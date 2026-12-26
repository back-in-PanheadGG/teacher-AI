import { getCurrentScope, onScopeDispose, ref } from 'vue'
import { clearAuthSession, hasTrustedCredentials } from '../api/authContext.js'

/**
 * 通用 SSE 流式读取与事件分发器（基于 Fetch ReadableStream，支持自定义认证请求头、UTF-8 多字节跨片、
 * 多行 data、空行分隔、事件类型、注释行忽略与 AbortSignal 取消）。
 */
export async function readSseStream(reader, handlers = {}, signal) {
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  let eventType = ''
  let dataLines = []

  function dispatch() {
    if (!dataLines.length) {
      eventType = ''
      return
    }
    const type = eventType || 'message'
    const data = dataLines.join('\n')
    eventType = ''
    dataLines = []
    const payload = { type, data }
    if (Object.hasOwn(handlers, type) && typeof handlers[type] === 'function') {
      handlers[type](payload)
    } else if (typeof handlers.message === 'function') {
      handlers.message(payload)
    }
  }

  while (!signal?.aborted) {
    const { value, done } = await reader.read()
    buffer += decoder.decode(value, { stream: !done })
    // Preserve trailing CR to properly split CRLF across chunk boundaries
    const tail = !done && buffer.endsWith('\r') ? '\r' : ''
    const lines = buffer.slice(0, buffer.length - tail.length).split(/\r\n|\n|\r/)
    buffer = done ? '' : lines.pop() + tail
    if (done) lines.push('')

    for (const line of lines) {
      if (signal?.aborted) return
      if (line === '') {
        dispatch()
      } else if (line.startsWith(':')) {
        // SSE comment / heartbeat
      } else if (line.startsWith('event:')) {
        eventType = line.slice(6).trim()
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).replace(/^ /, ''))
      }
    }
    if (done) return
  }
}

export function isRetryableSseHttpStatus(status) {
  return status === 408 || status === 429 || status >= 500
}

export function useEventStream(deps = {}) {
  const fetchImpl = deps.fetch ?? ((...args) => globalThis.fetch(...args))
  const connected = ref(false)
  const error = ref(null)
  let source = null
  let listeners = []
  let abortController = null
  let reconnectTimer = null
  let connectionEpoch = 0
  let reconnectAttempt = 0
  let hasConnectedBefore = false

  function clearReconnect() {
    if (reconnectTimer) {
      clearTimeout(reconnectTimer)
      reconnectTimer = null
    }
  }

  function disconnect() {
    connectionEpoch++
    reconnectAttempt = 0
    hasConnectedBefore = false
    clearReconnect()
    if (abortController) {
      abortController.abort()
      abortController = null
    }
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

  function connectViaFetch(url, handlers, options, myEpoch) {
    const controller = new AbortController()
    abortController = controller
    const { signal } = controller
    const resolveHeaders = typeof options.headers === 'function'
      ? options.headers
      : () => (options.headers || {})

    const markConnected = () => {
      if (myEpoch !== connectionEpoch || signal.aborted) return
      connected.value = true
      error.value = null
    }

    const wrappedHandlers = {
      ...handlers,
      connected: (event) => {
        markConnected()
        handlers.connected?.(event)
      },
    }

    ;(async () => {
      let reader = null
      try {
        const authHeaders = resolveHeaders() || {}
        const response = await fetchImpl(url, {
          method: 'GET',
          headers: { Accept: 'text/event-stream, application/json', ...authHeaders },
          signal,
        })
        if (myEpoch !== connectionEpoch || signal.aborted) return

        const contentType = response.headers?.get?.('content-type') || ''
        if (!response.ok || contentType.includes('application/json')) {
          const payload = await response.json?.().catch(() => null)
          const status = response.status || 500
          if (status === 401 && hasTrustedCredentials()) {
            clearAuthSession()
          }
          const err = Object.assign(
            new Error(payload?.message || `事件流连接失败 (HTTP ${status})`),
            { status, response: { status, data: payload } },
          )
          connected.value = false
          error.value = err
          if (options.reconnect && status !== 401 && status !== 403 && isRetryableSseHttpStatus(status)) {
            scheduleReconnect(url, handlers, options, myEpoch)
          }
          return
        }

        if (!response.body || typeof response.body.getReader !== 'function') {
          const err = new Error('当前环境不支持流式响应读取')
          connected.value = false
          error.value = err
          return
        }

        const wasReconnect = hasConnectedBefore || reconnectAttempt > 0
        reconnectAttempt = 0
        hasConnectedBefore = true
        markConnected()
        if (wasReconnect && typeof options.onReconnect === 'function') {
          try {
            options.onReconnect()
          } catch {
            // keep stream active even if reconnect sync callback throws
          }
        }
        reader = response.body.getReader()
        await readSseStream(reader, wrappedHandlers, signal)
        if (myEpoch !== connectionEpoch || signal.aborted) return
        connected.value = false
        if (options.reconnect) {
          scheduleReconnect(url, handlers, options, myEpoch)
        }
      } catch (cause) {
        if (myEpoch !== connectionEpoch || signal.aborted) return
        connected.value = false
        error.value = cause
        const status = cause?.status ?? cause?.response?.status
        const retryable = status === undefined || isRetryableSseHttpStatus(status)
        if (options.reconnect && status !== 401 && status !== 403 && retryable) {
          scheduleReconnect(url, handlers, options, myEpoch)
        }
      } finally {
        await reader?.cancel?.().catch(() => {})
      }
    })()
  }

  function scheduleReconnect(url, handlers, options, myEpoch) {
    clearReconnect()
    const baseDelayMs = Math.max(0, options.reconnectDelayMs ?? 3000)
    const maxDelayMs = Math.max(baseDelayMs, options.maxReconnectDelayMs ?? 30_000)
    const backoffFactor = Math.pow(2, Math.min(reconnectAttempt, 5))
    const delayMs = Math.min(maxDelayMs, baseDelayMs * backoffFactor)
    reconnectAttempt++
    reconnectTimer = setTimeout(() => {
      if (myEpoch !== connectionEpoch) return
      connectViaFetch(url, handlers, options, myEpoch)
    }, delayMs)
  }

  function connect(url, handlers = {}, options = {}) {
    disconnect()
    const myEpoch = ++connectionEpoch
    const useFetch = options.transport === 'fetch' || options.headers !== undefined
    if (useFetch) {
      connectViaFetch(url, handlers, options, myEpoch)
      return
    }

    try {
      source = new EventSource(url)
    } catch (cause) {
      error.value = cause
      return
    }

    function markConnected() {
      if (myEpoch !== connectionEpoch) return
      connected.value = true
      error.value = null
    }

    source.onopen = markConnected
    source.onerror = (event) => {
      if (myEpoch !== connectionEpoch) return
      connected.value = false
      error.value = event
    }
    listeners = Object.entries({
      ...handlers,
      connected: (event) => {
        markConnected()
        handlers.connected?.(event)
      },
    })
    for (const [name, listener] of listeners) source.addEventListener(name, listener)
  }

  if (getCurrentScope()) onScopeDispose(disconnect)

  return { connected, error, connect, disconnect }
}
