<template>
  <aside class="artifact-pane">
    <header class="artifact-header">
      <div class="mode-tabs" role="tablist" aria-label="画布视图切换" @keydown="switchTab">
        <button
          v-for="tab in tabs"
          :id="`${tabId}-${tab.key}`"
          :key="tab.key"
          class="mode-tab"
          type="button"
          role="tab"
          :aria-controls="`${tabId}-panel-${tab.key}`"
          :aria-selected="mode === tab.key"
          :tabindex="mode === tab.key ? 0 : -1"
          @click="emit('update:mode', tab.key)"
        >
          {{ tab.label }}
          <span v-if="tab.badge != null" class="tab-pill">{{ tab.badge }}</span>
        </button>
      </div>
    </header>

    <div v-show="mode === 'canvas'" :id="`${tabId}-panel-canvas`" class="pane-body"
      role="tabpanel" :aria-labelledby="`${tabId}-canvas`">
      <LessonCanvasView
        :key="projectId"
        :project-id="projectId"
        :subject="subject"
        :materials="materials"
        :active="mode === 'canvas' && visible"
        :versions="versions"
        :selected-version-id="selectedVersionId"
        :current-version-no="currentVersionNo"
        :snapshot="snapshot"
        :snapshot-error="snapshotError"
        :loading-versions="loadingVersions"
        :loading-snapshot="loadingSnapshot"
        @select-version="loadSnapshot"
        @retry-snapshot="retryFailedSnapshot"
        @refresh-versions="refreshVersions"
        @version-patched="refreshVersions"
        @jump-to-sandbox="jumpToSandbox"
      />
    </div>
    <div v-if="hasRunnableCode" v-show="mode === 'sandbox'" :id="`${tabId}-panel-sandbox`" class="pane-body"
      role="tabpanel" :aria-labelledby="`${tabId}-sandbox`">
      <CodeSandboxView
        :project-id="projectId"
        :version-id="selectedVersionId"
        :code-blocks="codeBlocks"
        v-model:selected-code-block-id="selectedCodeBlockId"
      />
    </div>
    <div v-show="mode === 'knowledge'" :id="`${tabId}-panel-knowledge`" class="pane-body"
      role="tabpanel" :aria-labelledby="`${tabId}-knowledge`">
      <KnowledgeBaseView v-if="knowledgeOpened" :project-id="projectId" :materials="materials" @refresh-materials="emit('refresh-materials')" />
    </div>
  </aside>
</template>

<script setup>
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref, useId, watch } from 'vue'
import { lessonApi } from '../api/endpoints'
import { useRevisionGuard } from '../composables/useRevisionGuard'
import { resolveArtifactTabs, runnableCodeBlocks } from '../kernel/lessonKernel'
import LessonCanvasView from './artifact/LessonCanvasView.vue'
import CodeSandboxView from './artifact/CodeSandboxView.vue'
const KnowledgeBaseView = defineAsyncComponent(() => import('./artifact/KnowledgeBaseView.vue'))

const props = defineProps({
  projectId: { type: String, required: true },
  subject: { type: String, default: '' },
  visible: { type: Boolean, default: true },
  mode: { type: String, default: 'canvas' },
  materials: { type: Array, default: () => [] },
})
const emit = defineEmits(['update:mode', 'refresh-materials'])
const knowledgeOpened = ref(false)
watch(() => props.mode, mode => {
  if (mode === 'knowledge') knowledgeOpened.value = true
}, { immediate: true })
const tabId = useId()
const versions = ref([])
const selectedVersionId = ref('')
const snapshot = ref(null)
const snapshotError = ref(null)
const loadingVersions = ref(false)
const loadingSnapshot = ref(false)
const selectedCodeBlockId = ref('')
const versionsGuard = useRevisionGuard()
const snapshotGuard = useRevisionGuard()

const currentVersionNo = computed(() => snapshot.value?.versionNo ??
  versions.value.find((version) => version.versionId === selectedVersionId.value)?.versionNo)
const codeBlocks = computed(() => runnableCodeBlocks(snapshot.value))
const hasRunnableCode = computed(() => codeBlocks.value.length > 0)
const tabs = computed(() => resolveArtifactTabs({
  versionNo: currentVersionNo.value,
  codeBlockCount: codeBlocks.value.length,
  materialCount: props.materials.length,
}))

function switchTab(event) {
  if (!['ArrowLeft', 'ArrowRight'].includes(event.key)) return
  event.preventDefault()
  const index = tabs.value.findIndex((tab) => tab.key === props.mode)
  const offset = event.key === 'ArrowLeft' ? -1 : 1
  const next = (index + offset + tabs.value.length) % tabs.value.length
  emit('update:mode', tabs.value[next].key)
  event.currentTarget.querySelectorAll('[role="tab"]')[next]?.focus()
}

async function refreshVersions(preferVersionId = '') {
  const request = versionsGuard.next()
  const projectId = props.projectId
  if (!projectId) return
  loadingVersions.value = true
  try {
    const list = await lessonApi.listVersions(projectId)
    if (!versionsGuard.isCurrent(request) || projectId !== props.projectId) return
    versions.value = list || []
    snapshotError.value = null
    const target = versions.value.find((version) => version.versionId === preferVersionId)
      || versions.value.find((version) => version.versionId === selectedVersionId.value)
      || versions.value[0]
    await loadSnapshot(target?.versionId || '')
  } catch (error) {
    if (versionsGuard.isCurrent(request) && projectId === props.projectId) {
      snapshotError.value = {
        versionId: preferVersionId || selectedVersionId.value || '',
        message: error?.userMessage || error?.message || '加载版本列表失败，请检查网络后重试。',
        category: error?.errorCategory || 'NETWORK',
        isVersionList: true,
      }
    }
    console.warn('刷新课时版本失败', error)
  } finally {
    if (versionsGuard.isCurrent(request)) loadingVersions.value = false
  }
}

async function loadSnapshot(versionId) {
  const request = snapshotGuard.next()
  const projectId = props.projectId
  if (!versionId) {
    selectedVersionId.value = ''
    snapshot.value = null
    snapshotError.value = null
    loadingSnapshot.value = false
    return
  }

  // 同项目切换版本时保留已成功加载的画布与选择器状态，直到新版本加载成功后再原子切换；
  // 若网络断开或加载失败，画布与选择器保持一致，不清空当前有效内容。
  const hasLoadedSameProject = snapshot.value && snapshot.value.projectId === projectId
  if (!hasLoadedSameProject) {
    selectedVersionId.value = versionId
    snapshot.value = null
  }
  snapshotError.value = null
  loadingSnapshot.value = true
  try {
    const data = await lessonApi.getVersion(versionId)
    if (snapshotGuard.isCurrent(request) && projectId === props.projectId) {
      selectedVersionId.value = versionId
      snapshot.value = data
      snapshotError.value = null
    }
  } catch (error) {
    if (snapshotGuard.isCurrent(request) && projectId === props.projectId) {
      snapshotError.value = {
        versionId,
        message: error?.userMessage || error?.message || '课时快照加载失败，请重试。',
        category: error?.errorCategory || 'NETWORK',
        isVersionList: false,
      }
    }
    console.warn('加载课时快照失败', error)
  } finally {
    if (snapshotGuard.isCurrent(request)) loadingSnapshot.value = false
  }
}

function retryFailedSnapshot() {
  const err = snapshotError.value
  if (!err) {
    void refreshVersions(selectedVersionId.value)
    return
  }
  if (err.isVersionList || !err.versionId) {
    void refreshVersions(err.versionId)
  } else {
    void loadSnapshot(err.versionId)
  }
}

function jumpToSandbox(blockId) {
  if (!hasRunnableCode.value) return
  selectedCodeBlockId.value = blockId
  emit('update:mode', 'sandbox')
}

function handleOnline() {
  if (snapshotError.value && ['OFFLINE', 'NETWORK', 'TIMEOUT'].includes(snapshotError.value.category)) {
    retryFailedSnapshot()
  }
}

onMounted(() => {
  window.addEventListener('online', handleOnline)
})

onBeforeUnmount(() => {
  window.removeEventListener('online', handleOnline)
})

watch(() => props.projectId, () => {
  versionsGuard.invalidate()
  snapshotGuard.invalidate()
  versions.value = []
  selectedVersionId.value = ''
  selectedCodeBlockId.value = ''
  snapshot.value = null
  snapshotError.value = null
  loadingVersions.value = false
  loadingSnapshot.value = false
  if (props.mode === 'sandbox') {
    emit('update:mode', 'canvas')
  }
  refreshVersions()
}, { immediate: true })

watch(codeBlocks, (list) => {
  if (!list.some((block) => block.blockId === selectedCodeBlockId.value)) {
    selectedCodeBlockId.value = list[0]?.blockId || ''
  }
  if (!list.length && props.mode === 'sandbox') {
    emit('update:mode', 'canvas')
  }
})

watch(() => props.mode, (mode) => {
  if (mode === 'sandbox' && !hasRunnableCode.value) {
    emit('update:mode', 'canvas')
  }
})

defineExpose({ refreshVersions })
</script>

<style scoped>
.artifact-pane {
  display: flex;
  flex-direction: column;
  width: 100%;
  height: 100%;
  min-height: 0;
  background: var(--bg-surface);
  color: var(--text-primary);
}
.artifact-header { padding: 12px 16px; border-bottom: 1px solid var(--border-subtle); }
.mode-tabs {
  display: flex;
  width: fit-content;
  gap: 4px;
  padding: 4px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--agent-radius);
  background: var(--bg-subtle);
}
.mode-tabs button {
  padding: 6px 10px;
  border: 0;
  border-radius: calc(var(--agent-radius) / 2);
  background: transparent;
  color: var(--text-secondary);
  font: 600 13px var(--font-sans);
  cursor: pointer;
}
.mode-tabs button[aria-selected="true"] {
  color: var(--accent);
  background: var(--bg-elevated);
  box-shadow: var(--agent-shadow-sm);
}
.mode-tabs button:focus-visible { outline: 2px solid var(--accent); outline-offset: -2px; }
.tab-pill {
  padding: 1px 5px;
  border-radius: 999px;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
}
.pane-body { display: flex; flex: 1; flex-direction: column; min-height: 0; min-width: 0; }
</style>
