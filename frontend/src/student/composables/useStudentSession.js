import { computed, getCurrentScope, onScopeDispose, ref, shallowRef } from 'vue'
import { learningApi, studentCourseApi, studentQaApi } from '../api/studentApi.js'
import {
  buildBookmarkFromCursor, computeNextSegmentIndex, computePrevSegmentIndex,
  describeEffectivePlaybackState, isStaleStateUpdate, normalizePlaybackRate,
  PLAYER_STATES, resolveSegmentAndSentence,
} from '../kernel/narrationEngine.js'
import { useNarrationPlayer } from './useNarrationPlayer.js'
import { toSpeechText } from '../../utils/markdown.js'

export function useStudentSession(deps = {}) {
  const learningClient = deps.learningApi ?? learningApi
  const courseClient = deps.studentCourseApi ?? studentCourseApi
  const qaClient = deps.studentQaApi ?? studentQaApi
  const player = deps.player ?? useNarrationPlayer(deps.playerOptions)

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
  // lectureIntent 表示用户当前希望进行讲授（可能处于 PREPARING 或 SPEAKING）
  const lectureIntent = ref(false)
  const localPaused = ref(false)
  // 对外暴露的 playing 严格反映本地真实正在播放（收到 onstart/playing），绝不提前伪报
  const playing = computed(() =>
    lectureIntent.value && !localPaused.value && player.playerState.value === PLAYER_STATES.SPEAKING)
  const assessing = ref(false)
  const effectiveState = computed(() =>
    describeEffectivePlaybackState(state.value, player.playerState.value, localPaused.value, {
      sourceKind: player.sourceKind.value,
      streaming: Boolean(streamingTurn.value),
      assessing: assessing.value,
    }))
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

  function halt(pauseLocally = true) {
    intent++
    lectureIntent.value = false
    localPaused.value = pauseLocally
    if (pauseLocally) player.pause()
    else player.stop()
    return intent
  }

  function dispose() {
    generation++
    halt(false)
    cancelStream()
    player.clear()
    session.value = course.value = bookmark.value = null
    turns.value = []
    quizFeedback.value = error.value = null
    loading.value = assessing.value = resuming = false
    localPaused.value = false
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
        halt(true)
        throw cause
      }
    })
    queue = pending.catch(() => {})
    return pending
  }

  async function write(method, payload) {
    const current = generation
    const { sessionId, stateVersion } = session.value
    const result = await learningClient[method](sessionId, { ...payload, expectedStateVersion: stateVersion })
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
      const pack = await courseClient.detail(publicationId)
      if (current !== generation) return
      if (!pack.script) pack.script = await courseClient.script(publicationId)
      await queue
      if (current !== generation) return
      const start = learningClient.startOrResume(publicationId, restart)
      queue = start.catch(() => {})
      const saved = await start
      if (current !== generation) return
      if (!pack.script?.segments?.length || saved.publicationId !== publicationId
        || saved.scriptId !== pack.script.scriptId || saved.versionId !== pack.script.versionId
        || isStaleStateUpdate(null, saved.stateVersion)) {
        throw new Error('课程脚本与学习会话不一致，请重新加载')
      }
      const [history] = await Promise.all([
        qaClient.listTurns(saved.sessionId, 2147483647),
        player.configure(pack.script, pack.ttsCapability),
      ])
      if (current !== generation) return
      course.value = pack
      turns.value = history
      session.value = saved
      bookmark.value = saved.currentBookmark
      if (saved.state === 'PLAYING') {
        localPaused.value = false
        lectureIntent.value = true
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
      halt(true)
    })
  }

  async function narrate(token) {
    while (token === intent && lectureIntent.value && state.value === 'PLAYING') {
      const position = bookmark.value
      const index = position.segmentIndex
      const segment = script.value.segments[index]
      let lastValidBookmark = position
      lastReport = Date.now()
      const finished = await player.playSegment(position, (sentence, offset) => {
        if (token !== intent) return
        const cursor = at(index, sentence, offset)
        lastValidBookmark = cursor
        bookmark.value = cursor
        if (Date.now() - lastReport < 3000) return
        lastReport = Date.now()
        void enqueue(() => token === intent && playback('PROGRESS', cursor)).catch(() => {})
      })
      if (finished !== true || token !== intent || player.playerState.value !== PLAYER_STATES.FINISHED) {
        // 保留失败前最后有效书签，绝不因故障自动跳段或提交 COMPLETE_SEGMENT
        if (token === intent) {
          bookmark.value = lastValidBookmark
          lectureIntent.value = false
          localPaused.value = true
          if (state.value === 'PLAYING'
            && [PLAYER_STATES.BLOCKED, PLAYER_STATES.UNAVAILABLE].includes(player.playerState.value)) {
            void enqueue(() => token === intent && state.value === 'PLAYING'
              && playback('PAUSE', lastValidBookmark)).catch(() => {})
          }
        }
        return
      }
      const done = await enqueue(() => token === intent &&
        playback('COMPLETE_SEGMENT', bookmark.value, segment.segmentId))
      if (!done || token !== intent) return
      if (done.state === 'COMPLETED') {
        lectureIntent.value = false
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
    const token = halt(!shouldPlay)
    localPaused.value = !shouldPlay
    lectureIntent.value = shouldPlay
    bookmark.value = position
    const next = await enqueue(() => playback(action, position))
    if (!next || token !== intent) return
    bookmark.value = next.currentBookmark
    if (shouldPlay && next.state === 'PLAYING') {
      localPaused.value = false
      launch(token)
    } else {
      lectureIntent.value = false
      localPaused.value = true
    }
    return next
  }

  function play() {
    if (state.value === 'RESUMING') return resumeLecture()
    return control('PLAY', bookmark.value, true)
  }

  function pause() {
    // 无论后端是否成功同步，先立即停止本地语音并保持本地真实暂停态
    const token = halt(true)
    if (!canControl()) {
      return Promise.resolve()
    }
    const position = bookmark.value
    return enqueue(() => {
      if (token !== intent) return
      return playback('PAUSE', position)
    }).catch(cause => {
      // 同步失败时维持本地暂停状态，绝不回滚为“讲授中”
      lectureIntent.value = false
      localPaused.value = true
      player.pause()
      throw cause
    })
  }

  function jumpToSegment(index) {
    const keepPlaying = lectureIntent.value && !localPaused.value
    if (canControl()) return control('SEEK', at(index), keepPlaying)
  }

  function setRate(rate) {
    if (!canControl()) return
    const keepPlaying = lectureIntent.value && !localPaused.value
    const position = { ...bookmark.value, playbackRate: normalizePlaybackRate(rate) }
    return control('SEEK', position, keepPlaying)
  }

  async function interruptWithQuestion(question, { mode = 'QUESTION', inputType = 'TEXT' } = {}) {
    if (!session.value || !question?.trim()) return
    halt(true)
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
    const qaStartAt = performance.now()
    let firstTokenMs = null
    streamingTurn.value = { question: payload.question, answer: '', citations: [], firstTokenLatencyMs: null }
    let answer
    try {
      await qaClient.askStream(payload, {
        onStart(data) {
          if (valid()) streamingTurn.value.turnId = data.turnId
        },
        onCitations({ citations, evidenceInsufficient, evidenceNotice }) {
          if (valid()) Object.assign(streamingTurn.value, { citations, evidenceInsufficient, evidenceNotice })
        },
        onDelta({ delta }) {
          if (valid()) {
            if (firstTokenMs === null && delta) {
              firstTokenMs = Math.round(performance.now() - qaStartAt)
              streamingTurn.value.firstTokenLatencyMs = firstTokenMs
            }
            streamingTurn.value.answer += delta || ''
          }
        },
        onDone({ turn, firstTokenLatencyMs, totalLatencyMs }) {
          if (!valid()) return
          if (turn?.learningSessionId !== sessionId || turn.turnId !== streamingTurn.value.turnId) {
            throw new Error('答疑记录与当前请求不一致')
          }
          const clientTotal = Math.round(performance.now() - qaStartAt)
          answer = {
            ...turn,
            firstTokenLatencyMs: turn.firstTokenLatencyMs ?? firstTokenLatencyMs ?? firstTokenMs,
            totalLatencyMs: turn.totalLatencyMs ?? totalLatencyMs ?? clientTotal,
          }
          turns.value.push(answer)
          streamingTurn.value = null
        },
      }, signal)
      if (valid() && answer && speakAnswers.value && voiceIntent === intent) {
        const spokenBody = answer.speechText || toSpeechText(answer.answer)
        const text = [answer.evidenceInsufficient && answer.evidenceNotice, spokenBody?.slice(0, 260)]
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
    halt(true)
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
    const token = halt(true)
    const current = generation
    resuming = true
    const next = await enqueue(() => write('resume', { skipSupplement, replayCurrentSegment })).finally(() => {
      if (current === generation) resuming = false
    })
    if (!next || token !== intent) return
    bookmark.value = next.currentBookmark
    localPaused.value = false
    lectureIntent.value = true
    if (next.resumeBridgeText) await player.speakOneShot(next.resumeBridgeText, bookmark.value.playbackRate)
    if (token === intent) launch(token)
    return next
  }

  function flushProgress() {
    if (!session.value || !bookmark.value || !['PLAYING', 'PAUSED'].includes(state.value)) return
    void enqueue(() => ['PLAYING', 'PAUSED'].includes(state.value) && playback('PROGRESS', bookmark.value)).catch(() => {})
  }

  return {
    course, script, session, state, effectiveState, bookmark, masteryList, activeSupplement, loading, error,
    turns, streamingTurn, qaRequestEpoch, speakAnswers, assessing, quizFeedback, player, playing, lectureIntent,
    localPaused,
    loadCourseAndSession, play, pause,
    togglePlay: () => (lectureIntent.value && !localPaused.value && player.active.value) ? pause() : play(),
    prevSegment: () => jumpToSegment(computePrevSegmentIndex(script.value, bookmark.value?.segmentIndex)),
    nextSegment: () => jumpToSegment(computeNextSegmentIndex(script.value, bookmark.value?.segmentIndex)),
    replaySegment: () => canControl() && control('PLAY', at(bookmark.value.segmentIndex), true),
    jumpToSegment, setRate, interruptWithQuestion, cancelStream, flushProgress,
    submitUnderstanding, submitQuizAnswer, resumeLecture, dispose,
  }
}
