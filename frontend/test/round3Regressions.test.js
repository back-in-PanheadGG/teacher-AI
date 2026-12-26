import test from 'node:test'
import assert from 'node:assert/strict'
import { useNarrationPlayer } from '../src/student/composables/useNarrationPlayer.js'
import { useStudentSession } from '../src/student/composables/useStudentSession.js'
import { describeEffectivePlaybackState, PLAYER_STATES } from '../src/student/kernel/narrationEngine.js'
import {
  bootstrapAuthSession,
  buildStudentAuthHeaders,
  buildTeacherAuthHeaders,
  clearAuthSession,
  getFanyaSignedContext,
  hasTrustedCredentials,
  isAuthStorageDegraded,
  onAuthStorageDegraded,
  resetAuthMemoryForTest,
} from '../src/api/authContext.js'
import { navigateToCourse, navigateToStudentCatalog } from '../src/student/kernel/studentRouter.js'
import { readSseStream, useEventStream } from '../src/composables/useEventStream.js'
import {
  buildDebugStreamRequest,
  createPreviewWindowManager,
  downloadAuthenticatedExport,
  fetchAuthenticatedPreviewHtml,
  parseContentDispositionFilename,
} from '../src/api/resourceClient.js'

function installFakeSpeech() {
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
  const prevSynth = globalThis.speechSynthesis
  const prevUtterance = globalThis.SpeechSynthesisUtterance
  globalThis.speechSynthesis = {
    getVoices: () => [{ lang: 'zh-CN', name: 'MockZH' }],
    addEventListener: () => {},
    removeEventListener: () => {},
    cancel: () => { cancelCount++ },
    speak: (u) => { spoken.push(u) },
  }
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

const wait = (ms = 20) => new Promise(r => setTimeout(r, ms))

function makeSignedTestToken(userId, role, expEpochSec, courseId = '') {
  const payload = `${userId}|${role}|${expEpochSec}|${courseId}`
  const b64 = Buffer.from(payload, 'utf8').toString('base64url')
  return `v1.${b64}.${'a'.repeat(64)}`
}

function makeMultiSentenceScript() {
  return {
    scriptId: 'scr-multi',
    versionId: 'ver-multi',
    segments: [
      {
        segmentId: 'seg-1',
        blockId: 'blk-1',
        title: '一次函数图像',
        knowledgePoint: '斜率与截距',
        spokenText: '第一句导入。第二句推导。第三句总结。',
        sentences: [
          { text: '第一句导入。', speechText: '第一句导入。', estimatedDurationMs: 1200 },
          { text: '第二句推导。', speechText: '第二句推导。', estimatedDurationMs: 1200 },
          { text: '第三句总结。', speechText: '第三句总结。', estimatedDurationMs: 1200 },
        ],
      },
      {
        segmentId: 'seg-2',
        blockId: 'blk-2',
        title: '课堂练习',
        knowledgePoint: '一次函数练习',
        spokenText: '练习第一句。练习第二句。',
        sentences: [
          { text: '练习第一句。', speechText: '练习第一句。', estimatedDurationMs: 1000 },
          { text: '练习第二句。', speechText: '练习第二句。', estimatedDurationMs: 1000 },
        ],
      },
    ],
  }
}

function makeMockSessionEnv(script = makeMultiSentenceScript(), { failPause = false } = {}) {
  let version = 1
  const actions = []
  let serverState = 'IDLE'
  let resumeAnchor = null
  let currentBookmark = {
    versionId: script.versionId, scriptId: script.scriptId, blockId: script.segments[0].blockId,
    knowledgePoint: script.segments[0].knowledgePoint, segmentIndex: 0, sentenceIndex: 0, offsetMs: 0, playbackRate: 1,
  }
  const makeSession = () => ({
    sessionId: 'ls-multi', publicationId: 'pub-multi', projectId: 'proj-multi',
    scriptId: script.scriptId, versionId: script.versionId, state: serverState,
    stateVersion: version, currentBookmark, resumeAnchor, masteryList: [],
    completedSegmentIds: [], totalSegments: script.segments.length,
  })
  return {
    actions,
    getState: () => serverState,
    courseClient: {
      detail: async () => ({
        publication: { publicationId: 'pub-multi', courseTitle: '一次函数', versionNo: 1 },
        script,
        snapshot: { blocks: [{ blockId: 'blk-1', title: '一次函数图像' }] },
        ttsCapability: { configured: false, available: false, degradedReason: 'disabled' },
      }),
      script: async () => script,
    },
    learningClient: {
      startOrResume: async () => makeSession(),
      playback: async (_sid, payload) => {
        actions.push(payload)
        if (failPause && payload.action === 'PAUSE') throw new Error('pause sync failed')
        version++
        currentBookmark = payload.bookmark || currentBookmark
        if (payload.action === 'PLAY') serverState = 'PLAYING'
        else if (payload.action === 'PAUSE') serverState = 'PAUSED'
        else if (payload.action === 'COMPLETE_SEGMENT' && payload.completedSegmentId === 'seg-2') serverState = 'COMPLETED'
        return makeSession()
      },
      interrupt: async (_sid, payload) => {
        actions.push({ action: 'INTERRUPT', ...payload })
        version++
        serverState = 'ANSWERING'
        resumeAnchor = { ...currentBookmark, ...(payload.bookmark || {}) }
        return makeSession()
      },
      resume: async () => {
        actions.push({ action: 'RESUME' })
        version++
        serverState = 'PLAYING'
        resumeAnchor = null
        return makeSession()
      },
    },
    qaClient: {
      listTurns: async () => [],
      askStream: async (_payload, handlers) => {
        handlers.onStart?.({ turnId: 'turn-1' })
        handlers.onDelta?.({ delta: '斜率决定直线的倾斜程度。' })
        handlers.onDone?.({
          turn: {
            turnId: 'turn-1', learningSessionId: 'ls-multi',
            answer: '斜率决定直线的倾斜程度。', speechText: '斜率决定直线的倾斜程度。',
          },
        })
      },
    },
  }
}

function withMockBrowserEnv({ hash = '', search = '', withSessionStorage = true } = {}, fn) {
  const prevWindow = globalThis.window
  const prevLocation = globalThis.location
  const prevSessionStorage = globalThis.sessionStorage
  const prevLocalStorage = globalThis.localStorage
  const prevHistory = globalThis.history

  const sessionMap = new Map()
  const localMap = new Map()
  const makeStorage = (map) => ({
    getItem: k => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => { map.set(k, String(v)) },
    removeItem: k => { map.delete(k) },
    clear: () => { map.clear() },
  })
  const loc = { hash, search, pathname: '/', origin: 'http://localhost' }
  const hist = {
    state: null,
    replaceState(_state, _title, nextUrl) {
      const parsed = new URL(nextUrl, 'http://localhost')
      loc.pathname = parsed.pathname
      loc.search = parsed.search
      loc.hash = parsed.hash
    },
  }
  globalThis.location = loc
  globalThis.window = { location: loc, history: hist }
  globalThis.history = hist
  globalThis.localStorage = makeStorage(localMap)
  if (withSessionStorage) {
    globalThis.sessionStorage = makeStorage(sessionMap)
  } else {
    delete globalThis.sessionStorage
  }
  clearAuthSession()

  const cleanup = () => {
    clearAuthSession()
    if (prevWindow === undefined) delete globalThis.window
    else globalThis.window = prevWindow
    if (prevLocation === undefined) delete globalThis.location
    else globalThis.location = prevLocation
    if (prevSessionStorage === undefined) delete globalThis.sessionStorage
    else globalThis.sessionStorage = prevSessionStorage
    if (prevLocalStorage === undefined) delete globalThis.localStorage
    else globalThis.localStorage = prevLocalStorage
    if (prevHistory === undefined) delete globalThis.history
    else globalThis.history = prevHistory
  }

  try {
    const res = fn({ loc, sessionMap, localMap })
    if (res && typeof res.then === 'function') {
      return res.finally(cleanup)
    }
    cleanup()
    return res
  } catch (err) {
    cleanup()
    throw err
  }
}

// =========================================================================
// P0-03 Multi-sentence playback & unified UI status tests (15 scenarios)
// =========================================================================

test('P0-03 (Round 3): 3 sentences normal playback re-enters PREPARING before each sentence and commits COMPLETE_SEGMENT once', async () => {
  const speech = installFakeSpeech()
  try {
    const env = makeMockSessionEnv()
    const session = useStudentSession({
      learningApi: env.learningClient,
      studentCourseApi: env.courseClient,
      studentQaApi: env.qaClient,
      playerOptions: { startTimeoutMs: 500 },
    })
    await session.loadCourseAndSession('pub-multi')
    await session.play()
    await wait()

    // Sentence 1 before onstart
    assert.equal(speech.spoken.length, 1)
    assert.equal(session.playing.value, false)
    assert.equal(session.player.preparing.value, true)
    assert.equal(session.player.playerState.value, PLAYER_STATES.PREPARING)
    assert.equal(session.effectiveState.value.label, '准备讲授')

    // Sentence 1 starts & finishes
    speech.spoken[0].onstart()
    assert.equal(session.playing.value, true)
    assert.equal(session.effectiveState.value.label, '讲授中')
    speech.spoken[0].onend()
    await wait()

    // Sentence 2 waiting for onstart -> MUST be PREPARING, playing=false!
    assert.equal(speech.spoken.length, 2)
    assert.equal(session.playing.value, false)
    assert.equal(session.player.preparing.value, true)
    assert.equal(session.player.playerState.value, PLAYER_STATES.PREPARING)
    assert.equal(session.effectiveState.value.label, '准备讲授')
    assert.equal(session.bookmark.value.sentenceIndex, 1)

    // Sentence 2 starts & finishes
    speech.spoken[1].onstart()
    assert.equal(session.playing.value, true)
    speech.spoken[1].onend()
    await wait()

    // Sentence 3 waiting for onstart -> MUST be PREPARING, playing=false!
    assert.equal(speech.spoken.length, 3)
    assert.equal(session.playing.value, false)
    assert.equal(session.player.playerState.value, PLAYER_STATES.PREPARING)
    assert.equal(session.bookmark.value.sentenceIndex, 2)

    // Sentence 3 starts & finishes -> commits COMPLETE_SEGMENT for seg-1 ONCE
    speech.spoken[2].onstart()
    assert.equal(session.playing.value, true)
    speech.spoken[2].onend()
    await wait(40)

    const completedSeg1 = env.actions.filter(a => a.action === 'COMPLETE_SEGMENT' && a.completedSegmentId === 'seg-1')
    assert.equal(completedSeg1.length, 1)
    assert.equal(session.bookmark.value.segmentIndex, 1)
    session.dispose()
  } finally {
    speech.restore()
  }
})

test('P0-03 (Round 3): sentence 2 ending without onstart or timing out never completes segment and preserves bookmark', async () => {
  const speech = installFakeSpeech()
  try {
    // Case A: sentence 2 fires onend without onstart
    const envA = makeMockSessionEnv()
    const sA = useStudentSession({
      learningApi: envA.learningClient,
      studentCourseApi: envA.courseClient,
      studentQaApi: envA.qaClient,
      playerOptions: { startTimeoutMs: 500 },
    })
    await sA.loadCourseAndSession('pub-multi')
    await sA.play()
    await wait()
    speech.spoken[0].onstart()
    speech.spoken[0].onend()
    await wait()
    assert.equal(sA.player.playerState.value, PLAYER_STATES.PREPARING)
    speech.spoken[1].onend() // no onstart!
    await wait(30)

    assert.equal(sA.player.playerState.value, PLAYER_STATES.UNAVAILABLE)
    assert.equal(sA.playing.value, false)
    assert.equal(sA.effectiveState.value.label, '语音不可用')
    assert.equal(sA.bookmark.value.segmentIndex, 0)
    assert.equal(sA.bookmark.value.sentenceIndex, 1)
    assert.equal(envA.actions.some(a => a.action === 'COMPLETE_SEGMENT'), false)
    sA.dispose()

    // Case B: sentence 2 start timeout
    const envB = makeMockSessionEnv()
    const sB = useStudentSession({
      learningApi: envB.learningClient,
      studentCourseApi: envB.courseClient,
      studentQaApi: envB.qaClient,
      playerOptions: { startTimeoutMs: 45 },
    })
    await sB.loadCourseAndSession('pub-multi')
    await sB.play()
    await wait(10)
    speech.spoken.at(-1).onstart()
    speech.spoken.at(-1).onend()
    await wait(90) // sentence 2 never fires onstart -> timeout!

    assert.equal(sB.player.playerState.value, PLAYER_STATES.UNAVAILABLE)
    assert.equal(sB.playing.value, false)
    assert.equal(sB.bookmark.value.segmentIndex, 0)
    assert.equal(sB.bookmark.value.sentenceIndex, 1)
    assert.equal(envB.actions.some(a => a.action === 'COMPLETE_SEGMENT'), false)
    sB.dispose()
  } finally {
    speech.restore()
  }
})

test('P0-03 (Round 3): pause during sentence 2, switch segment while preparing sentence 2, late callbacks, QA mutual exclusion & resume', async () => {
  const speech = installFakeSpeech()
  try {
    const env = makeMockSessionEnv()
    const session = useStudentSession({
      learningApi: env.learningClient,
      studentCourseApi: env.courseClient,
      studentQaApi: env.qaClient,
      playerOptions: { startTimeoutMs: 500 },
    })
    await session.loadCourseAndSession('pub-multi')
    await session.play()
    await wait()

    // Finish sentence 1, enter sentence 2 PREPARING
    speech.spoken[0].onstart()
    speech.spoken[0].onend()
    await wait()
    const sent2 = speech.spoken[1]
    const lateEnd = sent2.onend
    const lateError = sent2.onerror

    // Switch segment while sentence 2 is waiting for onstart
    await session.jumpToSegment(1)
    await wait()
    assert.equal(session.bookmark.value.segmentIndex, 1)
    assert.equal(session.player.playerState.value, PLAYER_STATES.PREPARING)

    // Late onend / onerror from old sentence 2 MUST be ignored
    lateEnd?.()
    lateError?.({ error: 'synthesis-failed' })
    assert.equal(session.player.playerState.value, PLAYER_STATES.PREPARING)

    // Start seg-2 sentence 0, then pause manually
    speech.spoken.at(-1).onstart()
    assert.equal(session.playing.value, true)
    await session.pause()
    assert.equal(session.playing.value, false)
    assert.equal(session.effectiveState.value.label, '已暂停')

    // Interrupt with QA + read answer -> effectiveState distinguishes 正在答疑 / 正在朗读回答 -> resume lecture
    session.speakAnswers.value = true
    const qaPromise = session.interruptWithQuestion('什么是斜率？')
    await wait(30)
    // QA speakOneShot queued
    const qaUtterance = speech.spoken.at(-1)
    assert.equal(session.player.sourceKind.value, 'qa')
    assert.equal(session.effectiveState.value.label, '准备朗读回答')
    qaUtterance.onstart()
    assert.equal(session.effectiveState.value.label, '正在朗读回答')

    // Resume lecture while QA is speaking -> cancels QA speech and starts lecture
    const resumePromise = session.resumeLecture()
    await Promise.all([qaPromise, resumePromise])
    await wait()
    assert.equal(session.player.sourceKind.value, 'lecture')
    assert.equal(session.effectiveState.value.label, '准备讲授')

    // Dispose (page unmount) and verify late callbacks are harmless
    const unmountUtterance = speech.spoken.at(-1)
    const lateStart = unmountUtterance.onstart
    const lateUnmountEnd = unmountUtterance.onend
    session.dispose()
    lateStart?.()
    lateUnmountEnd?.()
    assert.equal(session.playing.value, false)
  } finally {
    speech.restore()
  }
})

test('P0-03 (Round 3): RealtimeQaDrawer & global status helper distinguish all required labels', () => {
  assert.equal(describeEffectivePlaybackState('PLAYING', PLAYER_STATES.SPEAKING).label, '讲授中')
  assert.equal(describeEffectivePlaybackState('PLAYING', PLAYER_STATES.PREPARING).label, '准备讲授')
  assert.equal(describeEffectivePlaybackState('ANSWERING', PLAYER_STATES.PAUSED).label, '正在答疑')
  assert.equal(describeEffectivePlaybackState('ANSWERING', PLAYER_STATES.SPEAKING, false, { sourceKind: 'qa' }).label, '正在朗读回答')
  assert.equal(describeEffectivePlaybackState('PLAYING', PLAYER_STATES.PAUSED, true).label, '已暂停')
  assert.equal(describeEffectivePlaybackState('PLAYING', PLAYER_STATES.UNAVAILABLE).label, '语音不可用')
})

// =========================================================================
// R3: Student auth session across routing, search, Fanya, refresh, expiry, switching
// =========================================================================

test('R3 (Round 3): hash token survives navigateToCourse, refresh, catalog return, and strips sensitive URL params without writing localStorage', () => {
  const futureExp = Math.floor(Date.now() / 1000) + 3600
  const stuTokenA = makeSignedTestToken('stu-alice', 'STUDENT', futureExp)
  const stuTokenB = makeSignedTestToken('stu-bob', 'STUDENT', futureExp)

  withMockBrowserEnv({ hash: `#/student?token=${stuTokenA}`, withSessionStorage: true }, ({ loc, localMap }) => {
    const prod = { PROD: true, DEV: false }
    const before = buildStudentAuthHeaders(prod)
    assert.equal(before.Authorization, `Bearer ${stuTokenA}`)
    // Sensitive token stripped from URL after session established & NEVER written to localStorage
    assert.equal(loc.hash.includes('token='), false)
    assert.equal(localMap.size, 0)

    // Navigate to course & back to catalog -> auth preserved
    navigateToCourse('pub-course-1')
    assert.equal(buildStudentAuthHeaders(prod).Authorization, `Bearer ${stuTokenA}`)
    navigateToStudentCatalog()
    assert.equal(buildStudentAuthHeaders(prod).Authorization, `Bearer ${stuTokenA}`)

    // Switch identity to Student B in same browser session -> replaces A cleanly
    loc.hash = `#/student?token=${stuTokenB}`
    assert.equal(buildStudentAuthHeaders(prod).Authorization, `Bearer ${stuTokenB}`)

    // Teacher headers do NOT get polluted by a student v1 token
    assert.equal(buildTeacherAuthHeaders(prod).Authorization, undefined)

    // Clear session -> prod does NOT fall back to demo student ID
    clearAuthSession()
    const afterClear = buildStudentAuthHeaders(prod)
    assert.equal(afterClear.Authorization, undefined)
    assert.equal(afterClear['X-Student-Id'], undefined)
    assert.equal(hasTrustedCredentials(), false)
  })
})

test('R3 (Round 3): works in headless/no-sessionStorage mode (QA probe), search params, Fanya embed, and rejects expired token', () => {
  // 1. Headless mode without sessionStorage (matches QA verify.mjs)
  withMockBrowserEnv({ hash: '#/student?token=local-fixture', withSessionStorage: false }, () => {
    const prod = { PROD: true, DEV: false }
    assert.equal(buildStudentAuthHeaders(prod).Authorization, 'Bearer local-fixture')
    navigateToCourse('fixture')
    assert.equal(buildStudentAuthHeaders(prod).Authorization, 'Bearer local-fixture')
  })

  // 2. Search param + Fanya embed context preserved across navigation
  const ts = String(Math.floor(Date.now() / 1000))
  withMockBrowserEnv({
    hash: '#/embed/fanya/pub-1',
    search: `?fanyaUserId=fy-stu-1&fanyaRole=STUDENT&fanyaCourseId=c-9&fanyaTimestamp=${ts}&fanyaSignature=${'b'.repeat(64)}`,
  }, () => {
    const prod = { PROD: true, DEV: false }
    const h1 = buildStudentAuthHeaders(prod)
    assert.equal(h1['X-Fanya-User-Id'], 'fy-stu-1')
    assert.equal(h1['X-Fanya-Signature'], 'b'.repeat(64))
    navigateToCourse('pub-2', { embedded: true, fanyaUserId: 'fy-stu-1', fanyaCourseId: 'c-9' })
    const h2 = buildStudentAuthHeaders(prod)
    assert.equal(h2['X-Fanya-User-Id'], 'fy-stu-1')
    assert.equal(h2['X-Fanya-Signature'], 'b'.repeat(64))
    assert.equal(getFanyaSignedContext().embed, 'fanya')
  })

  // 3. Expired v1 token is immediately rejected and cleared
  const expiredToken = makeSignedTestToken('stu-expired', 'STUDENT', Math.floor(Date.now() / 1000) - 60)
  withMockBrowserEnv({ hash: `#/student?token=${expiredToken}` }, () => {
    const prod = { PROD: true, DEV: false }
    assert.equal(bootstrapAuthSession(), null)
    assert.equal(buildStudentAuthHeaders(prod).Authorization, undefined)
  })
})

// =========================================================================
// R2: Authenticated preview, export download, and fetch-based SSE streams
// =========================================================================

test('R2 (Round 3): teacher preview and export download send trusted headers, parse Chinese filenames, and reject JSON errors', async () => {
  const teacherToken = makeSignedTestToken('teacher-1', 'TEACHER', Math.floor(Date.now() / 1000) + 3600)
  await withMockBrowserEnv({ hash: `#/teacher?token=${teacherToken}` }, async () => {
    // 1. Authenticated HTML preview
    let seenHeaders = null
    const html = await fetchAuthenticatedPreviewHtml('ver-1', 123, {
      fetchImpl: async (url, init) => {
        seenHeaders = init.headers
        assert.match(url, /\/api\/versions\/ver-1\/preview\?t=123/)
        assert.equal(url.includes('token='), false)
        return {
          ok: true,
          status: 200,
          headers: new Headers({ 'content-type': 'text/html; charset=UTF-8' }),
          text: async () => '<!doctype html><h1>一次函数</h1>',
        }
      },
    })
    assert.equal(seenHeaders.Authorization, `Bearer ${teacherToken}`)
    assert.match(html, /一次函数/)

    // 2. Authenticated binary export download with RFC 5987 Chinese filename
    const downloaded = await downloadAuthenticatedExport('/api/exports/exp-1/download', 'fallback.docx', {
      fetchImpl: async (url, init) => {
        assert.equal(init.headers.Authorization, `Bearer ${teacherToken}`)
        assert.equal(url.includes('token='), false)
        return {
          ok: true,
          status: 200,
          headers: new Headers({
            'content-type': 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
            'content-disposition': "attachment; filename=\"lesson-v1.docx\"; filename*=UTF-8''%E4%B8%80%E6%AC%A1%E5%87%BD%E6%95%B0.docx",
          }),
          blob: async () => new Blob([new Uint8Array([0x50, 0x4b, 0x03, 0x04])], {
            type: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
          }),
        }
      },
    })
    assert.equal(downloaded.fileName, '一次函数.docx')
    assert.equal(downloaded.blob.size, 4)

    // 3. JSON business error on download MUST throw and never save as Office file
    await assert.rejects(
      () => downloadAuthenticatedExport('/api/exports/exp-bad/download', 'fallback.pptx', {
        fetchImpl: async () => ({
          ok: false,
          status: 401,
          headers: new Headers({ 'content-type': 'application/json' }),
          json: async () => ({ code: 40101, message: '未授权访问导出文件' }),
        }),
      }),
      /未授权访问导出文件/,
    )

    assert.equal(
      parseContentDispositionFilename("attachment; filename*=UTF-8''%E8%AF%BE%E4%BB%B6.pptx", 'x.pptx'),
      '课件.pptx',
    )
  })
})

test('R2 (Round 3): student & teacher debug SSE use authenticated fetch headers (no token or bare studentId in URL) and parse chunked UTF-8 multi-line SSE', async () => {
  const stuToken = makeSignedTestToken('stu-debug-1', 'STUDENT', Math.floor(Date.now() / 1000) + 3600)
  await withMockBrowserEnv({ hash: `#/student/course/pub-1?token=${stuToken}` }, async () => {
    const prod = { PROD: true, DEV: false }
    const req = buildDebugStreamRequest('sess-99', true, prod)
    assert.equal(req.url, '/api/code-sessions/sess-99/events')
    assert.equal(req.url.includes('studentId'), false)
    assert.equal(req.url.includes('token='), false)
    assert.equal(req.headers().Authorization, `Bearer ${stuToken}`)

    // Test chunked UTF-8 multi-byte split + multi-line data + event types + comments + disconnect
    const rawSse = ': heartbeat\n\nevent: connected\ndata: {"ok":true}\n\nevent: debug_event\ndata: {"line":1,\ndata: "msg":"中文分片测试"}\n\n'
    const fullBytes = new TextEncoder().encode(rawSse)
    // Split right in the middle of a multi-byte UTF-8 Chinese character!
    const cut = rawSse.indexOf('分') + 5
    const chunks = [fullBytes.slice(0, cut), fullBytes.slice(cut)]
    let idx = 0
    const received = []
    let connectedEventCount = 0

    const stream = useEventStream({
      fetch: async (url, init) => {
        assert.equal(url, '/api/code-sessions/sess-99/events')
        assert.equal(init.headers.Authorization, `Bearer ${stuToken}`)
        return {
          ok: true,
          status: 200,
          headers: new Headers({ 'content-type': 'text/event-stream' }),
          body: {
            getReader: () => ({
              read: async () => (idx < chunks.length ? { value: chunks[idx++], done: false } : { value: undefined, done: true }),
              cancel: async () => {},
            }),
          },
        }
      },
    })

    stream.connect(req.url, {
      connected: () => { connectedEventCount++ },
      debug_event: (ev) => { received.push(ev.data) },
    }, { transport: 'fetch', headers: req.headers })

    await wait(30)
    assert.equal(connectedEventCount, 1)
    assert.equal(received.length, 1)
    assert.deepEqual(JSON.parse(received[0]), { line: 1, msg: '中文分片测试' })
    stream.disconnect()
    assert.equal(stream.connected.value, false)

    // Verify 401 SSE response reports error cleanly
    const unauthorizedStream = useEventStream({
      fetch: async () => ({
        ok: false,
        status: 401,
        headers: new Headers({ 'content-type': 'application/json' }),
        json: async () => ({ code: 40101, message: '缺少有效身份凭证' }),
      }),
    })
    unauthorizedStream.connect(req.url, {}, { transport: 'fetch', headers: {} })
    await wait(20)
    assert.equal(unauthorizedStream.connected.value, false)
    assert.match(unauthorizedStream.error.value?.message || '', /缺少有效身份凭证/)
  })

  // Direct readSseStream abort test
  const ac = new AbortController()
  const events = []
  let calls = 0
  await readSseStream({
    read: async () => {
      calls++
      if (calls === 1) return { value: new TextEncoder().encode('event: ping\ndata: one\n\n'), done: false }
      ac.abort()
      return { value: new TextEncoder().encode('event: ping\ndata: two\n\n'), done: false }
    },
  }, { ping: e => events.push(e.data) }, ac.signal)
  assert.deepEqual(events, ['one'])
})

// =========================================================================
// Round 3 Audit Remediation Tests: N5 (SSE 503 reconnect), N6 (storage failure), N7 (preview popup)
// =========================================================================

test('N5: useEventStream reconnects with backoff after 503 -> 200, triggers onReconnect, stops on 401/403/disconnect/switch', async () => {
  const seenAcceptHeaders = []
  let attempts = 0
  let reconnectCallbacks = 0
  const taskUpdates = []
  let keepOpenResolve

  const stream = useEventStream({
    fetch: async (url, init) => {
      seenAcceptHeaders.push(init.headers?.Accept)
      attempts++
      if (attempts <= 2) {
        return new Response(JSON.stringify({ message: '服务暂不可用' }), {
          status: 503,
          headers: { 'content-type': 'application/json' },
        })
      }
      let sent = false
      return {
        ok: true,
        status: 200,
        headers: new Headers({ 'content-type': 'text/event-stream' }),
        body: {
          getReader: () => ({
            read: async () => {
              if (!sent) {
                sent = true
                return {
                  value: new TextEncoder().encode('event: task_update\ndata: {"taskId":"t-1","status":"SUCCEEDED"}\n\n'),
                  done: false,
                }
              }
              await new Promise(resolve => {
                keepOpenResolve = resolve
                init.signal?.addEventListener('abort', resolve, { once: true })
              })
              return { value: undefined, done: true }
            },
            cancel: async () => { keepOpenResolve?.() },
          }),
        },
      }
    },
  })

  stream.connect('/api/projects/p-1/events', {
    task_update: (ev) => taskUpdates.push(JSON.parse(ev.data)),
  }, {
    transport: 'fetch',
    reconnect: true,
    reconnectDelayMs: 10,
    maxReconnectDelayMs: 40,
    onReconnect: () => { reconnectCallbacks++ },
  })

  await wait(120)
  assert.equal(attempts, 3)
  assert.equal(stream.connected.value, true)
  assert.equal(reconnectCallbacks, 1)
  assert.deepEqual(taskUpdates, [{ taskId: 't-1', status: 'SUCCEEDED' }])
  assert.equal(seenAcceptHeaders[0], 'text/event-stream, application/json')

  // Manual disconnect cancels further retries
  stream.disconnect()
  assert.equal(stream.connected.value, false)

  // 401 and 403 MUST NOT reconnect
  for (const forbiddenStatus of [401, 403]) {
    let calls = 0
    const authStream = useEventStream({
      fetch: async () => {
        calls++
        return new Response('', { status: forbiddenStatus })
      },
    })
    authStream.connect('/api/projects/p-auth/events', {}, {
      transport: 'fetch',
      reconnect: true,
      reconnectDelayMs: 10,
    })
    await wait(60)
    assert.equal(calls, 1, `HTTP ${forbiddenStatus} must stop reconnecting`)
    authStream.disconnect()
  }

  // Project switch cancels pending reconnect of old project
  const urlsCalled = []
  const switchStream = useEventStream({
    fetch: async (url) => {
      urlsCalled.push(url)
      if (url.includes('p-old')) {
        return new Response('', { status: 503 })
      }
      return {
        ok: true,
        status: 200,
        headers: new Headers({ 'content-type': 'text/event-stream' }),
        body: {
          getReader: () => ({
            read: () => new Promise(() => {}),
            cancel: async () => {},
          }),
        },
      }
    },
  })
  switchStream.connect('/api/projects/p-old/events', {}, { transport: 'fetch', reconnect: true, reconnectDelayMs: 25 })
  await wait(10)
  switchStream.connect('/api/projects/p-new/events', {}, { transport: 'fetch', reconnect: true, reconnectDelayMs: 25 })
  await wait(80)
  assert.deepEqual(urlsCalled, ['/api/projects/p-old/events', '/api/projects/p-new/events'])
  switchStream.disconnect()
})

test('N6: authContext survives sessionStorage write failure in memory, notifies warning, never reuses stale old account, and resets on clear/expiry/refresh', () => {
  const now = 1_800_000_000
  const oldToken = makeSignedTestToken('stu-old', 'STUDENT', now + 3600)
  const newToken = makeSignedTestToken('stu-new', 'STUDENT', now + 3600)
  const shortLivedToken = makeSignedTestToken('stu-exp', 'STUDENT', now + 5)

  // Case 1: quota exceeded (getItem returns null, setItem throws)
  withMockBrowserEnv({ hash: `#/student?token=${newToken}` }, ({ loc }) => {
    const warnings = []
    const unsub = onAuthStorageDegraded(msg => warnings.push(msg))
    globalThis.sessionStorage = {
      getItem: () => null,
      setItem: () => { throw new Error('QuotaExceededError') },
      removeItem: () => {},
    }
    try {
      const h1 = buildStudentAuthHeaders({ PROD: true }, now)
      assert.equal(h1.Authorization, `Bearer ${newToken}`)
      assert.equal(loc.hash.includes('token='), false)
      assert.equal(isAuthStorageDegraded(), true)
      assert.equal(warnings.length, 1)

      // Subsequent reads in the same page MUST keep memory session (true -> true -> true)
      const h2 = buildStudentAuthHeaders({ PROD: true }, now)
      const h3 = buildStudentAuthHeaders({ PROD: true }, now)
      assert.equal(h2.Authorization, `Bearer ${newToken}`)
      assert.equal(h3.Authorization, `Bearer ${newToken}`)

      // Simulated page refresh loses memory-only session -> must re-enter
      resetAuthMemoryForTest()
      assert.equal(hasTrustedCredentials(now), false)
      assert.equal(buildStudentAuthHeaders({ PROD: true }, now).Authorization, undefined)
    } finally {
      unsub()
    }
  })

  // Case 2: storage already holds stale old account A, BOTH setItem and removeItem throw -> NEVER reuse old account A!
  withMockBrowserEnv({ hash: `#/student?token=${shortLivedToken}` }, () => {
    const stalePayload = JSON.stringify({ token: oldToken })
    globalThis.sessionStorage = {
      getItem: (k) => (k === 'teacherAiAuthSession' ? stalePayload : null),
      setItem: () => { throw new Error('QuotaExceededError') },
      removeItem: () => { throw new Error('SecurityError') },
    }
    // New user enters -> uses shortLivedToken, NOT oldToken
    assert.equal(buildStudentAuthHeaders({ PROD: true }, now).Authorization, `Bearer ${shortLivedToken}`)
    assert.equal(buildStudentAuthHeaders({ PROD: true }, now + 1).Authorization, `Bearer ${shortLivedToken}`)

    // After token expires -> returns NO auth (NEVER resurrects oldToken!)
    assert.equal(buildStudentAuthHeaders({ PROD: true }, now + 60).Authorization, undefined)
    assert.equal(hasTrustedCredentials(now + 60), false)

    // Explicit clearAuthSession -> stays cleared (NEVER resurrects oldToken!)
    clearAuthSession()
    assert.equal(buildStudentAuthHeaders({ PROD: true }, now).Authorization, undefined)
  })

  // Case 3: storage holds old account A, setItem throws, removeItem succeeds -> old account A is purged so refresh won't reuse A!
  withMockBrowserEnv({ hash: `#/student?token=${newToken}` }, ({ sessionMap }) => {
    sessionMap.set('teacherAiAuthSession', JSON.stringify({ token: oldToken }))
    globalThis.sessionStorage = {
      getItem: (k) => (sessionMap.has(k) ? sessionMap.get(k) : null),
      setItem: () => { throw new Error('QuotaExceededError') },
      removeItem: (k) => { sessionMap.delete(k) },
    }
    assert.equal(buildStudentAuthHeaders({ PROD: true }, now).Authorization, `Bearer ${newToken}`)
    assert.equal(sessionMap.has('teacherAiAuthSession'), false)

    // After refresh, user is logged out cleanly rather than silently logged in as old account A
    resetAuthMemoryForTest()
    assert.equal(buildStudentAuthHeaders({ PROD: true }, now).Authorization, undefined)
  })
})

test('N7: createPreviewWindowManager isolates opener without false popup warning, detects real block, and cleans up on unmount', async () => {
  const createdUrls = []
  const revokedUrls = []
  const timers = new Map()
  let nextTimerId = 1
  const urlApi = {
    createObjectURL: () => {
      const u = `blob:http://localhost/preview-${createdUrls.length + 1}`
      createdUrls.push(u)
      return u
    },
    revokeObjectURL: (u) => { revokedUrls.push(u) },
  }
  const setTimeoutFn = (fn) => {
    const id = nextTimerId++
    timers.set(id, fn)
    return id
  }
  const clearTimeoutFn = (id) => { timers.delete(id) }

  // 1. Popup allowed: opener cleared BEFORE navigation, no false block warning, delayed revoke
  const navOrder = []
  const fakePopup = {
    _opener: globalThis,
    set opener(v) {
      this._opener = v
      navOrder.push(`opener:${v}`)
    },
    get opener() { return this._opener },
    location: {
      replace(u) { navOrder.push(`nav:${u}`) },
    },
    closed: false,
    close() { this.closed = true },
  }
  const openCalls = []
  const manager = createPreviewWindowManager({
    windowObj: {
      open: (url, target, features) => {
        openCalls.push({ url, target, features })
        return fakePopup
      },
    },
    urlApi,
    setTimeoutFn,
    clearTimeoutFn,
    revokeDelayMs: 60_000,
  })

  const okRes = await manager.openHtmlPreview(async () => '<html><body>preview</body></html>')
  assert.equal(okRes.opened, true)
  assert.equal(okRes.blocked, false)
  assert.equal(openCalls[0].features, undefined)
  assert.equal(fakePopup.opener, null)
  assert.deepEqual(navOrder, ['opener:null', `nav:${okRes.blobUrl}`])
  assert.equal(revokedUrls.length, 0)
  assert.equal(manager.getActiveCount(), 1)

  // Delayed timer fires -> revokes Blob URL cleanly
  for (const fn of [...timers.values()]) fn()
  assert.deepEqual(revokedUrls, [okRes.blobUrl])
  assert.equal(manager.getActiveCount(), 0)

  // 2. Popup genuinely blocked (window.open returns null) -> blocked=true, zero Blob URLs leaked
  const blockedManager = createPreviewWindowManager({
    windowObj: { open: () => null },
    urlApi,
    setTimeoutFn,
    clearTimeoutFn,
  })
  const countBeforeBlock = createdUrls.length
  const blockedRes = await blockedManager.openHtmlPreview('<html></html>')
  assert.equal(blockedRes.opened, false)
  assert.equal(blockedRes.blocked, true)
  assert.equal(createdUrls.length, countBeforeBlock)

  // 3. Unmount cleanup (revokeAll) revokes active Blob URL and cancels pending timer
  const okRes2 = await manager.openHtmlPreview('<html>second</html>')
  assert.equal(manager.getActiveCount(), 1)
  manager.revokeAll()
  assert.equal(manager.getActiveCount(), 0)
  assert.ok(revokedUrls.includes(okRes2.blobUrl))

  // 4. Aborted mid-fetch closes blank popup without creating Blob URL
  fakePopup.closed = false
  const abortedRes = await manager.openHtmlPreview(async () => '<html>stale</html>', { shouldAbort: () => true })
  assert.equal(abortedRes.aborted, true)
  assert.equal(fakePopup.closed, true)
})
