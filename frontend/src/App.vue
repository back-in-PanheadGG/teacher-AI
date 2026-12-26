<template>
  <StudentCatalogPage v-if="route.name === 'student-catalog'" />
  <StudentClassroomPage v-else-if="route.name === 'student-classroom' || route.name === 'fanya-embed'"
    :publication-id="route.publicationId" :embedded="route.embedded"
    :fanya-user-id="route.fanyaUserId" :fanya-course-id="route.fanyaCourseId" />
  <div v-else class="agent-workspace" @keydown.esc="closeOverlay">
    <button
      v-if="overlayOpen"
      class="workspace-scrim"
      type="button"
      aria-label="关闭工作区浮层"
      tabindex="-1"
      @click="closeOverlay"
    />

    <Transition name="sidebar-slide">
      <div
        v-show="!narrowScreen || sidebarOpen"
        id="workspace-sidebar"
        ref="sidebarPanel"
        class="workspace-sidebar"
        :role="narrowScreen ? 'dialog' : undefined"
        :aria-modal="narrowScreen ? true : undefined"
        aria-label="项目与课件"
        :inert="narrowScreen && canvasVisible"
      >
        <AgentSidebar
          :projects="projects"
          :current-project-id="currentProjectId"
          :materials="materials"
          v-model:bound-material-ids="boundMaterialIds"
          :sse-connected="sseConnected"
          :system-info="systemInfo"
          :active-parse-task="activeParseTask"
          :task-events="taskEvents"
          :mobile-open="narrowScreen && sidebarOpen"
          @close-mobile-sidebar="sidebarOpen = false"
          @switch-project="handleProjectSwitch"
          @open-create-project="openCreateDialog"
          @open-student-portal="navigateToStudentCatalog"
          @open-course-starter="openCourseStarter"
          @material-uploaded="loadMaterials"
          @open-knowledge-pane="openArtifactMode('knowledge')"
          @open-api-settings="apiSettingsVisible = true"
        />
      </div>
    </Transition>

    <div ref="workArea" class="work-area">
      <main v-if="!currentProjectId" class="empty-shell" :inert="overlayOpen">
        <el-button
          v-if="narrowScreen"
          class="empty-menu"
          :icon="Menu"
          aria-label="打开项目侧栏"
          aria-controls="workspace-sidebar"
          @click="sidebarOpen = true"
        />
        <el-empty description="请先选择或新建一个备课项目">
          <el-button type="primary" @click="openCreateDialog">新建备课项目</el-button>
        </el-empty>
      </main>

      <template v-else>
        <AgentChatPane
          :key="currentProjectId"
          ref="chatPaneRef"
          :project-id="currentProjectId"
          :materials="materials"
          v-model:bound-material-ids="boundMaterialIds"
          :tasks="taskEvents"
          :canvas-visible="canvasVisible"
          :inert="overlayOpen"
          @lesson-generated="handleLessonGenerated"
          @open-version="handleOpenVersion"
          @toggle-canvas="canvasVisible = !canvasVisible"
          @open-knowledge-pane="openArtifactMode('knowledge')"
          @open-mobile-sidebar="sidebarOpen = true"
          @open-course-starter="openCourseStarter"
        />

        <div
          v-if="!narrowScreen && canvasVisible"
          class="split-resizer"
          :class="{ dragging: resizing }"
          role="slider"
          tabindex="0"
          aria-label="调整画布宽度"
          aria-orientation="horizontal"
          aria-controls="workspace-canvas"
          :aria-valuemin="Math.min(MIN_CANVAS_WIDTH, maxCanvasWidth)"
          :aria-valuemax="maxCanvasWidth"
          :aria-valuenow="renderedCanvasWidth"
          :aria-valuetext="renderedCanvasWidth + ' 像素'"
          @pointerdown="startResize"
          @pointermove="moveResize"
          @pointerup="stopResize"
          @pointercancel="stopResize"
          @lostpointercapture="stopResize"
          @dblclick="canvasRatio = DEFAULT_CANVAS_RATIO"
          @keydown="handleResizeKey"
        />

        <Transition name="canvas-slide">
          <div
            v-show="canvasVisible"
            id="workspace-canvas"
            ref="canvasPanel"
            class="canvas-column"
            :class="{ 'canvas-drawer': narrowScreen }"
            :style="narrowScreen ? undefined : { width: renderedCanvasWidth + 'px' }"
            :role="narrowScreen ? 'dialog' : undefined"
            :aria-modal="narrowScreen ? true : undefined"
            aria-label="课时画布"
          >
            <div v-if="narrowScreen" class="canvas-drawer-header">
              <strong>课时画布</strong>
              <el-button :icon="Close" text aria-label="关闭画布" @click="closeOverlay" />
            </div>
            <ArtifactCanvasPane
              v-show="canvasVisible"
              ref="artifactPaneRef"
              :project-id="currentProjectId"
              :subject="currentProjectSubject"
              :visible="canvasVisible"
              v-model:mode="artifactMode"
              :materials="materials"
              @refresh-materials="loadMaterials"
            />
          </div>
        </Transition>
      </template>
    </div>

    <el-dialog v-model="createDialogVisible" class="project-dialog" title="新建备课项目" width="min(420px, calc(100vw - 32px))">
      <el-form id="create-project-form" :model="newProjectForm" label-position="top" @submit.prevent="submitCreateProject">
        <el-form-item label="项目名称" required>
          <el-input v-model="newProjectForm.name" placeholder="例如：数据结构 - 单链表与二叉树专题" />
        </el-form-item>
        <el-form-item label="所属学科" required>
          <el-input v-model="newProjectForm.subject" placeholder="例如：计算机科学与技术" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createDialogVisible = false">取消</el-button>
        <el-button type="primary" native-type="submit" form="create-project-form" :loading="creatingProject">创建项目</el-button>
      </template>
    </el-dialog>
    <CourseStarterModal v-model="courseStarterVisible" :project-id="currentProjectId" :busy="startingCourse"
      @start="startCourse" />
    <ApiSettingsModal v-model="apiSettingsVisible" @saved="loadSystemInfo" />
  </div>
</template>

<script setup>
import { computed, defineAsyncComponent, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useAppRoute, navigateToStudentCatalog, navigateToTeacher, navigateToCourse } from './student/kernel/studentRouter'
import { ElMessage } from 'element-plus'
import { Close, Menu } from '@element-plus/icons-vue'
import { workspaceState, mergeTasks } from './kernel/workspaceState'
import { buildProjectEventsUrl, getTeacherId, taskApi, materialApi, projectApi, systemApi } from './api/endpoints'
import { AUTH_STORAGE_DEGRADED_WARNING, buildTeacherAuthHeaders, isAuthStorageDegraded, onAuthStorageDegraded } from './api/authContext'
import AgentSidebar from './components/AgentSidebar.vue'
import AgentChatPane from './components/AgentChatPane.vue'
import ArtifactCanvasPane from './components/ArtifactCanvasPane.vue'
import CourseStarterModal from './components/CourseStarterModal.vue'
import ApiSettingsModal from './components/ApiSettingsModal.vue'
import { useEventStream } from './composables/useEventStream'
import { MAX_TASK_EVENTS } from './constants/workspace'

const StudentCatalogPage = defineAsyncComponent(() => import('./student/pages/StudentCatalogPage.vue'))
const StudentClassroomPage = defineAsyncComponent(() => import('./student/pages/StudentClassroomPage.vue'))
const route = useAppRoute()
const DEFAULT_CANVAS_RATIO = 0.48
const MAX_CANVAS_RATIO = 0.65
const MIN_CANVAS_WIDTH = 380
const mobileQuery = window.matchMedia('(width < 1024px)')

const projects = ref([])
const currentProjectId = ref('')
const currentProjectSubject = computed(() =>
  projects.value.find((project) => project.projectId === currentProjectId.value)?.subject || '')
const chatPaneRef = ref(null)
const courseStarterVisible = ref(false)
const startingCourse = ref(false)
const materials = ref([])
const boundMaterialIds = ref([])
const systemInfo = ref(null)
const activeParseTask = ref(null)
const taskEvents = ref([])
const { connected: sseConnected, connect, disconnect } = useEventStream()

const narrowScreen = ref(mobileQuery.matches)
const sidebarOpen = ref(false)
const desktopCanvasVisible = ref(true)
const mobileCanvasVisible = ref(false)
const canvasVisible = computed({
  get: () => narrowScreen.value ? mobileCanvasVisible.value : desktopCanvasVisible.value,
  set: (visible) => {
    if (narrowScreen.value) mobileCanvasVisible.value = visible
    else desktopCanvasVisible.value = visible
  },
})
const overlayOpen = computed(() => narrowScreen.value && (sidebarOpen.value || canvasVisible.value))
const sidebarPanel = ref(null)
const canvasPanel = ref(null)
const artifactMode = ref('canvas')
const artifactPaneRef = ref(null)
let overlayTrigger = null

const workArea = ref(null)
const workAreaWidth = ref(0)
const canvasRatio = ref(DEFAULT_CANVAS_RATIO)
const maxCanvasWidth = computed(() => Math.floor(workAreaWidth.value * MAX_CANVAS_RATIO))
const renderedCanvasWidth = computed(() => clampCanvasWidth(workAreaWidth.value * canvasRatio.value))
const resizing = ref(false)
let resizeStart = null
let materialRequest = 0
let taskSyncInFlightProjectId = null
let storageWarningShown = false

function warnAuthStorageDegraded(message = AUTH_STORAGE_DEGRADED_WARNING) {
  if (storageWarningShown) return
  storageWarningShown = true
  ElMessage.warning(message)
}

const stopAuthStorageWatch = onAuthStorageDegraded((message) => {
  warnAuthStorageDegraded(message)
})
if (isAuthStorageDegraded()) {
  warnAuthStorageDegraded()
}
onBeforeUnmount(() => {
  stopAuthStorageWatch()
})

const createDialogVisible = ref(false)
const apiSettingsVisible = ref(false)
const creatingProject = ref(false)
const newProjectForm = reactive({ name: '', subject: '' })

function syncScreen(event) {
  if (window.matchMedia('print').matches) return
  narrowScreen.value = event.matches
  if (!event.matches) {
    sidebarOpen.value = false
    mobileCanvasVisible.value = false
  }
}

function closeOverlay() {
  if (!overlayOpen.value) return
  sidebarOpen.value = false
  mobileCanvasVisible.value = false
}

watch(
  () => narrowScreen.value && (sidebarOpen.value ? 'sidebar' : canvasVisible.value && 'canvas'),
  (panel, previous) => {
    if (panel) {
      if (!previous) overlayTrigger = document.activeElement
      const container = panel === 'sidebar' ? sidebarPanel.value : canvasPanel.value
      container?.querySelector('button')?.focus()
    } else if (previous) {
      if (!createDialogVisible.value && overlayTrigger instanceof HTMLElement) overlayTrigger.focus()
      overlayTrigger = null
    }
  },
  { flush: 'post' },
)

function clampCanvasWidth(width) {
  return Math.min(Math.max(Math.round(width), MIN_CANVAS_WIDTH), maxCanvasWidth.value)
}

function setCanvasWidth(width) {
  if (workAreaWidth.value) canvasRatio.value = clampCanvasWidth(width) / workAreaWidth.value
}

function startResize(event) {
  if (!event.isPrimary || event.button !== 0) return
  event.currentTarget.focus()
  event.preventDefault()
  event.currentTarget.setPointerCapture(event.pointerId)
  resizeStart = { pointerId: event.pointerId, x: event.clientX, width: renderedCanvasWidth.value }
  resizing.value = true
}

function moveResize(event) {
  if (event.pointerId !== resizeStart?.pointerId) return
  setCanvasWidth(resizeStart.width + resizeStart.x - event.clientX)
}

function stopResize(event) {
  if (event.pointerId !== resizeStart?.pointerId) return
  resizeStart = null
  resizing.value = false
}

function handleResizeKey(event) {
  const widths = {
    ArrowLeft: renderedCanvasWidth.value - 16,
    ArrowDown: renderedCanvasWidth.value - 16,
    ArrowRight: renderedCanvasWidth.value + 16,
    ArrowUp: renderedCanvasWidth.value + 16,
    Home: Math.min(MIN_CANVAS_WIDTH, maxCanvasWidth.value),
    End: maxCanvasWidth.value,
  }
  if (!Object.hasOwn(widths, event.key)) return
  event.preventDefault()
  setCanvasWidth(widths[event.key])
}

function openArtifactMode(mode) {
  sidebarOpen.value = false
  artifactMode.value = mode
  canvasVisible.value = true
}

async function syncProjectTasks(projectId) {
  if (!projectId || currentProjectId.value !== projectId || taskSyncInFlightProjectId === projectId) return
  taskSyncInFlightProjectId = projectId
  try {
    const tasks = await taskApi.listByProject(projectId)
    if (currentProjectId.value !== projectId) return
    taskEvents.value = mergeTasks(taskEvents.value, tasks, MAX_TASK_EVENTS)
    const latestParse = (tasks || []).find((t) => t?.taskType === 'PARSE')
    if (latestParse) {
      activeParseTask.value = latestParse
      if (['SUCCEEDED', 'FAILED', 'RUNNING'].includes(latestParse.status)) void loadMaterials()
    }
  } catch (error) {
    console.warn('恢复项目任务失败', error)
  } finally {
    if (taskSyncInFlightProjectId === projectId) {
      taskSyncInFlightProjectId = null
    }
  }
}

function connectProjectSse(projectId) {
  if (!projectId || route.value.name !== 'teacher') {
    disconnect()
    return
  }

  connect(buildProjectEventsUrl(projectId), {
    async connected() {
      await syncProjectTasks(projectId)
    },
    task_update(event) {
      let data
      try {
        data = JSON.parse(event.data)
      } catch {
        return
      }
      if (!data || data.projectId && data.projectId !== currentProjectId.value) return

      taskEvents.value = mergeTasks(taskEvents.value, [data], MAX_TASK_EVENTS)
      if (data.taskType === 'PARSE') {
        activeParseTask.value = data
        if (['SUCCEEDED', 'FAILED', 'RUNNING'].includes(data.status)) void loadMaterials()
      }
    },
  }, {
    transport: 'fetch',
    headers: () => buildTeacherAuthHeaders(),
    reconnect: true,
    onReconnect: () => {
      void syncProjectTasks(projectId)
    },
  })
}

async function loadProjects() {
  try {
    const list = await projectApi.list()
    if (route.value.name !== 'teacher') return
    projects.value = list || []
    if (projects.value.length && !currentProjectId.value) {
      const previous = workspaceState(getTeacherId()).read().projectId
      const selected = projects.value.find(item => item.projectId === previous) || projects.value[0]
      await handleProjectSwitch(selected.projectId)
    }
  } catch (error) {
    console.warn('加载备课项目失败', error)
  }
}

async function loadMaterials() {
  const projectId = currentProjectId.value
  if (!projectId) return
  const request = ++materialRequest
  try {
    const list = await materialApi.list(projectId)
    if (request !== materialRequest || projectId !== currentProjectId.value) return
    materials.value = list || []
    const validIds = new Set(materials.value.map((item) => item.materialId))
    boundMaterialIds.value = boundMaterialIds.value.filter((id) => validIds.has(id))
  } catch (error) {
    console.warn('加载项目资料失败', error)
  }
}

async function loadSystemInfo() {
  try {
    systemInfo.value = await systemApi.info()
  } catch (error) {
    console.warn('加载系统信息失败', error)
  }
}

async function handleProjectSwitch(projectId) {
  sidebarOpen.value = false
  if (projectId === currentProjectId.value) return
  currentProjectId.value = projectId
  workspaceState(getTeacherId()).write({ projectId })
  activeParseTask.value = null
  taskEvents.value = []
  boundMaterialIds.value = []
  materials.value = []
  connectProjectSse(projectId)
  await loadMaterials()
}

function handleLessonGenerated(payload) {
  return handleOpenVersion(payload?.versionId)
}

async function handleOpenVersion(versionId) {
  openArtifactMode('canvas')
  try {
    await artifactPaneRef.value?.refreshVersions(versionId)
  } catch (error) {
    console.warn('刷新课时版本失败', error)
  }
}

function openCreateDialog() {
  createDialogVisible.value = true
  sidebarOpen.value = false
}

function openCourseStarter() {
  if (!currentProjectId.value) return
  sidebarOpen.value = false
  courseStarterVisible.value = true
}

async function startCourse(instruction) {
  if (startingCourse.value || !chatPaneRef.value) return
  startingCourse.value = true
  try {
    const sent = await chatPaneRef.value.sendCourseStarter(instruction)
    if (sent) courseStarterVisible.value = false
    else ElMessage.warning('暂时无法发送备课指令，请稍后重试。')
  } finally {
    startingCourse.value = false
  }
}

async function submitCreateProject() {
  if (creatingProject.value) return
  const name = newProjectForm.name.trim()
  const subject = newProjectForm.subject.trim()
  if (!name || !subject) {
    ElMessage.warning('请填写项目名称与所属学科')
    return
  }

  creatingProject.value = true
  try {
    const created = await projectApi.create({ name, subject })
    ElMessage.success('备课项目创建成功')
    createDialogVisible.value = false
    newProjectForm.name = ''
    newProjectForm.subject = ''
    await Promise.all([handleProjectSwitch(created.projectId), loadProjects()])
  } catch (error) {
    console.warn('创建备课项目失败', error)
  } finally {
    creatingProject.value = false
  }
}

watch(workArea, (area, previous, onCleanup) => {
  if (!area) return
  syncScreen(mobileQuery)
  mobileQuery.addEventListener('change', syncScreen)
  workAreaWidth.value = area.clientWidth
  const resizeObserver = new ResizeObserver(([entry]) => {
    workAreaWidth.value = entry.contentRect.width
  })
  resizeObserver.observe(area)
  if (currentProjectId.value) {
    connectProjectSse(currentProjectId.value)
    void loadMaterials()
  } else {
    void loadProjects()
  }
  void loadSystemInfo()
  onCleanup(() => {
    disconnect()
    closeOverlay()
    mobileQuery.removeEventListener('change', syncScreen)
    resizeObserver.disconnect()
  })
}, { flush: 'post' })
</script>

<style scoped>
.agent-workspace {
  position: relative;
  display: flex;
  width: 100%;
  height: 100vh;
  height: 100dvh;
  overflow: hidden;
  background: var(--bg-canvas);
}

.workspace-sidebar {
  width: 272px;
  height: 100%;
  flex: 0 0 auto;
}

.work-area { display: flex; flex: 1; min-width: 0; }
.empty-shell { position: relative; flex: 1; display: grid; place-items: center; }
.empty-menu { position: absolute; top: 12px; left: 12px; }

.split-resizer {
  position: relative;
  flex: 0 0 6px;
  padding: 0;
  border: 0;
  background: none;
  z-index: 2;
  cursor: col-resize;
  touch-action: none;
  user-select: none;
}

.split-resizer::after {
  position: absolute;
  inset: 0 2px;
  content: '';
  background: var(--border-subtle);
}

.split-resizer:is(:hover, :focus-visible, .dragging)::after { background: var(--accent); }

.canvas-column {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  min-width: 0;
  background: var(--bg-surface);
}

.canvas-column > :deep(.artifact-pane) {
  width: 100%;
  min-width: 0;
  max-width: none;
  min-height: 0;
  flex: 1;
  border-left: 0;
}

.canvas-column :deep(.sub-toolbar-left),
.canvas-column :deep(.debug-controls) { max-width: 100%; flex-wrap: wrap; }
.canvas-column :deep(.patch-workspace) { grid-template-columns: minmax(0, 44fr) minmax(0, 56fr); }
.canvas-column :deep(.mode-tabs) { max-width: 100%; overflow-x: auto; }
.canvas-column :deep(.mode-tab) { flex-shrink: 0; }
.project-dialog :deep(.el-form-item:last-child) { margin-bottom: 6px; }

@media (max-width: 1023.98px) {
  .workspace-scrim {
    position: absolute;
    inset: 0;
    z-index: 10;
    width: 100%;
    border: 0;
    background: var(--el-mask-color);
  }

  .workspace-sidebar {
    position: absolute;
    inset: 0 auto 0 0;
    width: min(300px, 90vw);
    z-index: 12;
    box-shadow: var(--agent-shadow-md);
  }

  .canvas-drawer {
    position: absolute;
    inset: 0;
    z-index: 11;
  }

  .canvas-drawer-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 6px 12px;
    border-bottom: 1px solid var(--border-subtle);
  }

  .sidebar-slide-enter-active, .sidebar-slide-leave-active,
  .canvas-slide-enter-active, .canvas-slide-leave-active {
    transition: transform 240ms ease;
  }

  .sidebar-slide-enter-from, .sidebar-slide-leave-to { transform: translateX(-100%); }
  .canvas-slide-enter-from, .canvas-slide-leave-to { transform: translateX(100%); }
}
</style>
