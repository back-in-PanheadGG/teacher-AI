import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { buildSandboxEventsUrl, sandboxApi } from '../api/endpoints'
import { getStudentId, studentHttp } from '../student/api/studentApi'
import { parseRoute } from '../student/kernel/studentRouter'
import { sourceLines, suggestedBreakpoints } from '../kernel/lessonKernel'
import { useEventStream } from './useEventStream'
import { useRevisionGuard } from './useRevisionGuard'

export const debugCommands = [
  { command: 'RUN', label: '运行' },
  { command: 'STEP', label: '单步' },
  { command: 'CONTINUE', label: '继续' },
]

const studentSessionPath = id => '/code-sessions/' + encodeURIComponent(id)
const studentSandboxApi = {
  createSession: payload => studentHttp.post('/code-sessions', payload),
  sendCommand: (id, payload) => studentHttp.post(studentSessionPath(id) + '/commands', payload),
  closeSession: id => studentHttp.delete(studentSessionPath(id)),
}

function studentEventsUrl(id) {
  const params = new URLSearchParams({ role: 'STUDENT', studentId: getStudentId() })
  return '/api' + studentSessionPath(id) + '/events?' + params
}

export function useDebugSession(getContext) {
  // Keep the original client for STOP and DELETE even after navigation changes the hash.
  const student = parseRoute(window.location.hash, window.location.search).name !== 'teacher'
  const api = student ? studentSandboxApi : sandboxApi
  const eventsUrl = student ? studentEventsUrl : buildSandboxEventsUrl
  const { connect, connected, disconnect, error: streamError } = useEventStream()
  const guard = useRevisionGuard()
  const sessionId = ref('')
  const debugStatus = ref('IDLE')
  const debugSourceCode = ref('')
  const simulated = ref(false)
  const breakpoints = ref([])
  const currentLine = ref(null)
  const debugLocals = ref({})
  const beforeLocals = ref({})
  const debugStdout = ref('')
  const debugLastMsg = ref('')
  const starting = ref(false)
  const closing = ref(false)
  const pendingCommand = ref('')
  let receivedEvents = 0
  let cancelStreamOpening

  function waitForStream() {
    return new Promise((resolve, reject) => {
      function finish(result, value) {
        stop()
        cancelStreamOpening = undefined
        result(value)
      }
      const stop = watch([connected, streamError], ([open, error]) => {
        if (open) finish(resolve, true)
        else if (error) finish(reject, error)
      }, { flush: 'sync' })
      cancelStreamOpening = () => finish(resolve, false)
    })
  }

  const busy = computed(() => starting.value || closing.value || Boolean(pendingCommand.value))
  const codeLines = computed(() => {
    const { payload, variant } = getContext()
    return sourceLines(debugSourceCode.value || variant?.sourceCode || payload?.sourceCode)
  })

  function receiveDebugEvent(event) {
    try {
      const data = JSON.parse(event.data)
      if (data.sessionId !== sessionId.value) return
      receivedEvents++
      debugStatus.value = data.eventType
      currentLine.value = data.eventType === 'PAUSED' ? data.currentLine : null
      if (data.locals && (data.eventType === 'PAUSED' || Object.keys(data.locals).length)) {
        beforeLocals.value = debugLocals.value
        debugLocals.value = data.locals
      }
      if (data.stdoutDelta) debugStdout.value += data.stdoutDelta
      debugLastMsg.value = data.message || ''
    } catch (error) {
      console.warn('读取调试事件失败', error)
    }
  }

  async function startDebugSession(autoRun = false) {
    const { versionId, blockId, payload, variant } = getContext()
    if (!versionId || !blockId || !payload?.sourceCode || busy.value || sessionId.value) return
    const revision = guard.current()
    starting.value = true
    try {
      const session = await api.createSession({
        versionId,
        codeBlockId: blockId,
        ...(variant && { customCode: variant.sourceCode, language: payload.language }),
      })
      if (!guard.isCurrent(revision)) {
        await api.closeSession(session.sessionId)
        return
      }
      sessionId.value = session.sessionId
      debugSourceCode.value = session.sourceCode || ''
      simulated.value = Boolean(session.capabilities?.includes('MOCK_RUNTIME'))
      debugStatus.value = session.status || 'READY'
      debugLocals.value = {}
      beforeLocals.value = {}
      debugStdout.value = ''
      debugLastMsg.value = simulated.value ? '模拟调试已就绪。' : '沙箱已就绪，可以运行或单步执行。'
      const streamOpening = waitForStream()
      connect(eventsUrl(session.sessionId), { debug_event: receiveDebugEvent })
      if (!await streamOpening || !guard.isCurrent(revision)) return
      await sendDebugCmd('SET_BREAKPOINT', true)
      if (autoRun && guard.isCurrent(revision)) await sendDebugCmd('RUN')
    } catch (error) {
      if (guard.isCurrent(revision)) {
        await stopAndCloseDebug()
        const body = error?.response?.data
        const detail = body?.data
        if (detail?.runtimeAvailable === false) {
          debugStatus.value = 'UNAVAILABLE'
          debugLastMsg.value = 'Python 不可用，当前仅可查看代码。请检查解释器配置后重新加载。'
        } else {
          const isBlocked = body?.code === 40301 || error?.response?.status === 403
          debugStatus.value = isBlocked ? 'BLOCKED' : 'ERROR'
          const reason = body?.message || error?.userMessage || error?.message
          debugLastMsg.value = reason
            ? `沙箱启动被拒绝：${reason}`
            : '沙箱启动失败，请检查代码或重试。'
        }
      }
      console.warn('启动代码沙箱失败', error)
    } finally {
      if (guard.isCurrent(revision)) starting.value = false
    }
  }

  async function sendDebugCmd(command, propagateError = false) {
    const id = sessionId.value
    if (!id || pendingCommand.value || closing.value) return
    const eventCount = receivedEvents
    pendingCommand.value = command
    try {
      const ack = await api.sendCommand(id, {
        command,
        breakpoints: command === 'SET_BREAKPOINT' ? breakpoints.value : undefined,
      })
      if (id === sessionId.value && eventCount === receivedEvents && ack?.sessionStatus) {
        debugStatus.value = ack.sessionStatus
      }
    } catch (error) {
      if (propagateError) throw error
      console.warn('执行沙箱指令失败', error)
    } finally {
      if (id === sessionId.value) pendingCommand.value = ''
    }
  }

  async function toggleBreakpoint(line) {
    if (busy.value || !codeLines.value[line - 1]?.trim()) return
    const previous = breakpoints.value
    breakpoints.value = previous.includes(line)
      ? previous.filter((point) => point !== line)
      : [...previous, line].sort((a, b) => a - b)
    if (!sessionId.value) return
    const revision = guard.current()
    try {
      await sendDebugCmd('SET_BREAKPOINT', true)
    } catch (error) {
      if (guard.isCurrent(revision)) breakpoints.value = previous
      console.warn('更新沙箱断点失败', error)
    }
  }

  async function stopAndCloseDebug() {
    const id = sessionId.value
    const revision = guard.current()
    cancelStreamOpening?.()
    disconnect()
    sessionId.value = ''
    currentLine.value = null
    pendingCommand.value = ''
    if (!id) return
    closing.value = true
    debugStatus.value = 'STOPPED'
    try {
      try {
        await api.sendCommand(id, { command: 'STOP' })
      } finally {
        await api.closeSession(id)
      }
    } catch (error) {
      console.warn('关闭沙箱会话失败', error)
    } finally {
      if (guard.isCurrent(revision)) closing.value = false
    }
  }

  function resetDebugContext() {
    guard.invalidate()
    void stopAndCloseDebug()
    const { payload, variant } = getContext()
    breakpoints.value = suggestedBreakpoints(payload, variant?.sourceCode || payload?.sourceCode, variant?.modifiedLines)
    starting.value = false
    closing.value = false
    debugSourceCode.value = ''
    simulated.value = false
    debugStatus.value = 'IDLE'
    debugLocals.value = {}
    beforeLocals.value = {}
    debugStdout.value = ''
    debugLastMsg.value = ''
  }

  watch([
    () => getContext().projectId,
    () => getContext().versionId,
    () => getContext().blockId,
    () => getContext().payload,
    () => getContext().variant,
  ], resetDebugContext, { immediate: true })
  onBeforeUnmount(() => {
    guard.invalidate()
    void stopAndCloseDebug()
  })

  return {
    sessionId, debugStatus, simulated, breakpoints, currentLine, debugLocals, beforeLocals, debugStdout, debugLastMsg,
    starting, closing, pendingCommand, streamError, busy, codeLines,
    startDebugSession, sendDebugCmd, toggleBreakpoint, stopAndCloseDebug,
  }
}
