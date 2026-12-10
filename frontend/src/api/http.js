import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'

const http = axios.create({
  baseURL: '/api',
  timeout: 60000,
})

http.interceptors.request.use((config) => {
  const teacherId = localStorage.getItem('teacherId') || 'teacher-demo-01'
  config.headers['X-Teacher-Id'] = teacherId
  return config
})

http.interceptors.response.use(
  (response) => {
    // 二进制流或纯 HTML 预览直接返回
    if (response.config.responseType === 'blob' || typeof response.data === 'string') {
      return response.data
    }
    const payload = response.data
    if (payload && typeof payload === 'object' && 'code' in payload) {
      if (payload.code === 0) {
        return payload.data
      }
      handleErrorCode(payload.code, payload.message, payload.traceId, payload.data)
      return Promise.reject(Object.assign(new Error(payload.message || '请求失败'), payload))
    }
    return payload
  },
  (error) => {
    const status = error.response?.status
    const body = error.response?.data
    const code = body?.code ?? status ?? 50000
    const message = body?.message || error.message || '网络异常'
    const traceId = body?.traceId

    if (status === 409 || code === 40901) {
      ElMessageBox.alert(
        `${message}\n\n请点击“刷新版本列表”获取最新课时版本后再提交修改。`,
        '版本冲突 (409)',
        { type: 'warning', confirmButtonText: '知道了' },
      )
    } else if (status >= 500 || code >= 50000) {
      ElMessageBox.alert(
        `${message}${traceId ? `\nTraceId: ${traceId}` : ''}`,
        '服务端异常 (500)',
        { type: 'error', confirmButtonText: '确定' },
      )
    } else {
      handleErrorCode(code, message, traceId)
    }
    return Promise.reject(error)
  },
)

function handleErrorCode(code, message, traceId) {
  const suffix = traceId ? ` [traceId: ${traceId}]` : ''
  ElMessage.error(`[${code}] ${message}${suffix}`)
}

export default http
