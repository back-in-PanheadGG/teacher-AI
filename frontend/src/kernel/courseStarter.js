export function buildCourseStarterInstruction(input) {
  const topic = input.topic.trim()
  const audience = input.targetAudience.trim()
  if (!topic || !audience) return ''
  const duration = Number(input.durationMinutes)
  if (!Number.isInteger(duration) || duration < 1) return ''

  const optional = [
    ['学生起点', input.priorKnowledge],
    ['课堂易错点', input.painPoint],
    ['预期学习成果', input.expectedOutcome],
  ].filter(([, value]) => value?.trim()).map(([label, value]) => label + '：' + value.trim())
  return [
    '课题：' + topic,
    '授课对象：' + audience,
    '课时时长：' + duration + ' 分钟',
    ...optional,
    input.needCodeDemo ? '课堂实验：安排 Python 断点调试和单变量对照。' : '课堂实验：采用纯讲义模式。',
    '请先梳理重点知识与教学目标，并确认备课意图。',
  ].join('\n')
}
