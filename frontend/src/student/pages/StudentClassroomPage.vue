<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { getStudentId } from '../api/studentApi'
import { navigateToStudentCatalog, navigateToTeacher } from '../kernel/studentRouter'
import { useStudentSession } from '../composables/useStudentSession'
import KnowledgeDirectoryPanel from '../components/KnowledgeDirectoryPanel.vue'
import StudentSlideStage from '../components/StudentSlideStage.vue'
import LecturePlayerBar from '../components/LecturePlayerBar.vue'
import RealtimeQaDrawer from '../components/RealtimeQaDrawer.vue'

const props = defineProps({
  publicationId: { type: String, required: true },
  embedded: Boolean, fanyaUserId: String, fanyaCourseId: String,
})
const classroom = useStudentSession()
const { course, session, script, state, effectiveState, bookmark, loading, error, player, playing,
  lectureIntent, localPaused, turns, streamingTurn, speakAnswers, assessing, quizFeedback } = classroom
const segment = computed(() => script.value?.segments[bookmark.value?.segmentIndex])
const locked = computed(() => busy.value || !!session.value?.resumeAnchor)
const tabs = { lecture: '课件讲授', qa: '实时答疑', directory: '知识点进度' }
const tab = ref('lecture')
const drawer = ref(null)
const busy = ref(false)
const exercise = ref(null)
const mini = ref(null)
let revision = 0
let previousTitle

async function load() {
  const token = ++revision
  busy.value = false
  exercise.value = mini.value = null
  try {
    const saved = await classroom.loadCourseAndSession(props.publicationId)
    if (!saved || token !== revision) return
    tab.value = saved.resumeAnchor ? 'qa' : 'lecture'
    document.title = saved.courseTitle + ' · Teacher-AI'
  } catch (cause) {
    if (token === revision) error.value = cause
  }
}
function syncStudent(event) {
  if (!event.key || event.key === 'studentId') void load()
}
function handleOnline() {
  if (error.value) void load()
}
function handlePageHide() {
  player.stop()
  classroom.flushProgress()
}
onMounted(() => {
  previousTitle = document.title
  void load()
  window.addEventListener('online', handleOnline)
  window.addEventListener('storage', syncStudent)
  window.addEventListener('pagehide', handlePageHide)
})
watch(() => [props.publicationId, props.embedded, props.fanyaUserId, props.fanyaCourseId], load)
onUnmounted(() => {
  revision++
  window.removeEventListener('online', handleOnline)
  window.removeEventListener('storage', syncStudent)
  window.removeEventListener('pagehide', handlePageHide)
  document.title = previousTitle
})

async function run(action, ...args) {
  const token = revision
  error.value = null
  try {
    const result = await action(...args)
    if (token === revision) return result
  } catch (cause) {
    if (token === revision) error.value = cause
  }
}
function select(index) {
  tab.value = 'lecture'
  void run(classroom.jumpToSegment, index)
}
function pause() {
  if (playing.value || lectureIntent.value || player.active.value) void run(classroom.pause)
  else player.pause()
}
function interrupt() {
  pause()
  tab.value = 'qa'
  nextTick(() => drawer.value?.focus())
}
async function read(turn) {
  const token = revision
  if ((playing.value || lectureIntent.value || player.active.value) && !await run(classroom.pause)) return
  if (token === revision) {
    const body = turn.speechText || turn.answer
    const text = [turn.evidenceInsufficient && (turn.evidenceNotice || '依据不足'), body].filter(Boolean)
    void run(player.speakOneShot, text.join('。'), bookmark.value.playbackRate)
  }
}
async function ask(text, options = {}) {
  const token = revision
  busy.value = true
  mini.value = null
  try {
    const result = await classroom.interruptWithQuestion(text, options)
    if (token === revision && result) options.onSuccess?.()
  } catch (cause) {
    if (token === revision) {
      error.value = cause
      options.onError?.(cause)
    }
  } finally {
    if (token === revision) busy.value = false
  }
}
function cancelQa() {
  classroom.cancelStream()
  busy.value = false
}
async function submit({ quizId, blockId, selectedKey }) {
  if (busy.value) return
  const token = revision
  busy.value = true
  const target = quizId ? mini : exercise
  target.value = null
  try {
    // Block 8 accepts ordinary exercises only during playback or pause.
    if (!quizId && state.value !== 'PAUSED' && !await run(classroom.pause)) return
    if (token !== revision) return
    const saved = await run(classroom.submitQuizAnswer, quizId || blockId, blockId, selectedKey)
    if (saved) target.value = { ...quizFeedback.value, blockId }
  } finally {
    if (token === revision) busy.value = false
  }
}
function understand(signal) {
  mini.value = null
  void run(classroom.submitUnderstanding, signal)
}
watch(() => session.value?.resumeAnchor, (anchor, previous) => {
  if (previous && !anchor && state.value === 'PLAYING') {
    tab.value = 'lecture'
    mini.value = null
  }
})
function resume() {
  void run(classroom.resumeLecture)
}
</script>

<template>
  <div class="classroom">
    <header v-if="embedded" class="compact">
      泛雅 · {{ fanyaCourseId }}　<strong>{{ course?.publication.courseTitle }}</strong>
      <small>{{ fanyaUserId || session?.studentId }}</small>
    </header>
    <header v-else>
      <button @click="navigateToStudentCatalog">返回选课列表</button>
      <h1 v-if="course">{{ course.publication.courseTitle }} · v{{ course.publication.versionNo }}</h1>
      <small>{{ session?.studentId || getStudentId() }}</small>
      <span v-if="session" class="badge">{{ effectiveState.label }}</span>
      <button @click="navigateToTeacher">进入教师端</button>
    </header>
    <p v-if="error" role="alert">{{ error.userMessage || error.message }} <button @click="load">重新加载</button></p>
    <p v-if="loading" role="status">正在恢复学习进度…</p>
    <template v-if="course && session && segment">
      <nav class="tabs" aria-label="课堂视图">
        <button v-for="(label, key) in tabs" :key="key" :aria-pressed="tab === key" @click="tab = key">
          {{ label }}
        </button>
      </nav>
      <main>
        <KnowledgeDirectoryPanel class="pane" :class="{ active: tab === 'directory' }"
          :segments="script.segments" :session="session" :index="bookmark.segmentIndex" :locked="locked"
          @select-segment="select" />
        <div class="pane lecture" :class="{ active: tab === 'lecture' }">
          <StudentSlideStage :publication="course.publication" :snapshot="course.snapshot"
            :segments="script.segments" :segment="segment" :feedback="exercise" :locked="locked"
            @select-segment="select" @submit-exercise="submit" />
          <LecturePlayerBar :segment="segment" :bookmark="bookmark" :total="script.segments.length"
            :state="state" :playing="playing" :player="player" :locked="locked" :local-paused="localPaused"
            :effective-state="effectiveState"
            @prev="run(classroom.prevSegment)" @next="run(classroom.nextSegment)"
            @toggle="run(classroom.togglePlay)" @replay="run(classroom.replaySegment)"
            @rate="run(classroom.setRate, $event)" @interrupt="interrupt" />
        </div>
        <RealtimeQaDrawer ref="drawer" class="pane" :class="{ active: tab === 'qa' }"
          :reading="player.sourceKind.value === 'qa' && player.active.value"
          :effective-state="effectiveState" :player-state="player.playerState.value"
          :source-kind="player.sourceKind.value" :local-paused="localPaused"
          :session="session" :segments="script.segments" :turns="turns" :streaming="streamingTurn"
          :assessing="assessing" :busy="busy" :feedback="mini" v-model:speak-answers="speakAnswers"
          @pause="pause" @read="read" @ask="ask" @cancel-stream="cancelQa" @submit-quiz="submit" @understand="understand" @resume="resume" />
      </main>
    </template>
  </div>
</template>

<style scoped>
.classroom { container-type: inline-size; display: flex; flex-direction: column; height: 100dvh; background: var(--bg-canvas); color: var(--text-primary); font-family: var(--font-sans); overflow: auto; overflow-wrap: anywhere; }
header { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; padding: 12px 18px; border-bottom: 1px solid var(--border-subtle); background: var(--bg-surface); }
h1 { font-size: 1.1rem; margin: 0 auto 0 0; }
.compact { padding: 6px 10px; font-size: .85rem; }
.classroom > p { padding-inline: 16px; }
main { display: grid; flex: 1; min-height: min(360px, 75dvh); grid-template-columns: clamp(230px, 20%, 320px) minmax(0, 1fr) clamp(320px, 29%, 460px); grid-template-rows: minmax(0, 1fr); gap: 1px; background: var(--border-subtle); }
.pane { overflow: auto; min-width: 0; background: var(--bg-surface); }
.lecture { display: grid; grid-template-rows: minmax(150px, 1fr) auto; grid-template-columns: minmax(0, 1fr); }
.tabs { display: none; }
.classroom :deep(:where(button, select, textarea)) { min-block-size: 36px; font: inherit; padding: 6px 10px; border: 1px solid var(--border-subtle); border-radius: 9px; background: var(--bg-surface); color: var(--text-primary); }
.classroom :deep(button:enabled), .classroom :deep(select:enabled) { cursor: pointer; }
.classroom :deep(button:disabled) { opacity: .65; }
.classroom :deep(:where(button:hover:enabled, [aria-pressed="true"], .badge)) { background: var(--accent-soft); color: var(--accent); }
.classroom :deep(.badge) { border-radius: 16px; padding: 3px 8px; font-size: .8rem; }
.classroom :deep(button.primary) { background: var(--accent); color: var(--accent-contrast); }
.classroom :deep(fieldset) { min-width: 0; border: 1px solid var(--border-subtle); border-radius: 10px; }
.classroom :deep(label) { display: flex; gap: 6px; align-items: center; min-block-size: 36px; }
.classroom :deep(input) { accent-color: var(--accent); }
.classroom :deep([role="alert"]) { color: var(--status-danger); }
@container (max-width: 1040px) {
  .tabs { display: flex; padding: 6px; gap: 4px; }
  .tabs button { flex: 1; padding-inline: 2px; font-size: .88rem; }
  main { grid-template-columns: minmax(0, 1fr); }
  .pane:not(.active) { display: none; }
  header { padding: 6px; gap: 6px; font-size: .82rem; }
  h1 { order: 1; width: 100%; font-size: 1rem; }
}
@media (pointer: coarse) {
  .classroom :deep(:is(button, select, textarea, label, summary, input[type="file"])) { min-block-size: 44px; }
}
</style>

