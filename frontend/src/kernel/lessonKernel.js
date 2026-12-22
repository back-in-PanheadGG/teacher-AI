const sectionNames = {
  INTRO: '课堂导入',
  KNOWLEDGE: '知识讲解',
  CODE: '代码实验',
  EXERCISE: '预测自测',
  SUMMARY: '课堂小结',
}
const statusRank = { PASS: 0, WARN: 1, FAIL: 2 }

export function sourceLines(source) {
  return source ? source.replace(/\r\n?/g, '\n').split('\n') : []
}

export function runnableCodeBlocks(snapshot) {
  return (snapshot?.blocks || []).filter(
    (b) => b && b.blockType === 'CODE' && Boolean(b.codePayload?.sourceCode?.trim()),
  )
}

export function resolveArtifactTabs({ versionNo, codeBlockCount, materialCount }) {
  const tabs = [
    { key: 'canvas', label: '教案画布', badge: versionNo == null ? null : `v${versionNo}` },
  ]
  if (codeBlockCount > 0) {
    tabs.push({ key: 'sandbox', label: '代码沙箱', badge: codeBlockCount })
  }
  tabs.push({ key: 'knowledge', label: '知识库切片', badge: materialCount })
  return tabs
}

export function suggestedBreakpoints(payload, source = payload?.sourceCode, fallback = []) {
  const lines = sourceLines(source)
  for (const suggestions of [payload?.suggestedBreakpoints, fallback]) {
    const valid = [...new Set(suggestions)].filter((line) =>
      Number.isInteger(line) && line > 0 && line <= lines.length && lines[line - 1].trim())
    if (valid.length) return valid.sort((a, b) => a - b)
  }
  let docstring = ''
  const index = lines.findIndex((line) => {
    const text = line.trim()
    if (docstring) {
      if (text.includes(docstring)) docstring = ''
      return false
    }
    const quote = text.match(/^(?:"""|''')/)?.[0]
    if (quote) {
      if (!text.slice(3).includes(quote)) docstring = quote
      return false
    }
    return text && !/^(#|\/\/|\/\*|\*\/|\*|\{|\})/.test(text)
  })
  return index < 0 ? [] : [index + 1]
}

function fallbackGate(title, outcomes, sections) {
  const item = (ruleId, status, message, fixHint) => ({ ruleId, status, message, fixHint })
  const codeSections = sections.filter((section) => section.blockType === 'CODE')
  const invalidCode = codeSections.find(({ codePayload }) =>
    !codePayload?.sourceCode?.trim() ||
      codePayload.suggestedBreakpoints?.some((line) =>
        !Number.isInteger(line) || line < 1 || !sourceLines(codePayload.sourceCode)[line - 1]?.trim()))
  const citedCount = sections.filter(({ citations }) => citations.length).length
  return [
    title
      ? item('TITLE', 'PASS', '课程标题已填写')
      : item('TITLE', 'FAIL', '缺少课程标题', '生成有明确课题的版本。'),
    outcomes.length
      ? item('OBJECTIVES', 'PASS', '已列出学习目标')
      : item('OBJECTIVES', 'FAIL', '缺少学习目标', '补充学生学完后能够完成的任务。'),
    sections.length >= 2
      ? item('BLOCKS', 'PASS', '已组织课程章节')
      : item('BLOCKS', sections.length ? 'WARN' : 'FAIL', '课程章节不足', '补充讲解、练习或小结。'),
    invalidCode
      ? item('CODE_AND_BREAKPOINT_VALID', 'FAIL', '代码或推荐断点无效', '补齐源码并核对断点行号。')
      : item('CODE_AND_BREAKPOINT_VALID', 'PASS',
        codeSections.length ? '代码与断点通过基础检查' : '当前为非代码课程，无需代码实验'),
    citedCount
      ? item('CITATION_COVERAGE', 'WARN', citedCount + ' 个章节记录了引用，暂无校验结果')
      : item('CITATION_COVERAGE', 'WARN', '当前课程尚无资料引用', '上传并绑定参考课件后补充证据。'),
  ]
}

export function buildLessonViewModel(snapshot, materials = []) {
  const lesson = snapshot || {}
  const glossary = new Map()
  for (const entry of [...(lesson.glossary || []), ...(lesson.blocks || []).flatMap((b) => b.terms || [])]) {
    const term = entry?.term?.trim()
    if (term && !glossary.has(term)) glossary.set(term, { ...entry, term })
  }

  const evidence = new Map()
  for (const material of materials) {
    for (const chunk of material.chunks || []) {
      evidence.set(chunk.chunkId, { ...chunk, materialId: material.materialId, fileName: material.fileName })
    }
  }
  const citedMaterials = new Map()
  const sections = (lesson.blocks || []).map((block, index) => {
    const id = 'sec-' + (block.blockId || 'section-' + (index + 1))
    const citations = [...new Set((block.citedChunkIds || []).filter(Boolean))]
    for (const chunkId of citations) {
      const existing = citedMaterials.get(chunkId)
      if (existing) {
        existing.count++
        existing.sectionIds.push(id)
      } else {
        citedMaterials.set(chunkId, { chunkId, ...evidence.get(chunkId), count: 1, sectionIds: [id] })
      }
    }
    return {
      ...block,
      id,
      title: block.title?.trim() || sectionNames[block.blockType] || '课程章节',
      label: block.sectionLabel?.trim() ||
        String(index + 1).padStart(2, '0') + ' / ' + (sectionNames[block.blockType] || '课程章节'),
      citations,
    }
  })
  const title = lesson.title?.trim()
  const outcomes = (lesson.learningObjectives || []).filter((objective) => objective?.trim())
  const gateItems = lesson.qualityGate?.length ? lesson.qualityGate.map((item) => ({
    ...item,
    status: Object.hasOwn(statusRank, item.status) ? item.status : 'WARN',
  })) : fallbackGate(title, outcomes, sections)
  return {
    header: {
      title: title || '未命名课时',
      subject: lesson.subject,
      versionNo: lesson.versionNo,
      durationMinutes: lesson.durationMinutes ?? (Number(title?.match(/[(（]\s*(\d+)\s*分钟教案\s*[)）]$/)?.[1]) || undefined),
    },
    outcomes,
    tocItems: sections.map(({ id, title, label }) => ({ id, title, label })),
    sections,
    glossary: [...glossary.values()],
    citedMaterials,
    gateItems,
    gateStatus: gateItems.reduce((worst, { status }) =>
      statusRank[status] > statusRank[worst] ? status : worst, 'PASS'),
  }
}

function equalValue(previous, next) {
  if (Object.is(previous, next)) return true
  if (!previous || !next || typeof previous !== 'object' || typeof next !== 'object' ||
    Array.isArray(previous) !== Array.isArray(next)) return false
  const keys = Object.keys(previous)
  return keys.length === Object.keys(next).length &&
    keys.every((key) => Object.hasOwn(next, key) && equalValue(previous[key], next[key]))
}

export function computeLocalsDiff(prevLocals = {}, nextLocals = {}) {
  const previous = prevLocals || {}
  const next = nextLocals || {}
  const keys = [...new Set([...Object.keys(previous), ...Object.keys(next)])]
  keys.sort((a, b) => a.localeCompare(b, 'en'))
  return keys.map((key) => ({
    key,
    value: Object.hasOwn(next, key) ? next[key] : undefined,
    prevValue: Object.hasOwn(previous, key) ? previous[key] : undefined,
    changed: !Object.hasOwn(previous, key) || !Object.hasOwn(next, key) || !equalValue(previous[key], next[key]),
    added: !Object.hasOwn(previous, key),
  }))
}

export function formatLocal(value) {
  return value === undefined ? '—' : JSON.stringify(value)
}
