<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { studentHttp } from '../api/studentApi'
import { describeEffectivePlaybackState } from '../kernel/narrationEngine'
import { renderInlineMarkdown, renderMarkdown } from '../../utils/markdown'
import { copyCode } from '../../utils/copyCode'

const props = defineProps({
  session: Object, segments: Array, turns: Array, streaming: Object,
  assessing: Boolean, busy: Boolean, feedback: Object, speakAnswers: Boolean, reading: Boolean,
  effectiveState: Object, playerState: String, sourceKind: String, localPaused: Boolean,
})
const emit = defineEmits([
  'ask', 'cancel-stream', 'read', 'update:speakAnswers', 'understand', 'submit-quiz', 'resume', 'pause',
])
const anchor = computed(() => props.session.resumeAnchor)
const extra = computed(() => props.session.activeSupplement)
const phase = computed(() => props.assessing ? 'ASSESSING' : props.session.state)
const drawerStatus = computed(() =>
  props.effectiveState || describeEffectivePlaybackState(phase.value, props.playerState, props.localPaused, {
    sourceKind: props.sourceKind || (props.reading ? 'qa' : 'none'),
    streaming: Boolean(props.streaming),
    assessing: props.assessing,
  }))
const messages = computed(() => props.streaming ? [...props.turns, props.streaming] : props.turns)
const shortcuts = { EXAMPLE: '举例解释', REPHRASE: '换一种方式讲解', FOLLOW_UP: '继续追问' }
const signals = {
  UNDERSTOOD: '我懂了，精准续接', PARTIAL: '有点懂，请举例补讲',
  NOT_UNDERSTOOD: '仍未理解，补讲+小测', SKIP: '跳过并继续原进度',
}
const selected = ref('')
const question = ref('')
const input = ref(null)
const history = ref(null)
const mode = ref('QUESTION')
const voice = ref(false)
const listening = ref(false)
const recording = ref(false)
const uploading = ref(false)
const warning = ref('')
const asrStatus = ref(null)
const Recognition = globalThis.SpeechRecognition || globalThis.webkitSpeechRecognition
const hasMicRecorder = typeof navigator !== 'undefined' && !!navigator.mediaDevices?.getUserMedia && typeof MediaRecorder !== 'undefined'
let recognition
let mediaRecorder
let mediaStream
let recordedChunks = []
const upload = new AbortController()
const pending = computed(() => props.busy || !!props.streaming || props.assessing || uploading.value || listening.value || recording.value)

watch(extra, () => { selected.value = '' })
watch(() => [props.streaming?.answer, props.turns.length], async () => {
  await nextTick()
  if (history.value) history.value.scrollTop = history.value.scrollHeight
}, { immediate: true })

onMounted(async () => {
  try {
    asrStatus.value = await studentHttp.get('/audio/status')
  } catch {
    asrStatus.value = null
  }
})

function focus() {
  input.value?.focus()
}
defineExpose({ focus })

function formatLatency(ms) {
  if (typeof ms !== 'number' || !Number.isFinite(ms) || ms <= 0) return ''
  return ms >= 1000 ? `${(ms / 1000).toFixed(2)}s` : `${Math.round(ms)}ms`
}

function ask(kind) {
  if (pending.value) return
  if (kind === 'FOLLOW_UP' && !question.value.trim()) {
    mode.value = kind
    focus()
    return
  }
  const text = question.value.trim() || shortcuts[kind]
  if (!text) return
  warning.value = ''
  const snapshot = question.value
  const wasVoice = voice.value
  emit('ask', text, {
    mode: kind,
    inputType: wasVoice ? 'VOICE_TRANSCRIPT' : 'TEXT',
    onSuccess() {
      question.value = ''
      mode.value = 'QUESTION'
      voice.value = false
    },
    onError(cause) {
      if (!question.value && snapshot) question.value = snapshot
      warning.value = cause?.userMessage || cause?.message || '发送失败，已保留你的提问内容，可点击重试。'
    },
  })
}

async function toggleMicRecord() {
  if (recording.value) {
    mediaRecorder?.stop()
    return
  }
  emit('pause')
  warning.value = ''
  try {
    mediaStream = await navigator.mediaDevices.getUserMedia({ audio: true })
    recordedChunks = []
    const mimeType = MediaRecorder.isTypeSupported('audio/webm') ? 'audio/webm' : ''
    mediaRecorder = mimeType ? new MediaRecorder(mediaStream, { mimeType }) : new MediaRecorder(mediaStream)
    mediaRecorder.ondataavailable = event => {
      if (event.data?.size > 0) recordedChunks.push(event.data)
    }
    mediaRecorder.onstop = async () => {
      recording.value = false
      mediaStream?.getTracks().forEach(track => track.stop())
      mediaStream = null
      const blob = new Blob(recordedChunks, { type: mimeType || 'audio/webm' })
      recordedChunks = []
      if (!blob.size) return
      await uploadAudioBlob(blob, 'mic-question.webm')
    }
    mediaRecorder.start()
    recording.value = true
  } catch {
    warning.value = '无法访问麦克风，请检查浏览器录音权限，或改用文字输入。'
    recording.value = false
  }
}

function dictate() {
  if (listening.value) return recognition.stop()
  emit('pause')
  warning.value = ''
  const prefix = question.value
  try {
    recognition = new Recognition()
    recognition.lang = 'zh-CN'
    recognition.interimResults = true
    recognition.onresult = event => {
      question.value = prefix + Array.from(event.results, item => item[0].transcript).join('')
      voice.value = true
    }
    recognition.onerror = event => { warning.value = '浏览器语音识别失败（' + event.error + '），请改用录音转写或直接输入文字。' }
    recognition.onend = () => { listening.value = false }
    recognition.start()
    listening.value = true
  } catch {
    warning.value = '无法启动浏览器语音识别，请检查麦克风权限或直接输入文字。'
  }
}

async function uploadAudioBlob(fileOrBlob, filename) {
  uploading.value = true
  warning.value = ''
  const form = new FormData()
  form.append('audio', fileOrBlob, filename)
  try {
    const result = await studentHttp.post('/audio/transcribe', form, { signal: upload.signal })
    if (!result?.text?.trim()) throw new Error('未识别到语音内容，请靠近麦克风重试。')
    question.value = (question.value ? question.value + ' ' : '') + result.text.trim()
    voice.value = true
  } catch (cause) {
    warning.value = cause?.userMessage || cause?.message || '语音转写失败，请改用文字提问。'
  } finally {
    uploading.value = false
  }
}

async function transcribe(event) {
  const file = event.target.files[0]
  if (!file) return
  event.target.value = ''
  emit('pause')
  await uploadAudioBlob(file, file.name || 'audio.webm')
}

onBeforeUnmount(() => {
  recognition?.abort()
  if (mediaRecorder && mediaRecorder.state !== 'inactive') mediaRecorder.stop()
  mediaStream?.getTracks().forEach(track => track.stop())
  upload.abort()
})
</script>

<template>
  <aside aria-label="实时答疑">
    <header>
      <strong>实时答疑</strong>
      <label><input type="checkbox" :checked="speakAnswers"
        @change="emit('update:speakAnswers', $event.target.checked)">自动语音朗读回答</label>
      <button v-if="reading" type="button" @click="emit('pause')">停止朗读</button>
    </header>
    <section v-if="anchor" class="anchor">
      <b>{{ drawerStatus.label }}</b>
      <div>已锁定 · 第 {{ anchor.segmentIndex + 1 }} 节
        {{ segments[anchor.segmentIndex]?.title || anchor.knowledgePoint }} · 第 {{ anchor.sentenceIndex + 1 }} 句</div>
    </section>
    <div ref="history" class="history" role="log" aria-label="答疑历史">
      <p v-if="!messages.length">随时打断提问，讲授会自动暂停并锁定当前位置。</p>
      <article v-for="turn in messages" :key="turn.turnId || turn.question">
        <div class="question" v-html="renderInlineMarkdown(turn.question)" />
        <div class="qa-answer md-prose" @click="copyCode" v-html="renderMarkdown(turn.answer)" />
        <div v-if="turn === streaming" class="stream-row">
          <small class="stream">正在回答…</small>
          <button type="button" class="stop-btn" @click="emit('cancel-stream')">停止生成</button>
        </div>
        <small v-else-if="turn.firstTokenLatencyMs || turn.totalLatencyMs" class="latency">
          <template v-if="turn.firstTokenLatencyMs">首字 {{ formatLatency(turn.firstTokenLatencyMs) }}</template>
          <template v-if="turn.firstTokenLatencyMs && turn.totalLatencyMs"> · </template>
          <template v-if="turn.totalLatencyMs">共 {{ formatLatency(turn.totalLatencyMs) }}</template>
        </small>
        <p v-if="turn.evidenceInsufficient" class="warning">
          依据不足 · {{ turn.evidenceNotice || '现有资料无法充分支持回答，请核对课件或咨询教师。' }}
        </p>
        <template v-for="(source, index) in turn.citations" :key="index">
          <blockquote v-if="source.sourceType === 'KB_CHUNK'">
            {{ source.materialName || '教学资料' }} {{ source.sourceLocator }}
            <div>{{ source.snippet }}</div>
          </blockquote>
          <blockquote v-else-if="source.sourceType === 'LESSON_BLOCK'">课件 · {{ source.blockTitle }}</blockquote>
        </template>
        <button v-if="turn.answer && turn !== streaming" type="button" :disabled="pending"
          @click="emit('read', turn)">朗读此回答</button>
      </article>
    </div>
    <div class="row">
      <button v-for="(label, key) in shortcuts" :key="key" type="button" :disabled="pending"
        :aria-pressed="mode === key" @click="ask(key)">{{ label }}</button>
    </div>
    <form @submit.prevent="ask(mode)">
      <label for="student-qa-input">{{ mode === 'FOLLOW_UP' ? '继续追问' : '输入问题' }}</label>
      <textarea id="student-qa-input" ref="input" v-model="question" rows="2" required
        placeholder="直接输入疑问，或点击下方麦克风提问…"
        :readonly="listening || recording || uploading" @input="voice = false" />
      <div class="row">
        <button v-if="hasMicRecorder && asrStatus?.configured" type="button"
          :disabled="busy || uploading || listening || !!streaming" @click="toggleMicRecord">
          {{ recording ? '停止并转写' : '麦克风录音' }}
        </button>
        <button v-if="Recognition" type="button"
          :disabled="busy || uploading || recording || !!streaming" @click="dictate">
          {{ listening ? '结束听写' : '语音提问' }}
        </button>
        <button type="submit" class="primary" :disabled="pending || !question.trim()">发送提问</button>
      </div>
      <details :open="(!Recognition && !(hasMicRecorder && asrStatus?.configured)) || !!warning">
        <summary>上传音频转文字</summary>
        <label for="qa-audio">{{ asrStatus?.configured ? '选择音频文件并由云端语音服务转写' : (asrStatus?.statusMessage || '需配置云端 ASR 后可上传音频转写') }}</label>
        <input id="qa-audio" type="file" accept="audio/*" :disabled="pending" @change="transcribe">
      </details>
      <p v-if="recording" role="status">正在录音，请讲话后点击「停止并转写」…</p>
      <p v-if="uploading" role="status">正在转写语音…</p>
      <p v-if="warning" role="alert">{{ warning }}</p>
    </form>

    <section v-if="extra">
      <h3>{{ extra.title }}</h3>
      <p v-if="extra.prerequisiteNote"><b>前置知识</b>　<span v-html="renderInlineMarkdown(extra.prerequisiteNote)" /></p>
      <div class="md-prose" @click="copyCode" v-html="renderMarkdown(extra.explanationMarkdown)" />
      <div v-if="extra.concreteExample" class="example-box">
        <b>案例拆解</b>
        <div class="md-prose" @click="copyCode" v-html="renderMarkdown(extra.concreteExample)" />
      </div>
      <p v-if="extra.guardReached" class="warning">本轮补讲到这里。请记下还不清楚的地方，先继续主线，稍后再复习。</p>
      <fieldset v-else-if="extra.miniQuiz" :disabled="pending">
        <legend v-html="renderInlineMarkdown(extra.miniQuiz.question)" />
        <label v-for="option in extra.miniQuiz.options" :key="option.key">
          <input v-model="selected" name="mini" type="radio" :value="option.key">
          <span>{{ option.key }} · <span v-html="renderInlineMarkdown(option.text)" /></span>
        </label>
        <button :disabled="!selected" @click="emit('submit-quiz', {
          quizId: extra.miniQuiz.quizId, blockId: anchor.blockId, selectedKey: selected,
        })">提交小测</button>
      </fieldset>
    </section>
    <p v-if="feedback" role="status">
      选择 {{ feedback.selectedKey }}，{{ feedback.correct ? '回答正确' : '回答有误，正确答案为 ' + feedback.correctKey }}。
      <span v-html="renderInlineMarkdown(feedback.explanation)" />
    </p>
    <section v-if="anchor">
      <div v-if="['ANSWERING','SUPPLEMENTING'].includes(phase) && !streaming && !extra?.guardReached" class="row">
        <button v-for="(label, key) in signals" :key="key" :disabled="pending"
          @click="emit('understand', key)">{{ label }}</button>
      </div>
      <p v-if="session.resumeBridgeText">{{ session.resumeBridgeText }}</p>
      <button class="primary resume" :disabled="pending" @click="emit('resume')">精准续接原进度</button>
    </section>
  </aside>
</template>

<style scoped>
aside { padding: 16px; font-size: .9rem; line-height: 1.65; }
header, .row, .stream-row { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 6px; }
.row button { flex: auto; font-size: .85rem; }
.history { max-height: 44dvh; min-height: 140px; overflow: auto; margin-block: 12px; }
.history :deep(pre) { overflow: auto; }
.qa-answer :deep(.katex-display), .md-prose :deep(.katex-display) { overflow-x: auto; overflow-y: hidden; margin: 10px 0; padding: 4px 0; }
article { margin-bottom: 12px; }
.question, .anchor, .warning, .example-box { padding: 10px; border-radius: 10px; background: var(--accent-soft); }
.example-box { margin-top: 8px; }
.warning { background: var(--status-warning-soft); color: var(--status-warning); }
.latency { display: block; color: var(--text-secondary); font-size: .78rem; margin: 4px 0; }
.stop-btn { padding: 4px 10px; font-size: .8rem; color: var(--status-danger); border-color: var(--status-danger); }
blockquote { margin: 8px 0; padding-inline: 10px; border-inline-start: 3px solid var(--border-strong); }
blockquote, details { color: var(--text-secondary); font-size: .82rem; }
summary { cursor: pointer; }
form, section { margin-top: 14px; padding-top: 12px; border-top: 1px solid var(--border-subtle); }
textarea, .resume { width: 100%; margin-block: 8px; }
input { max-width: 100%; }
.stream { color: var(--accent); }
@media (prefers-reduced-motion: no-preference) {
  .stream { animation: pulse .8s infinite alternate; }
  @keyframes pulse { to { opacity: .55; } }
}
</style>
