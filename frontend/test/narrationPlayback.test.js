import test from 'node:test'
import assert from 'node:assert/strict'
import { useNarrationPlayer } from '../src/student/composables/useNarrationPlayer.js'
import { useStudentSession } from '../src/student/composables/useStudentSession.js'
import { describeEffectivePlaybackState, PLAYER_STATES } from '../src/student/kernel/narrationEngine.js'
import {
  appendSseAuthQuery,
  buildStudentAuthHeaders,
  buildTeacherAuthHeaders,
  isDemoAuthAllowed,
} from '../src/api/authContext.js'

function installFakeSpeech({ voices = [{ lang: 'zh-CN', name: 'MockZH' }] } = {}) {
  const spoken = []
  let cancelCount = 0
  class FakeUtterance {
    constructor(text) {
      this.text = text
      this.lang = ''
      this.rate = 1
      this.voice = null
      this.onstart = null
      this.onend = null
      this.onerror = null
      this.onboundary = null
    }
  }
  const fakeSynth = {
    getVoices: () => voices,
    addEventListener: () => {},
    removeEventListener: () => {},
    cancel: () => { cancelCount++ },
    speak: (utterance) => { spoken.push(utterance) },
  }
  const prevSynth = globalThis.speechSynthesis
  const prevUtterance = globalThis.SpeechSynthesisUtterance
  globalThis.speechSynthesis = fakeSynth
  globalThis.SpeechSynthesisUtterance = FakeUtterance
  return {
    spoken,
    getCancelCount: () => cancelCount,
    restore() {
      if (prevSynth === undefined) delete globalThis.speechSynthesis
      else globalThis.speechSynthesis = prevSynth
      if (prevUtterance === undefined) delete globalThis.SpeechSynthesisUtterance
      else globalThis.SpeechSynthesisUtterance = prevUtterance
    },
  }
}

const sampleScript = {
  scriptId: 'scr-1',
  versionId: 'ver-1',
  segments: [
    {
      segmentId: 'seg-1',
      blockId: 'blk-1',
      title: '第一节 通分引入',
      knowledgePoint: '通分',
      spokenText: '我们先把异分母分数化为同分母分数。',
      sentences: [{ text: '我们先把异分母分数化为同分母分数。', speechText: '我们先把异分母分数化为同分母分数。', estimatedDurationMs: 2000 }],
    },
    {
      segmentId: 'seg-2',
      blockId: 'blk-2',
      title: '第二节 最小公倍数',
      knowledgePoint: '最小公倍数',
      spokenText: '求分母的最小公倍数作为公分母。',
      sentences: [{ text: '求分母的最小公倍数作为公分母。', speechText: '求分母的最小公倍数作为公分母。', estimatedDurationMs: 2000 }],
    },
  ],
}

const disabledTtsCapability = { configured: false, available: false, degradedReason: '未配置云端语音' }

function makeMockSessionEnv({ failPause = false, initialState = 'IDLE' } = {}) {
  let version = 1
  const actions = []
  let serverState = initialState
  let currentBookmark = {
    versionId: 'ver-1', scriptId: 'scr-1', blockId: 'blk-1', knowledgePoint: '通分',
    segmentIndex: 0, sentenceIndex: 0, offsetMs: 0, playbackRate: 1,
  }
  const courseClient = {
    detail: async () => ({
      publication: { publicationId: 'pub-1', courseTitle: '分数加减法', versionNo: 1 },
      script: sampleScript,
      snapshot: { blocks: [] },
      ttsCapability: disabledTtsCapability,
    }),
    script: async () => sampleScript,
  }
  const learningClient = {
    startOrResume: async () => ({
      sessionId: 'ls-1', publicationId: 'pub-1', projectId: 'proj-1',
      scriptId: 'scr-1', versionId: 'ver-1', state: serverState,
      stateVersion: version, currentBookmark, masteryList: [],
    }),
    playback: async (_sid, payload) => {
      actions.push(payload)
      if (failPause && payload.action === 'PAUSE') {
        throw new Error('网络中断：暂停同步失败')
      }
      version++
      currentBookmark = payload.bookmark || currentBookmark
      if (payload.action === 'PLAY') serverState = 'PLAYING'
      else if (payload.action === 'PAUSE') serverState = 'PAUSED'
      else if (payload.action === 'COMPLETE_SEGMENT' && payload.completedSegmentId === 'seg-2') serverState = 'COMPLETED'
      return {
        sessionId: 'ls-1', publicationId: 'pub-1', projectId: 'proj-1',
        scriptId: 'scr-1', versionId: 'ver-1', state: serverState,
        stateVersion: version, currentBookmark, masteryList: [],
      }
    },
  }
  const qaClient = { listTurns: async () => [] }
  return { actions, courseClient, learningClient, qaClient }
}

test('P0-03: before onstart playing is false and playerState is PREPARING', async () => {
  const speech = installFakeSpeech()
  try {
    const player = useNarrationPlayer({ startTimeoutMs: 500 })
    await player.configure(sampleScript, disabledTtsCapability)
    const runPromise = player.playSegment({ segmentIndex: 0, sentenceIndex: 0, offsetMs: 0, playbackRate: 1 })
    await new Promise(r => setTimeout(r, 10))

    assert.equal(speech.spoken.length, 1)
    assert.equal(player.playing.value, false)
    assert.equal(player.playerState.value, PLAYER_STATES.PREPARING)
    assert.equal(describeEffectivePlaybackState('PLAYING', player.playerState.value).label, '准备讲授')

    player.stop()
    const finished = await runPromise
    assert.equal(finished, false)
  } finally {
    speech.restore()
  }
})

test('P0-03: onend without onstart must return finished=false and mark UNAVAILABLE without completing segment', async () => {
  const speech = installFakeSpeech()
  try {
    const env = makeMockSessionEnv()
    const session = useStudentSession({
      learningApi: env.learningClient,
      studentCourseApi: env.courseClient,
      studentQaApi: env.qaClient,
      playerOptions: { startTimeoutMs: 500 },
    })
    await session.loadCourseAndSession('pub-1')
    await session.play()
    await new Promise(r => setTimeout(r, 15))

    assert.equal(speech.spoken.length, 1)
    assert.equal(session.playing.value, false)
    // Simulate broken engine firing onend without onstart
    speech.spoken[0].onend()
    await new Promise(r => setTimeout(r, 30))

    assert.equal(session.player.playerState.value, PLAYER_STATES.UNAVAILABLE)
    assert.equal(session.playing.value, false)
    assert.equal(session.bookmark.value.segmentIndex, 0)
    assert.equal(env.actions.some(a => a.action === 'COMPLETE_SEGMENT'), false)
    assert.equal(env.actions.some(a => a.action === 'PAUSE'), true)
  } finally {
    speech.restore()
  }
})

test('P0-03: normal onstart -> onend sets SPEAKING then completes segment and advances', async () => {
  const speech = installFakeSpeech()
  try {
    const env = makeMockSessionEnv()
    const session = useStudentSession({
      learningApi: env.learningClient,
      studentCourseApi: env.courseClient,
      studentQaApi: env.qaClient,
      playerOptions: { startTimeoutMs: 500 },
    })
    await session.loadCourseAndSession('pub-1')
    await session.play()
    await new Promise(r => setTimeout(r, 15))

    assert.equal(session.playing.value, false)
    speech.spoken[0].onstart()
    assert.equal(session.player.playerState.value, PLAYER_STATES.SPEAKING)
    assert.equal(session.playing.value, true)
    assert.equal(session.effectiveState.value.label, '讲授中')

    speech.spoken[0].onend()
    await new Promise(r => setTimeout(r, 30))

    assert.equal(env.actions.some(a => a.action === 'COMPLETE_SEGMENT' && a.completedSegmentId === 'seg-1'), true)
    assert.equal(session.bookmark.value.segmentIndex, 1)
    session.dispose()
  } finally {
    speech.restore()
  }
})

test('P0-03: start timeout marks UNAVAILABLE and does not advance progress', async () => {
  const speech = installFakeSpeech()
  try {
    const env = makeMockSessionEnv()
    const session = useStudentSession({
      learningApi: env.learningClient,
      studentCourseApi: env.courseClient,
      studentQaApi: env.qaClient,
      playerOptions: { startTimeoutMs: 40 },
    })
    await session.loadCourseAndSession('pub-1')
    await session.play()
    await new Promise(r => setTimeout(r, 90))

    assert.equal(session.player.playerState.value, PLAYER_STATES.UNAVAILABLE)
    assert.equal(session.playing.value, false)
    assert.equal(session.bookmark.value.segmentIndex, 0)
    assert.equal(env.actions.some(a => a.action === 'COMPLETE_SEGMENT'), false)
  } finally {
    speech.restore()
  }
})

test('P0-03: explicit cancel and late events from cancelled utterance are ignored and do not complete', async () => {
  const speech = installFakeSpeech()
  try {
    const player = useNarrationPlayer({ startTimeoutMs: 500 })
    await player.configure(sampleScript, disabledTtsCapability)
    const p1 = player.playSegment({ segmentIndex: 0, sentenceIndex: 0, offsetMs: 0, playbackRate: 1 })
    await new Promise(r => setTimeout(r, 10))
    const staleUtterance = speech.spoken[0]

    // Keep reference to original handlers before stop clears them, simulating a browser that caches callbacks
    const lateStart = staleUtterance.onstart
    const lateEnd = staleUtterance.onend
    const lateError = staleUtterance.onerror

    player.pause()
    const finished = await p1
    assert.equal(finished, false)
    assert.equal(player.playerState.value, PLAYER_STATES.PAUSED)

    // Fire stale callbacks after cancellation
    lateStart?.()
    lateEnd?.()
    lateError?.({ error: 'synthesis-failed' })
    assert.equal(player.playing.value, false)
    assert.equal(player.playerState.value, PLAYER_STATES.PAUSED)
  } finally {
    speech.restore()
  }
})

test('P0-03: lecture and QA speech are strictly mutually exclusive', async () => {
  const speech = installFakeSpeech()
  try {
    const player = useNarrationPlayer({ startTimeoutMs: 500 })
    await player.configure(sampleScript, disabledTtsCapability)
    const lecturePromise = player.playSegment({ segmentIndex: 0, sentenceIndex: 0, offsetMs: 0, playbackRate: 1 })
    await new Promise(r => setTimeout(r, 10))
    speech.spoken[0].onstart()
    assert.equal(player.sourceKind.value, 'lecture')
    assert.equal(player.playing.value, true)

    const qaPromise = player.speakOneShot('这是答疑回复', 1)
    assert.equal(await lecturePromise, false)
    await new Promise(r => setTimeout(r, 10))
    assert.equal(player.sourceKind.value, 'qa')
    assert.equal(speech.spoken.length, 2)
    assert.ok(speech.getCancelCount() >= 2)
    speech.spoken[1].onstart()
    speech.spoken[1].onend()
    assert.equal(await qaPromise, true)
    assert.equal(player.sourceKind.value, 'none')
  } finally {
    speech.restore()
  }
})

test('P0-03: unsupported Web Speech degrades to UNAVAILABLE without fake playing', async () => {
  const prevSynth = globalThis.speechSynthesis
  const prevUtterance = globalThis.SpeechSynthesisUtterance
  delete globalThis.speechSynthesis
  delete globalThis.SpeechSynthesisUtterance
  try {
    const player = useNarrationPlayer({ startTimeoutMs: 200 })
    await player.configure(sampleScript, disabledTtsCapability)
    assert.equal(player.playerState.value, PLAYER_STATES.UNAVAILABLE)
    const finished = await player.playSegment({ segmentIndex: 0, sentenceIndex: 0, offsetMs: 0, playbackRate: 1 })
    assert.equal(finished, false)
    assert.equal(player.playing.value, false)
    assert.equal(player.playerState.value, PLAYER_STATES.UNAVAILABLE)
  } finally {
    if (prevSynth !== undefined) globalThis.speechSynthesis = prevSynth
    if (prevUtterance !== undefined) globalThis.SpeechSynthesisUtterance = prevUtterance
  }
})

test('P0-03: pause sync failure keeps local UI honestly paused instead of showing speaking', async () => {
  const speech = installFakeSpeech()
  try {
    const env = makeMockSessionEnv({ failPause: true })
    const session = useStudentSession({
      learningApi: env.learningClient,
      studentCourseApi: env.courseClient,
      studentQaApi: env.qaClient,
      playerOptions: { startTimeoutMs: 500 },
    })
    await session.loadCourseAndSession('pub-1')
    await session.play()
    await new Promise(r => setTimeout(r, 15))
    speech.spoken[0].onstart()
    assert.equal(session.effectiveState.value.label, '讲授中')

    await assert.rejects(() => session.pause(), /暂停同步失败/)
    assert.equal(session.playing.value, false)
    assert.equal(session.localPaused.value, true)
    assert.equal(session.player.playerState.value, PLAYER_STATES.PAUSED)
    // Even though server state is still PLAYING, UI badge MUST stay paused!
    assert.equal(session.state.value, 'PLAYING')
    assert.equal(session.effectiveState.value.label, '已暂停')
  } finally {
    speech.restore()
  }
})

test('P0-03: rapid segment switching only speaks the latest selected segment', async () => {
  const speech = installFakeSpeech()
  try {
    const env = makeMockSessionEnv()
    const session = useStudentSession({
      learningApi: env.learningClient,
      studentCourseApi: env.courseClient,
      studentQaApi: env.qaClient,
      playerOptions: { startTimeoutMs: 500 },
    })
    await session.loadCourseAndSession('pub-1')
    await session.play()
    await new Promise(r => setTimeout(r, 15))
    speech.spoken[0].onstart()

    // Rapidly switch segments: 1 -> 0 -> 1
    const p1 = session.jumpToSegment(1)
    const p2 = session.jumpToSegment(0)
    const p3 = session.jumpToSegment(1)
    await Promise.all([p1, p2, p3])
    await new Promise(r => setTimeout(r, 20))

    const lastUtterance = speech.spoken[speech.spoken.length - 1]
    assert.match(lastUtterance.text, /最小公倍数/)
    assert.equal(session.bookmark.value.segmentIndex, 1)
    session.dispose()
  } finally {
    speech.restore()
  }
})

test('P0-02: frontend auth context disables demo ID fallback in production mode', () => {
  const prodEnv = { DEV: false, PROD: true }
  const devEnv = { DEV: true, PROD: false }

  assert.equal(isDemoAuthAllowed(prodEnv), false)
  assert.equal(isDemoAuthAllowed(devEnv), true)

  const prodTeacherHeaders = buildTeacherAuthHeaders(prodEnv)
  const prodStudentHeaders = buildStudentAuthHeaders(prodEnv)
  assert.equal(prodTeacherHeaders['X-Teacher-Id'], undefined)
  assert.equal(prodStudentHeaders['X-Student-Id'], undefined)
  assert.equal(appendSseAuthQuery('/api/projects/p1/events', 'TEACHER', prodEnv), '/api/projects/p1/events')

  const devTeacherHeaders = buildTeacherAuthHeaders(devEnv)
  const devStudentHeaders = buildStudentAuthHeaders(devEnv)
  assert.equal(devTeacherHeaders['X-Teacher-Id'], 'teacher-demo-01')
  assert.equal(devStudentHeaders['X-Student-Id'], 'student-demo-01')
})
