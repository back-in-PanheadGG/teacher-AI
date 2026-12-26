import katex from 'katex'

const entities = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }

function escapeHtml(text) {
  return String(text).replace(/[&<>"']/g, (char) => entities[char])
}

const fence = /^ {0,3}(`{3,}|~{3,})/
const heading = /^ {0,3}(#{1,6})(?=\s)/
const listItem = /^ {0,3}([-+*]|\d+[.)])(?=\s)/
const quote = /^ {0,3}>\s?(.*)$/
const hr = /^ {0,3}(?:-{3,}|\*{3,}|_{3,})\s*$/
const tableSep = /^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)+\|?\s*$/

const SMALL_CN_NUM = {
  0: '零', 1: '一', 2: '二', 3: '三', 4: '四',
  5: '五', 6: '六', 7: '七', 8: '八', 9: '九', 10: '十', 12: '十二', 100: '一百',
}

/**
 * 语法感知的 Markdown 表格拆列：
 * 忽略转义竖线 `\|`、行内代码 `` `...` ``、以及数学公式 `$...$`/`$$...$$`/`\(...\)`/`\[...\]` 内的绝对值竖线。
 */
function splitTableCells(line) {
  let s = String(line ?? '').trim()
  if (s.startsWith('|')) s = s.slice(1)
  if (s.endsWith('|') && !/(?:^|[^\\])(?:\\\\)*\\\|$/.test(s)) {
    s = s.slice(0, -1)
  }
  const cells = []
  let current = ''
  let inCode = false
  let mathCloser = null
  for (let i = 0; i < s.length; i++) {
    const ch = s[i]
    const next = s[i + 1] ?? ''
    if (inCode) {
      if (ch === '`') inCode = false
      current += ch
      continue
    }
    if (mathCloser) {
      if (mathCloser === '$$' && ch === '$' && next === '$') {
        current += '$$'
        i++
        mathCloser = null
        continue
      }
      if (mathCloser === '\\)' && ch === '\\' && next === ')') {
        current += '\\)'
        i++
        mathCloser = null
        continue
      }
      if (mathCloser === '\\]' && ch === '\\' && next === ']') {
        current += '\\]'
        i++
        mathCloser = null
        continue
      }
      if (mathCloser === '$' && ch === '$' && (i === 0 || s[i - 1] !== '\\')) {
        current += '$'
        mathCloser = null
        continue
      }
      current += ch
      continue
    }
    if (ch === '\\' && next === '|') {
      current += '|'
      i++
      continue
    }
    if (ch === '`') {
      const close = s.indexOf('`', i + 1)
      if (close > i) {
        inCode = true
        current += ch
        continue
      }
    }
    if (ch === '\\' && next === '(' && s.indexOf('\\)', i + 2) > i + 1) {
      mathCloser = '\\)'
      current += '\\('
      i++
      continue
    }
    if (ch === '\\' && next === '[' && s.indexOf('\\]', i + 2) > i + 1) {
      mathCloser = '\\]'
      current += '\\['
      i++
      continue
    }
    if (ch === '$' && next === '$' && s.indexOf('$$', i + 2) > i + 1) {
      mathCloser = '$$'
      current += '$$'
      i++
      continue
    }
    if (ch === '$' && (i === 0 || s[i - 1] !== '\\') && next !== '$') {
      const close = s.indexOf('$', i + 1)
      if (close > i + 1) {
        const inner = s.slice(i + 1, close)
        if (inner.trim().length > 0 && !/^\s/.test(inner) && !/\s$/.test(inner)) {
          mathCloser = '$'
          current += '$'
          continue
        }
      }
    }
    if (ch === '|') {
      cells.push(current.trim())
      current = ''
      continue
    }
    current += ch
  }
  cells.push(current.trim())
  return cells
}

function isTableRow(line) {
  const trimmed = String(line ?? '').trim()
  if (!trimmed.includes('|')) return false
  return splitTableCells(trimmed).length >= 2
}

function readTextBlock(line, pattern) {
  const match = line.match(pattern)
  if (!match) return null
  const text = line.slice(match[0].length).trimStart()
  return text ? [match[1], text] : null
}

function startsBlock(lines, idx) {
  const line = lines[idx]
  if (!line) return false
  const trimmed = line.trim()
  if (trimmed === '\\[' || trimmed === '$$') return true
  if (idx + 1 < lines.length && isTableRow(line) && tableSep.test(lines[idx + 1])) return true
  return fence.test(line) || quote.test(line) || hr.test(line)
    || Boolean(readTextBlock(line, heading)) || Boolean(readTextBlock(line, listItem))
}

function renderKatex(expr, displayMode) {
  const clean = String(expr ?? '').trim()
  if (!clean) return ''
  try {
    return katex.renderToString(clean, {
      displayMode,
      throwOnError: false,
      strict: 'ignore',
      trust: false,
      output: 'htmlAndMathml',
    })
  } catch {
    return `<span class="math-fallback">${escapeHtml(clean)}</span>`
  }
}

function termDecorator(terms) {
  if (!terms?.length) return (text) => text
  const indexes = new Map(terms.map(({ term }, index) => [escapeHtml(term), index]))
  const alternatives = [...indexes.keys()].sort((a, b) => b.length - a.length)
    .map((term) => term.replace(/[.*+?^$()|[\]\\]/g, '\\$&'))
  const pattern = new RegExp([...alternatives, '&(?:amp|lt|gt|quot|#39);'].join('|'), 'g')
  return (text) => text.replace(pattern, (term) => indexes.has(term)
    ? '<button type="button" class="term" data-term-index="' + indexes.get(term) + '">' + term + '</button>'
    : term)
}

function isSafeHttpUrl(url) {
  return /^https?:\/\/[^\s<>"]+$/i.test(url)
}

/**
 * 严格按上下文优先顺序提取行内节点：
 * 1. 行内代码 `` `...` `` 原样保护（不渲染数学公式或链接）；
 * 2. Markdown 链接 `[label](https://...)` 先于数学公式解析，确保 URL 地址永不插入公式 HTML，
 *    同时允许链接可见文字 `label` 安全包含数学公式；
 * 3. 数学公式 `\[...\]`、`$$...$$`、`\(...\)`、`$...$` 仅在正文节点渲染。
 */
function extractInlineTokens(raw, protectedSlots, terms) {
  let out = ''
  let i = 0
  const n = raw.length
  while (i < n) {
    // 1. Inline code has highest precedence: protect verbatim before links/math/markdown
    if (raw[i] === '`') {
      const close = raw.indexOf('`', i + 1)
      if (close > i + 1) {
        const idx = protectedSlots.length
        protectedSlots.push('<code>' + escapeHtml(raw.slice(i + 1, close)) + '</code>')
        out += `\u0000SLOT${idx}\u0000`
        i = close + 1
        continue
      }
    }

    // 2. Markdown link [label](url): parse before math so $...$ inside href is never converted into HTML
    if (raw[i] === '[') {
      const closeBracket = findMatchingBracket(raw, i)
      if (closeBracket > i + 1 && raw[closeBracket + 1] === '(') {
        const closeParen = findLinkUrlEnd(raw, closeBracket + 1)
        if (closeParen > closeBracket + 2) {
          const label = raw.slice(i + 1, closeBracket)
          const url = raw.slice(closeBracket + 2, closeParen).trim()
          if (isSafeHttpUrl(url)) {
            const idx = protectedSlots.length
            const renderedLabel = renderInlineMarkdown(label, terms)
            protectedSlots.push(
              `<a href="${escapeHtml(url)}" target="_blank" rel="noopener noreferrer">${renderedLabel}</a>`,
            )
            out += `\u0000SLOT${idx}\u0000`
            i = closeParen + 1
            continue
          }
          // Unsafe protocol (e.g., javascript:): keep escaped plain text, do not render math inside URL
          const idx = protectedSlots.length
          protectedSlots.push(escapeHtml(raw.slice(i, closeParen + 1)))
          out += `\u0000SLOT${idx}\u0000`
          i = closeParen + 1
          continue
        }
      }
    }

    // 3. Display math inline: \[ ... \]
    if (raw[i] === '\\' && raw[i + 1] === '[') {
      const close = raw.indexOf('\\]', i + 2)
      if (close > i + 2) {
        const idx = protectedSlots.length
        protectedSlots.push(`<span class="md-math-block">${renderKatex(raw.slice(i + 2, close), true)}</span>`)
        out += `\u0000SLOT${idx}\u0000`
        i = close + 2
        continue
      }
    }
    // 4. Display math inline: $$ ... $$
    if (raw[i] === '$' && raw[i + 1] === '$') {
      const close = raw.indexOf('$$', i + 2)
      if (close > i + 2) {
        const idx = protectedSlots.length
        protectedSlots.push(`<span class="md-math-block">${renderKatex(raw.slice(i + 2, close), true)}</span>`)
        out += `\u0000SLOT${idx}\u0000`
        i = close + 2
        continue
      }
    }
    // 5. Inline math: \( ... \)
    if (raw[i] === '\\' && raw[i + 1] === '(') {
      const close = raw.indexOf('\\)', i + 2)
      if (close > i + 2) {
        const idx = protectedSlots.length
        protectedSlots.push(`<span class="md-math-inline">${renderKatex(raw.slice(i + 2, close), false)}</span>`)
        out += `\u0000SLOT${idx}\u0000`
        i = close + 2
        continue
      }
    }
    // 6. Inline math: $ ... $ (non-empty, single line, not escaped \$, not currency prose like "$10 到 $20")
    if (raw[i] === '$' && (i === 0 || raw[i - 1] !== '\\') && raw[i + 1] !== '$') {
      const close = findClosingSingleDollar(raw, i + 1)
      if (close > i + 1) {
        const expr = raw.slice(i + 1, close)
        const nextChar = raw[close + 1] ?? ''
        if (!expr.includes('\n') && expr.trim().length > 0 && !/^\s/.test(expr) && !/\s$/.test(expr)
          && !/\d/.test(nextChar)) {
          const idx = protectedSlots.length
          protectedSlots.push(`<span class="md-math-inline">${renderKatex(expr, false)}</span>`)
          out += `\u0000SLOT${idx}\u0000`
          i = close + 1
          continue
        }
      }
    }
    out += raw[i++]
  }
  return out
}

function findMatchingBracket(raw, openIdx) {
  let depth = 0
  for (let i = openIdx; i < raw.length; i++) {
    if (raw[i] === '\\') { i++; continue }
    if (raw[i] === '[') depth++
    else if (raw[i] === ']') {
      depth--
      if (depth === 0) return i
    }
  }
  return -1
}

function findLinkUrlEnd(raw, openParenIdx) {
  let depth = 0
  for (let i = openParenIdx; i < raw.length; i++) {
    const ch = raw[i]
    if (ch === '\n' || ch === '\r') return -1
    if (ch === '(') depth++
    else if (ch === ')') {
      depth--
      if (depth === 0) return i
    } else if (/\s/.test(ch)) {
      return -1
    }
  }
  return -1
}

function findClosingSingleDollar(raw, startIdx) {
  for (let i = startIdx; i < raw.length; i++) {
    if (raw[i] === '\n') return -1
    if (raw[i] === '$' && raw[i - 1] !== '\\') return i
  }
  return -1
}

function formatEscapedInline(escapedLine, decorate) {
  const marks = /\*\*(.+?)\*\*|__(.+?)__|~~(.+?)~~|\*([^*]+)\*/g
  let result = ''
  let end = 0
  for (const token of escapedLine.matchAll(marks)) {
    const [match, strong1, strong2, strike, emphasis] = token
    result += decorate(escapedLine.slice(end, token.index))
    if (strong1 !== undefined || strong2 !== undefined) {
      result += '<strong>' + formatEscapedInline(strong1 ?? strong2, decorate) + '</strong>'
    } else if (strike !== undefined) {
      result += '<del>' + formatEscapedInline(strike, decorate) + '</del>'
    } else {
      result += '<em>' + decorate(emphasis) + '</em>'
    }
    end = token.index + match.length
  }
  return result + decorate(escapedLine.slice(end))
}

function restoreSlots(html, slots) {
  if (!slots.length) return html
  return html.replace(/\u0000SLOT(\d+)\u0000/g, (_, idx) => slots[Number(idx)] ?? '')
}

export function renderInlineMarkdown(text, terms = []) {
  if (text === null || text === undefined || !String(text).trim()) return ''
  const decorate = termDecorator(terms)
  const slots = []
  const staged = extractInlineTokens(String(text), slots, terms)
  const formatted = formatEscapedInline(escapeHtml(staged), decorate)
  return restoreSlots(formatted, slots)
}

export function renderMarkdown(text, terms = []) {
  if (!text?.trim()) return ''

  const renderInline = (line) => renderInlineMarkdown(line, terms)
  const lines = String(text).replace(/\r\n?/g, '\n').split('\n')
  const blocks = []
  let i = 0

  while (i < lines.length) {
    const line = lines[i++]
    if (!line.trim()) continue

    const opening = line.match(fence)
    if (opening) {
      const [, marker] = opening
      const language = line.slice(opening[0].length).trimStart().match(/^\S+/)?.[0]
      const end = new RegExp(`^ {0,3}${marker[0]}{${marker.length},}\\s*$`)
      const code = []
      while (i < lines.length && !end.test(lines[i])) code.push(escapeHtml(lines[i++]))
      if (i < lines.length) i++
      blocks.push(
        `<div class="md-code"><div class="md-code-header"><span>${escapeHtml(language || '代码')}</span>` +
        `<button type="button" data-copy-code>复制</button></div><pre><code>${code.join('\n')}</code></pre></div>`,
      )
      continue
    }

    // Standalone multi-line display math blocks: \[ ... \] or $$ ... $$
    const trimmed = line.trim()
    if (trimmed === '\\[' || trimmed === '$$') {
      const closer = trimmed === '\\[' ? '\\]' : '$$'
      let j = i
      const exprLines = []
      while (j < lines.length && lines[j].trim() !== closer) {
        exprLines.push(lines[j++])
      }
      if (j < lines.length) {
        blocks.push(`<div class="md-math-block">${renderKatex(exprLines.join('\n'), true)}</div>`)
        i = j + 1
        continue
      }
      // Streaming partial display math: render gracefully without crashing
      if (exprLines.length) {
        blocks.push(`<div class="md-math-block md-math-streaming">${renderKatex(exprLines.join('\n'), true)}</div>`)
        i = j
        continue
      }
    }

    // Markdown table
    if (i < lines.length && isTableRow(line) && tableSep.test(lines[i])) {
      const headers = splitTableCells(line)
      i++ // skip separator
      const rows = []
      while (i < lines.length && lines[i].trim() && isTableRow(lines[i])) {
        rows.push(splitTableCells(lines[i++]))
      }
      const headHtml = headers.map((cell) => `<th>${renderInline(cell)}</th>`).join('')
      const bodyHtml = rows.map((row) => {
        const cols = Math.max(headers.length, row.length)
        const cells = Array.from({ length: cols }, (_, idx) => `<td>${renderInline(row[idx] ?? '')}</td>`).join('')
        return `<tr>${cells}</tr>`
      }).join('')
      blocks.push(`<div class="md-table-wrap"><table class="md-table"><thead><tr>${headHtml}</tr></thead><tbody>${bodyHtml}</tbody></table></div>`)
      continue
    }

    if (hr.test(line)) {
      blocks.push('<hr>')
      continue
    }

    const title = readTextBlock(line, heading)
    const item = readTextBlock(line, listItem)

    if (title) {
      const level = Math.min(6, title[0].length)
      blocks.push(`<h${level}>${renderInline(title[1])}</h${level}>`)
    } else if (item) {
      const ordered = /^\d/.test(item[0])
      const tag = ordered ? 'ol' : 'ul'
      const start = ordered ? ` start="${escapeHtml(item[0].slice(0, -1))}"` : ''
      const items = [item[1]]
      while (i < lines.length) {
        const next = readTextBlock(lines[i], listItem)
        if (!next || /^\d/.test(next[0]) !== ordered) break
        items.push(next[1])
        i++
      }
      blocks.push(`<${tag}${start}>${items.map((value) => `<li>${renderInline(value)}</li>`).join('')}</${tag}>`)
    } else if (quote.test(line)) {
      const quotes = [line.match(quote)[1]]
      while (i < lines.length && quote.test(lines[i])) quotes.push(lines[i++].match(quote)[1])
      blocks.push(`<blockquote>${quotes.map(renderInline).join('<br>')}</blockquote>`)
    } else {
      const paragraph = [line]
      while (i < lines.length && lines[i].trim() && !startsBlock(lines, i)) {
        paragraph.push(lines[i++])
      }
      blocks.push(`<p>${paragraph.map(renderInline).join('<br>')}</p>`)
    }
  }

  return blocks.join('\n')
}

// ============================================================================
// 递归 LaTeX 分词与中文语音语义转换（与后端 LatexMathParser / SpeechTextNormalizer 对齐）
// ============================================================================

const SPEECH_CMD_MAP = {
  times: '乘以', cdot: '乘以', div: '除以', pm: '正负', mp: '负正',
  leq: '小于等于', le: '小于等于', geq: '大于等于', ge: '大于等于',
  neq: '不等于', ne: '不等于', approx: '约等于', equiv: '恒等于',
  infty: '无穷大', because: '因为', therefore: '所以',
  rightarrow: '推出', to: '趋近于', Rightarrow: '推出',
  leftarrow: '向左箭头', Leftarrow: '由右推出', leftrightarrow: '等价于', Leftrightarrow: '等价于',
  in: '属于', notin: '不属于', subset: '真包含于', subseteq: '包含于', cup: '并', cap: '交',
  alpha: '阿尔法', beta: '贝塔', gamma: '伽马', delta: '德尔塔', Delta: '德尔塔',
  epsilon: '艾普西隆', varepsilon: '艾普西隆', theta: '西塔', lambda: '拉姆达',
  mu: '缪', pi: '派', sigma: '西格玛', Sigma: '西格玛', phi: '斐', varphi: '斐',
  omega: '欧米伽', Omega: '欧米伽',
  sin: '正弦', cos: '余弦', tan: '正切', log: '对数', ln: '自然对数',
  lim: '极限', max: '最大值', min: '最小值', gcd: '最大公因数', lcm: '最小公倍数',
  angle: '角', triangle: '三角形', perp: '垂直于', parallel: '平行于', circ: '度', degree: '度',
  quad: '', qquad: '', ',': '', ';': '', ':': '', '!': '', ' ': '', '%': '百分之',
}

const LAYOUT_CMDS = new Set(['left', 'right', 'big', 'Big', 'bigg', 'Bigg', 'displaystyle', 'textstyle', 'limits'])
const TEXT_CMDS = new Set(['text', 'mathrm', 'mathbf', 'mathit', 'operatorname', 'textbf', 'textit', 'rm', 'bf'])

function formatSmallCn(val) {
  const t = String(val ?? '').trim()
  return SMALL_CN_NUM[t] ?? t
}

function formatFractionSpeech(num, den) {
  return `${formatSmallCn(den)}分之${formatSmallCn(num)}`
}

function isSimpleAtom(raw) {
  const t = String(raw ?? '').trim()
  return /^[0-9a-zA-Z\u4e00-\u9fa5]+$/.test(t)
}

function readBalancedGroup(src, idx) {
  let i = idx
  while (i < src.length && /\s/.test(src[i])) i++
  if (i >= src.length) return { content: '', next: i }
  if (src[i] === '{') {
    let depth = 0
    const start = i + 1
    for (let j = i; j < src.length; j++) {
      if (src[j] === '\\' && j + 1 < src.length) { j++; continue }
      if (src[j] === '{') depth++
      else if (src[j] === '}') {
        depth--
        if (depth === 0) return { content: src.slice(start, j), next: j + 1 }
      }
    }
    return { content: src.slice(start), next: src.length }
  }
  if (src[i] === '\\') {
    let j = i + 1
    if (j < src.length && /[a-zA-Z]/.test(src[j])) {
      while (j < src.length && /[a-zA-Z]/.test(src[j])) j++
    } else if (j < src.length) {
      j++
    }
    return { content: src.slice(i, j), next: j }
  }
  return { content: src[i], next: i + 1 }
}

function readOptionalBracket(src, idx) {
  let i = idx
  while (i < src.length && /\s/.test(src[i])) i++
  if (i >= src.length || src[i] !== '[') return { content: null, next: idx }
  let depth = 0
  const start = i + 1
  for (let j = i; j < src.length; j++) {
    if (src[j] === '[') depth++
    else if (src[j] === ']') {
      depth--
      if (depth === 0) return { content: src.slice(start, j), next: j + 1 }
    }
  }
  return { content: null, next: idx }
}

function formatPowerSpeech(base, expSpeech) {
  const e = expSpeech.trim()
  if (e === '2' || e === '二') return `${base}的平方`
  if (e === '3' || e === '三') return `${base}的立方`
  if (e === '度') return `${base}度`
  return `${base}的${e}次方`
}

export function mathExprToChinese(expr) {
  if (!expr) return ''
  const src = String(expr).trim()
  const pieces = []
  let i = 0

  const isUnaryPosition = () => {
    if (!pieces.length) return true
    const last = pieces[pieces.length - 1]
    return ['加', '减', '乘以', '除以', '等于', '不等于', '小于', '大于', '小于等于', '大于等于', '推出', '趋近于', '(', '括号', '，', ','].includes(last)
  }

  while (i < src.length) {
    const ch = src[i]
    if (/\s/.test(ch)) { i++; continue }

    // LaTeX command: read FULL alphabetic identifier so \rightarrow never collides with \right
    if (ch === '\\') {
      let j = i + 1
      let cmd = ''
      if (j < src.length && /[a-zA-Z]/.test(src[j])) {
        while (j < src.length && /[a-zA-Z]/.test(src[j])) j++
        cmd = src.slice(i + 1, j)
      } else if (j < src.length) {
        cmd = src[j]
        j++
      }
      i = j

      if (cmd === 'left' || cmd === 'right') {
        while (i < src.length && /\s/.test(src[i])) i++
        if (i < src.length && src[i] === '.') { i++; continue }
        if (cmd === 'left' && src[i] === '|') {
          const endBar = findMatchingAbs(src, i)
          if (endBar > i) {
            const inner = src.slice(i + 1, endBar).replace(/\\right\s*$/, '')
            pieces.push(`${mathExprToChinese(inner)}的绝对值`)
            i = endBar + 1
            continue
          }
        }
        continue
      }
      if (LAYOUT_CMDS.has(cmd)) continue

      if (cmd === 'frac' || cmd === 'dfrac' || cmd === 'tfrac') {
        const numArg = readBalancedGroup(src, i)
        const denArg = readBalancedGroup(src, numArg.next)
        i = denArg.next
        const numSpoken = mathExprToChinese(numArg.content)
        const denSpoken = mathExprToChinese(denArg.content)
        pieces.push(formatFractionSpeech(numSpoken, denSpoken))
        continue
      }

      if (cmd === 'sqrt') {
        const opt = readOptionalBracket(src, i)
        const bodyArg = readBalancedGroup(src, opt.next)
        i = bodyArg.next
        const bodySpoken = mathExprToChinese(bodyArg.content)
        const prefix = opt.content ? `${mathExprToChinese(opt.content)}次根号` : '根号'
        pieces.push(isSimpleAtom(bodyArg.content) ? `${prefix}${bodySpoken}` : `${prefix}下${bodySpoken}`)
        continue
      }

      if (cmd === 'sum' || cmd === 'prod' || cmd === 'int') {
        const opName = cmd === 'sum' ? '求和' : (cmd === 'prod' ? '连乘' : '积分')
        let lower = null
        let upper = null
        for (let k = 0; k < 2; k++) {
          while (i < src.length && /\s/.test(src[i])) i++
          if (i < src.length && src[i] === '_') {
            const arg = readBalancedGroup(src, i + 1)
            lower = mathExprToChinese(arg.content)
            i = arg.next
          } else if (i < src.length && src[i] === '^') {
            const arg = readBalancedGroup(src, i + 1)
            upper = mathExprToChinese(arg.content)
            i = arg.next
          }
        }
        if (lower && upper) pieces.push(`从${lower}到${upper}${opName}`)
        else if (lower) pieces.push(`对${lower}${opName}`)
        else pieces.push(opName)
        continue
      }

      if (TEXT_CMDS.has(cmd)) {
        const arg = readBalancedGroup(src, i)
        i = arg.next
        pieces.push(arg.content.trim())
        continue
      }

      if (cmd === '%') {
        const prev = pieces.length ? pieces.pop() : ''
        pieces.push(`百分之${prev}`)
        continue
      }

      if (Object.hasOwn(SPEECH_CMD_MAP, cmd)) {
        if (SPEECH_CMD_MAP[cmd]) pieces.push(SPEECH_CMD_MAP[cmd])
        continue
      }

      // Safe degradation for unknown command: preserve name instead of silently dropping math content
      if (cmd) pieces.push(cmd)
      continue
    }

    // Grouped expression (...) — attach power directly if followed by ^
    if (ch === '(') {
      const close = findMatchingParen(src, i)
      if (close > i) {
        const innerRaw = src.slice(i + 1, close)
        const innerSpoken = mathExprToChinese(innerRaw)
        i = close + 1
        while (i < src.length && /\s/.test(src[i])) i++
        if (i < src.length && src[i] === '^') {
          const expArg = readBalancedGroup(src, i + 1)
          i = expArg.next
          pieces.push(formatPowerSpeech(`括号${innerSpoken}`, mathExprToChinese(expArg.content)))
        } else {
          pieces.push(innerSpoken)
        }
        continue
      }
      i++
      continue
    }
    if (ch === ')') { i++; continue }

    // Braced group {...}
    if (ch === '{') {
      const grp = readBalancedGroup(src, i)
      i = grp.next
      const spoken = mathExprToChinese(grp.content)
      if (spoken) pieces.push(spoken)
      continue
    }
    if (ch === '}') { i++; continue }

    // Absolute value |expr|
    if (ch === '|') {
      const close = findMatchingAbs(src, i)
      if (close > i) {
        const inner = src.slice(i + 1, close)
        pieces.push(`${mathExprToChinese(inner)}的绝对值`)
        i = close + 1
        continue
      }
      i++
      continue
    }

    // Superscript / subscript
    if (ch === '^') {
      const expArg = readBalancedGroup(src, i + 1)
      i = expArg.next
      const base = pieces.length ? pieces.pop() : ''
      pieces.push(formatPowerSpeech(base, mathExprToChinese(expArg.content)))
      continue
    }
    if (ch === '_') {
      const subArg = readBalancedGroup(src, i + 1)
      i = subArg.next
      const base = pieces.length ? pieces.pop() : ''
      pieces.push(`${base}下标${mathExprToChinese(subArg.content)}`)
      continue
    }

    // Multi-char operators MUST be matched before single-char operators!
    const two = src.slice(i, i + 2)
    if (two === '!=') { pieces.push('不等于'); i += 2; continue }
    if (two === '<=') { pieces.push('小于等于'); i += 2; continue }
    if (two === '>=') { pieces.push('大于等于'); i += 2; continue }
    if (two === '->') { pieces.push('推出'); i += 2; continue }
    if (two === '=>') { pieces.push('推出'); i += 2; continue }
    if (two === '==') { pieces.push('等于'); i += 2; continue }

    // Percentage suffix: 50% -> 百分之50
    if (ch === '%') {
      const prev = pieces.length ? pieces.pop() : ''
      pieces.push(`百分之${prev}`)
      i++
      continue
    }

    // Numbers (digits + optional decimal)
    if (/[0-9]/.test(ch)) {
      let j = i
      while (j < src.length && /[0-9.]/.test(src[j])) j++
      pieces.push(src.slice(i, j))
      i = j
      continue
    }

    // Single-char operators & Unicode math symbols
    if (ch === '+') { pieces.push('加'); i++; continue }
    if (ch === '-') { pieces.push(isUnaryPosition() ? '负' : '减'); i++; continue }
    if (ch === '=') { pieces.push('等于'); i++; continue }
    if (ch === '<') { pieces.push('小于'); i++; continue }
    if (ch === '>') { pieces.push('大于'); i++; continue }
    if (ch === '×' || ch === '*') { pieces.push('乘以'); i++; continue }
    if (ch === '÷') { pieces.push('除以'); i++; continue }
    if (ch === '≤') { pieces.push('小于等于'); i++; continue }
    if (ch === '≥') { pieces.push('大于等于'); i++; continue }
    if (ch === '≠') { pieces.push('不等于'); i++; continue }
    if (ch === '≈') { pieces.push('约等于'); i++; continue }
    if (ch === '→' || ch === '⇒') { pieces.push('推出'); i++; continue }

    pieces.push(ch)
    i++
  }

  return pieces.join('').replace(/\s+/g, '')
}

function findMatchingParen(src, openIdx) {
  let depth = 0
  for (let i = openIdx; i < src.length; i++) {
    if (src[i] === '\\' && i + 1 < src.length) { i++; continue }
    if (src[i] === '(') depth++
    else if (src[i] === ')') {
      depth--
      if (depth === 0) return i
    }
  }
  return -1
}

function findMatchingAbs(src, openIdx) {
  let braceDepth = 0
  for (let i = openIdx + 1; i < src.length; i++) {
    if (src[i] === '{') braceDepth++
    else if (src[i] === '}') braceDepth = Math.max(0, braceDepth - 1)
    else if (src[i] === '|' && braceDepth === 0) return i
  }
  return -1
}

/** 将含 Markdown 与 LaTeX 公式的文本转为自然流畅的中文口语朗读稿，供 TTS/Web Speech 朗读。 */
export function toSpeechText(raw) {
  if (!raw?.trim()) return ''
  let text = String(raw).replace(/\r\n?/g, '\n')
  const protectedInlineCode = []
  text = text.replace(/```[\s\S]*?```/g, '，请结合屏幕上的代码示例来看，')
  text = text.replace(/`([^`]+)`/g, (_, code) => {
    const idx = protectedInlineCode.length
    protectedInlineCode.push(code)
    return `\u0000CODE${idx}\u0000`
  })
  text = text.replace(/\[([^\]]+)\]\([^)]+\)/g, '$1')
  text = text.replace(/\\\[([\s\S]*?)\\\]/g, (_, expr) => `，${mathExprToChinese(expr)}，`)
  text = text.replace(/\$\$([\s\S]*?)\$\$/g, (_, expr) => `，${mathExprToChinese(expr)}，`)
  text = text.replace(/\\\(([\s\S]*?)\\\)/g, (_, expr) => mathExprToChinese(expr))
  text = text.replace(/(?<!\\)\$([^$\n]+?)(?<!\\)\$(?!\d)/g, (full, expr) => {
    if (/^\s|\s$/.test(expr)) return full
    return mathExprToChinese(expr)
  })
  if (/\\(?:d?frac|tfrac|times|div|sqrt|rightarrow|Rightarrow|alpha|beta|pi|sum|leq|geq|neq)\b/.test(text)) {
    text = mathExprToChinese(text)
  }
  text = text
    .replace(/^ {0,3}#{1,6}\s+/gm, '')
    .replace(/^ {0,3}>\s?/gm, '')
    .replace(/^ {0,3}[-*+]\s+/gm, '')
    .replace(/^\s*\|[-:\s|]+\|\s*$/gm, '')
    .replace(/\|/g, '，')
    .replace(/\*\*|__|~~/g, '')
    .replace(/(?<!\*)\*(?!\*)/g, '')
    .replace(/(?<![0-9a-zA-Z/])(\d{1,3})\/(\d{1,3})(?![0-9a-zA-Z/])/g, (_, n, d) => formatFractionSpeech(n, d))
    .replace(/\u0000CODE(\d+)\u0000/g, (_, idx) => protectedInlineCode[Number(idx)] ?? '')
    .replace(/[ \t\n]+/g, ' ')
    .replace(/，\s*，+/g, '，')
    .replace(/^[,，\s]+|[,，\s]+$/g, '')
    .trim()
  return text
}
