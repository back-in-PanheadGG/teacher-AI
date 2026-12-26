import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { classifyHttpError } from './errorClassifier.js'
import { buildTeacherAuthHeaders, clearAuthSession, hasTrustedCredentials } from './authContext.js'

const http = axios.create({
  baseURL: '/api',
  timeout: 60000,
})

http.interceptors.request.use((config) => {
  Object.assign(config.headers, buildTeacherAuthHeaders())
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
      handleErrorCode(payload.code, payload.message, payload.traceId)
      return Promise.reject(Object.assign(new Error(payload.message || '请求失败'), payload, {
        errorCategory: 'BUSINESS',
        userMessage: payload.message || '请求失败',
      }))
    }
    return payload
  },
  (error) => {
    if (error?.response?.status === 401 && hasTrustedCredentials()) {
      clearAuthSession()
    }
    const info = classifyHttpError(error)
    error.errorCategory = info.category
    error.userMessage = info.message

    if (info.silent) {
      return Promise.reject(error)
    }

    if (info.category === 'CONFLICT') {
      ElMessageBox.alert(
        `${info.message}\n\n请点击“刷新版本列表”获取最新课时版本后再提交修改。`,
        info.title,
        { type: 'warning', confirmButtonText: '知道了' },
      )
    } else if (info.category === 'SERVER') {
      ElMessageBox.alert(
        `${info.message}${info.traceId ? `\nTraceId: ${info.traceId}` : ''}`,
        info.title,
        { type: 'error', confirmButtonText: '确定' },
      )
    } else if (info.category === 'OFFLINE' || info.category === 'NETWORK' || info.category === 'TIMEOUT') {
      ElMessage.error(`${info.title}：${info.message}`)
    } else {
      handleErrorCode(info.code, info.message, info.traceId)
    }
    return Promise.reject(error)
  },
)

function handleErrorCode(code, message) {
  ElMessage.error(message || `操作失败（错误码 ${code}）`)
}

export default http
