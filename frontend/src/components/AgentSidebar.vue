<template>
  <aside class="agent-sidebar">
    <!-- Brand Header -->
    <div class="sidebar-header">
      <div class="brand-wrap">
        <div class="brand-badge">AI</div>
        <div class="brand-text">
          <div class="brand-title">Teacher-AI</div>
          <div class="brand-sub">备课智能体工作台</div>
        </div>
      </div>
      <el-tooltip :content="sseConnected ? 'SSE 实时事件通道在线' : 'SSE 连接已断开'" placement="right">
        <span class="status-pill" :class="{ online: sseConnected }">
          <span class="live-dot" :class="{ offline: !sseConnected }" />
          {{ sseConnected ? 'LIVE' : 'OFF' }}
        </span>
      </el-tooltip>
    </div>

    <!-- Project Switcher -->
    <div class="sidebar-section">
      <div class="section-head">
        <span class="section-label">当前备课项目</span>
        <el-button link type="primary" size="small" @click="$emit('open-create-project')">
          <el-icon><Plus /></el-icon> 新建
        </el-button>
      </div>
      <el-select
        :model-value="currentProjectId"
        placeholder="选择备课项目"
        style="width: 100%"
        @change="(val) => $emit('switch-project', val)"
      >
        <el-option
          v-for="p in projects"
          :key="p.projectId"
          :label="p.name"
          :value="p.projectId"
        >
          <div class="project-opt">
            <span class="project-opt-name">{{ p.name }}</span>
            <span class="project-opt-sub">{{ p.subject }}</span>
          </div>
        </el-option>
      </el-select>
    </div>

    <!-- Knowledge Context (Bound Materials) -->
    <div class="sidebar-section flex-section">
      <div class="section-head">
        <span class="section-label">
          知识库上下文
          <span class="count-badge">{{ materials.length }}</span>
        </span>
        <div class="section-actions">
          <el-upload
            :show-file-list="false"
            :http-request="handleQuickUpload"
            accept=".pdf,.pptx,.docx,.txt,.md,.mp3,.wav,.mp4"
          >
            <el-button link type="primary" size="small" :loading="uploading">
              <el-icon><Upload /></el-icon> 上传
            </el-button>
          </el-upload>
          <el-button link size="small" @click="$emit('open-knowledge-pane')">管理</el-button>
        </div>
      </div>

      <div v-if="activeParseTask" class="mini-progress-card">
        <div class="mini-progress-text">{{ activeParseTask.message }}</div>
        <el-progress
          :percentage="activeParseTask.progress || 0"
          :stroke-width="4"
          :show-text="false"
          :status="activeParseTask.status === 'SUCCEEDED' ? 'success' : activeParseTask.status === 'FAILED' ? 'exception' : undefined"
        />
      </div>

      <div class="material-list">
        <div v-if="materials.length === 0" class="empty-hint">
          暂无参考课件，点击上方“上传”注入上下文
        </div>
        <div
          v-for="m in materials"
          :key="m.materialId"
          class="material-item"
          :class="{ bound: isBound(m.materialId) }"
          @click="toggleBind(m.materialId)"
        >
          <el-checkbox
            :model-value="isBound(m.materialId)"
            size="small"
            @click.stop
            @change="() => toggleBind(m.materialId)"
          />
          <div class="material-meta">
            <div class="material-name" :title="m.fileName">{{ m.fileName }}</div>
            <div class="material-sub">
              <span>{{ m.usageTag }}</span>
              <span>·</span>
              <span :class="['status-text', m.status?.toLowerCase()]">{{ m.status }}</span>
              <span v-if="m.chunkCount > 0">· {{ m.chunkCount }}片</span>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- Live Agent Event Feed -->
    <div class="sidebar-section">
      <div class="section-head">
        <span class="section-label">Agent 任务流</span>
        <span class="count-badge">{{ taskEvents.length }}</span>
      </div>
      <div class="event-feed">
        <div v-if="taskEvents.length === 0" class="empty-hint">等待异步任务事件...</div>
        <div v-for="(evt, i) in taskEvents.slice(0, 4)" :key="`${evt.taskId}-${i}`" class="event-row">
          <span class="event-type">{{ evt.taskType }}</span>
          <span class="event-msg" :title="evt.message">{{ evt.message }}</span>
          <span class="event-pct mono">{{ evt.progress }}%</span>
        </div>
      </div>
    </div>

    <!-- Footer Status & Links -->
    <div class="sidebar-footer">
      <div class="footer-row">
        <span class="footer-chip" :class="{ mock: systemInfo?.mockFlags?.appAiMock }">
          {{ systemInfo?.mockFlags?.appAiMock ? 'Mock 离线模式' : (systemInfo?.chatModel || 'Live AI') }}
        </span>
        <a href="http://localhost:8080/swagger-ui.html" target="_blank" class="swagger-link">
          API 文档 ↗
        </a>
      </div>
      <div class="footer-teacher mono">
        教师上下文: {{ systemInfo?.currentTeacherId || 'teacher-demo-01' }}
      </div>
    </div>
  </aside>
</template>

<script setup>
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Plus, Upload } from '@element-plus/icons-vue'
import { materialApi } from '../api/endpoints'

const props = defineProps({
  projects: { type: Array, default: () => [] },
  currentProjectId: { type: String, default: '' },
  materials: { type: Array, default: () => [] },
  boundMaterialIds: { type: Array, default: () => [] },
  sseConnected: { type: Boolean, default: false },
  systemInfo: { type: Object, default: null },
  activeParseTask: { type: Object, default: null },
  taskEvents: { type: Array, default: () => [] },
})

const emit = defineEmits([
  'switch-project',
  'open-create-project',
  'update:boundMaterialIds',
  'material-uploaded',
  'open-knowledge-pane',
])

const uploading = ref(false)

function isBound(id) {
  return props.boundMaterialIds.includes(id)
}

function toggleBind(id) {
  const next = isBound(id)
    ? props.boundMaterialIds.filter((x) => x !== id)
    : [...props.boundMaterialIds, id]
  emit('update:boundMaterialIds', next)
}

async function handleQuickUpload({ file }) {
  if (!props.currentProjectId) {
    ElMessage.warning('请先选择备课项目')
    return
  }
  uploading.value = true
  try {
    const res = await materialApi.upload(props.currentProjectId, file, '参考课件')
    ElMessage.success(`资料已入队解析 (${res.taskId})`)
    emit('material-uploaded', res)
  } finally {
    uploading.value = false
  }
}
</script>

<style scoped>
.agent-sidebar {
  width: 272px;
  flex-shrink: 0;
  height: 100%;
  background: var(--agent-surface);
  border-right: 1px solid var(--agent-border);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.sidebar-header {
  padding: 14px 16px;
  border-bottom: 1px solid var(--agent-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.brand-wrap {
  display: flex;
  align-items: center;
  gap: 10px;
}

.brand-badge {
  width: 32px;
  height: 32px;
  border-radius: 9px;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #fff;
  font-weight: 700;
  font-size: 13px;
  display: flex;
  align-items: center;
  justify-content: center;
  letter-spacing: 0.5px;
}

.brand-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--agent-text);
  line-height: 1.2;
}

.brand-sub {
  font-size: 11px;
  color: var(--agent-text-muted);
}

.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 10px;
  font-weight: 600;
  padding: 3px 8px;
  border-radius: 999px;
  background: #fef2f2;
  color: #dc2626;
}

.status-pill.online {
  background: #ecfdf5;
  color: #059669;
}

.sidebar-section {
  padding: 14px 14px 10px;
  border-bottom: 1px solid var(--agent-border);
}

.flex-section {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.section-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--agent-text-secondary);
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.section-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

.count-badge {
  font-size: 11px;
  background: var(--agent-surface-subtle);
  color: var(--agent-text-secondary);
  padding: 1px 6px;
  border-radius: 999px;
}

.project-opt {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.project-opt-name {
  overflow: hidden;
  text-overflow: ellipsis;
}

.project-opt-sub {
  font-size: 11px;
  color: var(--agent-text-muted);
}

.mini-progress-card {
  background: var(--agent-primary-soft);
  border-radius: 8px;
  padding: 8px 10px;
  margin-bottom: 8px;
}

.mini-progress-text {
  font-size: 11px;
  color: var(--agent-primary);
  margin-bottom: 5px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.material-list {
  flex: 1;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.material-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid transparent;
  background: var(--agent-bg);
  cursor: pointer;
  transition: all 0.15s ease;
}

.material-item:hover {
  border-color: var(--agent-border-strong);
}

.material-item.bound {
  background: var(--agent-primary-soft);
  border-color: #c7d2fe;
}

.material-meta {
  min-width: 0;
  flex: 1;
}

.material-name {
  font-size: 12px;
  font-weight: 500;
  color: var(--agent-text);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.material-sub {
  font-size: 11px;
  color: var(--agent-text-muted);
  display: flex;
  gap: 4px;
  margin-top: 2px;
}

.status-text.ready {
  color: var(--agent-success);
}
.status-text.parsing {
  color: var(--agent-warning);
}
.status-text.failed {
  color: var(--agent-danger);
}

.event-feed {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 118px;
  overflow-y: auto;
}

.event-row {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  padding: 5px 8px;
  border-radius: 6px;
  background: var(--agent-bg);
}

.event-type {
  font-weight: 600;
  color: var(--agent-primary);
  flex-shrink: 0;
}

.event-msg {
  flex: 1;
  min-width: 0;
  color: var(--agent-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.event-pct {
  font-size: 10px;
  color: var(--agent-text-muted);
  flex-shrink: 0;
}

.empty-hint {
  font-size: 12px;
  color: var(--agent-text-muted);
  text-align: center;
  padding: 12px 6px;
}

.sidebar-footer {
  padding: 10px 14px;
  background: var(--agent-bg);
}

.footer-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 4px;
}

.footer-chip {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 6px;
  background: #ecfdf5;
  color: #059669;
}

.footer-chip.mock {
  background: #fffbeb;
  color: #d97706;
}

.swagger-link {
  font-size: 12px;
  color: var(--agent-primary);
  text-decoration: none;
  font-weight: 500;
}

.swagger-link:hover {
  text-decoration: underline;
}

.footer-teacher {
  font-size: 11px;
  color: var(--agent-text-muted);
}
</style>
