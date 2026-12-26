<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { getStudentId, setStudentId, studentCourseApi, learningApi } from '../api/studentApi'
import { isDemoAuthAllowed } from '../../api/authContext'
import { navigateToCourse, navigateToTeacher } from '../kernel/studentRouter'
import { useTheme } from '../../composables/useTheme'

const { theme, toggleTheme } = useTheme()
const demoAuthAllowed = isDemoAuthAllowed()

const identity = ref(getStudentId())
const draft = ref(identity.value)
const subject = ref('')
const query = ref('')
const courses = ref([])
const sessions = ref(new Map())
const busy = ref(false)
const error = ref('')
const subjects = computed(() => [...new Set(courses.value.map(c => c.subject).filter(Boolean))])
const filtered = computed(() => courses.value.filter(c =>
  (!subject.value || c.subject === subject.value) &&
  [c.courseTitle, c.subject, c.description].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())
).map(course => ({ course, record: sessions.value.get(course.publicationId) })))

let revision = 0
async function refresh() {
  const token = ++revision
  identity.value = draft.value = getStudentId()
  sessions.value.clear()
  error.value = ''
  busy.value = true
  try {
    const [list, records] = await Promise.all([studentCourseApi.list(), learningApi.listSessions()])
    if (token !== revision) return
    courses.value = list
    const published = new Map(list.map(item => [item.publicationId, item]))
    for (const record of records) {
      const course = published.get(record.publicationId)
      if (!course || course.versionId !== record.versionId || course.activeScriptId !== record.scriptId) continue
      const previous = sessions.value.get(record.publicationId)
      if (!previous || Date.parse(record.updatedAt) > Date.parse(previous.updatedAt)) {
        sessions.value.set(record.publicationId, record)
      }
    }
  } catch (cause) {
    if (token === revision) error.value = cause.userMessage || cause.message
  } finally {
    if (token === revision) busy.value = false
  }
}

function changeStudent(id) {
  try {
    setStudentId(id)
    void refresh()
  } catch (cause) {
    error.value = '无法保存学号，请检查浏览器存储设置。' + cause.message
  }
}

async function restart(id) {
  const token = revision
  busy.value = true
  try {
    await learningApi.startOrResume(id, true)
    if (token === revision) navigateToCourse(id)
  } catch (cause) {
    if (token === revision) error.value = cause.userMessage || cause.message
  } finally {
    if (token === revision) busy.value = false
  }
}

function syncIdentity(event) {
  if (!event.key || event.key === 'studentId') void refresh()
}
function courseStatus(record) {
  if (!record) return { label: '未开始', cta: '开始学习', tone: 'idle' }
  if (record.state === 'COMPLETED' || record.progressPercent >= 100) {
    return { label: '已完成', cta: '复习课程', tone: 'done' }
  }
  return { label: '学习中', cta: '继续学习', tone: 'active' }
}

onMounted(() => {
  void refresh()
  window.addEventListener('storage', syncIdentity)
})
onUnmounted(() => {
  revision++
  window.removeEventListener('storage', syncIdentity)
})
</script>

<template>
  <div class="catalog">
    <header>
      <h1>Teacher-AI · 学生智课学习空间</h1>
      <form v-if="demoAuthAllowed" @submit.prevent="changeStudent(draft)">
        <label for="student-id">当前账号 · {{ identity || '未配置' }}</label>
        <input id="student-id" v-model.trim="draft" placeholder="输入学号切换账号" required>
        <button type="submit" :disabled="busy || !draft">切换账号</button>
      </form>
      <span v-else class="identity-pill">正式身份认证模式</span>
      <button type="button" @click="toggleTheme">{{ theme === 'dark' ? '浅色模式' : '深色模式' }}</button>
      <button type="button" @click="navigateToTeacher">返回教师备课工作台</button>
    </header>
    <main>
      <h2>我的课程</h2>
      <nav aria-label="筛选课程">
        <button v-for="name in ['', ...subjects]" :key="name" type="button" :aria-pressed="subject === name"
          @click="subject = name">{{ name || '全部学科' }}</button>
        <label for="course-search">搜索</label>
        <input id="course-search" v-model="query" type="search" placeholder="课程名称、学科或关键词">
      </nav>
      <p v-if="error" role="alert">{{ error }} <button type="button" @click="refresh">重试</button></p>
      <p v-else-if="busy" role="status">正在加载学习记录…</p>
      <p v-else-if="!courses.length">暂无可学课程，请教师先在备课端发布课程。</p>
      <p v-else-if="!filtered.length">未找到匹配课程，请调整学科或关键词。</p>
      <div v-else class="grid">
        <article v-for="{ course, record } in filtered" :key="course.publicationId">
          <div>
            <div class="meta-row">
              <small>{{ course.subject }} · v{{ course.versionNo }}</small>
              <small class="status-pill" :data-tone="courseStatus(record).tone">{{ courseStatus(record).label }}</small>
            </div>
            <h3>{{ course.courseTitle }}</h3>
            {{ course.segmentCount }} 段讲授 · 预计 {{ course.estimatedMinutes }} 分钟
            <p v-if="course.allowCodeSandbox"><small>含 Python 互动实验</small></p>
          </div>
          <div>
            <template v-if="record">
              <p>上次学到 · 第 {{ (record.currentBookmark?.segmentIndex ?? 0) + 1 }} 节 {{ record.currentBookmark?.knowledgePoint || '课程开头' }}</p>
              <progress :aria-label="course.courseTitle + '进度'" :value="record.progressPercent" max="100" />
              {{ record.progressPercent }}%（已完播 {{ record.completedSegmentIds?.length || 0 }}/{{ record.totalSegments || course.segmentCount }} 段）
            </template>
            <footer>
              <button class="primary" :disabled="busy" @click="navigateToCourse(course.publicationId)">
                {{ courseStatus(record).cta }}
              </button>
              <button v-if="record" :disabled="busy" @click="restart(course.publicationId)">重新开始</button>
            </footer>
          </div>
        </article>
      </div>
    </main>
  </div>
</template>

<style scoped>
.catalog { height: 100dvh; overflow: auto; container-type: inline-size; background: var(--bg-canvas); overflow-wrap: anywhere; }
header, nav, form, footer { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
header { padding: 16px 4%; background: var(--bg-surface); border-bottom: 1px solid var(--border-subtle); }
h1 { font-size: 1.15rem; margin-inline-end: auto; }
main { max-width: 1200px; margin: auto; padding: 3%; }
h2, h3 { font-family: var(--font-serif); }
h2 { font-size: 2rem; }
h3 { font-size: 1.4rem; margin: 18px 0 10px; }
button, input { min-block-size: 36px; max-width: 100%; padding: 6px 12px; border: 1px solid var(--border-subtle); border-radius: 9px; background: var(--bg-surface); color: var(--text-primary); }
button:enabled { cursor: pointer; }
button:disabled { opacity: .6; cursor: not-allowed; }
button[aria-pressed="true"], button:hover:enabled, small { color: var(--accent); background: var(--accent-soft); }
.meta-row { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 6px; }
.status-pill[data-tone="done"] { background: #e8f5e9; color: #1b5e20; }
.status-pill[data-tone="idle"] { background: var(--bg-subtle); color: var(--text-secondary); }
small { border-radius: 16px; padding: 4px 10px; }
button.primary { background: var(--accent); color: var(--accent-contrast); }
nav label { margin-inline-start: auto; }
.grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 320px), 1fr)); gap: 20px; margin-top: 24px; }
article { padding: 24px; background: var(--bg-surface); border: 1px solid var(--border-subtle); border-radius: 16px; display: flex; flex-direction: column; justify-content: space-between; gap: 16px; }
progress { width: 75%; accent-color: var(--accent); }
footer { margin-top: 14px; }
[role="alert"] { color: var(--status-danger); }
@container (max-width: 630px) {
  form label, nav label { width: 100%; }
  article { padding: 16px; }
}
@media (pointer: coarse) { button, input { min-block-size: 44px; } }
</style>
