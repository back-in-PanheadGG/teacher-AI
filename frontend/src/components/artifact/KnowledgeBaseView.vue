<template>
  <section class="knowledge-stage">
    <div class="toolbar">
      <el-select v-model="usageTag" size="small" class="usage-select" aria-label="资料用途"
        placeholder="选择或输入用途" allow-create filterable default-first-option>
        <el-option v-for="tag in USAGE_TAG_OPTIONS" :key="tag" :label="tag" :value="tag" />
      </el-select>
      <el-upload :show-file-list="false" :http-request="handleKnowledgeUpload" :accept="MATERIAL_ACCEPT"
        :disabled="uploadingMaterial || !projectId">
        <el-button size="small" type="primary" :loading="uploadingMaterial">上传教学资料</el-button>
      </el-upload>
      <el-button size="small" :disabled="!projectId" @click="emit('refresh-materials')">刷新资料</el-button>
    </div>

    <el-table :data="materials" row-key="materialId" size="small" class="materials-table" height="100%"
      empty-text="暂无教学资料">
      <el-table-column label="文件名" min-width="110">
        <template #default="{ row }">
          <span>{{ row.fileName }}</span>
          <div v-if="row.status === 'FAILED'" class="parse-error">
            {{ row.errorMsg || '资料解析失败' }}。请检查文件后重新上传。
          </div>
        </template>
      </el-table-column>
      <el-table-column label="用途" width="74" show-overflow-tooltip>
        <template #default="{ row }"><span class="usage-badge">{{ row.usageTag || '—' }}</span></template>
      </el-table-column>
      <el-table-column label="状态" width="76">
        <template #default="{ row }">
          <span class="status-badge" :class="statusMeta[row.status]?.tone || 'pending'">
            <span aria-hidden="true">●</span> {{ statusMeta[row.status]?.label || row.status || '未知' }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="切片" width="48" align="right">
        <template #default="{ row }"><span class="count">{{ row.chunkCount ?? '—' }}</span></template>
      </el-table-column>
      <el-table-column label="操作" width="136" align="right">
        <template #default="{ row }">
          <el-button link type="primary" size="small" :disabled="row.status !== 'READY'" @click="openChunks(row)">切片</el-button>
          <el-button link type="warning" size="small" :loading="reindexingMaterialId === row.materialId"
            :disabled="row.status === 'PARSING' || !!reindexingMaterialId" @click="reindexMaterial(row)">
            {{ row.status === 'FAILED' ? '重试' : '重索引' }}
          </el-button>
          <el-button link type="danger" size="small" :loading="deletingMaterialId === row.materialId"
            :disabled="!!deletingMaterialId" @click="deleteMaterial(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-drawer v-model="chunkDrawerVisible" :title="`证据切片 · ${selectedMaterialName}`" size="min(620px, 92vw)">
      <div v-loading="loadingChunks" class="chunks" :aria-busy="loadingChunks">
        <el-empty v-if="!loadingChunks && !chunks.length" :description="chunkError ? '切片加载失败' : '暂无证据切片'" />
        <article v-for="chunk in chunks" :key="chunk.chunkId" class="chunk-card">
          <header>
            <span class="chunk-id">{{ chunk.chunkId }}</span>
            <span v-if="chunk.sourceLocator" class="locator">{{ chunk.sourceLocator }}</span>
          </header>
          <p>{{ chunk.content }}</p>
        </article>
      </div>
    </el-drawer>
  </section>
</template>

<script setup>
import { ref, watch } from 'vue'
import { ElMessage, ElMessageBox, ElTable, ElTableColumn } from 'element-plus'
import { materialApi } from '../../api/endpoints'
import { useRevisionGuard } from '../../composables/useRevisionGuard'
import { MATERIAL_ACCEPT, USAGE_TAG_OPTIONS } from '../../constants/workspace'

const props = defineProps({
  projectId: { type: String, required: true },
  materials: { type: Array, required: true },
})
const emit = defineEmits(['refresh-materials'])
const statusMeta = {
  READY: { label: '已就绪', tone: 'ready' },
  FAILED: { label: '解析失败', tone: 'failed' },
  PARSING: { label: '解析中', tone: 'pending' },
  PENDING: { label: '等待解析', tone: 'pending' },
}
const usageTag = ref(USAGE_TAG_OPTIONS[1])
const uploadingMaterial = ref(false)
const reindexingMaterialId = ref('')
const deletingMaterialId = ref('')
const chunkDrawerVisible = ref(false)
const selectedMaterialName = ref('')
const chunks = ref([])
const loadingChunks = ref(false)
const chunkError = ref(false)
const chunkGuard = useRevisionGuard()
const projectGuard = useRevisionGuard()

watch(() => props.projectId, () => {
  projectGuard.invalidate()
  chunkGuard.invalidate()
  chunkDrawerVisible.value = false
  loadingChunks.value = false
  chunks.value = []
})

async function handleKnowledgeUpload({ file }) {
  if (!props.projectId || uploadingMaterial.value) return
  const revision = projectGuard.current()
  uploadingMaterial.value = true
  try {
    const res = await materialApi.upload(props.projectId, file, usageTag.value)
    ElMessage.success(`已提交解析任务 · ${res.taskId}`)
    if (projectGuard.isCurrent(revision)) emit('refresh-materials')
    return res
  } catch (error) {
    console.warn('上传教学资料失败', error)
    throw error
  } finally {
    uploadingMaterial.value = false
  }
}

async function openChunks(row) {
  const request = chunkGuard.next()
  selectedMaterialName.value = row.fileName
  chunks.value = []
  chunkError.value = false
  loadingChunks.value = true
  chunkDrawerVisible.value = true
  try {
    const page = await materialApi.chunks(row.materialId)
    if (chunkGuard.isCurrent(request)) chunks.value = page?.items || []
  } catch (error) {
    if (chunkGuard.isCurrent(request)) chunkError.value = true
    console.warn('加载证据切片失败', error)
  } finally {
    if (chunkGuard.isCurrent(request)) loadingChunks.value = false
  }
}

async function reindexMaterial(row) {
  if (reindexingMaterialId.value || row.status === 'PARSING') return
  const revision = projectGuard.current()
  reindexingMaterialId.value = row.materialId
  try {
    const res = await materialApi.reindex(row.materialId)
    ElMessage.success(`已重新提交解析任务 · ${res.taskId}`)
    if (projectGuard.isCurrent(revision)) emit('refresh-materials')
  } catch (error) {
    console.warn('重新索引资料失败', error)
  } finally {
    reindexingMaterialId.value = ''
  }
}

async function deleteMaterial(row) {
  if (deletingMaterialId.value) return
  const revision = projectGuard.current()
  deletingMaterialId.value = row.materialId
  try {
    await ElMessageBox.confirm(`确定删除资料“${row.fileName}”吗？删除后将无法在备课对话中引用。`, '删除确认', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
    if (!projectGuard.isCurrent(revision)) return
    await materialApi.remove(row.materialId)
    ElMessage.success('资料已删除')
    if (projectGuard.isCurrent(revision)) emit('refresh-materials')
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') console.warn('删除教学资料失败', error)
  } finally {
    deletingMaterialId.value = ''
  }
}
</script>

<style scoped>
.parse-error { color: var(--el-color-danger); overflow-wrap: anywhere; font-size: 12px; }
.knowledge-stage {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
  gap: 14px;
  padding: 14px 16px 16px;
  background: var(--bg-canvas);
}
.toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.usage-select { width: 150px; }
.materials-table {
  flex: 1;
  min-height: 0;
  border: 1px solid var(--border-subtle);
  border-radius: var(--agent-radius);
  --el-table-header-bg-color: var(--bg-subtle);
  --el-table-row-hover-bg-color: var(--bg-elevated);
}
.usage-badge, .status-badge, .locator {
  padding: 2px 6px;
  border-radius: 999px;
  font-size: 11px;
}
.usage-badge { background: var(--bg-subtle); color: var(--text-secondary); }
.status-badge { display: inline-flex; align-items: center; gap: 4px; white-space: nowrap; }
.status-badge span { font-size: 8px; }
.ready { color: var(--status-success); background: var(--status-success-soft); }
.failed { color: var(--status-danger); background: var(--status-danger-soft); }
.pending { color: var(--status-warning); background: var(--status-warning-soft); }
.count { font-variant-numeric: tabular-nums; }
.chunks { display: grid; gap: 12px; min-height: 140px; }
.chunk-card {
  padding: 12px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--agent-radius);
  background: var(--bg-surface);
  color: var(--text-primary);
}
.chunk-card header { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.chunk-id { color: var(--text-secondary); font: 11px var(--font-mono); overflow-wrap: anywhere; }
.locator { color: var(--accent); background: var(--accent-soft); }
.chunk-card p { margin: 10px 0 0; white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
