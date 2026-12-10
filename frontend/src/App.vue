<template>
  <div class="agent-workspace">
    <!-- Left Context & Project Sidebar -->
    <AgentSidebar
      :projects="projects"
      :current-project-id="currentProjectId"
      :materials="materials"
      v-model:bound-material-ids="boundMaterialIds"
      :sse-connected="sseConnected"
      :system-info="systemInfo"
      :active-parse-task="activeParseTask"
      :task-events="taskEvents"
      @switch-project="handleProjectSwitch"
      @open-create-project="createDialogVisible = true"
      @material-uploaded="loadMaterials"
      @open-knowledge-pane="openArtifactMode('knowledge')"
    />

    <!-- Empty Project Fallback -->
    <main v-if="!currentProjectId" class="empty-shell">
      <el-empty description="请先在左侧选择或新建一个备课项目">
        <el-button type="primary" @click="createDialogVisible = true">新建备课项目</el-button>
      </el-empty>
    </main>

    <!-- Center Conversational Agent Stream + Right Live Artifact Canvas -->
    <template v-else>
      <AgentChatPane
        :project-id="currentProjectId"
        :materials="materials"
        v-model:bound-material-ids="boundMaterialIds"
        :latest-task-event="latestTaskEvent"
        :canvas-visible="canvasVisible"
        @lesson-generated="handleLessonGenerated"
        @open-version="handleOpenVersion"
        @toggle-canvas="canvasVisible = !canvasVisible"
        @open-knowledge-pane="openArtifactMode('knowledge')"
      />

      <ArtifactCanvasPane
        v-show="canvasVisible"
        ref="artifactPaneRef"
        :project-id="currentProjectId"
        v-model:mode="artifactMode"
        :materials="materials"
        @refresh-materials="loadMaterials"
      />
    </template>

    <!-- Create Project Dialog -->
    <el-dialog v-model="createDialogVisible" title="新建备课项目" width="420px">
      <el-form :model="newProjectForm" label-position="top">
        <el-form-item label="项目名称" required>
          <el-input v-model="newProjectForm.name" placeholder="例如：数据结构 - 单链表与二叉树专题" />
        </el-form-item>
        <el-form-item label="所属学科" required>
          <el-input v-model="newProjectForm.subject" placeholder="例如：计算机科学与技术" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="creatingProject" @click="submitCreateProject">创建项目</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { materialApi, projectApi, systemApi } from './api/endpoints'
import AgentSidebar from './components/AgentSidebar.vue'
import AgentChatPane from './components/AgentChatPane.vue'
import ArtifactCanvasPane from './components/ArtifactCanvasPane.vue'

const projects = ref([])
const currentProjectId = ref('')
const materials = ref([])
const boundMaterialIds = ref([])
const systemInfo = ref(null)

const sseConnected = ref(false)
const latestTaskEvent = ref(null)
const activeParseTask = ref(null)
const taskEvents = ref([])

const canvasVisible = ref(true)
const artifactMode = ref('canvas')
const artifactPaneRef = ref(null)

const createDialogVisible = ref(false)
const creatingProject = ref(false)
const newProjectForm = reactive({ name: '', subject: '' })

let eventSource = null

function openArtifactMode(mode) {
  canvasVisible.value = true
  artifactMode.value = mode
}

function disconnectSse() {
  if (eventSource) {
    eventSource.close()
    eventSource = null
  }
  sseConnected.value = false
}

function connectProjectSse(projectId) {
  disconnectSse()
  if (!projectId) return
  const teacherId = localStorage.getItem('teacherId') || 'teacher-demo-01'
  const url = `/api/projects/${encodeURIComponent(projectId)}/events?teacherId=${encodeURIComponent(teacherId)}`
  eventSource = new EventSource(url)

  eventSource.addEventListener('connected', () => {
    sseConnected.value = true
  })

  eventSource.addEventListener('task_update', (evt) => {
    try {
      const data = JSON.parse(evt.data)
      latestTaskEvent.value = data
      taskEvents.value.unshift(data)
      if (taskEvents.value.length > 20) {
        taskEvents.value.pop()
      }
      if (data.taskType === 'PARSE') {
        activeParseTask.value = data
        if (data.status === 'SUCCEEDED' || data.status === 'FAILED' || data.status === 'RUNNING') {
          loadMaterials()
        }
      }
    } catch {
      // ignore malformed event
    }
  })

  eventSource.onopen = () => {
    sseConnected.value = true
  }

  eventSource.onerror = () => {
    sseConnected.value = false
  }
}

async function loadProjects() {
  const list = await projectApi.list()
  projects.value = list || []
  if (projects.value.length > 0 && !currentProjectId.value) {
    currentProjectId.value = projects.value[0].projectId
    await onProjectActivated(currentProjectId.value)
  }
}

async function loadMaterials() {
  if (!currentProjectId.value) return
  const list = await materialApi.list(currentProjectId.value)
  materials.value = list || []
  // Clean up bound IDs that no longer exist
  const validIds = new Set(materials.value.map((m) => m.materialId))
  boundMaterialIds.value = boundMaterialIds.value.filter((id) => validIds.has(id))
}

async function loadSystemInfo() {
  try {
    systemInfo.value = await systemApi.info()
  } catch {
    // ignore
  }
}

async function onProjectActivated(projectId) {
  latestTaskEvent.value = null
  activeParseTask.value = null
  taskEvents.value = []
  boundMaterialIds.value = []
  connectProjectSse(projectId)
  await loadMaterials()
}

async function handleProjectSwitch(projectId) {
  currentProjectId.value = projectId
  await onProjectActivated(projectId)
}

function handleLessonGenerated(payload) {
  canvasVisible.value = true
  artifactMode.value = 'canvas'
  if (artifactPaneRef.value?.refreshVersions) {
    artifactPaneRef.value.refreshVersions(payload?.versionId)
  }
}

function handleOpenVersion(versionId) {
  canvasVisible.value = true
  artifactMode.value = 'canvas'
  if (artifactPaneRef.value?.refreshVersions) {
    artifactPaneRef.value.refreshVersions(versionId)
  }
}

async function submitCreateProject() {
  if (!newProjectForm.name.trim() || !newProjectForm.subject.trim()) {
    ElMessage.warning('请填写项目名称与所属学科')
    return
  }
  creatingProject.value = true
  try {
    const created = await projectApi.create({
      name: newProjectForm.name.trim(),
      subject: newProjectForm.subject.trim(),
    })
    ElMessage.success('备课项目创建成功')
    createDialogVisible.value = false
    newProjectForm.name = ''
    newProjectForm.subject = ''
    await loadProjects()
    await handleProjectSwitch(created.projectId)
  } finally {
    creatingProject.value = false
  }
}

onMounted(async () => {
  await Promise.all([loadProjects(), loadSystemInfo()])
})

onBeforeUnmount(() => {
  disconnectSse()
})
</script>

<style scoped>
.agent-workspace {
  display: flex;
  width: 100%;
  height: 100vh;
  overflow: hidden;
  background: var(--agent-bg);
}

.empty-shell {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}
</style>
