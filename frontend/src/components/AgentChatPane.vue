<template>
  <main class="chat-pane">
    <header class="chat-header">
      <div class="chat-heading">
        <el-button
          class="mobile-menu"
          :icon="Menu"
          text
          aria-label="打开项目侧栏"
          aria-controls="workspace-sidebar"
          @click="$emit('open-mobile-sidebar')"
        />
        <div class="chat-heading-text">
          <div class="chat-title">备课编排智能体</div>
          <div v-if="sessionId" class="session-details">
            <span class="session-id mono" :title="sessionId">{{ sessionId.slice(0, 12) }}{{ sessionId.length > 12 ? '…' : '' }}</span>
            <span class="tone-label session-status" :data-tone="sessionMeta.tone">{{ sessionMeta.label }}</span>
          </div>
        </div>
      </div>
      <div class="chat-actions">
        <el-button size="small" :icon="ChatDotRound" :disabled="initializing || sending || transcribing || generating" @click="initSession()">
          新对话
        </el-button>
        <el-button size="small" :icon="Monitor" :aria-expanded="canvasVisible" @click="$emit('toggle-canvas')">
          {{ canvasVisible ? '收起画布' : '展开画布' }}
        </el-button>
      </div>
    </header>

    <div ref="scrollAreaRef" class="chat-scroll">
      <div v-if="!messages.length" class="welcome">
        <div class="welcome-mark" aria-hidden="true">
          <svg viewBox="0 0 56 56" fill="none">
            <path d="M28 8c1.8 13 7 18.2 20 20-13 1.8-18.2 7-20 20-1.8-13-7-18.2-20-20C21 26.2 26.2 21 28 8Z" stroke="currentColor" stroke-width="1.5" />
            <path d="M28 18c.9 6.5 3.5 9.1 10 10-6.5.9-9.1 3.5-10 10-.9-6.5-3.5-9.1-10-10 6.5-.9 9.1-3.5 10-10Z" fill="currentColor" />
            <circle cx="43" cy="12" r="2" fill="currentColor" />
          </svg>
        </div>
        <h1>今天想备哪一节互动课？</h1>
        <p class="welcome-intro">告诉我课题、授课对象与时长，也可以引用课件或上传语音。我会先和你确认教学意图，再编排互动课时。</p>
        <button type="button" class="lab-btn lab-primary welcome-course-starter" :disabled="sending || transcribing"
          @click="emit('open-course-starter')">新课向导</button>
        <div class="starter-grid">
          <button
            v-for="(prompt, index) in STARTER_PROMPTS"
            :key="prompt.title"
            class="starter-card"
            type="button"
            :disabled="sending || transcribing"
            @click="useStarter(prompt.text)"
          >
            <span class="starter-top">
              <span class="tone-label" :data-tone="index === 2 ? 'warm' : 'accent'">{{ prompt.badge }}</span>
              <span class="starter-arrow" aria-hidden="true">↗</span>
            </span>
            <strong>{{ prompt.title }}</strong>
            <span class="starter-desc">{{ prompt.desc }}</span>
            <span class="starter-preview">{{ prompt.text }}</span>
          </button>
        </div>
      </div>

      <div class="conversation" role="log" aria-label="备课对话" aria-live="polite">
        <article v-for="message in messages" :key="message.msgId" class="turn" :class="{ 'is-user': message.role === 'USER' }">
          <span class="turn-avatar" aria-hidden="true">{{ message.role === 'USER' ? '师' : '✦' }}</span>
          <div class="turn-content">
            <div class="turn-meta">
              <strong>{{ message.role === 'USER' ? '教师' : 'Teacher-AI' }}</strong>
              <span v-if="message.inputType === 'VOICE_TRANSCRIPT'" class="tone-label" data-tone="warm">语音转写</span>
              <time v-if="message.createdAt" class="mono" :datetime="message.createdAt">{{ formatTime(message.createdAt) }}</time>
            </div>
            <div v-if="message.role === 'USER'" class="user-bubble">{{ message.content }}</div>
            <div v-else class="md-prose" v-html="renderMarkdown(message.content)" @click="copyCode" />
          </div>
        </article>

        <section v-if="intent" class="agent-card" aria-labelledby="intent-title">
          <header class="card-heading">
            <div class="card-label">
              <span class="card-icon" aria-hidden="true">◈</span>
              <h2 id="intent-title">结构化教学意图快照</h2>
              <span class="tone-label" :data-tone="canGenerate ? 'success' : 'warning'">
                {{ canGenerate ? '必填项已齐备' : '待补充 ' + missingFields.length + ' 项' }}
              </span>
            </div>
            <el-button link type="primary" size="small" :aria-expanded="showIntentJson" aria-controls="intent-json" @click="showIntentJson = !showIntentJson">
              {{ showIntentJson ? '收起 JSON' : '查看 JSON' }}
            </el-button>
          </header>

          <dl class="intent-grid">
            <div><dt>课题</dt><dd :class="{ missing: !intent.topic }">{{ intent.topic || '待补充' }}</dd></div>
            <div><dt>授课对象</dt><dd :class="{ missing: !intent.targetAudience }">{{ intent.targetAudience || '待补充' }}</dd></div>
            <div><dt>课时时长</dt><dd :class="{ missing: !intent.durationMinutes }">{{ intent.durationMinutes ? intent.durationMinutes + ' 分钟' : '待补充' }}</dd></div>
            <div><dt>代码互动</dt><dd>{{ intent.needCodeDemo ? '包含可调试代码块' : '无需代码（纯讲义）' }}</dd></div>
            <div v-if="intent.needExercise != null"><dt>课堂自测</dt><dd>{{ intent.needExercise ? '包含课堂自测与解析' : '无需课堂自测' }}</dd></div>
            <div v-if="intent.priorKnowledge"><dt>学生起点</dt><dd>{{ intent.priorKnowledge }}</dd></div>
            <div v-if="intent.painPoint"><dt>课堂易错点</dt><dd>{{ intent.painPoint }}</dd></div>
            <div v-if="intent.expectedOutcome"><dt>预期学习成果</dt><dd>{{ intent.expectedOutcome }}</dd></div>
          </dl>
          <div v-if="intent.keyPoints?.length" class="key-points">
            <span>核心知识点</span>
            <span v-for="(point, index) in intent.keyPoints" :key="index" class="tone-label" data-tone="accent">{{ point }}</span>
          </div>
          <pre v-show="showIntentJson" id="intent-json" class="intent-json mono">{{ JSON.stringify(intent, null, 2) }}</pre>

          <footer class="intent-footer">
            <span v-if="!canGenerate" class="intent-hint missing">
              请继续回复补充<span v-if="missingFields.length">：<strong>{{ missingFields.join('、') }}</strong></span>
            </span>
            <span v-else class="intent-hint">生成时将使用这份意图快照。</span>
            <el-button type="primary" :disabled="!canGenerate || generating || sending" :loading="generating" @click="triggerGenerate">
              确认生成课时 →
            </el-button>
          </footer>
        </section>

        <section v-if="generateTask" class="agent-card" aria-labelledby="workflow-title">
          <header class="card-heading">
            <div class="card-label">
              <span class="card-icon" aria-hidden="true">⌁</span>
              <h2 id="workflow-title">Agent 编排执行流水线</h2>
              <span class="tone-label mono" :data-tone="workflowTone">{{ workflowLabel }} · {{ taskProgress }}%</span>
            </div>
          </header>

          <ol class="pipeline">
            <li v-for="(step, index) in PIPELINE_STEPS" :key="step.pct" :data-state="stepState(index)">
              <span class="step-marker" aria-hidden="true">
                <span v-if="stepState(index) === 'active'" class="live-dot" />
                <template v-else>{{ stepState(index) === 'done' ? '✓' : stepState(index) === 'failed' ? '!' : index + 1 }}</template>
              </span>
              <span>{{ step.label }}</span>
              <span class="visually-hidden">{{ stepLabels[stepState(index)] }}</span>
            </li>
          </ol>

          <el-progress :percentage="taskProgress" :stroke-width="5" :show-text="false" :status="workflowProgressStatus" />
          <div class="workflow-message">{{ generateTask.message }}</div>

          <div v-if="generateTask.status === 'SUCCEEDED' && generateTask.payload?.versionId" class="artifact-ready">
            <span class="ready-icon" aria-hidden="true">✓</span>
            <div class="ready-copy">
              <strong>课时版本 v{{ generateTask.payload.versionNo }} 已生成</strong>
              <div class="mono">{{ generateTask.payload.versionId }}</div>
            </div>
            <el-button type="primary" size="small" @click="$emit('open-version', generateTask.payload.versionId)">
              在右侧画布打开 ↗
            </el-button>
          </div>
        </section>

        <div v-if="sending" class="thinking">
          <span class="live-dot" aria-hidden="true" />
          Teacher-AI 正在思考并提取教学意图...
        </div>
      </div>
    </div>

    <footer class="composer-wrap">
      <form class="composer" @submit.prevent="sendChat">
        <div class="composer-context">
          <button type="button" class="context-action" aria-label="添加引用课件" @click="$emit('open-knowledge-pane')">
            @引用课件 <span aria-hidden="true">+</span>
          </button>
          <span v-if="!boundMaterials.length" class="context-hint">默认检索项目内所有已就绪资料</span>
          <button
            v-for="material in boundMaterials"
            :key="material.materialId"
            type="button"
            class="material-chip"
            :aria-label="'取消引用 ' + material.fileName"
            :title="material.fileName"
            @click="removeBound(material.materialId)"
          >
            <span>{{ material.fileName }}</span><span aria-hidden="true">×</span>
          </button>
        </div>

        <label for="chat-input" class="visually-hidden">备课需求</label>
        <textarea
          id="chat-input"
          v-model="inputText"
          rows="2"
          :readonly="sending"
          placeholder="描述你的课题或继续补充教学需求…"
          @keydown="handleKeydown"
        />
        <div class="composer-toolbar">
          <div class="composer-tools">
            <el-upload :show-file-list="false" :http-request="handleAudioUpload" :accept="AUDIO_ACCEPT" :disabled="transcribing || sending">
              <el-button text size="small" :icon="Microphone" :loading="transcribing">语音转写</el-button>
            </el-upload>
            <el-button text size="small" :icon="FolderOpened" @click="$emit('open-knowledge-pane')">资料库</el-button>
          </div>
          <span class="shortcut">Enter 发送 · Shift + Enter 换行</span>
          <button class="send-button" type="submit" :disabled="!inputText.trim() || sending || transcribing">
            {{ sending ? '发送中' : '发送' }} <el-icon aria-hidden="true"><Position /></el-icon>
          </button>
        </div>
      </form>
    </footer>
  </main>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ChatDotRound, FolderOpened, Menu, Microphone, Monitor, Position } from '@element-plus/icons-vue'
import { mergeTasks, workspaceState } from '../kernel/workspaceState'
import { audioApi, chatApi, getTeacherId, taskApi } from '../api/endpoints'
import { AUDIO_ACCEPT, PIPELINE_STEPS, SESSION_STATUS_META, STARTER_PROMPTS } from '../constants/workspace'
import { renderMarkdown } from '../utils/markdown'
import { copyCode } from '../utils/copyCode'

const props = defineProps({
  projectId: { type: String, required: true },
  materials: { type: Array, default: () => [] },
  boundMaterialIds: { type: Array, default: () => [] },
  tasks: { type: Array, default: () => [] },
  canvasVisible: { type: Boolean, default: true },
})

const emit = defineEmits([
  'update:boundMaterialIds',
  'lesson-generated',
  'open-version',
  'toggle-canvas',
  'open-knowledge-pane',
  'open-mobile-sidebar',
  'open-course-starter',
])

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
const initializing = ref(false)
const generating = ref(false)
const generateTask = ref(null)
let sessionRequest = null
let projectRevision = 0

const boundMaterials = computed(() => props.materials.filter((material) => props.boundMaterialIds.includes(material.materialId)))
const sessionMeta = computed(() => SESSION_STATUS_META[sessionStatus.value] || { label: sessionStatus.value, tone: 'neutral' })
const taskProgress = computed(() => Math.min(100, Math.max(0, Number(generateTask.value?.progress) || 0)))
const taskStatus = computed(() => generateTask.value?.status)
const workflowLabels = { PENDING: '等待启动', RUNNING: '执行中', SUCCEEDED: '已完成', FAILED: '执行失败' }
const workflowLabel = computed(() => workflowLabels[taskStatus.value] || taskStatus.value)
const workflowTone = computed(() => taskStatus.value === 'FAILED' ? 'danger' : taskStatus.value === 'SUCCEEDED' ? 'success' : 'accent')
const workflowProgressStatus = computed(() => taskStatus.value === 'FAILED' ? 'exception' : taskStatus.value === 'SUCCEEDED' ? 'success' : undefined)
const stepLabels = { done: '已完成', active: '进行中', failed: '失败', pending: '未开始' }
const currentStep = computed(() => {
  const index = PIPELINE_STEPS.findIndex((step) => taskProgress.value < step.pct)
  return index < 0 && taskStatus.value === 'FAILED' ? PIPELINE_STEPS.length - 1 : index
})

function stepState(index) {
  if (taskStatus.value === 'SUCCEEDED') return 'done'
  if (currentStep.value < 0) return index === PIPELINE_STEPS.length - 1 ? 'active' : 'done'
  if (index < currentStep.value) return 'done'
  if (index === currentStep.value && taskStatus.value === 'FAILED') return 'failed'
  if (index === currentStep.value && taskStatus.value !== 'PENDING') return 'active'
  return 'pending'
}

function removeBound(id) {
  emit('update:boundMaterialIds', props.boundMaterialIds.filter((item) => item !== id))
}

async function scrollToBottom() {
  await nextTick()
  if (scrollAreaRef.value) scrollAreaRef.value.scrollTop = scrollAreaRef.value.scrollHeight
}

function initSession(restore = false) {
  if (!props.projectId) return
  if (sessionRequest) return sessionRequest
  const revision = projectRevision
  initializing.value = true
  sessionRequest = createSession(props.projectId, revision, restore)
  return sessionRequest
}

async function createSession(projectId, revision, restore) {
  const state = workspaceState(getTeacherId(), projectId)
  const saved = restore ? state.read() : {}
  try {
    if (saved.sessionId) {
      try {
        const history = await chatApi.getMessages(saved.sessionId)
        if (revision !== projectRevision) return
        sessionId.value = history.sessionId
        sessionStatus.value = history.status
        messages.value = history.messages || []
        intent.value = messages.value.length ? history.intent : null
        missingFields.value = history.intent?.missingFields || []
        canGenerate.value = ['READY_TO_GENERATE', 'COMPLETED'].includes(history.status)
        generating.value = history.status === 'GENERATING'
        if (history.intent?.boundMaterialIds) {
          const ids = history.intent.boundMaterialIds
          emit('update:boundMaterialIds', props.materials.length
            ? ids.filter(id => props.materials.some(item => item.materialId === id))
            : ids)
        }
        const taskId = saved.taskId
        if (taskId && ['GENERATING', 'COMPLETED', 'READY_TO_GENERATE'].includes(history.status)) {
          if (generating.value) bindTask(taskId)
          await refreshTask(history.sessionId, taskId, revision)
        }
        void scrollToBottom()
        return
      } catch (error) {
        if (revision !== projectRevision) return
        if (![403, 404].includes(error.response?.status)) throw error
      }
    }
    const dto = await chatApi.createSession(projectId)
    if (revision !== projectRevision) return
    state.write({ sessionId: dto.sessionId })
    sessionId.value = dto.sessionId
    sessionStatus.value = dto.status
    messages.value = []
    intent.value = null
    missingFields.value = dto.activeIntent?.missingFields || []
    canGenerate.value = false
    showIntentJson.value = false
    generateTask.value = null
    generating.value = false
  } catch (error) {
    console.warn('创建备课对话失败', error)
  } finally {
    if (revision === projectRevision) {
      initializing.value = false
      sessionRequest = null
    }
  }
}

function useStarter(text) {
  if (sending.value || transcribing.value) return
  inputText.value = text
  lastInputType.value = 'TEXT'
  sendChat()
}

function handleKeydown(event) {
  if (event.isComposing || event.keyCode === 229) return
  if (event.key !== 'Enter' || event.shiftKey) return
  event.preventDefault()
  event.currentTarget.form.requestSubmit()
}

async function handleAudioUpload({ file, onError }) {
  if (transcribing.value || sending.value) return
  const revision = projectRevision
  transcribing.value = true
  try {
    const result = await audioApi.transcribe(file)
    if (revision !== projectRevision) return
    inputText.value = result.text || ''
    lastInputType.value = 'VOICE_TRANSCRIPT'
    ElMessage.success('语音转写完成（' + (result.durationSec ?? 0) + 's），已填入输入框')
  } catch (error) {
    onError(error)
    console.warn('语音转写失败', error)
  } finally {
    if (revision === projectRevision) transcribing.value = false
  }
}

async function sendChat() {
  const content = inputText.value.trim()
  const sent = await sendChatMessage(content, lastInputType.value)
  if (sent && inputText.value.trim() === content) {
    inputText.value = ''
    lastInputType.value = 'TEXT'
  }
}

async function sendChatMessage(content, inputType = 'TEXT') {
  if (!content || sending.value || transcribing.value || generating.value) return false
  const revision = projectRevision
  const payload = { content, inputType, boundMaterialIds: props.boundMaterialIds }
  let sent = false
  sending.value = true
  void scrollToBottom()

  try {
    if (sessionRequest || !sessionId.value) await initSession()
    if (revision !== projectRevision || !sessionId.value) return
    const id = sessionId.value
    const reply = await chatApi.sendMessage(id, payload)
    if (revision !== projectRevision) return

    sent = true
    generateTask.value = null
    workspaceState(getTeacherId(), props.projectId).write({ sessionId: id })
    intent.value = reply.intent
    missingFields.value = reply.missingFields || []
    canGenerate.value = Boolean(reply.canGenerate)
    sessionStatus.value = reply.sessionStatus || 'COLLECTING'
    const history = await chatApi.getMessages(id)
    if (revision === projectRevision) messages.value = history.messages || []
  } catch (error) {
    console.warn('处理备课消息失败', error)
  } finally {
    if (revision === projectRevision) {
      sending.value = false
      void scrollToBottom()
    }
  }
  return sent
}

defineExpose({ sendCourseStarter: sendChatMessage })

async function triggerGenerate() {
  if (!sessionId.value || !canGenerate.value || generating.value || sending.value) return
  const id = sessionId.value
  generateTask.value = null
  workspaceState(getTeacherId(), props.projectId).write({ sessionId: id })
  generating.value = true
  try {
    const result = await chatApi.generate(id)
    if (sessionId.value !== id) return
    workspaceState(getTeacherId(), props.projectId).write({ sessionId: id, taskId: result.taskId })
    if (generateTask.value?.taskId !== result.taskId) {
      generating.value = true
      sessionStatus.value = 'GENERATING'
      generateTask.value = { taskId: result.taskId, status: 'PENDING', progress: 5, message: '正在启动教学编排…' }
      const early = props.tasks.find(task => task.taskId === result.taskId)
      if (early) applyTask(early)
    }
    await scrollToBottom()
  } catch (error) {
    if (sessionId.value === id) {
      const code = error?.response?.data?.code ?? error?.code
      if (code === 40903) {
        sessionStatus.value = 'GENERATING'
        generating.value = true
      } else {
        generating.value = false
        if (sessionStatus.value === 'GENERATING') {
          sessionStatus.value = canGenerate.value ? 'READY_TO_GENERATE' : 'COLLECTING'
        }
      }
    }
    console.warn('启动课时编排失败', error)
  }
}

function bindTask(taskId) {
  workspaceState(getTeacherId(), props.projectId).write({ sessionId: sessionId.value, taskId })
  generateTask.value = { taskId, status: 'PENDING', progress: 0 }
}

async function refreshTask(id, taskId, revision) {
  const task = await taskApi.get(taskId).catch(() => null)
  if (revision !== projectRevision || sessionId.value !== id) return
  if ((generating.value || generateTask.value) && generateTask.value?.taskId !== taskId) return
  const candidates = [generateTask.value, ...props.tasks, task]
    .filter(item => item?.taskId === taskId && item.projectId === props.projectId)
  const [latest] = mergeTasks([], candidates, 1)
  if (!latest) return
  if (generating.value) applyTask(latest)
  else if (['FAILED', 'SUCCEEDED'].includes(latest.status)) generateTask.value = latest
}

// A reload may happen before the generate response reaches session storage.
watch([sessionId, sessionStatus, generating], ([id, status, active], _, cleanup) => {
  if (!id || status !== 'GENERATING' || !active) return
  const revision = projectRevision
  let cancelled = false
  let timer
  async function reconcile() {
    try {
      const history = await chatApi.getMessages(id)
      if (cancelled || !generating.value || revision !== projectRevision) return
      const taskId = generateTask.value?.taskId
      if (taskId) {
        await refreshTask(id, taskId, revision)
      }
      if (cancelled || !generating.value || history.status === 'GENERATING') return
      generating.value = false
      generateTask.value = null
      sessionStatus.value = history.status
      canGenerate.value = ['READY_TO_GENERATE', 'COMPLETED'].includes(history.status)
      if (history.status === 'COMPLETED') emit('lesson-generated', {})
    } catch (error) {
      console.warn('恢复生成进度失败', error)
    } finally {
      if (!cancelled && generating.value) timer = setTimeout(reconcile, 2500)
    }
  }
  timer = setTimeout(reconcile, 2500)
  cleanup(() => {
    cancelled = true
    clearTimeout(timer)
  })
})

function formatTime(value) {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
}

watch(() => props.projectId, () => {
  projectRevision++
  sessionRequest = null
  sessionId.value = ''
  sessionStatus.value = 'COLLECTING'
  messages.value = []
  intent.value = null
  canGenerate.value = false
  generateTask.value = null
  generating.value = false
  sending.value = false
  transcribing.value = false
  inputText.value = ''
  showIntentJson.value = false
  initSession(true)
}, { immediate: true })

watch(() => props.tasks, tasks => {
  if (!generating.value || !generateTask.value) return
  const task = tasks.find(item => item.taskId === generateTask.value.taskId)
  if (task && task !== generateTask.value) applyTask(task)
})

function applyTask(event) {
  if (!event || event.projectId !== props.projectId || event.taskType !== 'GENERATE') return
  const repeatedSuccess = generateTask.value?.taskId === event.taskId && generateTask.value?.status === 'SUCCEEDED'
  generateTask.value = event
  if (['SUCCEEDED', 'FAILED'].includes(event.status)) canGenerate.value = true

  if (event.status === 'SUCCEEDED') {
    generating.value = false
    sessionStatus.value = 'COMPLETED'
    if (!repeatedSuccess) {
      ElMessage.success('课时编排完成，已在右侧画布加载最新版本')
      emit('lesson-generated', event.payload)
    }
  } else if (event.status === 'FAILED') {
    generating.value = false
    sessionStatus.value = 'READY_TO_GENERATE'
  } else if (event.status === 'RUNNING' || event.status === 'PENDING') {
    generating.value = true
    sessionStatus.value = 'GENERATING'
  }
  void scrollToBottom()
}

onBeforeUnmount(() => {
  projectRevision++
  sessionId.value = ''
})
</script>

<style scoped>
.chat-pane {
  container: chat / inline-size;
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  height: 100%;
  overflow: hidden;
  background: var(--bg-canvas);
}

.chat-header {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-height: 60px;
  padding: 8px clamp(9px, 3cqi, 23px);
  border-bottom: 1px solid var(--border-subtle);
  background: var(--bg-elevated);
  background: color-mix(in srgb, var(--bg-elevated) 85%, transparent);
  backdrop-filter: blur(12px);
}

.chat-heading, .chat-actions, .session-details { display: flex; align-items: center; gap: 6px; }
.chat-heading, .chat-heading-text { min-width: 0; }
.chat-title { font-size: 13px; line-height: 1.3; font-weight: 700; }
.session-details { margin-top: 4px; }
.session-id { color: var(--text-secondary); font-size: 10px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.session-status { flex-shrink: 0; padding: 1px 6px; font-size: 10px; }
.chat-actions { flex-shrink: 0; }
.chat-actions :deep(.el-button) { margin: 0; padding-inline: 7px; }
.mobile-menu { display: none; }

.chat-scroll { flex: 1; min-height: 0; overflow: auto; padding: 24px clamp(10px, 4cqi, 36px); }
.welcome, .conversation { max-width: 720px; margin-inline: auto; }
.welcome { margin-top: clamp(14px, 9dvh, 100px); text-align: center; }

.welcome-mark {
  display: grid;
  place-items: center;
  width: 64px;
  height: 64px;
  margin: 0 auto 20px;
  border: 1px solid var(--border-strong);
  border-radius: 21px;
  background: var(--accent-soft);
  color: var(--accent);
  box-shadow: 0 0 42px 8px var(--accent-soft);
}

.welcome-mark svg { width: 42px; height: 42px; }
.welcome h1 { margin: 0; font: 700 clamp(22px, 5.7cqi, 44px)/1.22 var(--font-serif); letter-spacing: -0.045em; }
.welcome-intro { max-width: 420px; margin: 13px auto 27px; color: var(--text-secondary); font-size: 13px; line-height: 1.75; }

.starter-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.welcome-course-starter { margin-bottom: 12px; }
.starter-card {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 6px;
  padding: 12px;
  border: 1px solid var(--border-strong);
  border-radius: 12px;
  background: var(--bg-elevated);
  text-align: left;
  cursor: pointer;
  box-shadow: var(--agent-shadow-sm);
  transition: transform 150ms, border-color 150ms, box-shadow 150ms;
}

.starter-card:hover:not(:disabled) { transform: translateY(-2px); border-color: var(--accent); box-shadow: var(--agent-shadow-md); }
.starter-top { display: flex; align-items: center; justify-content: space-between; gap: 4px; }
.starter-arrow { color: var(--accent); transition: transform 150ms; }
.starter-card:hover .starter-arrow { transform: translate(2px, -2px); }
.starter-card strong { line-height: 1.45; font-size: 12px; }
.starter-desc, .starter-preview { font-size: 11px; line-height: 1.6; color: var(--text-secondary); }
.starter-preview {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  margin-top: auto;
  padding-top: 6px;
  border-top: 1px solid var(--border-subtle);
}

.conversation { display: grid; gap: 19px; }
.welcome + .conversation:not(:empty) { margin-top: 19px; }
.turn { display: flex; align-items: flex-start; gap: 9px; min-width: 0; }
.turn-content { min-width: 0; max-width: 100%; }
.turn.is-user { flex-direction: row-reverse; }
.is-user .turn-content { max-width: 84%; }
.turn-avatar {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  flex-shrink: 0;
  border: 1px solid var(--border-subtle);
  border-radius: 8px;
  background: var(--accent-soft);
  color: var(--accent);
}

.is-user .turn-avatar { background: var(--accent-warm-soft); color: var(--accent-warm); font-size: 12px; }
.turn-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; min-height: 25px; margin-bottom: 3px; color: var(--text-secondary); font-size: 11px; }
.is-user .turn-meta { justify-content: flex-end; }
.turn-meta time { font-size: 10px; }
.md-prose { max-width: 100%; font-size: 14px; }

.user-bubble {
  padding: 9px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: 12px 3px 12px 12px;
  background: var(--accent-warm-soft);
  font-size: 13px;
  line-height: 1.65;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.agent-card {
  min-width: 0;
  padding: 14px;
  border: 1px solid var(--border-strong);
  border-radius: 13px;
  background: var(--bg-elevated);
  box-shadow: var(--agent-shadow-sm);
}

.card-heading, .card-label, .intent-footer { display: flex; align-items: center; gap: 7px; }
.card-heading, .intent-footer { justify-content: space-between; flex-wrap: wrap; }
.card-heading { margin-bottom: 12px; }
.card-label { flex-wrap: wrap; }
.card-label h2 { margin: 0; font-size: 13px; }
.card-icon { color: var(--accent); font-size: 16px; }
.intent-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 6px; margin: 0; }
.intent-grid > div { padding: 8px 9px; border: 1px solid var(--border-subtle); border-radius: 8px; background: var(--bg-canvas); }
.intent-grid dt, .key-points { color: var(--text-secondary); font-size: 11px; }
.intent-grid dd { margin: 3px 0 0; font-size: 12px; font-weight: 600; overflow-wrap: anywhere; }
.missing { color: var(--status-warning); }
.key-points { display: flex; align-items: center; flex-wrap: wrap; gap: 5px; margin-top: 10px; }
.intent-json { padding: 10px; max-height: 200px; overflow: auto; border: 1px solid var(--border-subtle); border-radius: 8px; background: var(--bg-sidebar); font-size: 11px; }
.intent-footer { margin-top: 12px; padding-top: 9px; border-top: 1px solid var(--border-subtle); }
.intent-hint { font-size: 11px; }
.intent-hint:not(.missing) { color: var(--text-secondary); }
.intent-footer :deep(.el-button) { margin-left: auto; }

.pipeline { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 6px; padding: 0; margin: 0 0 10px; list-style: none; }
.pipeline li {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  padding: 6px;
  border: 1px dashed var(--border-strong);
  border-radius: 7px;
  color: var(--text-secondary);
  font-size: 11px;
  line-height: 1.4;
}

.pipeline li[data-state="done"] { background: var(--status-success-soft); color: var(--status-success); border-style: solid; }
.pipeline li[data-state="active"] { background: var(--accent-soft); color: var(--accent); border-style: solid; }
.pipeline li[data-state="failed"] { background: var(--status-danger-soft); color: var(--status-danger); border-style: solid; }
.step-marker { display: grid; flex: 0 0 17px; height: 17px; place-items: center; border: 1px solid var(--border-strong); border-radius: 50%; font-size: 10px; }
.workflow-message { margin-top: 6px; color: var(--text-secondary); font-size: 12px; overflow-wrap: anywhere; }
.artifact-ready { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-top: 12px; padding: 9px; border: 1px solid var(--border-strong); border-radius: 9px; background: var(--accent-soft); }
.ready-icon { display: grid; place-items: center; width: 25px; height: 25px; border: 1px solid var(--border-strong); border-radius: 50%; color: var(--accent); }
.ready-copy { flex: 1; min-width: 0; color: var(--accent); font-size: 12px; overflow-wrap: anywhere; }
.ready-copy .mono { margin-top: 3px; color: var(--text-secondary); font-size: 10px; }
.artifact-ready :deep(.el-button) { margin-left: auto; }
.thinking { display: flex; align-items: center; gap: 7px; color: var(--accent); font-size: 12px; }

.composer-wrap { flex-shrink: 0; padding: 8px clamp(9px, 4cqi, 36px) max(13px, env(safe-area-inset-bottom)); }
.composer { max-width: 720px; margin: 0 auto; padding: 8px 10px 9px; border: 1px solid var(--border-strong); border-radius: 14px; background: var(--bg-surface); box-shadow: var(--agent-shadow-md); }
.composer:focus-within { border-color: var(--accent); }
.composer-context { display: flex; align-items: center; flex-wrap: wrap; gap: 5px; max-height: 84px; overflow: auto; padding: 3px 3px 6px; border-bottom: 1px solid var(--border-subtle); }
.context-action, .material-chip { display: flex; align-items: center; gap: 6px; max-width: 100%; padding: 3px 7px; border: 1px solid var(--border-subtle); border-radius: 6px; background: var(--accent-soft); color: var(--accent); font-size: 11px; cursor: pointer; }
.context-action:hover, .material-chip:hover { border-color: var(--accent); }
.material-chip > span:first-child { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.context-hint { color: var(--text-secondary); font-size: 11px; }
.composer textarea {
  display: block;
  width: 100%;
  min-height: 50px;
  max-height: 125px;
  field-sizing: content;
  resize: none;
  padding: 7px 4px;
  border: 0;
  border-radius: 3px;
  background: transparent;
  color: var(--text-primary);
  font-size: 14px;
  line-height: 1.5;
}

.composer textarea::placeholder { color: var(--text-muted); }
.composer-toolbar, .composer-tools { display: flex; align-items: center; gap: 4px; }
.composer-toolbar { justify-content: space-between; margin-top: 6px; }
.composer-tools :deep(.el-button) { margin: 0; padding-inline: 5px; }
.shortcut { margin-left: auto; margin-right: 5px; color: var(--text-secondary); font-size: 10px; }
.send-button { display: flex; align-items: center; gap: 5px; margin-left: auto; padding: 6px 9px; border: 1px solid var(--accent); border-radius: 8px; background: var(--accent); color: var(--accent-contrast); font-size: 12px; cursor: pointer; }
.send-button:hover:not(:disabled) { background: var(--accent-hover); }
.send-button:disabled { background: var(--bg-subtle); border-color: var(--border-subtle); color: var(--text-secondary); cursor: not-allowed; }

@container chat (max-width: 470px) {
  .starter-grid { grid-template-columns: 1fr; }
  .starter-card { gap: 4px; padding: 8px 10px; }
  .starter-preview { -webkit-line-clamp: 1; padding-top: 3px; }
  .pipeline { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .shortcut { display: none; }
}

@media (max-width: 1023.98px) {
  .mobile-menu { display: inline-flex; padding: 5px; }
}

@container chat (max-width: 330px) {
  .session-id { display: none; }
  .chat-actions :deep(.el-icon) { display: none; }
  .chat-actions :deep(.el-icon + span) { margin-left: 0; }
}
</style>
