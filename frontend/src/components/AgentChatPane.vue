<template>
  <section class="chat-pane">
    <!-- Top Context Bar -->
    <header class="chat-header">
      <div class="chat-header-left">
        <span class="chat-title">备课编排智能体</span>
        <span class="session-pill mono" v-if="sessionId">{{ sessionId }}</span>
        <el-tag size="small" :type="statusTagType" effect="light" round>
          {{ statusLabel }}
        </el-tag>
      </div>
      <div class="chat-header-right">
        <el-button size="small" plain @click="initSession">
          <el-icon><ChatDotRound /></el-icon> 新对话
        </el-button>
        <el-button size="small" plain @click="$emit('toggle-canvas')">
          <el-icon><Monitor /></el-icon>
          {{ canvasVisible ? '收起画布' : '展开画布' }}
        </el-button>
      </div>
    </header>

    <!-- Scrollable Message & Agent Execution Stream -->
    <div ref="scrollAreaRef" class="chat-stream">
      <!-- Empty Welcome State -->
      <div v-if="messages.length === 0" class="welcome-stage">
        <div class="welcome-orb">✦</div>
        <h2 class="welcome-title">今天想备哪一节互动课？</h2>
        <p class="welcome-desc">
          告诉我课题、授课对象、时长与核心知识点，或上传课件/语音。我将先与您对齐教学意图，再自动检索课件证据并编排可交互课时与代码调试示例。
        </p>
        <div class="starter-grid">
          <button
            v-for="prompt in starterPrompts"
            :key="prompt.title"
            class="starter-card"
            type="button"
            @click="useStarter(prompt.text)"
          >
            <div class="starter-title">{{ prompt.title }}</div>
            <div class="starter-text">{{ prompt.text }}</div>
          </button>
        </div>
      </div>

      <!-- Conversation Turns -->
      <div v-else class="messages-list">
        <div
          v-for="m in messages"
          :key="m.msgId"
          class="turn-row"
          :class="m.role === 'USER' ? 'is-user' : 'is-assistant'"
        >
          <div class="avatar" :class="m.role === 'USER' ? 'user-avatar' : 'ai-avatar'">
            {{ m.role === 'USER' ? '师' : 'AI' }}
          </div>
          <div class="bubble-wrap">
            <div class="bubble-meta">
              <span>{{ m.role === 'USER' ? '教师' : 'Teacher-AI Agent' }}</span>
              <el-tag v-if="m.inputType === 'VOICE_TRANSCRIPT'" size="small" type="warning" effect="plain">
                语音转写
              </el-tag>
            </div>
            <div class="bubble">{{ m.content }}</div>
          </div>
        </div>

        <!-- Inline Agent Intent Alignment Card -->
        <div v-if="intent" class="agent-card intent-card">
          <div class="agent-card-head">
            <div class="agent-card-title">
              <span class="step-icon">◈</span>
              <span>结构化教学意图快照</span>
              <el-tag size="small" :type="canGenerate ? 'success' : 'warning'" effect="plain">
                {{ canGenerate ? '必填项已齐备' : `待补充 ${missingFields.length} 项` }}
              </el-tag>
            </div>
            <el-button link size="small" type="primary" @click="showIntentJson = !showIntentJson">
              {{ showIntentJson ? '收起 JSON' : '查看 JSON' }}
            </el-button>
          </div>

          <div class="intent-grid">
            <div class="intent-field">
              <span class="field-k">课题 topic</span>
              <span class="field-v" :class="{ missing: !intent.topic }">
                {{ intent.topic || '待补充' }}
              </span>
            </div>
            <div class="intent-field">
              <span class="field-k">授课对象</span>
              <span class="field-v" :class="{ missing: !intent.targetAudience }">
                {{ intent.targetAudience || '待补充' }}
              </span>
            </div>
            <div class="intent-field">
              <span class="field-k">课时时长</span>
              <span class="field-v" :class="{ missing: !intent.durationMinutes }">
                {{ intent.durationMinutes ? `${intent.durationMinutes} 分钟` : '待补充' }}
              </span>
            </div>
            <div class="intent-field">
              <span class="field-k">代码互动</span>
              <span class="field-v">{{ intent.needCodeDemo ? '包含可调试代码块' : '纯讲义模式' }}</span>
            </div>
          </div>

          <div v-if="intent.keyPoints?.length" class="kp-row">
            <span class="field-k">核心知识点：</span>
            <el-tag v-for="kp in intent.keyPoints" :key="kp" size="small" effect="plain" style="margin: 2px 4px 2px 0">
              {{ kp }}
            </el-tag>
          </div>

          <pre v-if="showIntentJson" class="intent-json mono">{{ JSON.stringify(intent, null, 2) }}</pre>

          <div class="intent-footer">
            <span v-if="!canGenerate" class="missing-tip">
              请继续回复补充：<strong>{{ missingFields.join('、') }}</strong>
            </span>
            <span v-else class="ready-tip">
              意图已就绪，点击右侧按钮将冻结快照并触发 4 阶段异步编排。
            </span>
            <el-button
              type="primary"
              :disabled="!canGenerate || generating"
              :loading="generating"
              @click="triggerGenerate"
            >
              确认生成课时 →
            </el-button>
          </div>
        </div>

        <!-- Inline Agent Multi-Step Execution Card (SSE Driven) -->
        <div v-if="generateTask" class="agent-card workflow-card">
          <div class="agent-card-head">
            <div class="agent-card-title">
              <span class="step-icon">⚡</span>
              <span>Agent 编排执行流水线</span>
              <el-tag
                size="small"
                :type="generateTask.status === 'SUCCEEDED' ? 'success' : generateTask.status === 'FAILED' ? 'danger' : 'primary'"
              >
                {{ generateTask.status }} · {{ generateTask.progress || 0 }}%
              </el-tag>
            </div>
            <span class="mono task-id-tag">{{ generateTask.taskId }}</span>
          </div>

          <div class="pipeline-steps">
            <div
              v-for="step in pipelineSteps"
              :key="step.pct"
              class="pipeline-step"
              :class="stepStateClass(step.pct)"
            >
              <span class="step-bullet">{{ (generateTask.progress || 0) >= step.pct ? '✓' : '•' }}</span>
              <span class="step-name">{{ step.label }}</span>
            </div>
          </div>

          <el-progress
            :percentage="generateTask.progress || 0"
            :stroke-width="6"
            :status="generateTask.status === 'SUCCEEDED' ? 'success' : generateTask.status === 'FAILED' ? 'exception' : undefined"
            style="margin: 10px 0 8px"
          />
          <div class="workflow-msg">{{ generateTask.message }}</div>

          <div v-if="generateTask.status === 'SUCCEEDED' && generateTask.payload?.versionId" class="artifact-banner">
            <div>
              <div class="artifact-title">
                新课时快照 v{{ generateTask.payload.versionNo }} 已生成
              </div>
              <div class="artifact-sub mono">{{ generateTask.payload.versionId }}</div>
            </div>
            <el-button type="primary" size="small" @click="$emit('open-version', generateTask.payload.versionId)">
              在右侧画布打开 ↗
            </el-button>
          </div>
        </div>
      </div>
    </div>

    <!-- Bottom Floating Agent Composer -->
    <footer class="composer-wrap">
      <div class="composer-box">
        <!-- Context Binding Chips -->
        <div class="context-bar">
          <span class="context-prefix">@引用课件</span>
          <span v-if="boundMaterials.length === 0" class="context-empty">
            未限定（默认检索项目下全部 READY 资料；可在左侧勾选绑定）
          </span>
          <el-tag
            v-for="m in boundMaterials"
            :key="m.materialId"
            size="small"
            closable
            effect="light"
            @close="removeBound(m.materialId)"
          >
            {{ m.fileName }}
          </el-tag>
        </div>

        <el-input
          v-model="inputText"
          type="textarea"
          :autosize="{ minRows: 2, maxRows: 5 }"
          resize="none"
          placeholder="向 Teacher-AI 描述您的备课想法（Enter 发送，Shift+Enter 换行）..."
          class="composer-input"
          @keydown="handleKeydown"
        />

        <div class="composer-toolbar">
          <div class="toolbar-left">
            <el-upload
              :show-file-list="false"
              :http-request="handleAudioUpload"
              accept=".mp3,.wav,.webm,.m4a,.ogg"
            >
              <el-button size="small" plain :loading="transcribing">
                <el-icon><Microphone /></el-icon> 上传语音转写
              </el-button>
            </el-upload>
            <el-button size="small" plain @click="$emit('open-knowledge-pane')">
              <el-icon><FolderOpened /></el-icon> 资料库
            </el-button>
          </div>
          <div class="toolbar-right">
            <el-button
              type="primary"
              size="small"
              :loading="sending"
              :disabled="!inputText.trim()"
              @click="sendChat"
            >
              发送 <el-icon style="margin-left: 4px"><Position /></el-icon>
            </el-button>
          </div>
        </div>
      </div>
    </footer>
  </section>
</template>

<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ChatDotRound, FolderOpened, Microphone, Monitor, Position } from '@element-plus/icons-vue'
import { audioApi, chatApi } from '../api/endpoints'

const props = defineProps({
  projectId: { type: String, required: true },
  materials: { type: Array, default: () => [] },
  boundMaterialIds: { type: Array, default: () => [] },
  latestTaskEvent: { type: Object, default: null },
  canvasVisible: { type: Boolean, default: true },
})

const emit = defineEmits([
  'update:boundMaterialIds',
  'lesson-generated',
  'open-version',
  'toggle-canvas',
  'open-knowledge-pane',
])

const starterPrompts = [
  {
    title: '完整一轮直达生成',
    text: '帮我备一节大二计算机专业的数据结构单链表课，课时45分钟，重点讲解单链表结点定义、插入与删除操作，并附带一个Python互动代码示例。',
  },
  {
    title: '体验多轮意图追问',
    text: '帮我备一节数据结构二叉树遍历的课',
  },
  {
    title: '基于课件梳理重难点',
    text: '面向本科大二学生，准备45分钟线性表对比专题课，重点讲解数组与链表的复杂度差异，并设计课堂代码调试环节。',
  },
]

const pipelineSteps = [
  { pct: 20, label: '1. RAG 证据检索' },
  { pct: 50, label: '2. 教学规则生成' },
  { pct: 75, label: '3. 契约校验自愈' },
  { pct: 100, label: '4. 渲染不可变版本' },
]

const scrollAreaRef = ref(null)
const sessionId = ref('')
const sessionStatus = ref('COLLECTING')
const messages = ref([])
const intent = ref(null)
const missingFields = ref([])
const canGenerate = ref(false)
const showIntentJson = ref(false)

const inputText = ref('')
const lastInputType = ref('TEXT')
const sending = ref(false)
const transcribing = ref(false)
const generating = ref(false)
const generateTask = ref(null)

const boundMaterials = computed(() =>
  props.materials.filter((m) => props.boundMaterialIds.includes(m.materialId)),
)

const statusLabel = computed(() => {
  const map = {
    COLLECTING: '意图收集中',
    READY_TO_GENERATE: '意图已就绪',
    GENERATING: 'Agent 编排中',
    COMPLETED: '课时已生成',
  }
  return map[sessionStatus.value] || sessionStatus.value
})

const statusTagType = computed(() => {
  if (sessionStatus.value === 'READY_TO_GENERATE' || sessionStatus.value === 'COMPLETED') return 'success'
  if (sessionStatus.value === 'GENERATING') return 'primary'
  return 'warning'
})

function stepStateClass(pct) {
  const cur = generateTask.value?.progress || 0
  if (generateTask.value?.status === 'FAILED' && cur >= pct) return 'failed'
  if (cur >= pct) return 'done'
  if (cur > 0 && pct - cur <= 30) return 'active'
  return ''
}

function removeBound(id) {
  emit(
    'update:boundMaterialIds',
    props.boundMaterialIds.filter((x) => x !== id),
  )
}

async function scrollToBottom() {
  await nextTick()
  if (scrollAreaRef.value) {
    scrollAreaRef.value.scrollTop = scrollAreaRef.value.scrollHeight
  }
}

async function initSession() {
  if (!props.projectId) return
  const dto = await chatApi.createSession(props.projectId)
  sessionId.value = dto.sessionId
  sessionStatus.value = dto.status
  intent.value = null
  missingFields.value = dto.activeIntent?.missingFields || []
  canGenerate.value = false
  messages.value = []
  generateTask.value = null
  generating.value = false
}

async function useStarter(text) {
  inputText.value = text
  lastInputType.value = 'TEXT'
  await sendChat()
}

function handleKeydown(e) {
  if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault()
    if (inputText.value.trim() && !sending.value) {
      sendChat()
    }
  }
}

async function handleAudioUpload({ file }) {
  transcribing.value = true
  try {
    const res = await audioApi.transcribe(file)
    inputText.value = res.text || ''
    lastInputType.value = 'VOICE_TRANSCRIPT'
    ElMessage.success(`语音转写完成（${res.durationSec ?? 0}s），已填入输入框`)
  } finally {
    transcribing.value = false
  }
}

async function sendChat() {
  if (!inputText.value.trim()) return
  if (!sessionId.value) {
    await initSession()
  }
  sending.value = true
  try {
    const reply = await chatApi.sendMessage(sessionId.value, {
      content: inputText.value.trim(),
      inputType: lastInputType.value,
      boundMaterialIds: props.boundMaterialIds,
    })
    inputText.value = ''
    lastInputType.value = 'TEXT'
    intent.value = reply.intent
    missingFields.value = reply.missingFields || []
    canGenerate.value = Boolean(reply.canGenerate)
    sessionStatus.value = reply.sessionStatus || 'COLLECTING'
    const history = await chatApi.getMessages(sessionId.value)
    messages.value = history.messages || []
    await scrollToBottom()
  } finally {
    sending.value = false
  }
}

async function triggerGenerate() {
  if (!sessionId.value) return
  generating.value = true
  try {
    const res = await chatApi.generate(sessionId.value)
    sessionStatus.value = 'GENERATING'
    generateTask.value = {
      taskId: res.taskId,
      status: 'PENDING',
      progress: 5,
      message: '已冻结意图快照，正在启动 4 阶段教学编排...',
    }
    await scrollToBottom()
  } catch {
    generating.value = false
  }
}

watch(
  () => props.projectId,
  () => {
    initSession()
  },
  { immediate: true },
)

watch(
  () => props.latestTaskEvent,
  async (evt) => {
    if (!evt || evt.projectId !== props.projectId || evt.taskType !== 'GENERATE') return
    generateTask.value = evt
    if (evt.status === 'SUCCEEDED') {
      generating.value = false
      sessionStatus.value = 'COMPLETED'
      ElMessage.success('课时编排完成，已在右侧画布加载最新版本')
      emit('lesson-generated', evt.payload)
    } else if (evt.status === 'FAILED') {
      generating.value = false
      sessionStatus.value = 'READY_TO_GENERATE'
    }
    await scrollToBottom()
  },
)
</script>

<style scoped>
.chat-pane {
  flex: 1;
  min-width: 420px;
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--agent-bg);
  overflow: hidden;
}

.chat-header {
  height: 54px;
  padding: 0 20px;
  background: var(--agent-surface);
  border-bottom: 1px solid var(--agent-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
}

.chat-header-left,
.chat-header-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.chat-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--agent-text);
}

.session-pill {
  font-size: 11px;
  color: var(--agent-text-muted);
  background: var(--agent-surface-subtle);
  padding: 2px 8px;
  border-radius: 6px;
}

.chat-stream {
  flex: 1;
  overflow-y: auto;
  padding: 20px 24px 16px;
}

.welcome-stage {
  max-width: 640px;
  margin: 48px auto 0;
  text-align: center;
}

.welcome-orb {
  width: 48px;
  height: 48px;
  margin: 0 auto 14px;
  border-radius: 14px;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #fff;
  font-size: 22px;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 10px 25px rgba(79, 70, 229, 0.25);
}

.welcome-title {
  margin: 0 0 8px;
  font-size: 22px;
  font-weight: 700;
  color: var(--agent-text);
}

.welcome-desc {
  margin: 0 auto 24px;
  font-size: 13px;
  line-height: 1.65;
  color: var(--agent-text-secondary);
}

.starter-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
  gap: 10px;
  text-align: left;
}

.starter-card {
  background: var(--agent-surface);
  border: 1px solid var(--agent-border);
  border-radius: 10px;
  padding: 12px 14px;
  cursor: pointer;
  transition: all 0.16s ease;
}

.starter-card:hover {
  border-color: var(--agent-primary);
  box-shadow: var(--agent-shadow-md);
  transform: translateY(-1px);
}

.starter-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--agent-primary);
  margin-bottom: 5px;
}

.starter-text {
  font-size: 12px;
  line-height: 1.5;
  color: var(--agent-text-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.messages-list {
  max-width: 760px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.turn-row {
  display: flex;
  gap: 12px;
  align-items: flex-start;
}

.turn-row.is-user {
  flex-direction: row-reverse;
}

.avatar {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  font-size: 12px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.user-avatar {
  background: #0f172a;
  color: #fff;
}

.ai-avatar {
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #fff;
}

.bubble-wrap {
  max-width: 82%;
}

.turn-row.is-user .bubble-wrap {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
}

.bubble-meta {
  font-size: 11px;
  color: var(--agent-text-muted);
  margin-bottom: 4px;
  display: flex;
  align-items: center;
  gap: 6px;
}

.bubble {
  padding: 10px 14px;
  border-radius: 12px;
  font-size: 13.5px;
  line-height: 1.65;
  white-space: pre-wrap;
  background: var(--agent-surface);
  border: 1px solid var(--agent-border);
  color: var(--agent-text);
  box-shadow: var(--agent-shadow-sm);
}

.turn-row.is-user .bubble {
  background: var(--agent-primary);
  border-color: var(--agent-primary);
  color: #fff;
}

.agent-card {
  background: var(--agent-surface);
  border: 1px solid var(--agent-border);
  border-radius: var(--agent-radius);
  padding: 14px 16px;
  box-shadow: var(--agent-shadow-sm);
}

.agent-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.agent-card-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  font-weight: 700;
}

.step-icon {
  color: var(--agent-primary);
}

.intent-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 8px;
  margin-bottom: 10px;
}

.intent-field {
  background: var(--agent-bg);
  padding: 7px 10px;
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.field-k {
  font-size: 11px;
  color: var(--agent-text-muted);
}

.field-v {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--agent-text);
}

.field-v.missing {
  color: var(--agent-danger);
  font-weight: 500;
}

.kp-row {
  margin-bottom: 10px;
  font-size: 12px;
}

.intent-json {
  background: #0f172a;
  color: #e2e8f0;
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 11.5px;
  max-height: 200px;
  overflow: auto;
  margin: 8px 0 12px;
}

.intent-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 10px;
  border-top: 1px dashed var(--agent-border);
}

.missing-tip {
  font-size: 12px;
  color: var(--agent-warning);
}

.ready-tip {
  font-size: 12px;
  color: var(--agent-success);
}

.task-id-tag {
  font-size: 11px;
  color: var(--agent-text-muted);
}

.pipeline-steps {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 6px;
}

.pipeline-step {
  font-size: 11.5px;
  padding: 6px 8px;
  border-radius: 8px;
  background: var(--agent-bg);
  color: var(--agent-text-muted);
  display: flex;
  align-items: center;
  gap: 5px;
}

.pipeline-step.done {
  background: #ecfdf5;
  color: #059669;
  font-weight: 600;
}

.pipeline-step.active {
  background: var(--agent-primary-soft);
  color: var(--agent-primary);
  font-weight: 600;
}

.pipeline-step.failed {
  background: #fef2f2;
  color: #dc2626;
}

.workflow-msg {
  font-size: 12px;
  color: var(--agent-text-secondary);
}

.artifact-banner {
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--agent-primary-soft);
  border: 1px solid #c7d2fe;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.artifact-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--agent-primary);
}

.artifact-sub {
  font-size: 11px;
  color: var(--agent-text-secondary);
}

.composer-wrap {
  padding: 10px 24px 16px;
  flex-shrink: 0;
}

.composer-box {
  max-width: 760px;
  margin: 0 auto;
  background: var(--agent-surface);
  border: 1px solid var(--agent-border-strong);
  border-radius: 14px;
  padding: 10px 12px;
  box-shadow: var(--agent-shadow-md);
}

.composer-box:focus-within {
  border-color: var(--agent-primary);
}

.context-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  padding-bottom: 8px;
  margin-bottom: 6px;
  border-bottom: 1px solid var(--agent-surface-subtle);
}

.context-prefix {
  font-size: 11px;
  font-weight: 700;
  color: var(--agent-primary);
  background: var(--agent-primary-soft);
  padding: 2px 7px;
  border-radius: 6px;
}

.context-empty {
  font-size: 11.5px;
  color: var(--agent-text-muted);
}

.composer-input :deep(.el-textarea__inner) {
  border: none;
  box-shadow: none;
  padding: 2px 0;
  font-size: 13.5px;
  background: transparent;
}

.composer-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 8px;
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>
