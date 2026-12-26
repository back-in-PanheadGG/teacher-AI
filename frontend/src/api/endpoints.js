import http from './http'
import { USAGE_TAG_OPTIONS } from '../constants/workspace'
import { getStoredTeacherId, isDemoAuthAllowed } from './authContext'
export {
  buildLessonPreviewUrl,
  buildProjectEventsUrl,
  buildSandboxEventsUrl,
  downloadAuthenticatedExport,
  fetchAuthenticatedPreviewHtml,
  parseContentDispositionFilename,
} from './resourceClient'

export function getTeacherId() {
  return getStoredTeacherId()
}

export function setTeacherId(teacherId) {
  if (!isDemoAuthAllowed()) return getTeacherId()
  const clean = String(teacherId || '').trim()
  if (!clean) return getTeacherId()
  localStorage.setItem('teacherId', clean)
  return clean
}

// Block 1: 项目、异步任务、语音转写与系统信息
export const projectApi = {
  list: () => http.get('/projects'),
  create: (data) => http.post('/projects', data),
  remove: (projectId) => http.delete(`/projects/${projectId}`),
}

export const taskApi = {
  get: (taskId) => http.get(`/tasks/${taskId}`),
  listByProject: (projectId) => http.get(`/projects/${projectId}/tasks`),
}

export const systemApi = {
  info: () => http.get('/system/info'),
  modelLogs: (projectId) => http.get('/system/model-logs', { params: { projectId } }),
  getAiConfig: () => http.get('/system/ai-config'),
  updateAiConfig: (payload) => http.put('/system/ai-config', payload),
  testAiConfig: (payload) => http.post('/system/ai-config/test', payload),
}

export const audioApi = {
  status: () => http.get('/audio/status'),
  transcribe: (file) => {
    const form = new FormData()
    form.append('audio', file)
    return http.post('/audio/transcribe', form, {
      headers: { 'Content-Type': 'multipart/form-data' },
    })
  },
}

// Block 2: 资料管理
export const materialApi = {
  list: (projectId) => http.get(`/projects/${projectId}/materials`),
  upload: (projectId, file, usageTag) => {
    const form = new FormData()
    form.append('file', file)
    form.append('usageTag', usageTag || USAGE_TAG_OPTIONS[1])
    return http.post(`/projects/${projectId}/materials`, form, {
      headers: { 'Content-Type': 'multipart/form-data' },
    })
  },
  chunks: (materialId, page = 0, size = 20) =>
    http.get(`/materials/${materialId}/chunks`, { params: { page, size } }),
  reindex: (materialId) => http.post(`/materials/${materialId}/reindex`),
  remove: (materialId) => http.delete(`/materials/${materialId}`),
}

// Block 3: 多轮对话与教学编排
export const chatApi = {
  createSession: (projectId) => http.post(`/projects/${projectId}/sessions`),
  getMessages: (sessionId) => http.get(`/sessions/${sessionId}/messages`),
  sendMessage: (sessionId, payload) => http.post(`/sessions/${sessionId}/messages`, payload),
  getIntent: (sessionId) => http.get(`/sessions/${sessionId}/intent`),
  generate: (sessionId, snapshotOverride = null) =>
    http.post(`/sessions/${sessionId}/generate`, snapshotOverride ? { snapshotOverride } : {}),
}

// Block 4: 课时版本、预览、局部修改与导出
export const lessonApi = {
  listVersions: (projectId) => http.get(`/projects/${projectId}/versions`),
  getVersion: (versionId) => http.get(`/versions/${versionId}`),
  patch: (versionId, payload) => http.post(`/versions/${versionId}/patches`, payload),
  restore: (versionId) => http.post(`/versions/${versionId}/restore`),
  exportLesson: (versionId, format) => http.post(`/versions/${versionId}/exports`, { format }),
}

// Block 5: 代码互动与断点调试沙箱
export const sandboxApi = {
  createSession: (payload) => http.post('/code-sessions', payload),
  sendCommand: (sessionId, payload) => http.post(`/code-sessions/${sessionId}/commands`, payload),
  closeSession: (sessionId) => http.delete(`/code-sessions/${sessionId}`),
}
