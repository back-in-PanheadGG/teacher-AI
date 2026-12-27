<template>
  <aside class="agent-sidebar">
    <header class="sidebar-header">
      <div class="brand">
        <svg class="brand-mark" viewBox="0 0 40 40" aria-hidden="true" fill="none">
          <rect width="40" height="40" rx="11" fill="currentColor" opacity=".12" />
          <path d="M20 17c-3-3-7-3.5-11-2.5v12c4-1 8-.5 11 2.5 3-3 7-3.5 11-2.5v-8M20 17v12" stroke="currentColor" stroke-width="1.55" stroke-linecap="round" stroke-linejoin="round" />
          <path d="M28 7c.6 3.4 1.6 4.4 5 5-3.4.6-4.4 1.6-5 5-.6-3.4-1.6-4.4-5-5 3.4-.6 4.4-1.6 5-5Z" fill="currentColor" />
        </svg>
        <div>
          <div class="brand-title">Teacher-AI</div>
          <div class="brand-subtitle">互动备课工作台</div>
        </div>
      </div>
      <span
        class="tone-label connection"
        role="status"
        :data-tone="sseConnected ? 'success' : 'neutral'"
        :aria-label="sseConnected ? 'SSE 实时连接在线' : 'SSE 实时连接离线'"
      >
        <span v-if="sseConnected" class="live-dot" aria-hidden="true" />
        <el-icon v-else aria-hidden="true"><Connection /></el-icon>
        {{ sseConnected ? '在线' : '离线' }}
      </span>
      <el-button v-if="mobileOpen" :icon="Close" text aria-label="关闭项目侧栏" @click="$emit('close-mobile-sidebar')" />
    </header>

    <div class="sidebar-content">
      <section class="project-card">
        <div class="section-head">
          <h2>备课项目</h2>
          <el-button link type="primary" size="small" :icon="Plus" @click="$emit('open-create-project')">新建</el-button>
        </div>
        <el-select
          :model-value="currentProjectId"
          aria-label="当前备课项目"
          placeholder="选择备课项目"
          @change="$emit('switch-project', $event)"
        >
          <el-option v-for="project in projects" :key="project.projectId" :label="project.name" :value="project.projectId">
            <div class="project-option">
              <span>{{ project.name }}</span><small>{{ project.subject }}</small>
            </div>
          </el-option>
        </el-select>
        <button type="button" class="lab-btn sidebar-starter" :disabled="!currentProjectId"
          @click="$emit('open-course-starter')">新课向导</button>
      </section>

      <section class="sidebar-section">
        <div class="section-head">
          <h2>知识库上下文</h2>
          <div class="section-actions">
            <el-upload :show-file-list="false" :http-request="handleQuickUpload" :accept="MATERIAL_ACCEPT" :disabled="uploading">
              <el-button link type="primary" size="small" :icon="Upload" :loading="uploading">上传</el-button>
            </el-upload>
            <el-button link size="small" @click="$emit('open-knowledge-pane')">管理</el-button>
          </div>
        </div>
        <p class="knowledge-stats"><strong>{{ materials.length }}</strong> 份资料<span> · </span><strong>{{ boundMaterialIds.length }}</strong> 份已绑定</p>

        <div v-if="activeParseTask" class="parse-card">
          <div class="parse-head" :data-tone="parseState.tone">
            <el-icon aria-hidden="true"><component :is="parseState.icon" /></el-icon>
            <strong>{{ parseState.label }}</strong>
            <span class="mono">{{ activeParseTask.progress ?? 0 }}%</span>
          </div>
          <el-progress
            :percentage="activeParseTask.progress ?? 0"
            :stroke-width="4"
            :show-text="false"
            :status="parseState.progressStatus"
          />
          <div class="parse-message">{{ activeParseTask.message }}</div>
        </div>

        <p v-if="!materials.length" class="empty-note">上传课件后可将资料绑定到当前对话。</p>
        <ul v-else class="material-list">
          <li v-for="material in materials" :key="material.materialId">
            <button
              type="button"
              class="material-row"
              :aria-pressed="isBound(material.materialId)"
              :disabled="material.status === 'FAILED'"
              :title="material.errorMsg || material.fileName"
              @click="toggleBind(material.materialId)"
            >
              <el-icon class="material-icon" aria-hidden="true">
                <Check v-if="isBound(material.materialId)" /><Document v-else />
              </el-icon>
              <span class="material-content">
                <span class="material-name" :title="material.fileName">{{ material.fileName }}</span>
                <span class="material-meta">
                  <span>{{ material.usageTag }}</span>
                  <span class="material-status" :data-status="material.status">{{ material.status }}</span>
                  <span v-if="material.chunkCount > 0">{{ material.chunkCount }} 片</span>
                </span>
              </span>
            </button>
          </li>
        </ul>
      </section>

      <section class="sidebar-section task-section">
        <div class="section-head">
          <h2>Agent 任务流</h2>
          <span class="tone-label">{{ taskEvents.length }}</span>
        </div>
        <p v-if="!taskEvents.length" class="empty-note">等待异步任务事件…</p>
        <ul v-else id="agent-task-events" class="event-list">
          <li v-for="(event, index) in visibleEvents" :key="event.taskId + '-' + index" class="event-row">
            <span class="event-type mono">{{ event.taskType }}</span>
            <span class="event-message" :title="event.message">{{ event.message }}</span>
            <span class="event-progress mono">{{ event.progress ?? 0 }}%</span>
          </li>
        </ul>
        <button
          v-if="taskEvents.length > 4"
          class="expand-events"
          type="button"
          :aria-expanded="showAllEvents"
          aria-controls="agent-task-events"
          @click="showAllEvents = !showAllEvents"
        >
          {{ showAllEvents ? '收起' : '展开全部 (' + taskEvents.length + ')' }}
        </button>
      </section>
    </div>

    <footer class="sidebar-footer">
      <el-button class="student-portal" type="primary" plain aria-label="进入学生听课端"
        @click="emit('open-student-portal')">学生听课端</el-button>
      <div class="footer-row">
        <span class="tone-label model-label" :data-tone="aiMock ? 'warm' : 'accent'" :title="modelLabel">{{ modelLabel }}</span>
        <el-button
          link
          size="small"
          type="primary"
          :icon="Setting"
          aria-label="模型 API 设置"
          @click="$emit('open-api-settings')"
        >
          API 设置
        </el-button>
      </div>
      <div class="footer-row">
        <div class="teacher-context">
          <span>教师账号</span>
          <button
            v-if="demoAuthAllowed"
            type="button"
            class="teacher-switch-btn mono"
            title="点击切换演示教师账号"
            @click="switchTeacherAccount"
          >
            {{ systemInfo?.currentTeacherId || getTeacherId() }}
          </button>
          <span v-else class="teacher-readonly mono" title="生产鉴权模式下教师身份由可信凭证决定">
            {{ systemInfo?.currentTeacherId || getTeacherId() || '已认证教师' }}
          </span>
        </div>
        <el-button
          class="theme-button"
          :icon="resolvedTheme === 'dark' ? Sunny : Moon"
          :aria-label="themeAction"
          :title="themeAction + (isPinned ? '（当前为手动设置）' : '（当前跟随系统）')"
          @click="toggleTheme"
        />
      </div>
    </footer>
  </aside>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  Check, CircleCheck, Close, Connection, Document, Loading, Moon, Plus, Setting, Sunny, Upload, Warning,
} from '@element-plus/icons-vue'
import { isDemoAuthAllowed } from '../api/authContext'
import { getTeacherId, materialApi, setTeacherId } from '../api/endpoints'
import { useTheme } from '../composables/useTheme'
import { MATERIAL_ACCEPT } from '../constants/workspace'

const demoAuthAllowed = isDemoAuthAllowed()

function switchTeacherAccount() {
  if (!demoAuthAllowed) return
  const current = getTeacherId()
  const next = window.prompt('输入要切换的教师账号 ID（不同教师账号项目与资料严格隔离）：', current)
  if (!next || !next.trim() || next.trim() === current) return
  setTeacherId(next.trim())
  window.location.reload()
}

const props = defineProps({
  projects: { type: Array, default: () => [] },
  currentProjectId: { type: String, default: '' },
  materials: { type: Array, default: () => [] },
  boundMaterialIds: { type: Array, default: () => [] },
  sseConnected: { type: Boolean, default: false },
  systemInfo: { type: Object, default: null },
  activeParseTask: { type: Object, default: null },
  taskEvents: { type: Array, default: () => [] },
  mobileOpen: { type: Boolean, default: false },
})

const emit = defineEmits([
  'switch-project',
  'open-create-project',
  'open-course-starter',
  'open-student-portal',
  'update:boundMaterialIds',
  'material-uploaded',
  'open-knowledge-pane',
  'open-api-settings',
  'close-mobile-sidebar',
])

const { resolvedTheme, isPinned, toggleTheme } = useTheme()
const themeAction = computed(() => resolvedTheme.value === 'dark' ? '切换到浅色主题' : '切换到深色主题')
const aiMock = computed(() => props.systemInfo?.mockFlags?.appAiMock)
const modelLabel = computed(() => aiMock.value ? 'Mock 离线模式' : props.systemInfo?.chatModel || 'Live AI')
const uploading = ref(false)
const showAllEvents = ref(false)
const visibleEvents = computed(() => showAllEvents.value ? props.taskEvents : props.taskEvents.slice(0, 4))
const parseState = computed(() => {
  switch (props.activeParseTask?.status) {
    case 'SUCCEEDED': return { label: '解析完成', tone: 'success', progressStatus: 'success', icon: CircleCheck }
    case 'FAILED': return { label: '解析失败', tone: 'danger', progressStatus: 'exception', icon: Warning }
    case 'RUNNING': return { label: '解析进行中', tone: 'accent', icon: Loading }
    default: return { label: '等待解析', tone: 'accent', icon: Loading }
  }
})

watch(() => props.currentProjectId, () => { showAllEvents.value = false })

function isBound(id) {
  return props.boundMaterialIds.includes(id)
}

function toggleBind(id) {
  const next = isBound(id) ? props.boundMaterialIds.filter((item) => item !== id) : [...props.boundMaterialIds, id]
  emit('update:boundMaterialIds', next)
}

async function handleQuickUpload({ file, onError }) {
  const projectId = props.currentProjectId
  if (!projectId) {
    ElMessage.warning('请先选择备课项目')
    onError(new Error('请先选择备课项目'))
    return
  }

  uploading.value = true
  try {
    const result = await materialApi.upload(projectId, file)
    ElMessage.success('资料已入队解析 (' + result.taskId + ')')
    if (props.currentProjectId === projectId) emit('material-uploaded', result)
  } catch (error) {
    onError(error)
    console.warn('上传资料失败', error)
  } finally {
    uploading.value = false
  }
}
</script>

<style scoped>
.agent-sidebar {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--bg-sidebar);
  border-right: 1px solid var(--border-subtle);
  overflow: hidden;
}

.sidebar-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 7px;
  padding: 18px 15px 15px;
}

.brand { display: flex; min-width: 0; align-items: center; gap: 8px; }
.brand-mark { width: 36px; height: 36px; flex-shrink: 0; color: var(--accent); }
.brand-title { font: 700 18px/1.15 var(--font-serif); white-space: nowrap; }
.brand-subtitle { margin-top: 3px; color: var(--text-secondary); font-size: 11px; }
.connection { flex-shrink: 0; }
.sidebar-header :deep(.el-button) { margin: 0; padding: 6px; }

.sidebar-content { flex: 1; min-height: 0; overflow: auto; padding: 4px 14px 16px; }
.project-card { padding: 11px; background: var(--bg-elevated); border: 1px solid var(--border-subtle); border-radius: 12px; }
.project-card :deep(.el-select) { width: 100%; }
.sidebar-starter { width: 100%; margin-top: 8px; }
.project-option { display: flex; justify-content: space-between; align-items: center; gap: 10px; }
.project-option > span { overflow: hidden; text-overflow: ellipsis; }
.project-option small { color: var(--text-secondary); }

.sidebar-section { padding-top: 19px; }
.section-head, .section-actions, .footer-row { display: flex; align-items: center; justify-content: space-between; gap: 6px; }
.section-head { margin-bottom: 8px; }
.section-head h2 { margin: 0; color: var(--text-primary); font-weight: 650; font-size: 13px; }
.section-actions :deep(.el-button) { margin: 0; }
.knowledge-stats { margin: 0 0 9px; color: var(--text-secondary); font-size: 11px; }
.knowledge-stats strong { color: var(--text-primary); }

.parse-card { margin-bottom: 9px; padding: 9px; border: 1px solid var(--border-subtle); border-radius: 9px; background: var(--bg-elevated); }
.parse-head { display: flex; align-items: center; gap: 5px; margin-bottom: 6px; font-size: 11px; color: var(--accent); }
.parse-head[data-tone="success"] { color: var(--status-success); }
.parse-head[data-tone="danger"] { color: var(--status-danger); }
.parse-head .mono { margin-left: auto; }
.parse-message { margin-top: 5px; font-size: 11px; color: var(--text-secondary); overflow-wrap: anywhere; }

.empty-note { margin: 0; padding: 9px; border: 1px dashed var(--border-strong); border-radius: 8px; font-size: 11px; line-height: 1.55; color: var(--text-secondary); }
.material-list, .event-list { display: grid; gap: 5px; margin: 0; padding: 0; list-style: none; }

.material-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 7px 8px;
  border: 1px solid transparent;
  border-inline-start: 2px solid transparent;
  border-radius: 8px;
  background: transparent;
  text-align: left;
  cursor: pointer;
  transition: background-color 150ms, border-color 150ms;
}

.material-row:hover { background: var(--bg-subtle); }
.material-row[aria-pressed="true"] { border-color: var(--border-strong); border-inline-start-color: var(--accent); background: var(--accent-soft); }
.material-icon { flex-shrink: 0; color: var(--accent); }
.material-content { min-width: 0; }
.material-name { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 12px; font-weight: 600; }
.material-meta { display: flex; flex-wrap: wrap; gap: 2px 6px; margin-top: 3px; color: var(--text-secondary); font-size: 10px; }
.material-status[data-status="READY"] { color: var(--status-success); }
.material-status[data-status="FAILED"] { color: var(--status-danger); }

.task-section { margin-top: 16px; padding-top: 13px; border-top: 1px solid var(--border-subtle); }
.event-row { display: grid; grid-template-columns: auto minmax(0, 1fr) auto; gap: 6px; align-items: center; padding: 4px 0; font-size: 11px; }
.event-type { padding: 2px 4px; border-radius: 4px; background: var(--bg-subtle); font-size: 10px; }
.event-message { overflow: hidden; color: var(--text-secondary); text-overflow: ellipsis; white-space: nowrap; }
.event-progress { color: var(--accent); }
.expand-events { margin-top: 7px; padding: 4px 0; border: 0; background: transparent; color: var(--accent); cursor: pointer; font-size: 11px; }

.sidebar-footer { padding: 11px 15px 13px; border-top: 1px solid var(--border-subtle); }
.student-portal { width: 100%; min-height: 44px; margin-bottom: 10px; }
.footer-row + .footer-row { margin-top: 9px; }
.footer-row a { flex-shrink: 0; color: var(--accent); font-size: 11px; text-underline-offset: 3px; }
.model-label { display: block; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.teacher-context { display: grid; min-width: 0; gap: 2px; color: var(--text-secondary); font-size: 10px; overflow-wrap: anywhere; }
.theme-button { width: 32px; height: 32px; padding: 0; }
</style>
