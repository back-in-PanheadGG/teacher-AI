<template>
  <section class="sandbox-stage">
    <div class="ide-toolbar">
      <el-select :model-value="selectedCodeBlockId" size="small" class="code-select" aria-label="代码块"
        placeholder="选择课时代码块" :teleported="false" @change="emit('update:selectedCodeBlockId', $event)">
        <el-option v-for="block in codeBlocks" :key="block.blockId"
          :label="`${block.blockId} · ${block.title}`" :value="block.blockId" />
      </el-select>
      <el-button type="primary" size="small" :loading="starting" :disabled="!selectedBlock || busy || !!sessionId"
        @click="startDebugSession">启动沙箱</el-button>
      <div class="debug-controls">
        <el-button v-for="action in commands" :key="action.command" size="small"
          :loading="pendingCommand === action.command" :disabled="!sessionId || busy"
          @click="sendDebugCmd(action.command)">{{ action.label }}</el-button>
        <el-button size="small" :loading="closing" :disabled="!sessionId || busy"
          @click="stopAndCloseDebug">结束</el-button>
      </div>
    </div>

    <div class="status-strip">
      <span>会话 {{ sessionId || '未启动' }}</span>
      <strong>{{ debugStatus }}</strong>
      <span>暂停行 {{ currentLine ?? '—' }}</span>
      <span v-if="streamError" class="stream-error">调试事件流连接异常</span>
    </div>
    <p class="debug-message">{{ debugLastMsg || '点击行号设置断点。启动沙箱后，即可运行或单步执行。' }}</p>

    <div class="code-stage" :aria-busy="pendingCommand === 'SET_BREAKPOINT'">
      <p v-if="!codeLines.length" class="placeholder">当前版本没有可调试的代码块。</p>
      <div v-else class="code-viewer">
        <div v-for="(line, index) in codeLines" :key="index" class="code-line" :class="{ paused: currentLine === index + 1 }">
          <button type="button" class="gutter-btn" :aria-pressed="breakpoints.includes(index + 1)"
            :aria-label="`第 ${index + 1} 行断点`" :aria-disabled="busy" @click="toggleBreakpoint(index + 1)">
            <span v-if="breakpoints.includes(index + 1)" class="bp-dot" aria-hidden="true">●</span>
            {{ index + 1 }}
          </button>
          <span class="execution-arrow" aria-hidden="true">{{ currentLine === index + 1 ? '▶' : '' }}</span>
          <code>{{ line }}</code>
        </div>
      </div>
    </div>

    <div class="inspectors">
      <section class="inspector">
        <header>
          <h3>局部变量 · Watch</h3>
          <button type="button" class="inspector-action" :aria-pressed="rawLocals" @click="rawLocals = !rawLocals">Raw JSON</button>
        </header>
        <pre v-if="rawLocals">{{ JSON.stringify(debugLocals, null, 2) }}</pre>
        <dl v-else-if="localEntries.length" class="local-list">
          <div v-for="[name, value] in localEntries" :key="name">
            <dt>{{ name }}</dt><dd>{{ JSON.stringify(value) }}</dd>
          </div>
        </dl>
        <p v-else class="placeholder">暂停执行后，局部变量会显示在这里。</p>
      </section>
      <section class="inspector">
        <header>
          <h3>终端 · stdout</h3>
          <button type="button" class="inspector-action" :disabled="!debugStdout" @click="debugStdout = ''">清空输出</button>
        </header>
        <pre ref="terminal" class="terminal">{{ debugStdout || '等待程序输出…' }}</pre>
      </section>
    </div>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { buildSandboxEventsUrl, sandboxApi } from '../../api/endpoints'
import { useEventStream } from '../../composables/useEventStream'

const props = defineProps({
  projectId: { type: String, required: true },
  versionId: { type: String, required: true },
  codeBlocks: { type: Array, required: true },
  selectedCodeBlockId: { type: String, required: true },
})
const emit = defineEmits(['update:selectedCodeBlockId'])
const { connect, disconnect, error: streamError } = useEventStream()
const commands = [
  { command: 'RUN', label: '运行' },
  { command: 'STEP', label: '单步' },
  { command: 'CONTINUE', label: '继续' },
]
const sessionId = ref('')
const debugStatus = ref('IDLE')
const debugSourceCode = ref('')
const breakpoints = ref([3])
const currentLine = ref(null)
const debugLocals = ref({})
const debugStdout = ref('')
const debugLastMsg = ref('')
const starting = ref(false)
const closing = ref(false)
const pendingCommand = ref('')
const rawLocals = ref(false)
const terminal = ref(null)
let contextRevision = 0

const busy = computed(() => starting.value || closing.value || Boolean(pendingCommand.value))
const selectedBlock = computed(() => props.codeBlocks.find((block) => block.blockId === props.selectedCodeBlockId))
const codeLines = computed(() => {
  const source = debugSourceCode.value || selectedBlock.value?.codePayload?.sourceCode
  return source ? source.split(/\r?\n/) : []
})
const localEntries = computed(() => Object.entries(debugLocals.value))

watch(debugStdout, () => {
  if (terminal.value) terminal.value.scrollTop = terminal.value.scrollHeight
}, { flush: 'post' })

function receiveDebugEvent(event) {
  try {
    const data = JSON.parse(event.data)
    debugStatus.value = data.eventType
    currentLine.value = data.currentLine
    debugLocals.value = data.locals || {}
    if (data.stdoutDelta) debugStdout.value += data.stdoutDelta
    debugLastMsg.value = data.message || ''
  } catch (error) {
    console.warn('读取调试事件失败', error)
  }
}

async function startDebugSession() {
  if (!props.versionId || !selectedBlock.value || busy.value || sessionId.value) return
  const revision = contextRevision
  starting.value = true
  try {
    const session = await sandboxApi.createSession({
      versionId: props.versionId,
      codeBlockId: props.selectedCodeBlockId,
    })
    if (revision !== contextRevision) {
      await closeRemoteSession(session.sessionId)
      return
    }
    sessionId.value = session.sessionId
    debugSourceCode.value = session.sourceCode || ''
    debugStatus.value = session.status || 'READY'
    currentLine.value = null
    debugLocals.value = {}
    debugStdout.value = ''
    debugLastMsg.value = '沙箱已就绪，可以运行或单步执行。'
    connect(buildSandboxEventsUrl(session.sessionId), { debug_event: receiveDebugEvent })
    if (breakpoints.value.length) await sendDebugCmd('SET_BREAKPOINT')
    if (revision === contextRevision) ElMessage.success(`代码沙箱已启动 · ${session.sessionId}`)
  } catch (error) {
    console.warn('启动代码沙箱失败', error)
  } finally {
    starting.value = false
  }
}

async function toggleBreakpoint(lineNo) {
  if (busy.value) return
  const previous = breakpoints.value
  breakpoints.value = previous.includes(lineNo)
    ? previous.filter((line) => line !== lineNo)
    : [...previous, lineNo].sort((a, b) => a - b)
  if (!sessionId.value) return
  const revision = contextRevision
  try {
    await sendDebugCmd('SET_BREAKPOINT', true)
  } catch (error) {
    if (revision === contextRevision) breakpoints.value = previous
    console.warn('更新沙箱断点失败', error)
  }
}

async function sendDebugCmd(command, propagateError = false) {
  const id = sessionId.value
  if (!id || pendingCommand.value || closing.value) return
  pendingCommand.value = command
  try {
    const ack = await sandboxApi.sendCommand(id, {
      command,
      breakpoints: command === 'SET_BREAKPOINT' ? [...breakpoints.value] : undefined,
    })
    if (id === sessionId.value && ack?.sessionStatus) debugStatus.value = ack.sessionStatus
  } catch (error) {
    if (propagateError) throw error
    console.warn('执行沙箱指令失败', error)
  } finally {
    pendingCommand.value = ''
  }
}

async function closeRemoteSession(id) {
  try {
    await sandboxApi.sendCommand(id, { command: 'STOP' })
  } catch (error) {
    console.warn('停止沙箱执行失败', error)
  }
  await sandboxApi.closeSession(id)
}

async function stopAndCloseDebug() {
  const id = sessionId.value
  disconnect()
  sessionId.value = ''
  currentLine.value = null
  if (!id) return
  closing.value = true
  debugStatus.value = 'STOPPED'
  try {
    await closeRemoteSession(id)
  } catch (error) {
    console.warn('关闭沙箱会话失败', error)
  } finally {
    closing.value = false
  }
}

function resetDebugContext() {
  ++contextRevision
  stopAndCloseDebug()
  debugSourceCode.value = ''
  debugStatus.value = 'IDLE'
  debugLocals.value = {}
  debugStdout.value = ''
  debugLastMsg.value = ''
  breakpoints.value = [3]
}

watch([() => props.projectId, () => props.versionId, () => props.selectedCodeBlockId], resetDebugContext)
onBeforeUnmount(resetDebugContext)
</script>

<style scoped>
.sandbox-stage {
  color-scheme: only dark;
  --ide-bg: #111318;
  --ide-chrome: #161922;
  --ide-panel: #0D0F14;
  --ide-border: rgba(248, 250, 252, 0.10);
  --ide-text: #E6EDF3;
  --ide-muted: #8B949E;
  --ide-accent: #2DD4BF;
  --ide-bp: #FB7185;
  --ide-paused-bg: rgba(45, 212, 191, 0.14);
  --ide-paused-border: #2DD4BF;
  --el-color-primary: var(--ide-accent);
  --el-color-primary-light-3: color-mix(in srgb, var(--ide-accent), var(--ide-chrome) 25%);
  --el-color-primary-light-5: var(--ide-paused-bg);
  --el-color-primary-light-9: var(--ide-paused-bg);
  --el-color-primary-dark-2: var(--el-color-primary-light-3);
  --el-fill-color-blank: var(--ide-chrome);
  --el-fill-color: var(--ide-panel);
  --el-fill-color-light: var(--ide-paused-bg);
  --el-bg-color: var(--ide-chrome);
  --el-bg-color-overlay: var(--ide-chrome);
  --el-text-color-primary: var(--ide-text);
  --el-text-color-regular: var(--ide-text);
  --el-text-color-secondary: var(--ide-muted);
  --el-text-color-placeholder: var(--ide-muted);
  --el-text-color-disabled: var(--ide-muted);
  --el-border-color: var(--ide-border);
  --el-border-color-hover: var(--ide-accent);
  --el-border-color-light: var(--ide-border);
  --el-border-color-lighter: var(--ide-border);
  --el-border-color-extra-light: var(--ide-border);
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
  padding: 14px 16px 16px;
  gap: 10px;
  overflow: auto;
  background: var(--ide-bg);
  color: var(--ide-text);
  accent-color: var(--ide-accent);
}
.sandbox-stage :deep(.el-button) {
  --el-button-bg-color: var(--ide-chrome);
  --el-button-text-color: var(--ide-text);
  --el-button-hover-bg-color: var(--ide-paused-bg);
  --el-button-hover-text-color: var(--ide-accent);
  --el-button-active-bg-color: var(--ide-paused-bg);
  --el-button-active-text-color: var(--ide-accent);
  --el-button-disabled-bg-color: var(--ide-chrome);
  --el-button-disabled-text-color: var(--ide-muted);
  --el-button-disabled-border-color: var(--ide-border);
}
.sandbox-stage :deep(.el-button--primary) { --el-button-text-color: var(--ide-accent); }
.ide-toolbar, .debug-controls, .status-strip {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.ide-toolbar { position: relative; z-index: 1; }
.debug-controls :deep(.el-button + .el-button) { margin-left: 0; }
.code-select { width: min(210px, 100%); }
.status-strip {
  background: var(--ide-chrome);
  border: 1px solid var(--ide-border);
  border-radius: 6px;
  padding: 7px 10px;
  font: 11px var(--font-mono);
  overflow-wrap: anywhere;
}
.status-strip strong, .execution-arrow { color: var(--ide-accent); }
.stream-error { color: var(--ide-bp); }
.debug-message { margin: 0; color: var(--ide-muted); font-size: 12px; }
.code-stage, .inspector {
  border: 1px solid var(--ide-border);
  border-radius: 8px;
  background: var(--ide-panel);
}
.code-stage { flex: 1; min-height: 120px; overflow: auto; }
.code-viewer { min-width: max-content; padding: 6px 0; font: 12px/1.75 var(--font-mono); }
.code-line { display: flex; align-items: stretch; border-left: 2px solid transparent; }
.code-line.paused { border-left-color: var(--ide-paused-border); background: var(--ide-paused-bg); }
.gutter-btn {
  display: flex;
  justify-content: flex-end;
  gap: 4px;
  width: 56px;
  flex: none;
  padding: 0 6px;
  border: 0;
  border-right: 1px solid var(--ide-border);
  background: transparent;
  color: var(--ide-muted);
  font: inherit;
  cursor: pointer;
}
.gutter-btn:hover { background: var(--ide-chrome); color: var(--ide-text); }
.gutter-btn:focus-visible, .inspector-action:focus-visible { outline: 2px solid var(--ide-accent); outline-offset: -2px; }
.gutter-btn[aria-disabled="true"] { cursor: wait; }
.bp-dot { color: var(--ide-bp); }
.execution-arrow { width: 22px; flex: none; text-align: center; }
.code-line code { font: inherit; white-space: pre; padding-right: 12px; }
.inspectors { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; height: 176px; flex: none; }
.inspector { display: flex; flex-direction: column; overflow: hidden; }
.inspector header {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 4px;
  padding: 6px 9px;
  background: var(--ide-chrome);
  border-bottom: 1px solid var(--ide-border);
}
.inspector h3 { margin: 0; font-size: 12px; }
.inspector-action { border: 0; background: transparent; color: var(--ide-accent); cursor: pointer; font-size: 11px; }
.inspector-action:disabled { color: var(--ide-muted); cursor: default; }
.inspector pre, .local-list {
  flex: 1;
  min-height: 0;
  overflow: auto;
  margin: 0;
  padding: 8px 10px;
  font: 11px/1.55 var(--font-mono);
}
.terminal { color: var(--ide-accent); white-space: pre-wrap; overflow-wrap: anywhere; }
.local-list div { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 2fr); gap: 8px; }
.local-list dt { color: var(--ide-accent); }
.local-list dt, .local-list dd { margin: 0; overflow-wrap: anywhere; }
.placeholder { margin: 0; padding: 12px; color: var(--ide-muted); font-size: 12px; }
</style>
