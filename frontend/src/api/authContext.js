import { DEFAULT_TEACHER_ID } from '../constants/workspace.js'
import { routeParams } from '../student/kernel/studentRouter.js'

export const DEFAULT_STUDENT_ID = 'student-demo-01'

const SESSION_KEY = 'teacherAiAuthSession'
const SENSITIVE_QUERY_KEYS = new Set(['token', 'fanyaSignature', 'fanyaTimestamp'])

// In-memory fallback for environments without sessionStorage or when sessionStorage writes fail
// (e.g., quota exceeded / privacy mode / restricted iframes / Node tests).
let memorySession = null
// When true, in-memory state (including null after explicit clear/expiry) is authoritative for the
// current page lifecycle and sessionStorage MUST NOT be read to resurrect a stale/old subject.
let memorySessionAuthoritative = false
let storageWriteFailed = false
const storageDegradedListeners = new Set()

const LEGACY_SESSION_KEYS = [
  'teacherAiAuthToken',
  'authToken',
  'fanyaUserId',
  'fanyaRole',
  'fanyaCourseId',
  'fanyaTimestamp',
  'fanyaSignature',
]

export const AUTH_STORAGE_DEGRADED_WARNING =
  '浏览器会话存储不可用，当前仅在内存中保留登录身份，刷新页面后需重新进入'

export function isAuthStorageDegraded() {
  return storageWriteFailed
}

export function onAuthStorageDegraded(listener) {
  if (typeof listener !== 'function') return () => {}
  storageDegradedListeners.add(listener)
  return () => {
    storageDegradedListeners.delete(listener)
  }
}

/** 仅用于测试模拟页面整页刷新（重置本页内存态，保留 sessionStorage）。 */
export function resetAuthMemoryForTest() {
  memorySession = null
  memorySessionAuthoritative = false
  storageWriteFailed = false
}

function notifyStorageDegraded() {
  for (const listener of storageDegradedListeners) {
    try {
      listener(AUTH_STORAGE_DEGRADED_WARNING)
    } catch {
      // ignore listener errors
    }
  }
}

/**
 * 正式生产构建默认禁用演示默认账号自动回退（teacher-demo-01 / student-demo-01）。
 * 仅在 Vite 本地开发模式（import.meta.env.DEV）或显式注入 VITE_ALLOW_DEMO_AUTH=true 时允许演示回退。
 */
export function isDemoAuthAllowed(envOverride) {
  const env = envOverride ?? (typeof import.meta !== 'undefined' ? import.meta.env : undefined)
  if (env && typeof env === 'object') {
    if (String(env.VITE_ALLOW_DEMO_AUTH || '').toLowerCase() === 'true') return true
    if (String(env.VITE_ALLOW_DEMO_AUTH || '').toLowerCase() === 'false') return false
    if (typeof env.DEV === 'boolean') return env.DEV
    if (typeof env.PROD === 'boolean') return !env.PROD
  }
  if (typeof process !== 'undefined' && process.env?.NODE_ENV === 'production') {
    return false
  }
  return true
}

function clean(value) {
  if (value === null || value === undefined) return ''
  return String(value).trim()
}

function decodeBase64Url(encoded) {
  const padded = encoded.replace(/-/g, '+').replace(/_/g, '/')
    + '='.repeat((4 - (encoded.length % 4)) % 4)
  if (typeof atob === 'function') {
    const binary = atob(padded)
    const bytes = Uint8Array.from(binary, ch => ch.charCodeAt(0))
    return new TextDecoder().decode(bytes)
  }
  if (typeof Buffer !== 'undefined') {
    return Buffer.from(padded, 'base64').toString('utf8')
  }
  return ''
}

/**
 * 仅用于前端会话生命周期管理（过期清理、角色切换防污染），绝不替代服务端签名校验。
 */
export function parseSignedTokenClaims(token) {
  const raw = clean(token)
  if (!raw.startsWith('v1.')) return null
  const rest = raw.slice(3)
  const dot = rest.indexOf('.')
  if (dot <= 0 || dot !== rest.lastIndexOf('.')) return null
  try {
    const decoded = decodeBase64Url(rest.slice(0, dot))
    const parts = decoded.split('|')
    if (parts.length < 3 || parts.length > 4) return null
    const userId = clean(parts[0])
    const role = clean(parts[1]).toUpperCase()
    const exp = Number(parts[2])
    const courseId = parts.length === 4 ? (clean(parts[3]) || null) : null
    if (!userId || !Number.isFinite(exp)) return null
    return { userId, role, exp, courseId }
  } catch {
    return null
  }
}

export function isTokenExpired(token, nowEpochSec = Math.floor(Date.now() / 1000)) {
  const claims = parseSignedTokenClaims(token)
  if (!claims) return false
  return claims.exp < nowEpochSec
}

function hasSessionStorage() {
  try {
    return typeof globalThis.sessionStorage !== 'undefined' && globalThis.sessionStorage !== null
  } catch {
    return false
  }
}

function readSessionStorageRaw(key) {
  try {
    return clean(globalThis.sessionStorage?.getItem(key))
  } catch {
    return ''
  }
}

function removeAllStorageKeys() {
  globalThis.sessionStorage.removeItem(SESSION_KEY)
  for (const key of LEGACY_SESSION_KEYS) {
    globalThis.sessionStorage.removeItem(key)
  }
}

function writeStoredSession(session) {
  memorySession = session ? { ...session } : null
  if (!hasSessionStorage()) {
    memorySessionAuthoritative = true
    storageWriteFailed = false
    return false
  }
  try {
    if (!session) {
      removeAllStorageKeys()
      memorySessionAuthoritative = false
      storageWriteFailed = false
      return true
    }
    for (const key of LEGACY_SESSION_KEYS) {
      try {
        globalThis.sessionStorage.removeItem(key)
      } catch {
        // ignore legacy cleanup error before attempting primary write
      }
    }
    globalThis.sessionStorage.setItem(SESSION_KEY, JSON.stringify(session))
    memorySessionAuthoritative = false
    storageWriteFailed = false
    return true
  } catch {
    // 浏览器存储容量满或被策略禁止写入时：绝不丢失当前页内存会话，也绝不复用存储中遗留的旧主体。
    memorySessionAuthoritative = true
    if (session) {
      storageWriteFailed = true
      try {
        removeAllStorageKeys()
      } catch {
        // ignore if removeItem also fails; memorySessionAuthoritative prevents reading stale storage
      }
      notifyStorageDegraded()
    } else {
      storageWriteFailed = false
    }
    return false
  }
}

function readStoredSession() {
  if (memorySessionAuthoritative) {
    return memorySession ? { ...memorySession } : null
  }
  if (hasSessionStorage()) {
    const raw = readSessionStorageRaw(SESSION_KEY)
    if (raw) {
      try {
        const parsed = JSON.parse(raw)
        if (parsed && typeof parsed === 'object') {
          memorySession = { ...parsed }
          return { ...parsed }
        }
      } catch {
        // fall through to legacy keys
      }
    }
    const legacyToken = readSessionStorageRaw('teacherAiAuthToken') || readSessionStorageRaw('authToken')
    const legacyFanyaUser = readSessionStorageRaw('fanyaUserId')
    const legacyFanyaSig = readSessionStorageRaw('fanyaSignature')
    if (legacyToken || legacyFanyaUser || legacyFanyaSig) {
      const legacy = {
        token: legacyToken || '',
        fanyaUserId: legacyFanyaUser || null,
        fanyaRole: readSessionStorageRaw('fanyaRole') || null,
        fanyaCourseId: readSessionStorageRaw('fanyaCourseId') || null,
        fanyaTimestamp: readSessionStorageRaw('fanyaTimestamp') || null,
        fanyaSignature: legacyFanyaSig || null,
        embed: null,
      }
      memorySession = { ...legacy }
      return legacy
    }
    return null
  }
  return memorySession ? { ...memorySession } : null
}

function stripSensitiveParamsFromUrl() {
  try {
    const loc = globalThis.location
    const hist = globalThis.history
    if (!loc || !hist || typeof hist.replaceState !== 'function') return

    let changed = false
    let nextSearch = loc.search || ''
    if (nextSearch) {
      const sp = new URLSearchParams(nextSearch)
      let searchChanged = false
      for (const key of SENSITIVE_QUERY_KEYS) {
        if (sp.has(key)) {
          sp.delete(key)
          searchChanged = true
        }
      }
      if (searchChanged) {
        const qs = sp.toString()
        nextSearch = qs ? `?${qs}` : ''
        changed = true
      }
    }

    let nextHash = loc.hash || ''
    const hashQueryIdx = nextHash.indexOf('?')
    if (hashQueryIdx >= 0) {
      const hashPath = nextHash.slice(0, hashQueryIdx)
      const hp = new URLSearchParams(nextHash.slice(hashQueryIdx + 1))
      let hashChanged = false
      for (const key of SENSITIVE_QUERY_KEYS) {
        if (hp.has(key)) {
          hp.delete(key)
          hashChanged = true
        }
      }
      if (hashChanged) {
        const qs = hp.toString()
        nextHash = qs ? `${hashPath}?${qs}` : hashPath
        changed = true
      }
    }

    if (changed) {
      const pathname = loc.pathname || '/'
      hist.replaceState(hist.state, '', `${pathname}${nextSearch}${nextHash}`)
    }
  } catch {
    // Ignore history API restrictions in sandboxed environments
  }
}

export function clearAuthSession() {
  writeStoredSession(null)
}

/**
 * 从当前 URL（hash 或 search）同步可信认证上下文至当前标签页受控会话（仅 sessionStorage + 内存，绝不写 localStorage）。
 * 新身份进入时完整替换旧身份，避免教师/学生或多账号切换串扰；过期令牌会被立即丢弃。
 */
export function bootstrapAuthSession(nowEpochSec = Math.floor(Date.now() / 1000)) {
  const { hash = '', search = '' } = globalThis.location || {}
  const params = routeParams(hash, search)
  const urlToken = clean(params.get('token'))
  const urlFanyaUser = clean(params.get('fanyaUserId'))
  const urlFanyaRole = clean(params.get('fanyaRole'))
  const urlFanyaCourse = clean(params.get('fanyaCourseId'))
  const urlFanyaTs = clean(params.get('fanyaTimestamp'))
  const urlFanyaSig = clean(params.get('fanyaSignature'))
  const urlEmbed = hash.startsWith('#/embed/fanya/') ? 'fanya' : (clean(params.get('embed')) || null)

  const hasUrlToken = Boolean(urlToken)
  const hasUrlFanyaSigned = Boolean(urlFanyaUser && urlFanyaTs && urlFanyaSig)

  if (hasUrlToken || hasUrlFanyaSigned) {
    if (hasUrlToken && isTokenExpired(urlToken, nowEpochSec)) {
      clearAuthSession()
      stripSensitiveParamsFromUrl()
      return null
    }
    const nextSession = {
      token: hasUrlToken ? urlToken : '',
      fanyaUserId: urlFanyaUser || null,
      fanyaRole: urlFanyaRole || null,
      fanyaCourseId: urlFanyaCourse || null,
      fanyaTimestamp: urlFanyaTs || null,
      fanyaSignature: urlFanyaSig || null,
      embed: urlEmbed,
    }
    writeStoredSession(nextSession)
    stripSensitiveParamsFromUrl()
    return nextSession
  }

  const existing = readStoredSession()
  if (existing?.token && isTokenExpired(existing.token, nowEpochSec)) {
    clearAuthSession()
    return null
  }
  if (existing && (urlFanyaUser || urlFanyaCourse || urlEmbed)) {
    const merged = {
      ...existing,
      fanyaUserId: urlFanyaUser || existing.fanyaUserId || null,
      fanyaCourseId: urlFanyaCourse || existing.fanyaCourseId || null,
      embed: urlEmbed || existing.embed || null,
    }
    writeStoredSession(merged)
    return merged
  }
  return existing
}

export function getAuthToken(nowEpochSec = Math.floor(Date.now() / 1000)) {
  const session = bootstrapAuthSession(nowEpochSec)
  return clean(session?.token)
}

export function getFanyaSignedContext(nowEpochSec = Math.floor(Date.now() / 1000)) {
  const session = bootstrapAuthSession(nowEpochSec)
  const { hash = '', search = '' } = globalThis.location || {}
  const params = routeParams(hash, search)
  return {
    fanyaUserId: clean(params.get('fanyaUserId')) || clean(session?.fanyaUserId) || null,
    fanyaRole: clean(params.get('fanyaRole')) || clean(session?.fanyaRole) || null,
    fanyaCourseId: clean(params.get('fanyaCourseId')) || clean(session?.fanyaCourseId) || null,
    fanyaTimestamp: clean(params.get('fanyaTimestamp')) || clean(session?.fanyaTimestamp) || null,
    fanyaSignature: clean(params.get('fanyaSignature')) || clean(session?.fanyaSignature) || null,
    embed: hash.startsWith('#/embed/fanya/')
      ? 'fanya'
      : (clean(params.get('embed')) || clean(session?.embed) || null),
  }
}

export function hasTrustedCredentials(nowEpochSec = Math.floor(Date.now() / 1000)) {
  const fanya = getFanyaSignedContext(nowEpochSec)
  return Boolean(getAuthToken(nowEpochSec) || (fanya.fanyaUserId && fanya.fanyaTimestamp && fanya.fanyaSignature))
}

export function getStoredTeacherId(envOverride) {
  try {
    const stored = globalThis.localStorage?.getItem('teacherId')?.trim()
    if (stored) return stored
  } catch {
    // ignore storage restriction
  }
  return isDemoAuthAllowed(envOverride) ? DEFAULT_TEACHER_ID : ''
}

export function getStoredStudentId(envOverride) {
  try {
    const stored = globalThis.localStorage?.getItem('studentId')?.trim()
    if (stored) return stored
  } catch {
    // ignore storage restriction
  }
  return isDemoAuthAllowed(envOverride) ? DEFAULT_STUDENT_ID : ''
}

function attachFanyaHeaders(headers, fanya) {
  if (fanya.fanyaUserId) headers['X-Fanya-User-Id'] = fanya.fanyaUserId
  if (fanya.fanyaRole) headers['X-Fanya-Role'] = fanya.fanyaRole
  if (fanya.fanyaCourseId) headers['X-Fanya-Course-Id'] = fanya.fanyaCourseId
  if (fanya.fanyaTimestamp) headers['X-Fanya-Timestamp'] = fanya.fanyaTimestamp
  if (fanya.fanyaSignature) headers['X-Fanya-Signature'] = fanya.fanyaSignature
  if (fanya.embed) headers['X-Fanya-Embed'] = fanya.embed
}

function tokenMatchesRole(token, expectedRole) {
  const claims = parseSignedTokenClaims(token)
  if (!claims) return true // opaque/test token without role claim
  if (expectedRole === 'TEACHER') {
    return claims.role === 'TEACHER' || claims.role === 'INSTRUCTOR'
  }
  if (expectedRole === 'STUDENT') {
    return claims.role === 'STUDENT' || claims.role === 'LEARNER'
  }
  return true
}

function fanyaMatchesRole(fanya, expectedRole) {
  const role = clean(fanya?.fanyaRole).toUpperCase()
  if (!role) return true
  if (expectedRole === 'TEACHER') return role === 'TEACHER' || role === 'INSTRUCTOR'
  if (expectedRole === 'STUDENT') return role === 'STUDENT' || role === 'LEARNER'
  return true
}

export function buildTeacherAuthHeaders(envOverride, nowEpochSec = Math.floor(Date.now() / 1000)) {
  const headers = {}
  const token = getAuthToken(nowEpochSec)
  const fanya = getFanyaSignedContext(nowEpochSec)
  const usableToken = token && tokenMatchesRole(token, 'TEACHER') ? token : ''
  const usableFanyaSigned = Boolean(fanya.fanyaUserId && fanya.fanyaSignature && fanyaMatchesRole(fanya, 'TEACHER'))

  if (usableToken) {
    headers.Authorization = `Bearer ${usableToken}`
  }
  if (usableFanyaSigned || (fanya.fanyaUserId && fanyaMatchesRole(fanya, 'TEACHER'))) {
    attachFanyaHeaders(headers, fanya)
  }
  if (usableToken || usableFanyaSigned) {
    return headers
  }
  if (isDemoAuthAllowed(envOverride)) {
    const teacherId = getStoredTeacherId(envOverride)
    headers['X-Role'] = 'TEACHER'
    if (teacherId) headers['X-Teacher-Id'] = teacherId
  }
  return headers
}

export function buildStudentAuthHeaders(envOverride, nowEpochSec = Math.floor(Date.now() / 1000)) {
  const headers = {}
  const token = getAuthToken(nowEpochSec)
  const fanya = getFanyaSignedContext(nowEpochSec)
  const usableToken = token && tokenMatchesRole(token, 'STUDENT') ? token : ''
  const usableFanyaSigned = Boolean(fanya.fanyaUserId && fanya.fanyaSignature && fanyaMatchesRole(fanya, 'STUDENT'))

  if (usableToken) {
    headers.Authorization = `Bearer ${usableToken}`
  }
  if (usableFanyaSigned || fanyaMatchesRole(fanya, 'STUDENT')) {
    attachFanyaHeaders(headers, fanya)
  }
  if (usableToken || usableFanyaSigned) {
    return headers
  }
  if (isDemoAuthAllowed(envOverride)) {
    const studentId = getStoredStudentId(envOverride)
    headers['X-Role'] = 'STUDENT'
    if (studentId) headers['X-Student-Id'] = studentId
  }
  return headers
}

export function buildSseAuthHeaders(role = 'TEACHER', envOverride, nowEpochSec = Math.floor(Date.now() / 1000)) {
  return role === 'STUDENT'
    ? buildStudentAuthHeaders(envOverride, nowEpochSec)
    : buildTeacherAuthHeaders(envOverride, nowEpochSec)
}

/**
 * 保留兼容性工具：正式 SSE 通道应优先使用 fetch + buildSseAuthHeaders 通过请求头传递身份，
 * 避免在 URL 查询串中暴露长期有效的 Bearer 令牌。
 */
export function appendSseAuthQuery(baseUrl, role = 'TEACHER', envOverride) {
  const params = new URLSearchParams()
  const fanya = getFanyaSignedContext()
  if (fanya.fanyaUserId && fanya.fanyaTimestamp && fanya.fanyaSignature && fanyaMatchesRole(fanya, role)) {
    params.set('fanyaUserId', fanya.fanyaUserId)
    params.set('fanyaRole', fanya.fanyaRole || role)
    if (fanya.fanyaCourseId) params.set('fanyaCourseId', fanya.fanyaCourseId)
    params.set('fanyaTimestamp', fanya.fanyaTimestamp)
    params.set('fanyaSignature', fanya.fanyaSignature)
  } else if (!hasTrustedCredentials() && isDemoAuthAllowed(envOverride)) {
    if (role === 'STUDENT') {
      const studentId = getStoredStudentId(envOverride)
      if (studentId) params.set('studentId', studentId)
      params.set('role', 'STUDENT')
    } else {
      const teacherId = getStoredTeacherId(envOverride)
      if (teacherId) params.set('teacherId', teacherId)
    }
  }
  const query = params.toString()
  if (!query) return baseUrl
  return baseUrl + (baseUrl.includes('?') ? '&' : '?') + query
}
