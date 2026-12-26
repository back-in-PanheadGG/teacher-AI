import { buildSseAuthHeaders, buildTeacherAuthHeaders } from './authContext.js'

export function buildProjectEventsUrl(projectId) {
  return `/api/projects/${encodeURIComponent(projectId)}/events`
}

export function buildLessonPreviewUrl(versionId, cacheBust) {
  return `/api/versions/${encodeURIComponent(versionId)}/preview?t=${cacheBust}`
}

export function buildSandboxEventsUrl(sessionId) {
  return `/api/code-sessions/${encodeURIComponent(sessionId)}/events`
}

export function buildDebugStreamRequest(sessionId, isStudent, envOverride) {
  const role = isStudent ? 'STUDENT' : 'TEACHER'
  return {
    url: buildSandboxEventsUrl(sessionId),
    headers: () => buildSseAuthHeaders(role, envOverride),
  }
}

export function parseContentDispositionFilename(headerValue, fallback = 'lesson-export') {
  const raw = String(headerValue || '')
  if (!raw) return fallback
  const rfc5987 = /filename\*\s*=\s*(?:UTF-8''|utf-8'')([^;\r\n]+)/i.exec(raw)
  if (rfc5987?.[1]) {
    try {
      return decodeURIComponent(rfc5987[1].trim().replace(/^["']|["']$/g, ''))
    } catch {
      // fall through to basic filename
    }
  }
  const basic = /filename\s*=\s*"([^"]+)"|filename\s*=\s*([^;\r\n]+)/i.exec(raw)
  const candidate = (basic?.[1] || basic?.[2] || '').trim()
  return candidate || fallback
}

export async function fetchAuthenticatedPreviewHtml(versionId, cacheBust = Date.now(), { signal, fetchImpl, envOverride } = {}) {
  const fetcher = fetchImpl ?? ((...args) => globalThis.fetch(...args))
  const url = buildLessonPreviewUrl(versionId, cacheBust)
  const response = await fetcher(url, {
    method: 'GET',
    headers: { Accept: 'text/html,application/xhtml+xml', ...buildTeacherAuthHeaders(envOverride) },
    signal,
  })
  const contentType = response.headers?.get?.('content-type') || ''
  if (!response.ok || contentType.includes('application/json')) {
    const payload = await response.json?.().catch(() => null)
    const status = response.status || 500
    throw Object.assign(
      new Error(payload?.message || (status === 401 ? '身份认证已失效，请重新登录' : status === 403 ? '无权预览该课件版本' : `预览加载失败 (HTTP ${status})`)),
      { status, response: { status, data: payload } },
    )
  }
  return await response.text()
}

export async function downloadAuthenticatedExport(downloadUrl, fallbackFileName = 'lesson-export', { signal, fetchImpl, envOverride } = {}) {
  const fetcher = fetchImpl ?? ((...args) => globalThis.fetch(...args))
  const response = await fetcher(downloadUrl, {
    method: 'GET',
    headers: { ...buildTeacherAuthHeaders(envOverride) },
    signal,
  })
  const contentType = response.headers?.get?.('content-type') || ''
  if (!response.ok || contentType.includes('application/json')) {
    const payload = await response.json?.().catch(() => null)
    const status = response.status || 500
    throw Object.assign(
      new Error(payload?.message || (status === 401 ? '身份认证已失效，无法下载课件' : status === 403 ? '无权下载该课件导出文件' : `课件下载失败 (HTTP ${status})`)),
      { status, response: { status, data: payload } },
    )
  }
  const blob = await response.blob()
  if (blob.type?.includes('application/json')) {
    const payload = JSON.parse(await blob.text())
    throw Object.assign(new Error(payload?.message || '课件导出下载失败'), { response: { status: response.status, data: payload } })
  }
  const disposition = response.headers?.get?.('content-disposition') || ''
  const fileName = parseContentDispositionFilename(disposition, fallbackFileName)
  return { blob, fileName, contentType: blob.type || contentType }
}

/**
 * 新窗口 Blob HTML 预览管理器：
 * - 避免使用会导致 window.open 恒返回 null 的 'noopener' 特性串误报“弹窗被拦截”；
 * - 同步打开空白窗口句柄后立即清空 opened.opener = null 保持窗口隔离，再导航至 Blob URL；
 * - 按明确生命周期延迟回收 Blob URL，并在组件卸载或切换版本时统一清理定时器与对象 URL。
 */
export function createPreviewWindowManager(deps = {}) {
  const getWindow = () => deps.windowObj ?? globalThis.window
  const getUrlApi = () => deps.urlApi ?? globalThis.URL
  const setTimer = deps.setTimeoutFn ?? ((fn, ms) => setTimeout(fn, ms))
  const clearTimer = deps.clearTimeoutFn ?? ((id) => clearTimeout(id))
  const revokeDelayMs = deps.revokeDelayMs ?? 60_000

  const activeTimers = new Map()

  function revokeBlobUrl(blobUrl) {
    if (!blobUrl) return
    const timer = activeTimers.get(blobUrl)
    if (timer !== undefined) {
      clearTimer(timer)
      activeTimers.delete(blobUrl)
    }
    try {
      getUrlApi()?.revokeObjectURL?.(blobUrl)
    } catch {
      // ignore revoke errors
    }
  }

  function revokeAll() {
    for (const blobUrl of [...activeTimers.keys()]) {
      revokeBlobUrl(blobUrl)
    }
  }

  async function openHtmlPreview(loadHtml, { shouldAbort } = {}) {
    const win = getWindow()
    if (!win || typeof win.open !== 'function') {
      throw new Error('当前环境不支持打开新窗口预览')
    }
    const opened = win.open('', '_blank')
    if (!opened) {
      return { opened: false, blocked: true, aborted: false, blobUrl: null }
    }
    try {
      opened.opener = null
    } catch {
      // ignore read-only opener in restricted environments
    }

    let html
    try {
      html = typeof loadHtml === 'function' ? await loadHtml() : loadHtml
    } catch (error) {
      try {
        opened.close?.()
      } catch {
        // ignore close failure
      }
      throw error
    }

    if (shouldAbort?.()) {
      try {
        opened.close?.()
      } catch {
        // ignore close failure
      }
      return { opened: false, blocked: false, aborted: true, blobUrl: null }
    }

    const blob = new Blob([html], { type: 'text/html; charset=UTF-8' })
    const blobUrl = getUrlApi().createObjectURL(blob)
    try {
      if (opened.location && typeof opened.location.replace === 'function') {
        opened.location.replace(blobUrl)
      } else if (opened.location) {
        opened.location.href = blobUrl
      }
    } catch (navError) {
      revokeBlobUrl(blobUrl)
      try {
        opened.close?.()
      } catch {
        // ignore close failure
      }
      throw navError
    }

    const timerId = setTimer(() => {
      activeTimers.delete(blobUrl)
      try {
        getUrlApi()?.revokeObjectURL?.(blobUrl)
      } catch {
        // ignore revoke errors
      }
    }, revokeDelayMs)
    activeTimers.set(blobUrl, timerId)

    return { opened: true, blocked: false, aborted: false, blobUrl }
  }

  return {
    openHtmlPreview,
    revokeBlobUrl,
    revokeAll,
    getActiveCount: () => activeTimers.size,
  }
}
