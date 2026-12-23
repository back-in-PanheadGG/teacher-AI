import axios from 'axios'
import http from '../../api/http'
import { classifyHttpError } from '../../api/errorClassifier'
import { routeParams } from '../kernel/studentRouter'

const demo = 'student-demo-01'
export function getStudentId() {
  try {
    return localStorage.getItem('studentId') || demo
  } catch {
    return demo
  }
}

export function setStudentId(id) {
  localStorage.setItem('studentId', String(id ?? '').trim() || demo)
}

export function getFanyaContext() {
  const { hash = '', search = '' } = globalThis.location || {}
  const params = routeParams(hash, search)
  return {
    fanyaUserId: params.get('fanyaUserId'),
    fanyaCourseId: params.get('fanyaCourseId'),
    embed: hash.startsWith('#/embed/fanya/') ? 'fanya' : params.get('embed'),
  }
}

function studentHeaders() {
  const { fanyaUserId, fanyaCourseId, embed } = getFanyaContext()
  const headers = { 'X-Role': 'STUDENT', 'X-Student-Id': getStudentId() }
  if (fanyaUserId) headers['X-Fanya-User-Id'] = fanyaUserId
  if (fanyaCourseId) headers['X-Fanya-Course-Id'] = fanyaCourseId
  if (embed) headers['X-Fanya-Embed'] = embed
  return headers
}

export const studentHttp = axios.create({ baseURL: '/api', timeout: 60000 })
studentHttp.interceptors.request.use(config => {
  Object.assign(config.headers, studentHeaders())
  return config
})

function unwrap(payload) {
  if (!payload || typeof payload !== 'object' || !('code' in payload)) return payload
  if (payload.code === 0) return payload.data
  const userMessage = payload.message || '请求失败'
  throw Object.assign(new Error(userMessage), payload, { errorCategory: 'BUSINESS', userMessage })
}

studentHttp.interceptors.response.use(response => {
  if (response.config.responseType === 'blob') return response
  return unwrap(response.data)
}, async error => {
  const response = error.response
  if (response?.data instanceof Blob) {
    try {
      response.data = JSON.parse(await response.data.text())
    } catch {
      // Preserve non-JSON provider failures on the original Axios error.
    }
  }
  const info = classifyHttpError(error)
  throw Object.assign(error, { errorCategory: info.category, userMessage: info.message, traceId: info.traceId })
})

export const ttsApi = {
  status: signal => studentHttp.get('/tts/status', { signal }),
  preload: (requests, signal) => studentHttp.post('/tts/preload', requests, { signal }),
  async synthesize(req, signal) {
    try {
      const { data: blob, headers } = await studentHttp.post('/tts/synthesize', req, { responseType: 'blob', signal })
      if (blob.type?.includes('json')) unwrap(JSON.parse(await blob.text()))
      if (!blob.size || /json|^text\//.test(blob.type)) throw new Error('未收到有效语音')
      return {
        blob, provider: headers['x-tts-provider'], cache: headers['x-tts-cache'],
        durationMs: Number(headers['x-tts-duration-ms']) || 0,
      }
    } catch (error) {
      if (signal?.aborted || axios.isCancel(error)) throw error
      throw Object.assign(error, { ttsUnavailable: true })
    }
  },
}

const id = encodeURIComponent
const course = value => '/student/courses/' + id(value)
export const studentCourseApi = {
  list: params => studentHttp.get('/student/courses', { params }),
  detail: publicationId => studentHttp.get(course(publicationId)),
  script: publicationId => studentHttp.get(course(publicationId) + '/script'),
  fanyaEmbedConfig: publicationId => studentHttp.get('/fanya/courses/' + id(publicationId) + '/embed-config'),
}

const sessions = '/learning/sessions'
const session = value => sessions + '/' + id(value)
const action = path => (sessionId, payload) => studentHttp.post(session(sessionId) + path, payload)
export const learningApi = {
  startOrResume: (publicationId, restart = false) => studentHttp.post(sessions, { publicationId, restart }),
  listSessions: publicationId => studentHttp.get(sessions, { params: { publicationId } }),
  getSession: sessionId => studentHttp.get(session(sessionId)),
  playback: action('/playback'),
  interrupt: action('/interrupt'),
  assess: action('/assess'),
  submitQuiz: action('/quiz-submit'),
  resume: action('/resume'),
  mastery: sessionId => studentHttp.get(session(sessionId) + '/mastery'),
}

async function readEvents(reader, handlers, signal) {
  const decoder = new TextDecoder()
  let buffer = ''
  let event = ''
  let lines = []
  const callbacks = { start: 'onStart', citations: 'onCitations', delta: 'onDelta', done: 'onDone' }

  function dispatch() {
    if (!lines.length) {
      event = ''
      return
    }
    const data = JSON.parse(lines.join('\n'))
    const type = (event || data.eventType || '').replace(/^qa_/, '')
    event = ''
    lines = []
    if (type === 'error') throw Object.assign(new Error(data.message || '答疑失败'), data)
    if (Object.hasOwn(callbacks, type)) handlers[callbacks[type]]?.(data)
    return type === 'done'
  }

  while (!signal?.aborted) {
    const { value, done } = await reader.read()
    buffer += decoder.decode(value, { stream: !done })
    // Keep a trailing CR until the next chunk can disambiguate CRLF.
    const tail = !done && buffer.endsWith('\r') ? '\r' : ''
    const parts = buffer.slice(0, buffer.length - tail.length).split(/\r\n|\n|\r/)
    buffer = done ? '' : parts.pop() + tail
    if (done) parts.push('')
    for (const line of parts) {
      if (signal?.aborted) return
      if (!line) {
        if (dispatch()) return
      } else if (line.startsWith('event:')) event = line.slice(6).trim()
      else if (line.startsWith('data:')) lines.push(line.slice(5).replace(/^ /, ''))
    }
    if (done) throw new Error('答疑流提前结束，请重试')
  }
}

export const studentQaApi = {
  ask: payload => studentHttp.post('/student/qa/ask', payload),
  listTurns: (learningSessionId, limit = 20) =>
    studentHttp.get('/student/qa/sessions/' + id(learningSessionId) + '/turns', { params: { limit } }),
  async askStream(payload, handlers = {}, signal) {
    let reader
    try {
      const response = await fetch('/api/student/qa/ask/stream', {
        method: 'POST', headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream', ...studentHeaders() },
        body: JSON.stringify(payload), signal,
      })
      if (!response.ok || response.headers.get('content-type')?.includes('json')) {
        const data = await response.json().catch(() => null)
        unwrap(data)
        throw new Error(data?.message || '答疑请求失败 HTTP ' + response.status)
      }
      reader = response.body.getReader()
      await readEvents(reader, handlers, signal)
    } catch (error) {
      if (signal?.aborted) return
      handlers.onError?.(error)
      throw error
    } finally {
      await reader?.cancel().catch(() => {})
    }
  },
}

const project = value => '/teacher/projects/' + id(value)
const scripts = (p, v) => project(p) + '/versions/' + id(v) + '/scripts'
export const teacherLectureApi = {
  generateScript: (p, v) => http.post(scripts(p, v) + '/generate'),
  listScripts: (p, v) => http.get(scripts(p, v)),
  getScript: scriptId => http.get('/teacher/scripts/' + id(scriptId)),
  updateScript: (scriptId, payload) => http.put('/teacher/scripts/' + id(scriptId), payload),
  publishCourse: payload => http.post('/teacher/publications', payload),
  listPublications: p => http.get(project(p) + '/publications'),
  archivePublication: publicationId => http.post('/teacher/publications/' + id(publicationId) + '/archive'),
}
