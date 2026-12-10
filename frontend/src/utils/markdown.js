const entities = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }

function escapeHtml(text) {
  return text.replace(/[&<>"']/g, (char) => entities[char])
}

const fence = /^ {0,3}(`{3,}|~{3,})[\t ]*(\S*)[^\n]*$/
const heading = /^ {0,3}(#{1,3})\s+(.+)$/
const listItem = /^ {0,3}([-+*]|\d+[.)])\s+(.+)$/
const quote = /^ {0,3}&gt; ?(.*)$/
const blockStarts = [fence, heading, listItem, quote]

function termDecorator(terms) {
  if (!terms.length) return (text) => text
  const indexes = new Map(terms.map(({ term }, index) => [escapeHtml(term), index]))
  const alternatives = [...indexes.keys()].sort((a, b) => b.length - a.length)
    .map((term) => term.replace(/[.*+?^$()|[\]\\]/g, '\\$&'))
  const pattern = new RegExp([...alternatives, '&(?:amp|lt|gt|quot|#39);'].join('|'), 'g')
  return (text) => text.replace(pattern, (term) => indexes.has(term)
    ? '<button type="button" class="term" data-term-index="' + indexes.get(term) + '">' + term + '</button>'
    : term)
}

export function renderMarkdown(text, terms = []) {
  if (!text?.trim()) return ''

  const decorate = termDecorator(terms)
  function renderInline(line) {
    const marks = /`([^`]+)`|\*\*(.+?)\*\*|\*([^*]+)\*/g
    let result = ''
    let end = 0
    for (const token of line.matchAll(marks)) {
      const [match, code, strong, emphasis] = token
      result += decorate(line.slice(end, token.index))
      if (code !== undefined) result += '<code>' + code + '</code>'
      else if (strong !== undefined) result += '<strong>' + renderInline(strong) + '</strong>'
      else result += '<em>' + decorate(emphasis) + '</em>'
      end = token.index + match.length
    }
    return result + decorate(line.slice(end))
  }

  const lines = escapeHtml(text).replace(/\r\n?/g, '\n').split('\n')
  const blocks = []
  let i = 0

  while (i < lines.length) {
    const line = lines[i++]
    if (!line.trim()) continue

    const opening = line.match(fence)
    const title = line.match(heading)
    const item = line.match(listItem)

    if (opening) {
      const [, marker, language] = opening
      const end = new RegExp(`^ {0,3}${marker[0]}{${marker.length},}\\s*$`)
      const code = []
      while (i < lines.length && !end.test(lines[i])) code.push(lines[i++])
      if (i < lines.length) i++
      blocks.push(
        `<div class="md-code"><div class="md-code-header"><span>${language || '代码'}</span>` +
        `<button type="button" data-copy-code>复制</button></div><pre><code>${code.join('\n')}</code></pre></div>`,
      )
    } else if (title) {
      const level = title[1].length
      blocks.push(`<h${level}>${renderInline(title[2])}</h${level}>`)
    } else if (item) {
      const ordered = /^\d/.test(item[1])
      const tag = ordered ? 'ol' : 'ul'
      const start = ordered ? ` start="${item[1].slice(0, -1)}"` : ''
      const items = [item[2]]
      while (i < lines.length) {
        const next = lines[i].match(listItem)
        if (!next || /^\d/.test(next[1]) !== ordered) break
        items.push(next[2])
        i++
      }
      blocks.push(`<${tag}${start}>${items.map((value) => `<li>${renderInline(value)}</li>`).join('')}</${tag}>`)
    } else if (quote.test(line)) {
      const quotes = [line.match(quote)[1]]
      while (i < lines.length && quote.test(lines[i])) quotes.push(lines[i++].match(quote)[1])
      blocks.push(`<blockquote>${quotes.map(renderInline).join('<br>')}</blockquote>`)
    } else {
      const paragraph = [line]
      while (i < lines.length && lines[i].trim() &&
        !blockStarts.some((pattern) => pattern.test(lines[i]))) {
        paragraph.push(lines[i++])
      }
      blocks.push(`<p>${paragraph.map(renderInline).join('<br>')}</p>`)
    }
  }

  return blocks.join('\n')
}
