<template>
  <div>
    <div class="debug-toolbar">
      <el-select v-model="selectedBlockId" placeholder="选择当前课时的代码示例块" style="width: 320px">
        <el-option
          v-for="b in codeBlocks"
          :key="b.blockId"
          :label="`${b.blockId} · ${b.title} (${b.codePayload?.language || 'python'})`"
          :value="b.blockId"
        />
      </el-select>
      <el-button type="primary" :disabled="!selectedBlockId" @click="startSession">
        启动调试会话
      </el-button>
      <el-divider direction="vertical" />
      <el-button type="success" :disabled="!debugSessionId" @click="sendCmd('RUN')">运行</el-button>
      <el-button type="warning" :disabled="!debugSessionId" @click="sendCmd('STEP')">单步</el-button>
      <el-button type="primary" plain :disabled="!debugSessionId" @click="sendCmd('CONTINUE')">继续</el-button>
      <el-button type="danger" plain :disabled="!debugSessionId" @click="stopAndClose">结束</el-button>
    </div>

    <el-row :gutter="16">
      <el-col :span="14">
        <el-card shadow="never">
          <template #header>
            <div class="header-row">
              <span>代码清单（点击左侧行号切换断点高亮）</span>
              <el-tag v-if="debugSessionId" type="info" size="small">Session: {{ debugSessionId }}</el-tag>
            </div>
          </template>

          <el-empty v-if="codeLines.length === 0" description="当前课时版本暂无 CODE 代码块，请先到 Tab 3 选择包含代码块的课时版本" />

          <div v-else class="code-list">
            <div
              v-for="(line, idx) in codeLines"
              :key="idx"
              class="code-row"
              :class="{ 'is-current': currentLine === idx + 1 }"
            >
              <span
                class="line-num"
                :class="{ 'has-bp': breakpoints.includes(idx + 1) }"
                title="点击切换断点"
                @click="toggleBreakpoint(idx + 1)"
              >
                <span class="bp-dot" v-if="breakpoints.includes(idx + 1)">●</span>
                {{ idx + 1 }}
              </span>
              <code class="line-code">{{ line }}</code>
            </div>
          </div>
        </el-card>
      </el-col>

      <el-col :span="10">
        <el-card shadow="never" style="margin-bottom: 12px">
          <template #header>
            <div class="header-row">
              <span>执行状态与当前行号</span>
              <el-tag :type="statusTag">{{ debugStatus }}</el-tag>
            </div>
          </template>
          <div>当前暂停行号：<strong>{{ currentLine ?? '-' }}</strong></div>
          <div style="margin-top: 6px; font-size: 13px; color: #606266">最近事件：{{ lastMessage || '等待运行指令' }}</div>
        </el-card>

        <el-card shadow="never" header="可见局部变量（JSON 只读）" style="margin-bottom: 12px">
          <el-input :model-value="formattedLocals" type="textarea" :rows="6" readonly />
        </el-card>

        <el-card shadow="never" header="标准输出（stdout 只读）">
          <el-input :model-value="stdoutLog" type="textarea" :rows="6" readonly />
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { sandboxApi } from '../api/endpoints'

const props = defineProps({
  projectId: { type: String, required: true },
  currentVersionId: { type: String, default: '' },
  currentSnapshot: { type: Object, default: null },
})

const selectedBlockId = ref('')
const debugSessionId = ref('')
const debugStatus = ref('IDLE')
const sourceCode = ref('')
const breakpoints = ref([])
const currentLine = ref(null)
const locals = ref({})
const stdoutLog = ref('')
const lastMessage = ref('')

let debugEventSource = null

const codeBlocks = computed(() =>
  (props.currentSnapshot?.blocks || []).filter((b) => b.blockType === 'CODE' && b.codePayload?.sourceCode),
)

const codeLines = computed(() => {
  const code = sourceCode.value || codeBlocks.value.find((b) => b.blockId === selectedBlockId.value)?.codePayload?.sourceCode || ''
  return code ? code.split(/\r?\n/) : []
})

const formattedLocals = computed(() => JSON.stringify(locals.value || {}, null, 2))

const statusTag = computed(() => {
  if (debugStatus.value === 'PAUSED') return 'warning'
  if (debugStatus.value === 'COMPLETED') return 'success'
  if (debugStatus.value === 'ERROR' || debugStatus.value === 'TIMEOUT') return 'danger'
  return 'info'
})

function closeEventStream() {
  if (debugEventSource) {
    debugEventSource.close()
    debugEventSource = null
  }
}

async function startSession() {
  if (!props.currentVersionId || !selectedBlockId.value) {
    ElMessage.warning('请先选择代码块')
    return
  }
  closeEventStream()
  const session = await sandboxApi.createSession({
    versionId: props.currentVersionId,
    codeBlockId: selectedBlockId.value,
  })
  debugSessionId.value = session.sessionId
  sourceCode.value = session.sourceCode || ''
  debugStatus.value = session.status || 'READY'
  currentLine.value = null
  locals.value = {}
  stdoutLog.value = ''
  lastMessage.value = '调试会话已创建，点击行号设断点后按“运行”'

  const teacherId = localStorage.getItem('teacherId') || 'teacher-demo-01'
  debugEventSource = new EventSource(
    `/api/code-sessions/${encodeURIComponent(session.sessionId)}/events?teacherId=${encodeURIComponent(teacherId)}`,
  )
  debugEventSource.addEventListener('debug_event', (evt) => {
    try {
      const data = JSON.parse(evt.data)
      debugStatus.value = data.eventType
      currentLine.value = data.currentLine
      locals.value = data.locals || {}
      if (data.stdoutDelta) {
        stdoutLog.value += data.stdoutDelta
      }
      lastMessage.value = data.message || ''
    } catch {
      // ignore
    }
  })

  if (breakpoints.value.length > 0) {
    await sendCmd('SET_BREAKPOINT')
  }
  ElMessage.success(`调试会话已就绪: ${session.sessionId}`)
}

async function toggleBreakpoint(lineNo) {
  const idx = breakpoints.value.indexOf(lineNo)
  if (idx >= 0) {
    breakpoints.value.splice(idx, 1)
  } else {
    breakpoints.value.push(lineNo)
    breakpoints.value.sort((a, b) => a - b)
  }
  if (debugSessionId.value) {
    await sendCmd('SET_BREAKPOINT')
  }
}

async function sendCmd(command) {
  if (!debugSessionId.value) return
  const ack = await sandboxApi.sendCommand(debugSessionId.value, {
    command,
    breakpoints: command === 'SET_BREAKPOINT' ? [...breakpoints.value] : undefined,
  })
  if (ack?.sessionStatus) {
    debugStatus.value = ack.sessionStatus
  }
}

async function stopAndClose() {
  if (!debugSessionId.value) return
  const sid = debugSessionId.value
  try {
    await sendCmd('STOP')
    await sandboxApi.closeSession(sid)
  } finally {
    closeEventStream()
    debugSessionId.value = ''
    debugStatus.value = 'STOPPED'
    currentLine.value = null
    ElMessage.info('调试会话已结束并回收资源')
  }
}

watch(
  codeBlocks,
  (list) => {
    if (list.length > 0 && !list.some((b) => b.blockId === selectedBlockId.value)) {
      selectedBlockId.value = list[0].blockId
      sourceCode.value = list[0].codePayload?.sourceCode || ''
    } else if (list.length === 0) {
      selectedBlockId.value = ''
      sourceCode.value = ''
    }
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  closeEventStream()
})
</script>

<style scoped>
.debug-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 16px;
}
.header-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.code-list {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 13px;
  border: 1px solid #ebeef5;
  border-radius: 4px;
  overflow: auto;
  max-height: 460px;
}
.code-row {
  display: flex;
  align-items: stretch;
  border-bottom: 1px solid #f2f6fc;
}
.code-row.is-current {
  background: #fdf6ec;
}
.line-num {
  width: 56px;
  padding: 4px 8px;
  text-align: right;
  color: #909399;
  background: #fafafa;
  border-right: 1px solid #ebeef5;
  cursor: pointer;
  user-select: none;
  flex-shrink: 0;
}
.line-num:hover {
  background: #ecf5ff;
}
.line-num.has-bp {
  color: #f56c6c;
  font-weight: bold;
}
.bp-dot {
  margin-right: 4px;
  color: #f56c6c;
}
.line-code {
  padding: 4px 12px;
  white-space: pre;
  flex: 1;
}
</style>
