import { onBeforeUnmount, ref } from 'vue'

export function useEventStream() {
  const connected = ref(false)
  const error = ref(null)
  let source = null
  let listeners = []

  function disconnect() {
    if (source) {
      for (const [name, listener] of listeners) source.removeEventListener(name, listener)
      source.onopen = null
      source.onerror = null
      source.close()
      source = null
      listeners = []
    }
    connected.value = false
    error.value = null
  }

  function connect(url, handlers = {}) {
    disconnect()
    try {
      source = new EventSource(url)
    } catch (cause) {
      error.value = cause
      return
    }

    function markConnected() {
      connected.value = true
      error.value = null
    }

    source.onopen = markConnected
    source.onerror = (event) => {
      connected.value = false
      error.value = event
    }
    listeners = Object.entries({ ...handlers, connected: (event) => {
      markConnected()
      handlers.connected?.(event)
    } })
    for (const [name, listener] of listeners) source.addEventListener(name, listener)
  }

  onBeforeUnmount(disconnect)

  return { connected, error, connect, disconnect }
}
