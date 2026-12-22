/**
 * 将 Axios / 网络 / 服务端异常精确分类，避免把离线、断网或超时误报为服务端 500。
 */
export function classifyHttpError(error, isOnline = typeof navigator === 'undefined' ? true : navigator.onLine) {
  if (!error) {
    return { category: 'UNKNOWN', code: null, status: null, title: '请求失败', message: '未知错误', silent: false }
  }

  if (error.code === 'ERR_CANCELED' || error.name === 'CanceledError' || error.name === 'AbortError') {
    return { category: 'CANCELED', code: null, status: null, title: '', message: '请求已取消', silent: true }
  }

  const response = error.response
  const status = response?.status ?? null
  const body = response?.data
  const traceId = body?.traceId

  if (!response) {
    const isTimeout = error.code === 'ECONNABORTED'
      || error.code === 'ETIMEDOUT'
      || /timeout/i.test(error.message || '')
    if (isTimeout) {
      return {
        category: 'TIMEOUT',
        code: null,
        status: null,
        title: '请求超时',
        message: '请求超时，请检查网络连接或稍后重试',
        traceId: null,
        silent: false,
      }
    }
    if (isOnline === false) {
      return {
        category: 'OFFLINE',
        code: null,
        status: null,
        title: '网络已断开',
        message: '当前处于离线状态，无法加载最新数据。恢复网络后请点击重试。',
        traceId: null,
        silent: false,
      }
    }
    return {
      category: 'NETWORK',
      code: null,
      status: null,
      title: '网络连接异常',
      message: '无法连接到服务器，请检查网络连接或确认后端服务已启动。',
      traceId: null,
      silent: false,
    }
  }

  const code = body?.code ?? status
  const message = body?.message || error.message || '请求失败'

  if (status === 409 || code === 40901) {
    return {
      category: 'CONFLICT',
      code,
      status,
      title: '版本冲突 (409)',
      message,
      traceId,
      silent: false,
    }
  }

  if (status >= 500) {
    return {
      category: 'SERVER',
      code,
      status,
      title: `服务端异常 (${status})`,
      message,
      traceId,
      silent: false,
    }
  }

  return {
    category: 'BUSINESS',
    code,
    status,
    title: '请求未通过',
    message,
    traceId,
    silent: false,
  }
}
