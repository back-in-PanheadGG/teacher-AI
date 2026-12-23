import { computed, getCurrentScope, onScopeDispose, ref, shallowRef } from 'vue'
import { learningApi, studentCourseApi, studentQaApi } from '../api/studentApi'
import {
  buildBookmarkFromCursor, computeNextSegmentIndex, computePrevSegmentIndex,
  isStaleStateUpdate, normalizePlaybackRate, resolveSegmentAndSentence,
} from '../kernel/narrationEngine'
import { useNarrationPlayer } from './useNarrationPlayer'

export function useStudentSession() {
  const player = useNarrationPlayer()
  const course = shallowRef(null)
  const script = computed(() => course.value?.script)
  const session = shallowRef(null)
  const bookmark = shallowRef(null)
  const state = computed(() => session.value?.state)
  const masteryList = computed(() => session.value?.masteryList || [])
  const activeSupplement = computed(() => session.value?.activeSupplement)
  const loading = ref(false)
  const error = shallowRef(null)
  const turns = ref([])
  const streamingTurn = ref(null)
  const qaRequestEpoch = ref(0)
  const speakAnswers = ref(false)
  const quizFeedback = shallowRef(null)
  const playing = ref(false)
  const assessing = ref(false)
  let generation = 0
  let intent = 0
  let stream
  let lockingQuestion = false
  let resuming = false
  let queue = Promise.resolve()
  let lastReport = 0

  function cancelStream() {
    qaRequestEpoch.value++
    lockingQuestion = false
    stream?.abort()
    streamingTurn.value = null
  }

  function halt() {
    intent++
    playing.value = false
    player.stop()
    return intent
  }

  function dispose() {
    generation++
    halt()
    cancelStream()
    player.clear()
    session.value = course.value = bookmark.value = null
    turns.value = []
    quizFeedback.value = error.value = null
    loading.value = assessing.value = resuming = false
  }
  if (getCurrentScope()) onScopeDispose(dispose)

  // Serialize writes, including a final in-flight progress report. Read the
  // revision at dispatch time, never from the original UI event.
  function enqueue(task) {
    const current = generation
    const pending = queue.then(async () => {
      if (current !== generation || !session.value) return
      try {
        return await task()
      } catch (cause) {
        if (current !== generation) return
        error.value = cause
        halt()
        throw cause
      }
    })
    queue = pending.catch(() => {})
    return pending
  }

  async function write(method, payload) {
    const current = generation
    const { sessionId, stateVersion } = session.value
    const result = await learningApi[method](sessionId, { ...payload, expectedStateVersion: stateVersion })
    if (current !== generation) return
    const next = method === 'submitQuiz' ? result.session : result
    if (next.sessionId !== sessionId || isStaleStateUpdate(session.value.stateVersion, next.stateVersion)
      || next.stateVersion <= stateVersion) throw new Error('学习会话版本不一致，请重新加载课程')
    session.value = next
    if (method === 'submitQuiz') quizFeedback.value = result
    return next
  }

  function playback(action, position, completedSegmentId) {
    return write('playback', {
      action, bookmark: position, playbackRate: position.playbackRate, completedSegmentId,
    })
  }

  async function loadCourseAndSession(publicationId, { restart = false } = {}) {
    dispose()
    const current = generation
    loading.value = true
    try {
      const pack = await studentCourseApi.detail(publicationId)
      if (current !== generation) return
      if (!pack.script) pack.script = await studentCourseApi.script(publicationId)
      await queue
      if (current !== generation) return
      const start = learningApi.startOrResume(publicationId, restart)
      queue = start.catch(() => {})
      const saved = await start
      if (current !== generation) return
      if (!pack.script?.segments?.length || saved.publicationId !== publicationId
        || saved.scriptId !== pack.script.scriptId || saved.versionId !== pack.script.versionId
        || isStaleStateUpdate(null, saved.stateVersion)) {
        throw new Error('课程脚本与学习会话不一致，请重新加载')
      }
      const [history] = await Promise.all([
        studentQaApi.listTurns(saved.sessionId, 2147483647),
        player.configure(pack.script, pack.ttsCapability),
      ])
      if (current !== generation) return
      course.value = pack
      turns.value = history
      session.value = saved
      bookmark.value = saved.currentBookmark
      if (saved.state === 'PLAYING') {
        playing.value = true
        launch(intent)
      }
      return saved
    } catch (cause) {
      if (current !== generation) return
      error.value = cause
      throw cause
    } finally {
      if (current === generation) loading.value = false
    }
  }

  function at(segment, sentence = 0, offset = 0, rate = bookmark.value.playbackRate) {
    return buildBookmarkFromCursor(script.value, segment, sentence, offset, rate)
  }

  function launch(token) {
    narrate(token).catch(cause => {
      if (token !== intent) return
      error.value = cause
      halt()
    })
  }

  async function narrate(token) {
    while (token === intent && playing.value && state.value === 'PLAYING') {
      const position = bookmark.value
      const index = position.segmentIndex
      const segment = script.value.segments[index]
      lastReport = Date.now()
      const finished = await player.playSegment(position, (sentence, offset) => {
        if (token !== intent) return
        const cursor = at(index, sentence, offset)
        bookmark.value = cursor
        if (Date.now() - lastReport < 3000) return
        lastReport = Date.now()
        void enqueue(() => token === intent && playback('PROGRESS', cursor))
      })
      if (!finished || token !== intent) return
      const done = await enqueue(() => token === intent &&
        playback('COMPLETE_SEGMENT', bookmark.value, segment.segmentId))
      if (!done || token !== intent) return
      if (done.state === 'COMPLETED') {
        playing.value = false
        return
      }
      // Reaching the last segment after a seek does not imply course completion.
      if (index + 1 >= script.value.segments.length) {
        await pause()
        return
      }
      bookmark.value = at(index + 1)
      await enqueue(() => token === intent && playback('PROGRESS', bookmark.value))
    }
  }

  function canControl() {
    return !lockingQuestion && ['IDLE', 'PAUSED', 'PLAYING', 'COMPLETED'].includes(state.value)
  }

  async function control(action, position, shouldPlay) {
    if (!canControl()) return
    const token = halt()
    playing.value = shouldPlay
    bookmark.value = position
    const next = await enqueue(() => playback(action, position))
    if (!next || token !== intent) return
    bookmark.value = next.currentBookmark
    if (shouldPlay && next.state === 'PLAYING') launch(token)
    return next
  }

  function play() {
    if (state.value === 'RESUMING') return resumeLecture()
    return control('PLAY', bookmark.value, true)
  }

  function pause() {
    if (!canControl()) {
      halt()
      return
    }
    return control('PAUSE', bookmark.value, false)
  }

  function jumpToSegment(index) {
    if (canControl()) return control('SEEK', at(index), playing.value)
  }

  function setRate(rate) {
    if (!canControl()) return
    const position = { ...bookmark.value, playbackRate: normalizePlaybackRate(rate) }
    return control('SEEK', position, playing.value)
  }

  async function interruptWithQuestion(question, { mode = 'QUESTION', inputType = 'TEXT' } = {}) {
    if (!session.value || !question?.trim()) return
    halt()
    cancelStream()
    const epoch = qaRequestEpoch.value
    const voiceIntent = intent
    lockingQuestion = true
    const position = bookmark.value
    const locked = await enqueue(async () => {
      if (epoch !== qaRequestEpoch.value) return
      if (['IDLE', 'COMPLETED'].includes(state.value)) await playback('PAUSE', position)
      if (epoch !== qaRequestEpoch.value) return
      if (state.value === 'ANSWERING') return session.value
      return write('interrupt', { bookmark: position, reason: 'QUESTION' })
    }).finally(() => {
      if (epoch === qaRequestEpoch.value) lockingQuestion = false
    })
    if (!locked || epoch !== qaRequestEpoch.value) return
    const { sessionId, publicationId, projectId, stateVersion, resumeAnchor } = locked
    const { segmentIndex, sentenceIndex, blockId, knowledgePoint, versionId, scriptId } = resumeAnchor
    const { segment, sentence } = resolveSegmentAndSentence(script.value, segmentIndex, sentenceIndex)
    const anchor = {
      publicationId, projectId, versionId, scriptId, blockId, knowledgePoint, segmentIndex, sentenceIndex,
      blockTitle: segment.title, spokenSnippet: sentence?.text || segment.spokenText,
      codeSnippet: course.value.snapshot?.blocks?.find(b => b.blockId === blockId)?.codePayload?.sourceCode,
    }
    const payload = {
      learningSessionId: sessionId, publicationId, mode, inputType, question: question.trim(),
      anchor, expectedStateVersion: stateVersion,
    }
    stream = new AbortController()
    const { signal } = stream
    const valid = () => epoch === qaRequestEpoch.value && !signal.aborted &&
      session.value?.sessionId === sessionId && session.value.stateVersion === stateVersion
    streamingTurn.value = { question: payload.question, answer: '', citations: [] }
    let answer
    try {
      await studentQaApi.askStream(payload, {
        onStart(data) {
          if (valid()) streamingTurn.value.turnId = data.turnId
        },
        onCitations({ citations, evidenceInsufficient, evidenceNotice }) {
          if (valid()) Object.assign(streamingTurn.value, { citations, evidenceInsufficient, evidenceNotice })
        },
        onDelta({ delta }) {
          if (valid()) streamingTurn.value.answer += delta || ''
        },
        onDone({ turn }) {
          if (!valid()) return
          if (turn?.learningSessionId !== sessionId || turn.turnId !== streamingTurn.value.turnId) {
            throw new Error('答疑记录与当前请求不一致')
          }
          answer = turn
          turns.value.push(turn)
          streamingTurn.value = null
        },
      }, signal)
      if (valid() && answer && speakAnswers.value && voiceIntent === intent) {
        const text = [answer.evidenceInsufficient && answer.evidenceNotice, answer.answer?.slice(0, 240)]
          .filter(Boolean).join('。')
        await player.speakOneShot(text, position.playbackRate)
      }
      if (valid()) return answer
    } catch (cause) {
      if (!valid()) return
      error.value = cause
      throw cause
    } finally {
      if (epoch === qaRequestEpoch.value) streamingTurn.value = null
    }
  }

  async function submitUnderstanding(signal, feedbackText = '') {
    if (lockingQuestion || resuming || assessing.value || streamingTurn.value ||
      !['ANSWERING', 'SUPPLEMENTING'].includes(state.value)) return
    halt()
    cancelStream()
    assessing.value = true
    const current = generation
    const turnId = turns.value.findLast(turn => turn.blockId === session.value.resumeAnchor?.blockId)?.turnId
    try {
      return await enqueue(() => write('assess', { turnId, explicitSignal: signal, studentFeedback: feedbackText }))
    } finally {
      if (current === generation) assessing.value = false
    }
  }

  function submitQuizAnswer(quizId, blockId, selectedKey) {
    if (lockingQuestion || resuming || assessing.value || !['PLAYING', 'PAUSED', 'SUPPLEMENTING'].includes(state.value)) return
    return enqueue(() => write('submitQuiz', { quizId, blockId, selectedKey }))
  }

  async function resumeLecture({ skipSupplement = false, replayCurrentSegment = false } = {}) {
    if (resuming || assessing.value || !['ANSWERING', 'ASSESSING', 'SUPPLEMENTING', 'RESUMING'].includes(state.value)) return
    cancelStream()
    const token = halt()
    const current = generation
    resuming = true
    const next = await enqueue(() => write('resume', { skipSupplement, replayCurrentSegment })).finally(() => {
      if (current === generation) resuming = false
    })
    if (!next || token !== intent) return
    bookmark.value = next.currentBookmark
    playing.value = true
    if (next.resumeBridgeText) await player.speakOneShot(next.resumeBridgeText, bookmark.value.playbackRate)
    if (token === intent) launch(token)
    return next
  }

  return {
    course, script, session, state, bookmark, masteryList, activeSupplement, loading, error,
    turns, streamingTurn, qaRequestEpoch, speakAnswers, assessing, quizFeedback, player, playing,
    loadCourseAndSession, play, pause, togglePlay: () => playing.value ? pause() : play(),
    prevSegment: () => jumpToSegment(computePrevSegmentIndex(script.value, bookmark.value?.segmentIndex)),
    nextSegment: () => jumpToSegment(computeNextSegmentIndex(script.value, bookmark.value?.segmentIndex)),
    replaySegment: () => canControl() && control('PLAY', at(bookmark.value.segmentIndex), true),
    jumpToSegment, setRate, interruptWithQuestion, submitUnderstanding, submitQuizAnswer, resumeLecture, dispose,
  }
}

