import test from 'node:test'
import assert from 'node:assert/strict'
import { mathExprToChinese, renderInlineMarkdown, renderMarkdown, toSpeechText } from '../src/utils/markdown.js'

test('renders observed fraction LaTeX \\[...\\] and \\(...\\) with KaTeX instead of raw LaTeX', () => {
  const input = '异分母分数相加需要先通分：\n\\[ \\frac12+\\frac13=\\frac36+\\frac26=\\frac{5}{6} \\]\n最终结果是 \\( \\frac56 \\)。'
  const html = renderMarkdown(input)

  const visibleHtml = html.replace(/<annotation[\s\S]*?<\/annotation>/g, '')
  assert.match(html, /class="katex"/)
  assert.match(html, /<mfrac>/)
  assert.doesNotMatch(visibleHtml, /\\frac12/)
  assert.doesNotMatch(visibleHtml, /\\frac56/)
  assert.doesNotMatch(visibleHtml, /\\\[/)
  assert.doesNotMatch(visibleHtml, /\\\(/)
})

test('protects fenced code blocks and inline code from math parsing and blocks XSS', () => {
  const input = [
    '安全校验 <script>alert(1)</script> 和 <span onclick="test">点击</span> 和 [坏链接](javascript:alert(1)) 以及 `$a+b$` 和 `\\frac{1}{2}`。',
    '```python',
    'x = "$1 + 2$"',
    'y = "\\frac{1}{2}"',
    '```',
  ].join('\n')
  const html = renderMarkdown(input)

  assert.doesNotMatch(html, /<script>/i)
  assert.doesNotMatch(html, /<[^>]*\sonclick\s*=/i)
  assert.match(html, /&lt;span onclick=&quot;test&quot;&gt;点击&lt;\/span&gt;/)
  assert.doesNotMatch(html, /href\s*=\s*"javascript:/i)
  assert.match(html, /&lt;script&gt;alert\(1\)&lt;\/script&gt;/)
  assert.match(html, /<code>\$a\+b\$<\/code>/)
  assert.match(html, /<code>\\frac\{1\}\{2\}<\/code>/)
  assert.match(html, /y = &quot;\\frac\{1\}\{2\}&quot;/)
})

test('handles streaming partial math blocks and Markdown tables cleanly', () => {
  const streaming = '先看推导：\n$$\n\\frac{1}{2} + \\frac{1}{3}'
  const html = renderMarkdown(streaming)
  assert.match(html, /md-math-streaming/)
  assert.match(html, /class="katex"/)

  const tableMd = '| 分数 | 通分后 |\n| --- | --- |\n| $\\frac{1}{2}$ | $\\frac{3}{6}$ |'
  const tableHtml = renderMarkdown(tableMd)
  assert.match(tableHtml, /<table class="md-table">/)
  assert.match(tableHtml, /class="katex"/)
})

test('P2-02: table with absolute value math $|x|$ and escaped pipe preserves exact column count', () => {
  const tableMd = [
    '| 表达式 | 说明 |',
    '| --- | --- |',
    '| $|x|$ | 绝对值 \\| 非负 |',
    '| `a|b` | 行内代码竖线 |',
  ].join('\n')
  const html = renderMarkdown(tableMd)
  const thCount = (html.match(/<th>/g) || []).length
  const trMatches = html.match(/<tbody>([\s\S]*?)<\/tbody>/)?.[1]?.match(/<tr>[\s\S]*?<\/tr>/g) || []
  assert.equal(thCount, 2)
  assert.equal(trMatches.length, 2)
  assert.equal((trMatches[0].match(/<td>/g) || []).length, 2)
  assert.equal((trMatches[1].match(/<td>/g) || []).length, 2)
  assert.match(trMatches[0], /class="katex"/)
  assert.match(trMatches[1], /<code>a\|b<\/code>/)
})

test('P2-02: link URL containing $x$ never injects math HTML into href attribute while label can render math', () => {
  const html = renderMarkdown('[参考 $\\frac{1}{2}$](https://example.org/path/$x$/query?a=$y$)')
  const anchorMatch = html.match(/<a\s+href="([^"]+)"[^>]*>([\s\S]*?)<\/a>/)
  assert.ok(anchorMatch, 'should produce a valid anchor element')
  const href = anchorMatch[1]
  const labelHtml = anchorMatch[2]
  assert.equal(href, 'https://example.org/path/$x$/query?a=$y$')
  assert.doesNotMatch(href, /<|span|katex/)
  assert.match(labelHtml, /class="katex"/)

  // KaTeX untrusted \href command must remain blocked (trust:false)
  const untrustedKatex = renderMarkdown('$\\href{javascript:void(0)}{click}$')
  assert.doesNotMatch(untrustedKatex, /href\s*=\s*"javascript:/i)
})

test('renders inline math in quiz/glossary slots and preserves term buttons outside KaTeX', () => {
  const html = renderInlineMarkdown('通分把 \\( \\frac12 \\) 化为 $\\frac{3}{6}$', [{ term: '通分' }])
  const visibleHtml = html.replace(/<annotation[\s\S]*?<\/annotation>/g, '')
  assert.match(html, /data-term-index="0"/)
  assert.match(html, /class="katex"/)
  assert.doesNotMatch(visibleHtml, /\\frac12/)
})

test('renders single-number inline LaTeX like $1$ without breaking currency prose', () => {
  const mathHtml = renderMarkdown('所以 $1$ 个 $\\frac{1}{5}$ 加 $2$ 个 $\\frac{1}{5}$ 等于 $3$ 个 $\\frac{1}{5}$。')
  const visibleMath = mathHtml.replace(/<annotation[\s\S]*?<\/annotation>/g, '')
  assert.doesNotMatch(visibleMath, /\$1\$|\$2\$|\$3\$/)
  assert.match(mathHtml, /class="katex"/)

  const currencyHtml = renderMarkdown('门票价格从 $10 到 $20，组合价 $10,$20。')
  assert.doesNotMatch(currencyHtml, /class="katex"/)
  assert.match(currencyHtml, /\$10/)
  assert.match(currencyHtml, /\$20/)
})

test('P2-01: converts nested fractions, arrows, operators, Greek letters, subscripts, and sums into accurate Chinese speech', () => {
  assert.equal(mathExprToChinese('\\frac{1}{2}'), '二分之一')
  assert.equal(mathExprToChinese('\\frac{1}{\\sqrt{2}}'), '根号2分之一')
  assert.match(mathExprToChinese('\\frac{\\sqrt{x+1}}{x^2+1}'), /x的平方加1分之根号下x加1/)
  assert.equal(mathExprToChinese('\\sqrt{\\frac{1}{2}}'), '根号下二分之一')
  assert.equal(mathExprToChinese('\\frac{a}{b}+\\frac{c}{d}'), 'b分之a加d分之c')
  assert.equal(mathExprToChinese('x^{2}+y^{2}=z^{2}'), 'x的平方加y的平方等于z的平方')
  assert.equal(mathExprToChinese('x_{i+1}'), 'x下标i加1')
  assert.equal(mathExprToChinese('x\\rightarrow y'), 'x推出y')
  assert.equal(mathExprToChinese('x\\Rightarrow y'), 'x推出y')
  assert.equal(mathExprToChinese('x!=y'), 'x不等于y')
  assert.equal(mathExprToChinese('x<=y'), 'x小于等于y')
  assert.equal(mathExprToChinese('x>=y'), 'x大于等于y')
  assert.equal(mathExprToChinese('\\alpha+\\beta'), '阿尔法加贝塔')
  assert.equal(mathExprToChinese('\\pi r^2'), '派r的平方')
  assert.match(mathExprToChinese('\\left(\\frac{1}{2}\\right)^2'), /二分之一的平方/)
  assert.equal(mathExprToChinese('-5'), '负5')
  assert.equal(mathExprToChinese('50\\%'), '百分之50')
  assert.equal(mathExprToChinese('|x|'), 'x的绝对值')
  assert.equal(mathExprToChinese('\\sum_{i=1}^{n} i'), '从i等于1到n求和i')

  // Inline code and dates/paths are not corrupted by math speech normalization
  const prose = toSpeechText('检查 `x!=y` 和 $x!=y$ 以及 $\\alpha+\\beta$，日期 2026/12/25。')
  assert.match(prose, /x!=y/)
  assert.match(prose, /x不等于y/)
  assert.match(prose, /阿尔法加贝塔/)
  assert.match(prose, /2026\/12\/25/)
})
