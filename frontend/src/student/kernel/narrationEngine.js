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
