export function normalizePlaybackRate(rate) {
  const value = Number(rate)
  return [0.75, 1, 1.25, 1.5, 2].includes(value) ? value : 1
}

function clamp(index, count) {
  return Math.max(0, Math.min(Math.trunc(index) || 0, count - 1))
}

export function resolveSegmentAndSentence(script, segmentIndex, sentenceIndex) {
  const segments = script?.segments || []
  segmentIndex = clamp(segmentIndex, segments.length)
  const segment = segments[segmentIndex] ?? null
  sentenceIndex = clamp(sentenceIndex, segment?.sentences?.length || 0)
  const sentence = segment?.sentences?.[sentenceIndex] ?? null
  return { segment, sentence, segmentIndex, sentenceIndex }
}

export function computeNextCursor(script, segmentIndex, sentenceIndex) {
  const pos = resolveSegmentAndSentence(script, segmentIndex, sentenceIndex)
  if (pos.sentenceIndex + 1 < pos.segment?.sentences?.length) {
    return { segmentIndex: pos.segmentIndex, sentenceIndex: pos.sentenceIndex + 1, completed: false }
  }
  if (pos.segmentIndex + 1 < script?.segments?.length) {
    return { segmentIndex: pos.segmentIndex + 1, sentenceIndex: 0, completed: false }
  }
  return { segmentIndex: pos.segmentIndex, sentenceIndex: pos.sentenceIndex, completed: true }
}

export function computePrevSegmentIndex(script, index) {
  return Math.max(0, clamp(index, script?.segments?.length || 0) - 1)
}

export function computeNextSegmentIndex(script, index) {
  const count = script?.segments?.length || 0
  return clamp(clamp(index, count) + 1, count)
}

export function isStaleStateUpdate(currentVersion, incomingVersion) {
  return !Number.isSafeInteger(incomingVersion) || incomingVersion < (currentVersion ?? 0)
}

export function buildBookmarkFromCursor(script, segmentIndex, sentenceIndex, offsetMs, playbackRate) {
  const pos = resolveSegmentAndSentence(script, segmentIndex, sentenceIndex)
  return {
    versionId: script?.versionId ?? null,
    scriptId: script?.scriptId ?? null,
    blockId: pos.segment?.blockId ?? null,
    knowledgePoint: pos.segment?.knowledgePoint ?? null,
    segmentIndex: pos.segmentIndex,
    sentenceIndex: pos.sentenceIndex,
    offsetMs: clamp(offsetMs, 2147483648),
    playbackRate: normalizePlaybackRate(playbackRate),
  }
}

export const PLAYER_STATES = Object.freeze({
  IDLE: 'IDLE',
  PREPARING: 'PREPARING',
  SPEAKING: 'SPEAKING',
  PAUSED: 'PAUSED',
  BLOCKED: 'BLOCKED',
  UNAVAILABLE: 'UNAVAILABLE',
  FINISHED: 'FINISHED',
})

const states = {
  IDLE: ['未开始', 'info'],
  PLAYING: ['讲授中', 'success'],
  PAUSED: ['已暂停', 'info'],
  ANSWERING: ['答疑中', 'primary'],
  ASSESSING: ['理解评估中', 'warning'],
  SUPPLEMENTING: ['补充讲解中', 'warning'],
  RESUMING: ['准备续讲', 'primary'],
  COMPLETED: ['已完课', 'success'],
}

export function describeLearningState(state) {
  const [label, tone] = Object.hasOwn(states, state) ? states[state] : ['未知状态', 'info']
  return { label, tone }
}

/**
 * 结合服务端学习会话状态与本地真实播放器事件状态，诚实展示前端状态徽章（全课堂唯一真源）：
 * - 服务端 PLAYING 不能单独触发“讲授中”；仅当本地播放器收到真实 onstart/playing 进入 SPEAKING 才显示“讲授中”；
 * - 每一句准备阶段显示“准备讲授”；自动播放拦截或语音不可用时立即停止并提示真实原因；
 * - 本地暂停时即便服务端 PAUSE 同步失败，也不继续虚假显示“讲授中”；
 * - 准确区分讲授中、准备讲授、正在答疑、正在朗读回答、已暂停与语音不可用。
 */
export function describeEffectivePlaybackState(serverState, playerState, localPaused = false, options = {}) {
  const { sourceKind = 'none', streaming = false, assessing = false } = options || {}

  if (sourceKind === 'qa') {
    if (playerState === PLAYER_STATES.SPEAKING) {
      return { label: '正在朗读回答', tone: 'primary' }
    }
    if (playerState === PLAYER_STATES.PREPARING) {
      return { label: '准备朗读回答', tone: 'info' }
    }
  }
  if (assessing || serverState === 'ASSESSING') {
    return { label: '理解评估中', tone: 'warning' }
  }
  if (streaming) {
    return { label: '正在答疑', tone: 'primary' }
  }
  if (serverState === 'PLAYING') {
    if (localPaused || playerState === PLAYER_STATES.PAUSED) {
      return { label: '已暂停', tone: 'info' }
    }
    if (playerState === PLAYER_STATES.SPEAKING) {
      return { label: '讲授中', tone: 'success' }
    }
    if (playerState === PLAYER_STATES.PREPARING) {
      return { label: '准备讲授', tone: 'info' }
    }
    if (playerState === PLAYER_STATES.BLOCKED) {
      return { label: '等待手动播放', tone: 'warning' }
    }
    if (playerState === PLAYER_STATES.UNAVAILABLE) {
      return { label: '语音不可用', tone: 'danger' }
    }
    return { label: '已暂停', tone: 'info' }
  }
  if (serverState === 'ANSWERING') {
    if (playerState === PLAYER_STATES.UNAVAILABLE) {
      return { label: '语音不可用', tone: 'danger' }
    }
    return { label: '正在答疑', tone: 'primary' }
  }
  if (serverState === 'RESUMING' && playerState === PLAYER_STATES.PREPARING) {
    return { label: '准备续讲', tone: 'primary' }
  }
  if (playerState === PLAYER_STATES.UNAVAILABLE && (serverState === 'IDLE' || serverState === 'PAUSED' || serverState === 'RESUMING')) {
    return { label: '语音不可用', tone: 'danger' }
  }
  return describeLearningState(serverState)
}
