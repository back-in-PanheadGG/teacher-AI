<template>
  <section class="publish-view" aria-label="讲授脚本与智课发布" :aria-busy="!!busy">
    <header>
      <div class="row">
        <h3>讲授脚本与智课发布</h3>
        <el-tag>锁定版本 v{{ snapshot.versionNo }}</el-tag>
        <el-tag v-if="script" :type="dirty ? 'warning' : 'info'">
          {{ dirty ? '有未保存修改' : script.status === 'APPROVED' ? '已定稿' : '草稿' }}
        </el-tag>
      </div>
      <p>发布将锁定此不可变版本，后续修改课件生成新版本不会覆盖已发布课程与学生历史记录。</p>
      <p v-if="script?.timeAllocation?.summary" class="time-plan">{{ script.timeAllocation.summary }}</p>
      <p v-if="live" class="warning">
        再次发布会更新本版本的在线课程。{{ live.activeScriptId === script?.scriptId
          ? '该脚本已发布锁定，修改讲授段落保存时将自动克隆为新草稿，不会影响正在听课的学生。' : '' }}
      </p>
      <p v-if="loadFailed" role="alert">加载失败，请重试。 <el-button @click="load">重试</el-button></p>
      <div class="row">
        <el-button :disabled="locked" :loading="busy === 'generate'" @click="generate">
          {{ script ? '重新生成' : '生成' }} AI 讲授脚本
        </el-button>
        <el-button :disabled="locked || !script" :loading="busy === 'DRAFT'" @click="save('DRAFT')">保存脚本草稿</el-button>
        <el-button type="primary" plain :disabled="locked || !script" :loading="busy === 'APPROVED'"
          @click="save('APPROVED')">确认定稿</el-button>
      </div>
      <div class="field"><span class="field-label">课程展示标题</span><el-input v-model="courseTitle" :disabled="locked" aria-label="课程展示标题" /></div>
      <div class="field"><span class="field-label">课程简介</span><el-input v-model="description" type="textarea" :disabled="locked" aria-label="课程简介" /></div>
      <div class="row">
        <el-button type="primary" :disabled="locked || !script || dirty" :loading="busy === 'publish'"
          @click="publish">发布为学生智课</el-button>
        <span v-if="dirty">请先保存脚本或确认定稿，切换版本或离开工作台会丢失未保存的修改。</span>
      </div>
    </header>

    <h3>讲授分段 · {{ script?.segments.length || 0 }}</h3>
    <p v-if="!script">{{ busy === 'load' ? '正在加载…' : '生成脚本后，可逐段编辑和试听。' }}</p>
    <article v-for="(segment, index) in script?.segments" :key="segment.segmentId">
      <div class="row">
        <strong>第 {{ index + 1 }} 段</strong>
        <el-tag>{{ roles[segment.role] }}</el-tag>
        <el-tag v-if="segment.citedChunkIds?.length" type="success">已引用 {{ segment.citedChunkIds.length }} 条资料</el-tag>
      </div>
      <div class="fields">
        <div class="field"><span class="field-label">角色</span>
          <el-select v-model="segment.role" aria-label="角色" :disabled="locked">
            <el-option v-for="(label, value) in roles" :key="value" :value="value" :label="label" />
          </el-select>
        </div>
        <div class="field"><span class="field-label">知识点</span><el-input v-model="segment.knowledgePoint" aria-label="知识点" :disabled="locked" /></div>
      </div>
      <div class="field"><span class="field-label">标题</span><el-input v-model="segment.title" aria-label="标题" :disabled="locked" /></div>
      <div class="field"><span class="field-label">讲授词</span><el-input v-model="segment.spokenText" aria-label="讲授词" type="textarea"
        :autosize="{ minRows: 3, maxRows: 12 }" :disabled="locked" /></div>
      <div class="field"><span class="field-label">互动提问</span><el-input v-model="segment.interactivePrompt" aria-label="互动提问" :disabled="locked" /></div>
      <div class="row">
        <el-button :disabled="!segment.spokenText?.trim() || locked" @click="preview(segment)">
          {{ playing && previewId === segment.segmentId ? '停止试听' : '试听语音' }}
        </el-button>
        <span v-if="previewId === segment.segmentId" role="status">{{ ttsNotice }}</span>
      </div>
    </article>

    <h3>已发布版本 · {{ publications.length }}</h3>
    <p v-if="!publications.length && !locked">本项目暂无发布记录。</p>
    <article v-for="item in publications" :key="item.publicationId">
      <strong>{{ item.courseTitle }}</strong>
      <div class="row">
        <el-tag :type="item.status === 'PUBLISHED' ? 'success' : 'info'">
          {{ statuses[item.status] || item.status }}
        </el-tag>
        <el-tag>锁定 v{{ item.versionNo }}</el-tag>
        <el-tag type="info">代码沙箱{{ item.allowCodeSandbox ? '开放' : '关闭' }}</el-tag>
      </div>
      <div v-if="item.status === 'PUBLISHED'" class="row">
        <el-button @click="navigateToCourse(item.publicationId)">打开学生端听课</el-button>
        <el-button @click="copyLink(item.publicationId)">复制泛雅嵌入链接</el-button>
        <el-button type="danger" plain :disabled="locked" @click="archive(item)">下线归档</el-button>
      </div>
    </article>
    <div v-if="manualLink" class="field"><span class="field-label">请手动复制泛雅嵌入链接</span>
      <el-input :model-value="manualLink" aria-label="泛雅嵌入链接" readonly @focus="$event.target.select()" />
    </div>
  </section>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { teacherLectureApi } from '../../student/api/studentApi'
import { useNarrationPlayer } from '../../student/composables/useNarrationPlayer'
import { buildFanyaEmbedUrl, navigateToCourse } from '../../student/kernel/studentRouter'

const props = defineProps({
  projectId: { type: String, required: true },
  snapshot: { type: Object, required: true },
  subject: { type: String, default: '' },
  active: { type: Boolean, default: true },
})
const roles = {
  OPENING: '开场白', EXPLANATION: '知识点讲解', EXAMPLE: '案例',
  TRANSITION: '过渡语', INTERACTIVE_QUESTION: '互动提问', SUMMARY: '总结',
}
const statuses = { PUBLISHED: '已发布', ARCHIVED: '已归档', DRAFT: '草稿' }
const script = ref(null)
const publications = ref([])
const live = computed(() => publications.value.find(item =>
  item.versionId === props.snapshot.versionId && item.status === 'PUBLISHED'))
const courseTitle = ref('')
const description = ref('')
const manualLink = ref('')
const busy = ref('')
const loadFailed = ref(false)
const locked = computed(() => !!busy.value || loadFailed.value)
const dirty = ref(false)
watch(script, () => { dirty.value = true }, { deep: true, flush: 'sync' })

const previewId = ref('')
const { configure, speakOneShot, stop, playing, ttsNotice } = useNarrationPlayer()
watch(() => props.active, active => { if (!active && playing.value) stop() })
async function preview(segment) {
  if (playing.value && previewId.value === segment.segmentId) return stop()
  previewId.value = segment.segmentId
  try {
    await speakOneShot(segment.spokenText)
  } catch (error) {
    console.warn('试听失败', error)
    ElMessage.error('试听失败，请检查语音设置')
  }
}

function setScript(next) {
  script.value = next
  dirty.value = false
  previewId.value = ''
}

async function run(action, operation) {
  if (busy.value) return
  busy.value = action
  if (playing.value) stop()
  try {
    await operation()
  } catch (error) {
    if (action === 'load') loadFailed.value = true
    console.warn('讲授脚本与智课发布操作失败', action, error)
  } finally {
    busy.value = ''
  }
}

function load() {
  return run('load', async () => {
    const [scripts, records] = await Promise.all([
      teacherLectureApi.listScripts(props.projectId, props.snapshot.versionId),
      teacherLectureApi.listPublications(props.projectId),
    ])
    publications.value = records
    setScript(scripts[0] || null)
    courseTitle.value = live.value?.courseTitle || props.snapshot.title || script.value?.courseTitle || ''
    description.value = live.value?.description || ''
    loadFailed.value = false
  })
}
onMounted(() => {
  void load()
  void configure(null)
})

function generate() {
  if (dirty.value && !window.confirm('重新生成会丢弃未保存的编辑，继续吗？')) return
  return run('generate', async () => {
    setScript(await teacherLectureApi.generateScript(props.projectId, props.snapshot.versionId))
  })
}

function save(status) {
  if (script.value.segments.some(segment => !segment.spokenText?.trim())) {
    return ElMessage.warning('请填写每一段的讲授词')
  }
  return run(status, async () => {
    const segments = script.value.segments.map(segment => ({
      segmentId: segment.segmentId, blockId: segment.blockId, knowledgePoint: segment.knowledgePoint,
      role: segment.role, title: segment.title, spokenText: segment.spokenText,
      interactivePrompt: segment.interactivePrompt, focusCodeLines: segment.focusCodeLines,
      citedChunkIds: segment.citedChunkIds,
    }))
    setScript(await teacherLectureApi.updateScript(script.value.scriptId, {
      title: script.value.courseTitle, status, segments,
    }))
    ElMessage.success(status === 'APPROVED' ? '脚本已定稿' : '草稿已保存')
  })
}

function replaceRecord(record) {
  publications.value = [record, ...publications.value.filter(item => item.publicationId !== record.publicationId)]
  manualLink.value = ''
}

function publish() {
  if (dirty.value || !script.value) return
  return run('publish', async () => {
    replaceRecord(await teacherLectureApi.publishCourse({
      projectId: props.projectId, versionId: props.snapshot.versionId, scriptId: script.value.scriptId,
      subject: props.subject, courseTitle: courseTitle.value.trim(), description: description.value.trim(),
    }))
    ElMessage.success('智课已发布')
  })
}

function archive(item) {
  if (!window.confirm('下线后学生将无法打开《' + item.courseTitle + '》，确认归档吗？')) return
  return run('archive', async () => {
    replaceRecord(await teacherLectureApi.archivePublication(item.publicationId))
    ElMessage.success('课程已归档')
  })
}

async function copyLink(id) {
  const link = buildFanyaEmbedUrl(id)
  try {
    await navigator.clipboard.writeText(link)
    manualLink.value = ''
    ElMessage.success('泛雅嵌入链接已复制')
  } catch {
    manualLink.value = link
    ElMessage.warning('无法访问剪贴板，请在列表下方手动复制')
  }
}
</script>

<style scoped>
.publish-view { flex: 1; min-height: 0; overflow: auto; overflow-wrap: anywhere; font-size: 13px; }
header, article {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  padding: 14px;
  margin-bottom: 12px;
  background: var(--bg-elevated);
  border: 1px solid var(--border-subtle);
  border-radius: var(--agent-radius);
}
.row { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.row :deep(.el-button) { margin: 0; }
.row :deep(.el-tag) { max-width: 100%; height: auto; min-height: 24px; white-space: normal; }
.fields { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 145px), 1fr)); gap: 10px; }
.field { display: grid; min-width: 0; gap: 5px; }
h3 { margin: 16px 0 10px; font: 600 16px var(--font-serif); }
header h3, p { margin: 0; }
.field-label, p, span { color: var(--text-secondary); line-height: 1.6; }
.warning { color: var(--accent-warm); }
</style>

