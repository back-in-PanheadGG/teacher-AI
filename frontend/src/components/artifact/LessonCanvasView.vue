<template>
  <section class="lesson-stage">
    <div class="toolbar">
      <el-select :model-value="selectedVersionId" aria-label="课时版本" placeholder="选择课时版本"
        size="small" class="version-select" :disabled="loadingVersions || patching" @change="emit('select-version', $event)">
        <el-option v-for="v in versions" :key="v.versionId"
          :label="`v${v.versionNo} · ${v.commitNote || ''}`" :value="v.versionId" />
      </el-select>
      <el-button size="small" :loading="loadingVersions" :disabled="patching" @click="emit('refresh-versions')">刷新</el-button>
      <el-button v-if="isHistoricalVersion" size="small" type="warning" plain :loading="patching" @click="handleRestore">
        撤销并恢复此版本
      </el-button>
      <el-segmented v-model="subView" :options="viewOptions" size="small" aria-label="教案画布子视图" />
      <el-dropdown trigger="click" @command="handleExport">
        <el-button size="small" :loading="exporting" :disabled="!selectedVersionId" type="primary" plain>
          导出课件 ▾
        </el-button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item v-for="format in EXPORT_FORMATS" :key="format" :command="format">
              {{ format }}
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>

    <div v-if="snapshotError" class="snapshot-error-banner" role="alert">
      <div class="snapshot-error-copy">
        <strong>{{ snapshotError.category === 'OFFLINE' ? '网络已断开' : '加载失败' }}：</strong>
        <span>{{ snapshotError.message }}</span>
        <span v-if="snapshot">（已保留当前展示的 v{{ snapshot.versionNo }} 画布）</span>
      </div>
      <el-button size="small" type="primary" plain :loading="loadingSnapshot || loadingVersions" @click="emit('retry-snapshot')">
        重试加载
      </el-button>
    </div>

    <div v-if="!selectedVersionId && !snapshot" v-loading="loadingVersions" class="lesson-empty">
      <el-empty :description="snapshotError ? '当前无法获取课时版本，恢复网络后请点击重试。' : '暂无课时版本，请在左侧对话中生成课时。'">
        <el-button v-if="snapshotError" type="primary" size="small" @click="emit('retry-snapshot')">重试</el-button>
      </el-empty>
    </div>

    <div v-else class="lesson-content">
      <InteractiveLessonView v-if="snapshot" :key="snapshot.versionId || selectedVersionId" :snapshot="snapshot"
        :project-id="projectId" :subject="subject" :materials="materials"
        :active="subView === 'interactive' && active" @revise="openPatch" />
      <div v-else-if="subView === 'interactive'" v-loading="loadingSnapshot" class="lesson-empty">
        <el-empty v-if="!loadingSnapshot" description="课时快照加载失败，请点击重试。">
          <el-button type="primary" size="small" @click="emit('retry-snapshot')">重试</el-button>
        </el-empty>
      </div>

      <template v-if="publishOpened">
        <ScriptPublishView v-if="snapshot && snapshot.versionId === selectedVersionId"
          v-show="subView === 'publish'" :key="snapshot.versionId"
          :project-id="projectId" :snapshot="snapshot" :subject="subject" :active="active && subView === 'publish'" />
        <div v-else-if="subView === 'publish'" v-loading="loadingSnapshot" class="lesson-empty">等待加载所选版本</div>
      </template>

      <div v-if="subView === 'preview'" class="preview">
        <div class="preview-bar">
          <el-button size="small" text :disabled="iframeLoading" @click="loadPreviewHtml">刷新预览</el-button>
          <button type="button" class="preview-link" :disabled="iframeLoading || !selectedVersionId" @click="openPreviewInNewWindow">
            新窗口打开预览 ↗
          </button>
        </div>
        <div v-if="previewError" class="snapshot-error-banner" role="alert">
          <div class="snapshot-error-copy">
            <strong>预览加载失败：</strong>
            <span>{{ previewError }}</span>
          </div>
          <el-button size="small" type="primary" plain :loading="iframeLoading" @click="loadPreviewHtml">重试</el-button>
        </div>
        <div class="document-frame" :aria-busy="iframeLoading">
          <iframe v-if="previewHtml" :key="previewRenderKey" :srcdoc="previewHtml" title="课时 HTML 预览" sandbox="allow-scripts"
            @load="iframeLoading = false" @error="iframeLoading = false" />
          <div v-if="iframeLoading" class="preview-loading" role="status">正在加载课时预览…</div>
        </div>
      </div>

      <div v-show="subView === 'patch'" v-loading="loadingSnapshot" class="patch-layout">
        <section class="block-outline" aria-label="稳定块大纲">
          <h3>稳定块大纲</h3>
          <p v-if="!snapshot?.blocks?.length" class="muted">当前版本暂无可修订的块。</p>
          <div v-for="b in snapshot?.blocks || []" :key="b.blockId" class="block-item">
            <button type="button" class="block-card" :aria-pressed="patchForm.blockId === b.blockId"
              :disabled="patching" @click="selectBlock(b)">
              <span class="block-meta">
                <span class="type-badge" :class="{ 'type-code': b.blockType === 'CODE' }">{{ b.blockType }}</span>
              </span>
              <strong>{{ b.title }}</strong>
              <span class="cite-badge">引用 {{ b.citedChunkIds?.length || 0 }} 条依据</span>
            </button>
            <button v-if="b.blockType === 'CODE' && b.codePayload?.sourceCode?.trim()" type="button" class="jump-button"
              @click="emit('jump-to-sandbox', b.blockId)">去沙箱调试 →</button>
          </div>
        </section>

        <section class="patch-editor">
          <div class="editor-heading">
            <h3>块级局部修订</h3>
            <span class="lock-badge">不可变版本保护</span>
          </div>
          <div class="patch-meta mono-sm">
            <span>当前版本 v{{ snapshot?.versionNo ?? '—' }}</span>
          </div>
          <el-form label-position="top" size="small" :disabled="patching" @submit.prevent>
            <el-form-item label="修订模式">
              <el-radio-group v-model="patchForm.mode">
                <el-radio-button value="AI_PATCH">AI 局部改写</el-radio-button>
                <el-radio-button value="MANUAL">手动改写</el-radio-button>
              </el-radio-group>
            </el-form-item>
            <el-form-item :label="patchForm.mode === 'AI_PATCH' ? '给 Agent 的修改意见' : '新正文（Markdown）'">
              <el-input v-model="patchForm.instructionOrContent" type="textarea" :rows="8" />
            </el-form-item>
            <el-button type="primary" :loading="patching"
              :disabled="!patchForm.blockId || loadingSnapshot || loadingVersions" @click="submitPatch">
              提交修订（生成 v{{ nextVersionNo }} 快照）
            </el-button>
          </el-form>
        </section>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  downloadAuthenticatedExport,
  fetchAuthenticatedPreviewHtml,
  lessonApi,
} from '../../api/endpoints'
import { createPreviewWindowManager } from '../../api/resourceClient'
import { EXPORT_FORMATS } from '../../constants/workspace'
import InteractiveLessonView from './InteractiveLessonView.vue'
import ScriptPublishView from './ScriptPublishView.vue'

const props = defineProps({
  projectId: { type: String, required: true },
  subject: { type: String, default: '' },
  materials: { type: Array, default: () => [] },
  versions: { type: Array, required: true },
  selectedVersionId: { type: String, required: true },
  currentVersionNo: { type: [Number, String], default: null },
  snapshot: { type: Object, default: null },
  snapshotError: { type: Object, default: null },
  loadingVersions: Boolean,
  loadingSnapshot: Boolean,
  active: Boolean,
})
const emit = defineEmits(['select-version', 'retry-snapshot', 'refresh-versions', 'version-patched', 'jump-to-sandbox'])
const viewOptions = [
  { label: '交互课程页', value: 'interactive' },
  { label: '块级改写', value: 'patch' },
  { label: '原始 HTML 预览', value: 'preview' },
  { label: '脚本发布', value: 'publish' },
]
const subView = ref('interactive')
const publishOpened = ref(false)
watch(subView, view => {
  if (view === 'publish') publishOpened.value = true
})
const cacheBust = ref(Date.now())
const iframeLoading = ref(false)
const previewHtml = ref('')
const previewError = ref('')
const previewRenderKey = ref(0)
let previewRequestSeq = 0
let previewAbortController = null
const previewWindowManager = createPreviewWindowManager({ revokeDelayMs: 60_000 })
const exporting = ref(false)
const patching = ref(false)
const patchForm = reactive({ blockId: '', mode: 'AI_PATCH', instructionOrContent: '' })
const nextVersionNo = computed(() => Number(props.currentVersionNo ?? 0) + 1)

function revokeAllBlobUrls() {
  previewWindowManager.revokeAll()
}

async function loadPreviewHtml() {
  const versionId = props.selectedVersionId
  if (!versionId) {
    previewHtml.value = ''
    previewError.value = ''
    iframeLoading.value = false
    return
  }
  previewAbortController?.abort()
  previewAbortController = new AbortController()
  const seq = ++previewRequestSeq
  iframeLoading.value = true
  previewError.value = ''
  try {
    const html = await fetchAuthenticatedPreviewHtml(versionId, cacheBust.value, {
      signal: previewAbortController.signal,
    })
    if (seq !== previewRequestSeq || props.selectedVersionId !== versionId) return
    previewHtml.value = html
    previewRenderKey.value++
  } catch (error) {
    if (error?.name === 'AbortError' || seq !== previewRequestSeq) return
    previewHtml.value = ''
    previewError.value = error?.userMessage || error?.message || '无法加载课时预览，请重试'
    iframeLoading.value = false
  }
}

async function openPreviewInNewWindow() {
  const versionId = props.selectedVersionId
  if (!versionId) return
  try {
    const result = await previewWindowManager.openHtmlPreview(
      () => previewHtml.value || fetchAuthenticatedPreviewHtml(versionId, cacheBust.value),
      { shouldAbort: () => props.selectedVersionId !== versionId },
    )
    if (result.blocked) {
      ElMessage.warning('浏览器拦截了新窗口弹出，请允许弹窗后重试')
    }
  } catch (error) {
    ElMessage.error(error?.userMessage || error?.message || '打开预览窗口失败')
  }
}

watch([() => props.selectedVersionId, () => props.snapshot], () => {
  cacheBust.value = Math.max(Date.now(), cacheBust.value + 1)
  previewHtml.value = ''
  previewError.value = ''
  revokeAllBlobUrls()
  if (subView.value === 'preview' && props.selectedVersionId) {
    void loadPreviewHtml()
  }
}, { immediate: true })

watch(subView, (view) => {
  if (view === 'preview' && props.selectedVersionId) {
    void loadPreviewHtml()
  } else {
    previewAbortController?.abort()
    iframeLoading.value = false
  }
})

onBeforeUnmount(() => {
  previewRequestSeq++
  previewAbortController?.abort()
  revokeAllBlobUrls()
})

watch(() => props.selectedVersionId, () => {
  publishOpened.value = subView.value === 'publish'
  patchForm.blockId = ''
  patchForm.instructionOrContent = ''
})
watch(() => props.snapshot, (snapshot) => {
  const blocks = snapshot?.blocks || []
  if (!blocks.some((block) => block.blockId === patchForm.blockId)) selectBlock(blocks[0])
}, { immediate: true })
watch(() => patchForm.mode, (mode) => {
  if (mode === 'MANUAL' && !patchForm.instructionOrContent.trim()) {
    const block = props.snapshot?.blocks?.find((item) => item.blockId === patchForm.blockId)
    patchForm.instructionOrContent = block?.markdownContent || ''
  }
})

function selectBlock(block) {
  patchForm.blockId = block?.blockId || ''
  if (patchForm.mode === 'MANUAL') patchForm.instructionOrContent = block?.markdownContent || ''
}

function openPatch(blockId) {
  if (patching.value) return
  if (blockId) selectBlock(props.snapshot?.blocks?.find((block) => block.blockId === blockId))
  subView.value = 'patch'
}

async function submitPatch() {
  const baseVersionId = props.selectedVersionId
  if (!baseVersionId || !patchForm.blockId || patching.value || props.loadingSnapshot || props.loadingVersions) return
  const instructionOrContent = patchForm.instructionOrContent.trim()
  if (!instructionOrContent) {
    ElMessage.warning('请输入修改内容或修改意见')
    return
  }
  patching.value = true
  try {
    const commit = await lessonApi.patch(baseVersionId, {
      baseVersionId,
      blockId: patchForm.blockId,
      mode: patchForm.mode,
      instructionOrContent,
    })
    ElMessage.success(`修订成功，已生成 v${commit.versionNo}`)
    if (commit.commitNote && commit.commitNote.includes('复核提示：')) {
      const tip = commit.commitNote.slice(commit.commitNote.indexOf('复核提示：'))
      ElMessage({ type: 'warning', message: tip, duration: 7000, showClose: true })
    }
    patchForm.instructionOrContent = ''
    subView.value = 'interactive'
    emit('version-patched', commit.versionId)
  } catch (error) {
    console.warn('提交块级修订失败', error)
  } finally {
    patching.value = false
  }
}

const isHistoricalVersion = computed(() => {
  if (!props.selectedVersionId || !props.versions?.length) return false
  return props.versions[0]?.versionId !== props.selectedVersionId
})

async function handleRestore() {
  if (!props.selectedVersionId || patching.value) return
  patching.value = true
  try {
    const commit = await lessonApi.restore(props.selectedVersionId)
    ElMessage.success(`已恢复为新版本 v${commit.versionNo}`)
    emit('version-patched', commit.versionId)
  } catch (error) {
    console.warn('恢复历史版本失败', error)
  } finally {
    patching.value = false
  }
}

async function handleExport(format) {
  if (!props.selectedVersionId || exporting.value) return
  exporting.value = true
  try {
    const res = await lessonApi.exportLesson(props.selectedVersionId, format)
    if (res.downloadUrl) {
      const ext = String(format || 'html').toLowerCase()
      const fallbackName = `lesson-v${props.currentVersionNo ?? '1'}.${ext}`
      const { blob, fileName } = await downloadAuthenticatedExport(res.downloadUrl, fallbackName)
      const blobUrl = URL.createObjectURL(blob)
      const link = document.createElement('a')
      link.href = blobUrl
      link.download = fileName
      document.body.appendChild(link)
      try {
        link.click()
      } finally {
        link.remove()
        setTimeout(() => URL.revokeObjectURL(blobUrl), 1000)
      }
    }
    ElMessage.success(`${format} 导出成功`)
  } catch (error) {
    ElMessage.error(error?.userMessage || error?.message || `${format} 导出或下载失败`)
    console.warn('导出课时失败', error)
  } finally {
    exporting.value = false
  }
}
</script>

<style scoped>
.lesson-stage, .lesson-content, .preview {
  display: flex;
  flex: 1;
  min-height: 0;
  flex-direction: column;
}
.lesson-stage { container-type: inline-size; padding: 14px 16px 16px; gap: 14px; }
.toolbar, .block-meta, .editor-heading, .patch-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.version-select { width: clamp(148px, 32%, 196px); }
.toolbar :deep(.el-segmented) { max-width: 100%; overflow-x: auto; }
.preview { gap: 8px; }
.preview-bar { display: flex; justify-content: flex-end; align-items: center; gap: 10px; }
.preview-link, .jump-button { color: var(--accent); font: 600 12px var(--font-sans); border: 0; background: transparent; cursor: pointer; }
.preview-link:disabled { color: var(--text-muted); cursor: not-allowed; }
.document-frame {
  position: relative;
  flex: 1;
  min-height: 0;
  padding: 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--agent-radius);
  background: var(--bg-canvas);
  box-shadow: var(--agent-shadow-sm);
  overflow: hidden;
}
.document-frame iframe { display: block; width: 100%; height: 100%; border: 0; background: var(--bg-surface); }
.preview-loading, .lesson-empty { display: grid; place-items: center; color: var(--text-secondary); }
.snapshot-error-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 9px 12px;
  border: 1px solid var(--status-warning, #e6a23c);
  border-radius: var(--agent-radius);
  background: var(--status-warning-soft, rgba(230, 162, 60, 0.1));
  color: var(--text-primary);
  font-size: 12px;
}
.snapshot-error-copy { overflow-wrap: anywhere; }
.preview-loading { position: absolute; inset: 8px; background: var(--bg-elevated); font: 15px var(--font-serif); }
.lesson-empty { flex: 1; border: 1px dashed var(--border-strong); border-radius: var(--agent-radius); }
.patch-layout {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 3fr);
  gap: 12px;
  flex: 1;
  min-height: 0;
}
.block-outline, .patch-editor {
  overflow: auto;
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--agent-radius);
}
.block-outline { background: var(--bg-canvas); }
.patch-editor { background: var(--bg-elevated); }
h3 { margin: 0 0 12px; font: 600 16px var(--font-serif); }
.editor-heading { margin-bottom: 12px; }
.editor-heading h3 { margin: 0; }
.block-item { margin-bottom: 8px; }
.block-card {
  display: grid;
  gap: 5px;
  width: 100%;
  padding: 9px;
  text-align: left;
  border: 1px solid var(--border-subtle);
  border-radius: calc(var(--agent-radius) / 2);
  background: var(--bg-surface);
  color: var(--text-primary);
  cursor: pointer;
  overflow-wrap: anywhere;
}
.block-card[aria-pressed="true"] { border-color: var(--accent); background: var(--accent-soft); }
.block-card:focus-visible, .jump-button:focus-visible { outline: 2px solid var(--accent); }
.jump-button { padding: 5px 9px; border: 0; background: transparent; cursor: pointer; }
.jump-button:disabled { color: var(--text-muted); cursor: default; }
.type-badge, .lock-badge, .cite-badge { padding: 2px 6px; border-radius: 999px; font-size: 11px; }
.type-badge, .cite-badge { color: var(--status-success); background: var(--status-success-soft); }
.type-code, .lock-badge { color: var(--accent-warm); background: var(--accent-warm-soft); }
.cite-badge { justify-self: start; }
.mono-sm { font: 11px var(--font-mono); }
.muted { color: var(--text-secondary); }
.patch-meta { padding: 8px; margin-bottom: 12px; background: var(--bg-subtle); overflow-wrap: anywhere; }
@container (width < 580px) {
  .patch-layout { grid-template-columns: minmax(0, 1fr); align-content: start; overflow: auto; }
  .block-outline, .patch-editor { overflow: visible; }
}
</style>
