import { ElMessage } from 'element-plus'

export async function copyCode(event) {
  const code = event.target.closest('[data-copy-code]')?.closest('.md-code')?.querySelector('pre code')
  if (!code) return
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(code.textContent)
    } else {
      const selection = window.getSelection()
      const range = document.createRange()
      range.selectNodeContents(code)
      selection.removeAllRanges()
      selection.addRange(range)
      try {
        if (!document.execCommand('copy')) throw new Error('Clipboard unavailable')
      } finally {
        selection.removeAllRanges()
      }
    }
    ElMessage.success('已复制代码')
  } catch {
    ElMessage.warning('无法复制代码，请手动选择并复制')
  }
}
