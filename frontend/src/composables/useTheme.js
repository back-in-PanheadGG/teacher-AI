import { computed, onBeforeUnmount, onMounted, ref } from 'vue'

const storageKey = 'color-scheme'

function readPin() {
  try {
    const saved = localStorage.getItem(storageKey)
    return saved === 'light' || saved === 'dark' ? saved : null
  } catch {
    return null
  }
}

export function useTheme() {
  const preference = window.matchMedia('(prefers-color-scheme: dark)')
  const systemTheme = ref(preference.matches ? 'dark' : 'light')
  const pinnedTheme = ref(readPin())
  const isPinned = computed(() => pinnedTheme.value !== null)
  const resolvedTheme = computed(() => pinnedTheme.value ?? systemTheme.value)

  function applyPin(pin) {
    pinnedTheme.value = pin
    const meta = document.querySelector('meta[name="color-scheme"]')
    if (meta) meta.content = pin ?? 'light dark'
  }

  function toggleTheme() {
    const target = resolvedTheme.value === 'dark' ? 'light' : 'dark'
    const pin = target === systemTheme.value ? null : target
    try {
      if (pin) localStorage.setItem(storageKey, pin)
      else localStorage.removeItem(storageKey)
    } catch {
      // Keep the current page usable when storage is unavailable.
    }
    applyPin(pin)
  }

  function syncSystem(event) {
    systemTheme.value = event.matches ? 'dark' : 'light'
  }

  function syncStorage(event) {
    if (event.key === storageKey || event.key === null) applyPin(readPin())
  }

  onMounted(() => {
    syncSystem(preference)
    applyPin(readPin())
    preference.addEventListener('change', syncSystem)
    window.addEventListener('storage', syncStorage)
  })
  onBeforeUnmount(() => {
    preference.removeEventListener('change', syncSystem)
    window.removeEventListener('storage', syncStorage)
  })

  return { resolvedTheme, isPinned, toggleTheme }
}
