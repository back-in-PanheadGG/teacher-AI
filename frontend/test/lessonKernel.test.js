import assert from 'node:assert/strict'
import { test } from 'node:test'
import { buildCourseStarterInstruction } from '../src/kernel/courseStarter.js'
import {
  buildLessonViewModel,
  computeLocalsDiff,
  resolveArtifactTabs,
  runnableCodeBlocks,
  suggestedBreakpoints,
} from '../src/kernel/lessonKernel.js'
import { renderMarkdown } from '../src/utils/markdown.js'

test('renders legacy snapshots with numbered sections and fallback quality findings', () => {
  const lesson = buildLessonViewModel({
    title: '单链表（45 分钟教案）',
    learningObjectives: ['找出链表后继'],
    blocks: [{ blockId: 'intro', blockType: 'INTRO' }, { blockId: 'code', blockType: 'CODE' }],
  })
  assert.equal(lesson.header.durationMinutes, 45)
  assert.deepEqual(lesson.tocItems.map(({ id }) => id), ['sec-intro', 'sec-code'])
  assert.equal(lesson.sections[0].label, '01 / 课堂导入')
  assert.equal(lesson.gateStatus, 'FAIL')
  assert.ok(lesson.gateItems.some(({ ruleId }) => ruleId === 'CODE_AND_BREAKPOINT_VALID'))
})

test('merges glossary and locations while preserving the authoritative quality result', () => {
  const term = { term: '后继', formalDef: '下一个结点' }
  const model = buildLessonViewModel({
    blocks: [
      { blockId: 'one', sectionLabel: '准备', terms: [term], citedChunkIds: ['chunk', 'chunk'] },
      { blockId: 'two', terms: [term], citedChunkIds: ['chunk'] },
    ],
    glossary: [term],
    qualityGate: [{ ruleId: 'sample', status: 'PASS' }],
  }, [{ materialId: 'file', chunks: [{ chunkId: 'chunk', sourceLocator: '第 2 页' }] }])
  assert.equal(model.sections[0].label, '准备')
  assert.deepEqual(model.glossary, [term])
  assert.equal(model.citedMaterials.get('chunk').count, 2)
  assert.equal(model.citedMaterials.get('chunk').sourceLocator, '第 2 页')
  assert.equal(model.gateStatus, 'PASS')
})

test('picks valid breakpoints and reports changed, added and removed locals in stable order', () => {
  assert.deepEqual(suggestedBreakpoints({ sourceCode: '# note\n\nx = 1', suggestedBreakpoints: [0, 2, 9] }), [3])
  assert.deepEqual(suggestedBreakpoints({ sourceCode: '"""说明\n第二行\n"""\nx = 1' }), [4])
  const diff = computeLocalsDiff({ b: { x: 1, y: 2 }, a: 'old', d: 'gone' },
    { c: 'new', a: 'next', b: { y: 2, x: 1 } })
  assert.deepEqual(diff.map(({ key, changed, added }) => [key, changed, added]),
    [['a', true, false], ['b', false, false], ['c', true, true], ['d', true, false]])
  assert.equal(diff[3].value, undefined)
})

test('term annotations preserve escaping and leave fenced code copyable', () => {
  const markdown = '术语 **C++** 与 <img onerror=alert(1)>\n\n```python\nprint("C++")\n```'
  const result = renderMarkdown(markdown, [{ term: 'C++' }, { term: 'lt' }])
  assert.match(result, /<strong><button[^>]+>C\+\+<\/button><\/strong>/)
  assert.match(result, /&lt;img onerror=alert\(1\)&gt;/)
  assert.match(result, /data-copy-code/)
  assert.doesNotMatch(result, /<img\b/)
  assert.equal((result.match(/data-term-index/g) || []).length, 1)
})

test('course intake includes the chosen experiment and leaves optional blanks out', () => {
  const form = { topic: ' 链表 ', targetAudience: '大二学生', durationMinutes: '45',
    priorKnowledge: 'Python', expectedOutcome: '找出后继', needCodeDemo: true }
  const message = buildCourseStarterInstruction(form)
  assert.match(message, /^课题：链表\n/)
  assert.match(message, /45 分钟/)
  assert.match(message, /学生起点：Python/)
  assert.match(message, /单变量对照/)
  assert.doesNotMatch(message, /课堂易错点/)
  assert.equal(buildCourseStarterInstruction({ ...form, durationMinutes: 0 }), '')
})

test('dynamic code sandbox tab hides when lesson has no runnable code and fallback gate does not warn', () => {
  const mathSnapshot = {
    title: '分数大小比较',
    learningObjectives: ['掌握同分母分数比较', '掌握同分子分数比较'],
    blocks: [
      { blockId: 'blk_intro_01', blockType: 'INTRO', title: '分蛋糕', markdownContent: '1/4 与 3/4' },
      { blockId: 'blk_kp_01', blockType: 'KNOWLEDGE', title: '比较法则', markdownContent: '同分母比分子' },
      { blockId: 'blk_ex_01', blockType: 'EXERCISE', title: '课堂自测', markdownContent: '选大分数' },
    ],
  }
  assert.equal(runnableCodeBlocks(mathSnapshot).length, 0)
  const mathTabs = resolveArtifactTabs({ versionNo: 1, codeBlockCount: 0, materialCount: 0 })
  assert.deepEqual(mathTabs.map((t) => t.key), ['canvas', 'knowledge'])

  const viewModel = buildLessonViewModel(mathSnapshot)
  const codeGate = viewModel.gateItems.find((item) => item.ruleId === 'CODE_AND_BREAKPOINT_VALID')
  assert.equal(codeGate?.status, 'PASS')

  const codingSnapshot = {
    title: '二分查找',
    blocks: [
      { blockId: 'blk_code_01', blockType: 'CODE', codePayload: { language: 'python', sourceCode: 'print(1)' } },
    ],
  }
  assert.equal(runnableCodeBlocks(codingSnapshot).length, 1)
  const codingTabs = resolveArtifactTabs({ versionNo: 2, codeBlockCount: 1, materialCount: 1 })
  assert.deepEqual(codingTabs.map((t) => t.key), ['canvas', 'sandbox', 'knowledge'])
  assert.equal(codingTabs[1].badge, 1)
})
