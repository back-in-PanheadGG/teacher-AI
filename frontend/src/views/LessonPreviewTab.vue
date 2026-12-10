<template>
  <div>
    <div class="toolbar">
      <div class="toolbar-left">
        <el-select
          v-model="selectedVersionId"
          placeholder="选择课时版本"
          style="width: 320px"
          @change="loadSnapshot"
        >
          <el-option
            v-for="v in versions"
            :key="v.versionId"
            :label="`v${v.versionNo} · ${v.title} (${v.commitNote})`"
            :value="v.versionId"
          />
        </el-select>
        <el-button @click="refreshVersions()">刷新版本列表</el-button>
      </div>

      <div class="toolbar-right">
        <el-button type="primary" plain :disabled="!selectedVersionId" @click="handleExport('HTML')">
          导出 HTML
        </el-button>
        <el-button type="success" plain :disabled="!selectedVersionId" @click="handleExport('PPTX')">
          导出 PPTX
        </el-button>
        <el-button type="warning" plain :disabled="!selectedVersionId" @click="handleExport('DOCX')">
          导出 DOCX
        </el-button>
      </div>
    </div>

    <el-row :gutter="16">
      <el-col :span="15">
        <el-card shadow="never" header="HTML 课时预览（iframe）">
          <iframe
            v-if="previewUrl"
            :src="previewUrl"
            class="preview-frame"
            title="课时 HTML 预览"
          />
          <el-empty v-else description="暂无可预览的课时版本" />
        </el-card>
      </el-col>

      <el-col :span="9">
        <el-card shadow="never" header="块级局部修改（带 409 基准版本冲突检测）">
          <el-form label-position="top">
            <el-form-item label="当前基准版本 baseVersionId">
              <el-input :model-value="selectedVersionId" disabled />
            </el-form-item>
            <el-form-item label="选择目标块 blockId">
              <el-select v-model="patchForm.blockId" placeholder="请选择要修改的课时块" style="width: 100%">
                <el-option
                  v-for="b in snapshot?.blocks || []"
                  :key="b.blockId"
                  :label="`[${b.blockType}] ${b.blockId} - ${b.title}`"
                  :value="b.blockId"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="修改模式">
              <el-radio-group v-model="patchForm.mode">
                <el-radio value="MANUAL">MANUAL 手改正文</el-radio>
                <el-radio value="AI_PATCH">AI_PATCH 对话补丁</el-radio>
              </el-radio-group>
            </el-form-item>
            <el-form-item label="修改意见或新正文">
              <el-input
                v-model="patchForm.instructionOrContent"
                type="textarea"
                :rows="5"
                placeholder="输入新的块正文或给 AI 的局部修改意见"
              />
            </el-form-item>
            <el-button
              type="primary"
              style="width: 100%"
              :loading="patching"
              :disabled="!selectedVersionId || !patchForm.blockId"
              @click="submitPatch"
            >
              提交局部修改（生成新不可变版本）
            </el-button>
          </el-form>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { lessonApi } from '../api/endpoints'

const props = defineProps({
  projectId: { type: String, required: true },
  latestTaskEvent: { type: Object, default: null },
})

const emit = defineEmits(['version-selected'])

const versions = ref([])
const selectedVersionId = ref('')
const snapshot = ref(null)
const patching = ref(false)
const cacheBust = ref(Date.now())

const patchForm = reactive({
  blockId: '',
  mode: 'AI_PATCH',
  instructionOrContent: '',
})

const previewUrl = computed(() =>
  selectedVersionId.value ? `/api/versions/${selectedVersionId.value}/preview?t=${cacheBust.value}` : '',
)

async function refreshVersions(preferVersionId = '') {
  if (!props.projectId) return
  const list = await lessonApi.listVersions(props.projectId)
  versions.value = list || []
  if (versions.value.length === 0) {
    selectedVersionId.value = ''
    snapshot.value = null
    emit('version-selected', { versionId: '', snapshot: null })
    return
  }
  const target = preferVersionId && versions.value.some((v) => v.versionId === preferVersionId)
    ? preferVersionId
    : versions.value[0].versionId
  selectedVersionId.value = target
  await loadSnapshot(target)
}

async function loadSnapshot(versionId) {
  if (!versionId) return
  const data = await lessonApi.getVersion(versionId)
  snapshot.value = data
  cacheBust.value = Date.now()
  if (data?.blocks?.length > 0 && !data.blocks.some((b) => b.blockId === patchForm.blockId)) {
    patchForm.blockId = data.blocks[0].blockId
  }
  emit('version-selected', { versionId, snapshot: data })
}

async function submitPatch() {
  if (!patchForm.instructionOrContent.trim()) {
    ElMessage.warning('请输入修改内容或修改意见')
    return
  }
  patching.value = true
  try {
    const commit = await lessonApi.patch(selectedVersionId.value, {
      baseVersionId: selectedVersionId.value,
      blockId: patchForm.blockId,
      mode: patchForm.mode,
      instructionOrContent: patchForm.instructionOrContent.trim(),
    })
    ElMessage.success(`修改成功，已生成不可变新版本 v${commit.versionNo}`)
    patchForm.instructionOrContent = ''
    await refreshVersions(commit.versionId)
  } finally {
    patching.value = false
  }
}

async function handleExport(format) {
  if (!selectedVersionId.value) return
  const res = await lessonApi.exportLesson(selectedVersionId.value, format)
  ElMessage.success(`${format} 导出完成，正在下载...`)
  if (res.downloadUrl) {
    const link = document.createElement('a')
    link.href = res.downloadUrl
    link.download = ''
    document.body.appendChild(link)
    link.click()
    document.body.removeChild(link)
  }
}

watch(
  () => props.projectId,
  () => {
    refreshVersions()
  },
  { immediate: true },
)

defineExpose({ refreshVersions })
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
}
.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
.preview-frame {
  width: 100%;
  height: 520px;
  border: 1px solid #e4e7ed;
  border-radius: 4px;
  background: #fff;
}
</style>
