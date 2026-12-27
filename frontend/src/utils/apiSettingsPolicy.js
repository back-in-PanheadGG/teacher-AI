const DEEPSEEK_OFFICIAL_BASE_URL = 'https://api.deepseek.com/v1'
const OPENAI_DEFAULT_BASE_URL = 'https://api.openai.com/v1'

export const LOCKED_READONLY_MESSAGE =
  '当前生产环境已锁定大模型 API 运行时修改，请通过服务端环境变量/密钥管理配置'

export const ENDPOINT_CHANGE_KEY_REQUIRED_MESSAGE =
  '切换接口类型或修改 Base URL 时必须重新填写对应的 API Key'

export function normalizeAiBaseUrl(provider, rawBaseUrl) {
  const normalizedProvider = String(provider || '').trim().toLowerCase()
  const raw = String(rawBaseUrl || '').trim()
  if (normalizedProvider === 'deepseek') {
    if (!raw) return DEEPSEEK_OFFICIAL_BASE_URL
    try {
      const parsed = new URL(raw)
      const host = parsed.hostname.toLowerCase()
      const path = (parsed.pathname || '').replace(/\/+$/, '')
      if (parsed.protocol === 'https:' && host === 'api.deepseek.com' && (path === '' || path.toLowerCase() === '/v1')) {
        return DEEPSEEK_OFFICIAL_BASE_URL
      }
    } catch {
      // fall through
    }
    return raw.replace(/\/+$/, '')
  }

  if (!raw) return OPENAI_DEFAULT_BASE_URL
  try {
    const parsed = new URL(raw)
    let path = (parsed.pathname || '').replace(/\/+$/, '')
    if (path.endsWith('/chat/completions')) {
      path = path.slice(0, -'/chat/completions'.length)
    }
    const port = parsed.port ? `:${parsed.port}` : ''
    return `${parsed.protocol.toLowerCase()}//${parsed.hostname.toLowerCase()}${port}${path}`
  } catch {
    let trimmed = raw.replace(/\/+$/, '')
    if (trimmed.endsWith('/chat/completions')) {
      trimmed = trimmed.slice(0, -'/chat/completions'.length)
    }
    return trimmed
  }
}

export function hasEndpointChanged(form, savedEndpoint) {
  if (!savedEndpoint || !savedEndpoint.provider) return false
  const currentProvider = String(form?.provider || '').trim().toLowerCase()
  const savedProvider = String(savedEndpoint.provider || '').trim().toLowerCase()
  if (currentProvider !== savedProvider) return true
  const currentUrl = normalizeAiBaseUrl(currentProvider, form?.baseUrl)
  const savedUrl = normalizeAiBaseUrl(savedProvider, savedEndpoint.baseUrl)
  return currentUrl !== savedUrl
}

export function evaluateApiSettingsState(form, configMeta, savedEndpoint) {
  const mutable = configMeta?.mutable !== false
  const endpointChanged = hasEndpointChanged(form, savedEndpoint)
  const hasStoredKey = Boolean(configMeta?.hasApiKey)
  const hasTypedKey = Boolean(String(form?.apiKey || '').trim())
  const clearApiKey = Boolean(form?.clearApiKey)
  const canReuseStoredKey = hasStoredKey && !endpointChanged && !clearApiKey
  const requiresNewApiKey = endpointChanged && !clearApiKey
  const readOnlyReason = !mutable
    ? (configMeta?.readOnlyReason || LOCKED_READONLY_MESSAGE)
    : ''

  return {
    mutable,
    readOnlyReason,
    endpointChanged,
    canReuseStoredKey,
    requiresNewApiKey,
    canTest: mutable && !clearApiKey && Boolean(String(form?.chatModel || '').trim()) && (hasTypedKey || canReuseStoredKey),
    canSave: mutable && Boolean(String(form?.baseUrl || '').trim()) && Boolean(String(form?.chatModel || '').trim())
      && (clearApiKey || hasTypedKey || !endpointChanged),
  }
}

export function validateApiSettingsAction(action, form, configMeta, savedEndpoint) {
  const state = evaluateApiSettingsState(form, configMeta, savedEndpoint)
  if (!state.mutable) {
    return { ok: false, reason: state.readOnlyReason }
  }
  const hasTypedKey = Boolean(String(form?.apiKey || '').trim())
  const clearApiKey = Boolean(form?.clearApiKey)

  if (action === 'test') {
    if (clearApiKey) {
      return { ok: false, reason: '已标记清除密钥，无法测试连通性' }
    }
    if (!String(form?.chatModel || '').trim()) {
      return { ok: false, reason: '请先填写模型名称' }
    }
    if (state.endpointChanged && !hasTypedKey) {
      return { ok: false, reason: ENDPOINT_CHANGE_KEY_REQUIRED_MESSAGE }
    }
    if (!hasTypedKey && !state.canReuseStoredKey) {
      return { ok: false, reason: '请先填写 API Key' }
    }
    return { ok: true, reason: '' }
  }

  if (!String(form?.baseUrl || '').trim() || !String(form?.chatModel || '').trim()) {
    return { ok: false, reason: '请完整填写接口地址与模型名称' }
  }
  if (!clearApiKey && state.endpointChanged && !hasTypedKey) {
    return { ok: false, reason: ENDPOINT_CHANGE_KEY_REQUIRED_MESSAGE }
  }
  return { ok: true, reason: '' }
}
