<template>
  <el-container class="workbench-root">
    <el-header class="top-bar">
      <div class="bar-left">
        <strong class="brand">Teacher-AI 极简备课工作台</strong>
        <el-select
          v-model="currentProjectId"
          placeholder="选择备课项目"
          style="width: 300px"
          @change="handleProjectSwitch"
        >
          <el-option
            v-for="p in projects"
            :key="p.projectId"
            :label="`${p.name} (${p.subject})`"
            :value="p.projectId"
          />
        </el-select>
        <el-button type="primary" plain @click="createDialogVisible = true">新建项目</el-button>
      </div>

      <div class="bar-right">
        <el-tag :type="sseConnected ? 'success' : 'danger'" effect="plain">
          SSE: {{ sseConnected ? '已连接' : '未连接' }}
        </el-tag>
        <el-tag v-if="systemInfo" :type="systemInfo.mockFlags?.appAiMock ? 'warning' : 'success'" effect="plain">
          AI: {{ systemInfo.mockFlags?.appAiMock ? 'Mock 模式' : systemInfo.chatModel }}
        </el-tag>
        <el-link href="http://localhost:8080/swagger-ui.html" target="_blank" type="primary">
          Swagger 文档
        </el-link>
      </div>
    </el-header>

    <el-main class="main-body">
      <el-alert
        v-if="latestTaskEvent"
        :title="`[SSE 实时推送] 任务 ${latestTaskEvent.taskType} (${latestTaskEvent.status}) · ${latestTaskEvent.progress}% — ${latestTaskEvent.message}`"
        :type="alertType(latestTaskEvent.status)"
        :closable="true"
        show-icon
        style="margin-bottom: 12px"
      />

      <el-empty v-if="!currentProjectId" description="请先在顶部选择或新建一个备课项目" />

      <el-tabs v-else v-model="activeTab" type="border-card">
        <el-tab-pane label="1. 资料管理区" name="materials">
          <MaterialsTab
            :project-id="currentProjectId"
            :latest-task-event="latestTaskEvent"
            @materials-updated="handleMaterialsUpdated"
          />
        </el-tab-pane>

        <el-tab-pane label="2. 对话与备课编排区" name="chat">
          <ChatOrchestrationTab
            :project-id="currentProjectId"
            :materials="materials"
            :latest-task-event="latestTaskEvent"
            @lesson-generated="handleLessonGenerated"
          />
        </el-tab-pane>

        <el-tab-pane label="3. 课时预览、修改与导出区" name="lesson">
          <LessonPreviewTab
            ref="lessonTabRef"
            :project-id="currentProjectId"
            :latest-task-event="latestTaskEvent"
            @version-selected="handleVersionSelected"
          />
        </el-tab-pane>

        <el-tab-pane label="4. 代码互动调试区" name="sandbox">
          <CodeSandboxTab
            :project-id="currentProjectId"
            :current-version-id="currentVersionId"
            :current-snapshot="currentSnapshot"
          />
        </el-tab-pane>
      </el-tabs>
    </el-main>

    <el-dialog v-model="createDialogVisible" title="新建备课项目" width="420px">
      <el-form :model="newProjectForm" label-width="80px">
        <el-form-item label="项目名称" required>
          <el-input v-model="newProjectForm.name" placeholder="例如：数据结构 - 二叉树遍历" />
        </el-form-item>
        <el-form-item label="所属学科" required>
          <el-input v-model="newProjectForm.subject" placeholder="例如：计算机科学与技术" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="creatingProject" @click="submitCreateProject">创建</el-button>
      </template>
    </el-dialog>
  </el-container>
</template>

<script setup>
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { projectApi, systemApi } from './api/endpoints'
import MaterialsTab from './views/MaterialsTab.vue'
import ChatOrchestrationTab from './views/ChatOrchestrationTab.vue'
import LessonPreviewTab from './views/LessonPreviewTab.vue'
import CodeSandboxTab from './views/CodeSandboxTab.vue'

const projects = ref([])
const currentProjectId = ref('')
const activeTab = ref('materials')
const systemInfo = ref(null)
const sseConnected = ref(false)
const latestTaskEvent = ref(null)
const materials = ref([])
const currentVersionId = ref('')
const currentSnapshot = ref(null)
const lessonTabRef = ref(null)

const createDialogVisible = ref(false)
const creatingProject = ref(false)
const newProjectForm = reactive({ name: '', subject: '' })

let eventSource = null

function alertType(status) {
  if (status === 'SUCCEEDED') return 'success'
  if (status === 'FAILED') return 'error'
  return 'info'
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
      latestTaskEvent.value = JSON.parse(evt.data)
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

function disconnectSse() {
  if (eventSource) {
    eventSource.close()
    eventSource = null
  }
  sseConnected.value = false
}

async function loadProjects() {
  const list = await projectApi.list()
  projects.value = list || []
  if (projects.value.length > 0 && !currentProjectId.value) {
    currentProjectId.value = projects.value[0].projectId
    connectProjectSse(currentProjectId.value)
  }
}

async function loadSystemInfo() {
  try {
    systemInfo.value = await systemApi.info()
  } catch {
    // ignore if backend starting
  }
}

function handleProjectSwitch(projectId) {
  latestTaskEvent.value = null
  currentVersionId.value = ''
  currentSnapshot.value = null
  connectProjectSse(projectId)
}

function handleMaterialsUpdated(list) {
  materials.value = list || []
}

function handleVersionSelected({ versionId, snapshot }) {
  currentVersionId.value = versionId || ''
  currentSnapshot.value = snapshot || null
}

function handleLessonGenerated(payload) {
  activeTab.value = 'lesson'
  if (lessonTabRef.value?.refreshVersions) {
    lessonTabRef.value.refreshVersions(payload?.versionId)
  }
}

async function submitCreateProject() {
  if (!newProjectForm.name.trim() || !newProjectForm.subject.trim()) {
    ElMessage.warning('请填写项目名称和所属学科')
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
    currentProjectId.value = created.projectId
    handleProjectSwitch(created.projectId)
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
.workbench-root {
  min-height: 100vh;
  background: #f5f7fa;
}
.top-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: #ffffff;
  border-bottom: 1px solid #e4e7ed;
  padding: 0 20px;
}
.bar-left,
.bar-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.brand {
  font-size: 16px;
  color: #303133;
}
.main-body {
  padding: 16px 20px;
}
</style>
