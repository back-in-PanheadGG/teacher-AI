import test from 'node:test'
import assert from 'node:assert/strict'
import { parseRoute, buildFanyaEmbedUrl } from '../src/student/kernel/studentRouter.js'
import {
  normalizePlaybackRate,
  resolveSegmentAndSentence,
  computeNextCursor,
  computePrevSegmentIndex,
  computeNextSegmentIndex,
  isStaleStateUpdate,
  buildBookmarkFromCursor,
  describeLearningState,
} from '../src/student/kernel/narrationEngine.js'

const sampleScript = {
  scriptId: 'scr-001',
  versionId: 'ver-001',
  segments: [
    {
      segmentId: 'seg-0',
      orderIndex: 0,
      blockId: 'blk-intro',
      knowledgePoint: '课程导入',
      role: 'OPENING',
      title: '开场白',
      spokenText: '欢迎来到二分查找课堂。今天我们掌握核心边界技巧。',
      sentences: [
        { sentenceId: 's0-0', sentenceIndex: 0, text: '欢迎来到二分查找课堂。', estimatedDurationMs: 2200 },
        { sentenceId: 's0-1', sentenceIndex: 1, text: '今天我们掌握核心边界技巧。', estimatedDurationMs: 2400 },
      ],
    },
    {
      segmentId: 'seg-1',
      orderIndex: 1,
      blockId: 'blk-code',
      knowledgePoint: '左边界收缩 mid+1',
      role: 'EXPLANATION',
      title: '代码剖析',
      spokenText: '当 nums[mid] < target 时令 left = mid + 1。',
      sentences: [
        { sentenceId: 's1-0', sentenceIndex: 0, text: '当 nums[mid] < target 时令 left = mid + 1。', estimatedDurationMs: 3000 },
      ],
    },
  ],
}

test('Block 9 router parses teacher, student catalog, classroom, and Fanya embed routes', () => {
  assert.equal(parseRoute('', '').name, 'teacher')
  assert.equal(parseRoute('#/teacher', '?mode=student').name, 'teacher')
  assert.equal(parseRoute('#/student', '').name, 'student-catalog')
  assert.equal(parseRoute('', '?mode=student').name, 'student-catalog')
  assert.equal(parseRoute('#/student/course/%', '').name, 'teacher')

  const classroom = parseRoute('#/student/course/pub-123', '')
  assert.equal(classroom.name, 'student-classroom')
  assert.equal(classroom.publicationId, 'pub-123')
  assert.equal(classroom.embedded, false)

  const fanyaHash = parseRoute('#/embed/fanya/pub-456?fanyaUserId=fy-u1&fanyaCourseId=fy-c9', '')
  assert.equal(fanyaHash.name, 'fanya-embed')
  assert.equal(fanyaHash.publicationId, 'pub-456')
  assert.equal(fanyaHash.embedded, true)
  assert.equal(fanyaHash.fanyaUserId, 'fy-u1')
  assert.equal(fanyaHash.fanyaCourseId, 'fy-c9')

  const fanyaQuery = parseRoute('', '?embed=fanya&publicationId=pub-789&fanyaUserId=fy-u2')
  assert.equal(fanyaQuery.name, 'fanya-embed')
  assert.equal(fanyaQuery.publicationId, 'pub-789')
  assert.equal(fanyaQuery.embedded, true)

  assert.ok(buildFanyaEmbedUrl('pub-456').includes('#/embed/fanya/pub-456'))
})

test('Block 9 narration engine guards cursor boundaries, rate normalization, and stale stateVersion', () => {
  assert.equal(normalizePlaybackRate(0.75), 0.75)
  assert.equal(normalizePlaybackRate(1.25), 1.25)
  assert.equal(normalizePlaybackRate(2), 2)
  assert.equal(normalizePlaybackRate(99), 1)
  assert.equal(normalizePlaybackRate(-1), 1)
  assert.equal(normalizePlaybackRate('bad'), 1)

  const clamped = resolveSegmentAndSentence(sampleScript, 99, 99)
  assert.equal(clamped.segmentIndex, 1)
  assert.equal(clamped.sentenceIndex, 0)

  const next1 = computeNextCursor(sampleScript, 0, 0)
  assert.deepEqual(next1, { segmentIndex: 0, sentenceIndex: 1, completed: false })

  const next2 = computeNextCursor(sampleScript, 0, 1)
  assert.deepEqual(next2, { segmentIndex: 1, sentenceIndex: 0, completed: false })

  const end = computeNextCursor(sampleScript, 1, 0)
  assert.equal(end.completed, true)

  assert.equal(computePrevSegmentIndex(sampleScript, 0), 0)
  assert.equal(computePrevSegmentIndex(sampleScript, 1), 0)
  assert.equal(computeNextSegmentIndex(sampleScript, 0), 1)
  assert.equal(computeNextSegmentIndex(sampleScript, 1), 1)

  assert.equal(isStaleStateUpdate(5, 4), true)
  assert.equal(isStaleStateUpdate(5, 5), false)
  assert.equal(isStaleStateUpdate(5, 6), false)
  assert.equal(isStaleStateUpdate(5, NaN), true)

  const bookmark = buildBookmarkFromCursor(sampleScript, 1, 0, 1200, 1.5)
  assert.equal(bookmark.versionId, 'ver-001')
  assert.equal(bookmark.scriptId, 'scr-001')
  assert.equal(bookmark.blockId, 'blk-code')
  assert.equal(bookmark.knowledgePoint, '左边界收缩 mid+1')
  assert.equal(bookmark.offsetMs, 1200)
  assert.equal(bookmark.playbackRate, 1.5)

  for (const state of ['IDLE', 'PLAYING', 'PAUSED', 'ANSWERING', 'ASSESSING', 'SUPPLEMENTING', 'RESUMING', 'COMPLETED']) {
    const desc = describeLearningState(state)
    assert.ok(desc.label && desc.label.length > 0, `missing label for ${state}`)
  }
})
