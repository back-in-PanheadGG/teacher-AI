import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'

export function usePresentation() {
  const presentationTarget = ref(null)
  const presenting = ref(false)
  let trigger

  function sync() {
    const wasPresenting = presenting.value
    presenting.value = document.fullscreenElement === presentationTarget.value && Boolean(presentationTarget.value)
    if (wasPresenting && !presenting.value) trigger?.focus({ preventScroll: true })
  }

  async function togglePresentation(event) {
    try {
      if (presenting.value) {
        await document.exitFullscreen()
      } else {
        trigger = event.currentTarget
        await presentationTarget.value.requestFullscreen()
      }
    } catch {
      ElMessage.warning('浏览器暂时无法切换全屏')
    }
  }

  onMounted(() => document.addEventListener('fullscreenchange', sync))
  onBeforeUnmount(() => document.removeEventListener('fullscreenchange', sync))
  return { presentationTarget, presenting, togglePresentation }
}
