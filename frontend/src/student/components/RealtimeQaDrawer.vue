<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { studentHttp } from '../api/studentApi'
import { describeLearningState } from '../kernel/narrationEngine'
import { renderMarkdown } from '../../utils/markdown'

const props = defineProps({
  session: Object, segments: Array, turns: Array, streaming: Object,
  assessing: Boolean, busy: Boolean, feedback: Object, speakAnswers: Boolean, reading: Boolean,
})
const emit = defineEmits(['ask', 'read', 'update:speakAnswers', 'understand', 'submit-quiz', 'resume', 'pause'])
const anchor = computed(() => props.session.resumeAnchor)
const extra = computed(() => props.session.activeSupplement)
const phase = computed(() => props.assessing ? 'ASSESSING' : props.session.state)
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
const uploading = ref(false)
const warning = ref('')
const Recognition = globalThis.SpeechRecognition || globalThis.webkitSpeechRecognition
let recognition
const upload = new AbortController()
const pending = computed(() => props.busy || !!props.streaming || props.assessing || uploading.value || listening.value)
watch(extra, () => { selected.value = '' })
watch(() => [props.streaming?.answer, props.turns.length], async () => {
  await nextTick()
  if (history.value) history.value.scrollTop = history.value.scrollHeight
}, { immediate: true })

function focus() {
  input.value?.focus()
}
defineExpose({ focus })
function ask(kind) {
  if (pending.value) return
  if (kind === 'FOLLOW_UP' && !question.value.trim()) {
    mode.value = kind
    focus()
    return
  }
  const text = question.value.trim() || shortcuts[kind]
  if (!text) return
  emit('ask', text, { mode: kind, inputType: voice.value ? 'VOICE_TRANSCRIPT' : 'TEXT' })
  question.value = ''
  mode.value = 'QUESTION'
  voice.value = false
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
    recognition.onerror = event => { warning.value = '语音识别失败（' + event.error + '），请上传音频或输入文字。' }
    recognition.onend = () => { listening.value = false }
    recognition.start()
    listening.value = true
  } catch {
    warning.value = '无法启动麦克风，请检查权限或上传音频。'
  }
}

async function transcribe(event) {
  const file = event.target.files[0]
  if (!file) return
  event.target.value = ''
  emit('pause')
  warning.value = ''
  uploading.value = true
  const form = new FormData()
  form.append('audio', file)
  try {
    const result = await studentHttp.post('/audio/transcribe', form, { signal: upload.signal })
    if (!result?.text?.trim()) throw new Error('未识别到语音，请重试。')
    question.value += result.text
    voice.value = true
  } catch (cause) {
    warning.value = cause.userMessage || cause.message
  } finally {
    uploading.value = false
  }
}
onBeforeUnmount(() => {
  recognition?.abort()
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
      <b>{{ describeLearningState(phase).label }}</b>
      <div>已锁定 · 第 {{ anchor.segmentIndex + 1 }} 节
        {{ segments[anchor.segmentIndex]?.title || anchor.knowledgePoint }} · 第 {{ anchor.sentenceIndex + 1 }} 句</div>
    </section>
    <div ref="history" class="history" role="log" aria-label="答疑历史">
      <p v-if="!messages.length">随时提问，讲授会停在当前句。</p>
      <article v-for="turn in messages" :key="turn.turnId">
        <p class="question">{{ turn.question }}</p>
        <div v-html="renderMarkdown(turn.answer)" />
        <small v-if="turn === streaming" class="stream">正在回答…</small>
        <p v-if="turn.evidenceInsufficient" class="warning">
          依据不足 · {{ turn.evidenceNotice || '现有资料无法充分支持回答，请核对课件或咨询教师。' }}
        </p>
        <template v-for="(source, index) in turn.citations" :key="index">
          <blockquote v-if="source.sourceType === 'KB_CHUNK'">
            {{ source.materialName || source.materialId }} {{ source.sourceLocator }}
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
        :readonly="listening || uploading" @input="voice = false" />
      <div class="row">
        <button v-if="Recognition" type="button" :disabled="busy || uploading || !!streaming" @click="dictate">
          {{ listening ? '结束录音' : '语音提问' }}
        </button>
        <button type="submit" class="primary" :disabled="pending || !question.trim()">发送提问</button>
      </div>
      <details :open="!Recognition || !!warning">
        <summary>{{ Recognition ? '上传音频转文字' : '浏览器不支持语音识别，可上传音频转文字' }}</summary>
        <label for="qa-audio">选择音频后将上传至服务端转写</label>
        <input id="qa-audio" type="file" accept="audio/*" :disabled="pending" @change="transcribe">
      </details>
      <p v-if="uploading" role="status">正在转写…</p>
      <p v-if="warning" role="alert">{{ warning }}</p>
    </form>

    <section v-if="extra">
      <h3>{{ extra.title }}</h3>
      <p v-if="extra.prerequisiteNote"><b>前置知识</b>　{{ extra.prerequisiteNote }}</p>
      <div v-html="renderMarkdown(extra.explanationMarkdown)" />
      <p v-if="extra.concreteExample"><b>案例拆解</b>　{{ extra.concreteExample }}</p>
      <p v-if="extra.guardReached" class="warning">本轮补讲到这里。请记下还不清楚的地方，先继续主线，稍后再复习。</p>
      <fieldset v-else-if="extra.miniQuiz" :disabled="pending">
        <legend>{{ extra.miniQuiz.question }}</legend>
        <label v-for="option in extra.miniQuiz.options" :key="option.key">
          <input v-model="selected" name="mini" type="radio" :value="option.key">
          {{ option.key }} · {{ option.text }}
        </label>
        <button :disabled="!selected" @click="emit('submit-quiz', {
          quizId: extra.miniQuiz.quizId, blockId: anchor.blockId, selectedKey: selected,
        })">提交小测</button>
      </fieldset>
    </section>
    <p v-if="feedback" role="status">
      选择 {{ feedback.selectedKey }}，{{ feedback.correct ? '回答正确' : '回答有误，正确答案为 ' + feedback.correctKey }}。
      {{ feedback.explanation }}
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
aside { padding: 16px; font-size: .9rem; line-height: 1.6; }
header, .row { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 6px; }
.row button { flex: auto; font-size: .85rem; }
.history { max-height: 38dvh; overflow: auto; margin-block: 12px; }
.history :deep(pre) { overflow: auto; }
article { margin-bottom: 12px; }
.question, .anchor, .warning { padding: 10px; border-radius: 10px; background: var(--accent-soft); }
.warning { background: var(--status-warning-soft); color: var(--status-warning); }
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
