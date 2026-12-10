<template>
  <div>
    <el-row :gutter="16" style="margin-bottom: 16px">
      <el-col :span="10">
        <el-input v-model="usageTag" placeholder="输入资料引用用途，如：主教材 / 参考课件 / 实验指导">
          <template #prepend>资料用途</template>
        </el-input>
      </el-col>
      <el-col :span="14">
        <el-upload
          :show-file-list="false"
          :http-request="handleUpload"
          accept=".pdf,.pptx,.docx,.txt,.md,.mp3,.wav,.mp4"
          style="display: inline-block; margin-right: 12px"
        >
          <el-button type="primary" :loading="uploading">上传教学资料</el-button>
        </el-upload>
        <el-button @click="loadMaterials">刷新列表</el-button>
      </el-col>
    </el-row>

    <el-card v-if="activeParseTask" shadow="never" style="margin-bottom: 16px">
      <div style="margin-bottom: 8px">
        当前解析任务 <code>{{ activeParseTask.taskId }}</code>：{{ activeParseTask.message }}
      </div>
      <el-progress
        :percentage="activeParseTask.progress || 0"
        :status="progressStatus(activeParseTask.status)"
      />
    </el-card>

    <el-table :data="materials" border stripe v-loading="loading">
      <el-table-column prop="fileName" label="文件名" min-width="220" />
      <el-table-column prop="fileType" label="格式" width="90" />
      <el-table-column prop="usageTag" label="引用用途" width="140" />
      <el-table-column label="解析状态" width="120">
        <template #default="{ row }">
          <el-tag :type="statusTagType(row.status)">{{ row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="chunkCount" label="切片数" width="90" />
      <el-table-column prop="errorMsg" label="错误信息" min-width="150" show-overflow-tooltip />
      <el-table-column label="操作" width="180" fixed="right">
        <template #default="{ row }">
          <el-button size="small" link type="primary" @click="openChunks(row)">查看切片</el-button>
          <el-button size="small" link type="danger" @click="deleteMaterial(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-drawer v-model="chunkDrawerVisible" :title="`切片预览 - ${selectedMaterialName}`" size="45%">
      <el-table :data="chunks" border size="small">
        <el-table-column prop="chunkId" label="Chunk ID" width="130" />
        <el-table-column prop="sourceLocator" label="来源定位" width="100" />
        <el-table-column prop="content" label="切片正文" />
      </el-table>
    </el-drawer>
  </div>
</template>

<script setup>
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { materialApi } from '../api/endpoints'

const props = defineProps({
  projectId: { type: String, required: true },
  latestTaskEvent: { type: Object, default: null },
})

const emit = defineEmits(['materials-updated'])

const usageTag = ref('参考课件')
const materials = ref([])
const loading = ref(false)
const uploading = ref(false)
const activeParseTask = ref(null)

const chunkDrawerVisible = ref(false)
const selectedMaterialName = ref('')
const chunks = ref([])

function statusTagType(status) {
  if (status === 'READY') return 'success'
  if (status === 'FAILED') return 'danger'
  if (status === 'PARSING') return 'warning'
  return 'info'
}

function progressStatus(status) {
  if (status === 'SUCCEEDED') return 'success'
  if (status === 'FAILED') return 'exception'
  return undefined
}

async function loadMaterials() {
  if (!props.projectId) return
  loading.value = true
  try {
    const list = await materialApi.list(props.projectId)
    materials.value = list || []
    emit('materials-updated', materials.value)
  } finally {
    loading.value = false
  }
}

async function handleUpload({ file }) {
  uploading.value = true
  try {
    const res = await materialApi.upload(props.projectId, file, usageTag.value)
    ElMessage.success(`已提交解析任务: ${res.taskId}`)
    activeParseTask.value = {
      taskId: res.taskId,
      status: 'PENDING',
      progress: 5,
      message: `文件 ${file.name} 已进入解析队列`,
    }
    await loadMaterials()
  } finally {
    uploading.value = false
  }
}

async function openChunks(row) {
  selectedMaterialName.value = row.fileName
  const page = await materialApi.chunks(row.materialId)
  chunks.value = page?.items || []
  chunkDrawerVisible.value = true
}

async function deleteMaterial(row) {
  await materialApi.remove(row.materialId)
  ElMessage.success('资料已删除')
  await loadMaterials()
}

watch(
  () => props.projectId,
  () => {
    activeParseTask.value = null
    loadMaterials()
  },
  { immediate: true },
)

watch(
  () => props.latestTaskEvent,
  (evt) => {
    if (!evt || evt.projectId !== props.projectId || evt.taskType !== 'PARSE') return
    activeParseTask.value = evt
    if (evt.status === 'SUCCEEDED' || evt.status === 'FAILED' || evt.status === 'RUNNING') {
      loadMaterials()
    }
  },
)
</script>
