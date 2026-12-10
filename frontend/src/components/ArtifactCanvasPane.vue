<template>
  <aside class="artifact-pane">
    <!-- Top Mode Switcher Bar -->
    <header class="artifact-header">
      <div class="mode-tabs">
        <button
          type="button"
          class="mode-tab"
          :class="{ active: mode === 'canvas' }"
          @click="$emit('update:mode', 'canvas')"
        >
          教案画布
          <span v-if="currentVersionNo" class="tab-pill">v{{ currentVersionNo }}</span>
        </button>
        <button
          type="button"
          class="mode-tab"
          :class="{ active: mode === 'sandbox' }"
          @click="$emit('update:mode', 'sandbox')"
        >
          代码沙箱
          <span v-if="codeBlocks.length" class="tab-pill">{{ codeBlocks.length }}</span>
        </button>
        <button
          type="button"
          class="mode-tab"
          :class="{ active: mode === 'knowledge' }"
          @click="$emit('update:mode', 'knowledge')"
        >
          知识库切片
          <span class="tab-pill">{{ materials.length }}</span>
        </button>
      </div>
    </header>

    <!-- MODE 1: LESSON ARTIFACT CANVAS -->
    <div v-show="mode === 'canvas'" class="pane-body">
      <div class="sub-toolbar">
        <div class="sub-toolbar-left">
          <el-select
            v-model="selectedVersionId"
            size="small"
            placeholder="选择课时版本"
            style="width: 240px"
            @change="loadSnapshot"
          >
            <el-option
              v-for="v in versions"
              :key="v.versionId"
              :label="`v${v.versionNo} · ${v.commitNote}`"
              :value="v.versionId"
            />
          </el-select>
          <el-button size="small" plain @click="refreshVersions()">刷新</el-button>
          <el-segmented v-model="canvasSubView" :options="canvasViewOptions" size="small" />
        </div>

        <el-dropdown trigger="click" @command="handleExport">
          <el-button size="small" type="primary" plain :disabled="!selectedVersionId">
            导出课件 ▾
          </el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="HTML">导出离线 HTML</el-dropdown-item>
              <el-dropdown-item command="PPTX">导出 PPTX 演示稿</el-dropdown-item>
              <el-dropdown-item command="DOCX">导出 DOCX 教案</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>

      <!-- SubView A: HTML Preview iframe -->
      <div v-if="canvasSubView === 'preview'" class="canvas-preview-wrap">
        <iframe
          v-if="previewUrl"
          :src="previewUrl"
          class="artifact-iframe"
          title="课时 HTML 预览"
        />
        <el-empty v-else description="暂无课时版本，请在左侧与 Agent 对话生成" />
      </div>

      <!-- SubView B: Structured Block Scoped Patch Editor -->
      <div v-else class="patch-workspace">
        <div class="block-outline">
          <div class="outline-head">稳定块结构（点击选择修改）</div>
          <div
            v-for="b in snapshot?.blocks || []"
            :key="b.blockId"
            class="block-card"
            :class="{ selected: patchForm.blockId === b.blockId }"
            @click="selectBlockForPatch(b)"
          >
            <div class="block-card-top">
              <el-tag size="small" :type="b.blockType === 'CODE' ? 'warning' : 'primary'" effect="plain">
                {{ b.blockType }}
              </el-tag>
              <span class="mono block-id">{{ b.blockId }}</span>
            </div>
            <div class="block-card-title">{{ b.title }}</div>
            <div class="block-card-foot">
              <span v-if="b.citedChunkIds?.length" class="cite-badge">
                引用 {{ b.citedChunkIds.length }} 条证据
              </span>
              <el-button
                v-if="b.blockType === 'CODE'"
                link
                type="primary"
                size="small"
                @click.stop="jumpToSandbox(b.blockId)"
              >
                去沙箱调试 →
              </el-button>
            </div>
          </div>
        </div>

        <div class="patch-editor">
          <div class="outline-head">
            块级局部修订（提交生成新不可变快照 · 40901 乐观锁保护）
          </div>
          <el-form label-position="top" size="small">
            <el-form-item label="目标块 / 基准版本">
              <div class="patch-meta-line mono">
                <span>block: <strong>{{ patchForm.blockId || '-' }}</strong></span>
                <span>base: <strong>{{ selectedVersionId || '-' }}</strong></span>
              </div>
            </el-form-item>

            <el-form-item label="修订模式">
              <el-radio-group v-model="patchForm.mode">
                <el-radio-button value="AI_PATCH">AI 局部补丁改写</el-radio-button>
                <el-radio-button value="MANUAL">手动改写正文</el-radio-button>
              </el-radio-group>
            </el-form-item>

            <el-form-item :label="patchForm.mode === 'AI_PATCH' ? '给 Agent 的局部修改意见' : '新正文内容 (Markdown)'">
              <el-input
                v-model="patchForm.instructionOrContent"
                type="textarea"
                :rows="8"
                :placeholder="patchForm.mode === 'AI_PATCH'
                  ? '例如：补充一个生活化类比，并强调指针修改先后顺序的常见错误'
                  : '直接编辑该块正文内容，其余未选中块保持 100% 不变'"
              />
            </el-form-item>

            <el-button
              type="primary"
              style="width: 100%"
              :loading="patching"
              :disabled="!selectedVersionId || !patchForm.blockId"
              @click="submitPatch"
            >
              提交修订（生成 v{{ (currentVersionNo || 0) + 1 }} 快照）
            </el-button>
          </el-form>
        </div>
      </div>
    </div>

    <!-- MODE 2: INTERACTIVE CODE SANDBOX -->
    <div v-show="mode === 'sandbox'" class="pane-body sandbox-body">
      <div class="sub-toolbar">
        <div class="sub-toolbar-left">
          <el-select v-model="selectedCodeBlockId" size="small" placeholder="选择课时代码块" style="width: 220px">
            <el-option
              v-for="b in codeBlocks"
              :key="b.blockId"
              :label="`${b.blockId} · ${b.title}`"
              :value="b.blockId"
            />
          </el-select>
          <el-button size="small" type="primary" :disabled="!selectedCodeBlockId" @click="startDebugSession">
            启动沙箱
          </el-button>
        </div>

        <div class="debug-controls">
          <el-button size="small" type="success" :disabled="!debugSessionId" @click="sendDebugCmd('RUN')">运行</el-button>
          <el-button size="small" type="warning" :disabled="!debugSessionId" @click="sendDebugCmd('STEP')">单步</el-button>
          <el-button size="small" type="primary" plain :disabled="!debugSessionId" @click="sendDebugCmd('CONTINUE')">继续</el-button>
          <el-button size="small" type="danger" plain :disabled="!debugSessionId" @click="stopAndCloseDebug">结束</el-button>
        </div>
      </div>

      <div class="sandbox-status-strip">
        <span class="mono">Session: {{ debugSessionId || '未启动' }}</span>
        <span>状态: <strong>{{ debugStatus }}</strong></span>
        <span>暂停行: <strong>{{ currentLine ?? '-' }}</strong></span>
        <span class="sandbox-msg">{{ debugLastMsg || '点击左侧行号设置断点，随后点击“启动沙箱”与“运行”' }}</span>
      </div>

      <div class="code-stage">
        <div v-if="codeLines.length === 0" class="code-empty">
          当前课时版本暂无 CODE 代码块，请先切换包含代码示例的课时版本
        </div>
        <div v-else class="code-viewer mono">
          <div
            v-for="(line, idx) in codeLines"
            :key="idx"
            class="code-line"
            :class="{ paused: currentLine === idx + 1 }"
          >
            <span
              class="gutter"
              :class="{ 'has-bp': breakpoints.includes(idx + 1) }"
              title="点击切换断点"
              @click="toggleBreakpoint(idx + 1)"
            >
              <span v-if="breakpoints.includes(idx + 1)" class="bp-dot">●</span>
              {{ idx + 1 }}
            </span>
            <span class="code-text">{{ line }}</span>
          </div>
        </div>
      </div>

      <div class="inspector-split">
        <div class="inspector-panel">
          <div class="inspector-title">局部变量 Watch（SSE 实时变量表）</div>
          <pre class="inspector-pre mono">{{ JSON.stringify(debugLocals || {}, null, 2) }}</pre>
        </div>
        <div class="inspector-panel">
          <div class="inspector-title">沙箱终端输出（stdout）</div>
          <pre class="inspector-pre mono terminal-out">{{ debugStdout || '// 等待程序输出...' }}</pre>
        </div>
      </div>
    </div>

    <!-- MODE 3: KNOWLEDGE BASE & RAG CHUNKS -->
    <div v-show="mode === 'knowledge'" class="pane-body knowledge-body">
      <div class="sub-toolbar">
        <div class="sub-toolbar-left">
          <el-select v-model="usageTag" size="small" allow-create filterable style="width: 140px">
            <el-option label="主教材" value="主教材" />
            <el-option label="参考课件" value="参考课件" />
            <el-option label="实验指导" value="实验指导" />
            <el-option label="课堂视频" value="课堂视频" />
          </el-select>
          <el-upload
            :show-file-list="false"
            :http-request="handleKnowledgeUpload"
            accept=".pdf,.pptx,.docx,.txt,.md,.mp3,.wav,.mp4"
          >
            <el-button size="small" type="primary" :loading="uploadingMaterial">上传教学资料</el-button>
          </el-upload>
        </div>
        <el-button size="small" plain @click="$emit('refresh-materials')">刷新资料</el-button>
      </div>

      <el-table :data="materials" size="small" border stripe style="flex: 1; width: 100%">
        <el-table-column prop="fileName" label="文件名" min-width="180" show-overflow-tooltip />
        <el-table-column prop="usageTag" label="用途" width="90" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.status === 'READY' ? 'success' : row.status === 'FAILED' ? 'danger' : 'warning'"
            >
              {{ row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="chunkCount" label="切片" width="65" />
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openChunks(row)">切片</el-button>
            <el-button link type="danger" size="small" @click="deleteMaterial(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-drawer v-model="chunkDrawerVisible" :title="`证据切片定位 - ${selectedMaterialName}`" size="46%">
        <el-table :data="chunks" border size="small">
          <el-table-column prop="chunkId" label="Chunk ID" width="130" />
          <el-table-column prop="sourceLocator" label="页码/时间" width="95" />
          <el-table-column prop="content" label="切片正文" />
        </el-table>
      </el-drawer>
    </div>
  </aside>
</template>

<script setup>
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { lessonApi, materialApi, sandboxApi } from '../api/endpoints'

const props = defineProps({
  projectId: { type: String, required: true },
  mode: { type: String, default: 'canvas' },
  materials: { type: Array, default: () => [] },
})

const emit = defineEmits(['update:mode', 'refresh-materials'])

// ---- Lesson Canvas State ----
const versions = ref([])
const selectedVersionId = ref('')
const snapshot = ref(null)
const canvasSubView = ref('preview')
const canvasViewOptions = [
  { label: 'HTML 预览', value: 'preview' },
  { label: '块级改写', value: 'patch' },
]
const cacheBust = ref(Date.now())
const patching = ref(false)
const patchForm = reactive({
  blockId: '',
  mode: 'AI_PATCH',
  instructionOrContent: '',
})

const currentVersionNo = computed(() => snapshot.value?.versionNo || null)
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
    return
  }
  const target =
    preferVersionId && versions.value.some((v) => v.versionId === preferVersionId)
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
  if (data?.blocks?.length && !data.blocks.some((b) => b.blockId === patchForm.blockId)) {
    patchForm.blockId = data.blocks[0].blockId
  }
}

function selectBlockForPatch(block) {
  patchForm.blockId = block.blockId
  if (patchForm.mode === 'MANUAL') {
    patchForm.instructionOrContent = block.markdownContent || ''
  }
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
    ElMessage.success(`修订成功，已生成新版本 v${commit.versionNo}`)
    patchForm.instructionOrContent = ''
    canvasSubView.value = 'preview'
    await refreshVersions(commit.versionId)
  } finally {
    patching.value = false
  }
}

async function handleExport(format) {
  if (!selectedVersionId.value) return
  const res = await lessonApi.exportLesson(selectedVersionId.value, format)
  ElMessage.success(`${format} 导出就绪，正在下载...`)
  if (res.downloadUrl) {
    const link = document.createElement('a')
    link.href = res.downloadUrl
    link.download = ''
    document.body.appendChild(link)
    link.click()
    document.body.removeChild(link)
  }
}

// ---- Code Sandbox State ----
const selectedCodeBlockId = ref('')
const debugSessionId = ref('')
const debugStatus = ref('IDLE')
const debugSourceCode = ref('')
const breakpoints = ref([3])
const currentLine = ref(null)
const debugLocals = ref({})
const debugStdout = ref('')
const debugLastMsg = ref('')
let debugEventSource = null

const codeBlocks = computed(() =>
  (snapshot.value?.blocks || []).filter((b) => b.blockType === 'CODE' && b.codePayload?.sourceCode),
)

const codeLines = computed(() => {
  const code =
    debugSourceCode.value ||
    codeBlocks.value.find((b) => b.blockId === selectedCodeBlockId.value)?.codePayload?.sourceCode ||
    ''
  return code ? code.split(/\r?\n/) : []
})

function jumpToSandbox(blockId) {
  selectedCodeBlockId.value = blockId
  emit('update:mode', 'sandbox')
}

function closeDebugSse() {
  if (debugEventSource) {
    debugEventSource.close()
    debugEventSource = null
  }
}

async function startDebugSession() {
  if (!selectedVersionId.value || !selectedCodeBlockId.value) return
  closeDebugSse()
  const session = await sandboxApi.createSession({
    versionId: selectedVersionId.value,
    codeBlockId: selectedCodeBlockId.value,
  })
  debugSessionId.value = session.sessionId
  debugSourceCode.value = session.sourceCode || ''
  debugStatus.value = session.status || 'READY'
  currentLine.value = null
  debugLocals.value = {}
  debugStdout.value = ''
  debugLastMsg.value = '沙箱已就绪，点击“运行”命中断点或单步执行'

  const teacherId = localStorage.getItem('teacherId') || 'teacher-demo-01'
  debugEventSource = new EventSource(
    `/api/code-sessions/${encodeURIComponent(session.sessionId)}/events?teacherId=${encodeURIComponent(teacherId)}`,
  )
  debugEventSource.addEventListener('debug_event', (evt) => {
    try {
      const data = JSON.parse(evt.data)
      debugStatus.value = data.eventType
      currentLine.value = data.currentLine
      debugLocals.value = data.locals || {}
      if (data.stdoutDelta) {
        debugStdout.value += data.stdoutDelta
      }
      debugLastMsg.value = data.message || ''
    } catch {
      // ignore
    }
  })

  if (breakpoints.value.length > 0) {
    await sendDebugCmd('SET_BREAKPOINT')
  }
  ElMessage.success(`代码沙箱已启动: ${session.sessionId}`)
}

async function toggleBreakpoint(lineNo) {
  const idx = breakpoints.value.indexOf(lineNo)
  if (idx >= 0) {
    breakpoints.value.splice(idx, 1)
  } else {
    breakpoints.value.push(lineNo)
    breakpoints.value.sort((a, b) => a - b)
  }
  if (debugSessionId.value) {
    await sendDebugCmd('SET_BREAKPOINT')
  }
}

async function sendDebugCmd(command) {
  if (!debugSessionId.value) return
  const ack = await sandboxApi.sendCommand(debugSessionId.value, {
    command,
    breakpoints: command === 'SET_BREAKPOINT' ? [...breakpoints.value] : undefined,
  })
  if (ack?.sessionStatus) {
    debugStatus.value = ack.sessionStatus
  }
}

async function stopAndCloseDebug() {
  if (!debugSessionId.value) return
  const sid = debugSessionId.value
  try {
    await sendDebugCmd('STOP')
    await sandboxApi.closeSession(sid)
  } finally {
    closeDebugSse()
    debugSessionId.value = ''
    debugStatus.value = 'STOPPED'
    currentLine.value = null
  }
}

// ---- Knowledge Base State ----
const usageTag = ref('参考课件')
const uploadingMaterial = ref(false)
const chunkDrawerVisible = ref(false)
const selectedMaterialName = ref('')
const chunks = ref([])

async function handleKnowledgeUpload({ file }) {
  uploadingMaterial.value = true
  try {
    const res = await materialApi.upload(props.projectId, file, usageTag.value)
    ElMessage.success(`已提交解析任务: ${res.taskId}`)
    emit('refresh-materials')
  } finally {
    uploadingMaterial.value = false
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
  emit('refresh-materials')
}

watch(
  () => props.projectId,
  () => {
    closeDebugSse()
    debugSessionId.value = ''
    refreshVersions()
  },
  { immediate: true },
)

watch(
  codeBlocks,
  (list) => {
    if (list.length > 0 && !list.some((b) => b.blockId === selectedCodeBlockId.value)) {
      selectedCodeBlockId.value = list[0].blockId
      debugSourceCode.value = list[0].codePayload?.sourceCode || ''
    } else if (list.length === 0) {
      selectedCodeBlockId.value = ''
      debugSourceCode.value = ''
    }
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  closeDebugSse()
})

defineExpose({ refreshVersions })
</script>

<style scoped>
.artifact-pane {
  width: 48%;
  min-width: 480px;
  max-width: 780px;
  height: 100%;
  background: var(--agent-surface);
  border-left: 1px solid var(--agent-border);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.artifact-header {
  height: 54px;
  padding: 0 16px;
  border-bottom: 1px solid var(--agent-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
}

.mode-tabs {
  display: flex;
  gap: 6px;
  background: var(--agent-surface-subtle);
  padding: 4px;
  border-radius: 10px;
}

.mode-tab {
  border: none;
  background: transparent;
  padding: 6px 12px;
  border-radius: 7px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--agent-text-secondary);
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  transition: all 0.15s ease;
}

.mode-tab.active {
  background: var(--agent-surface);
  color: var(--agent-primary);
  box-shadow: var(--agent-shadow-sm);
}

.tab-pill {
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--agent-primary-soft);
  color: var(--agent-primary);
}

.pane-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 12px 16px 16px;
  overflow: hidden;
}

.sub-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
  flex-shrink: 0;
  flex-wrap: wrap;
}

.sub-toolbar-left,
.debug-controls {
  display: flex;
  align-items: center;
  gap: 8px;
}

.canvas-preview-wrap {
  flex: 1;
  min-height: 0;
  border: 1px solid var(--agent-border);
  border-radius: 10px;
  overflow: hidden;
  background: #fff;
}

.artifact-iframe {
  width: 100%;
  height: 100%;
  border: none;
}

.patch-workspace {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: 44% 56%;
  gap: 12px;
  overflow: hidden;
}

.block-outline,
.patch-editor {
  border: 1px solid var(--agent-border);
  border-radius: 10px;
  padding: 12px;
  overflow-y: auto;
  background: var(--agent-bg);
}

.patch-editor {
  background: var(--agent-surface);
}

.outline-head {
  font-size: 12px;
  font-weight: 700;
  color: var(--agent-text-secondary);
  margin-bottom: 10px;
}

.block-card {
  background: var(--agent-surface);
  border: 1px solid var(--agent-border);
  border-radius: 8px;
  padding: 9px 10px;
  margin-bottom: 8px;
  cursor: pointer;
  transition: all 0.14s ease;
}

.block-card:hover {
  border-color: var(--agent-border-strong);
}

.block-card.selected {
  border-color: var(--agent-primary);
  background: var(--agent-primary-soft);
}

.block-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 4px;
}

.block-id {
  font-size: 11px;
  color: var(--agent-text-muted);
}

.block-card-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--agent-text);
  margin-bottom: 4px;
}

.block-card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.cite-badge {
  font-size: 11px;
  color: var(--agent-success);
}

.patch-meta-line {
  display: flex;
  gap: 12px;
  font-size: 11.5px;
  color: var(--agent-text-secondary);
  background: var(--agent-bg);
  padding: 6px 10px;
  border-radius: 6px;
  width: 100%;
}

/* Code Sandbox Dark IDE Theme */
.sandbox-status-strip {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 11.5px;
  padding: 7px 12px;
  border-radius: 8px;
  background: #1e293b;
  color: #cbd5e1;
  margin-bottom: 10px;
  flex-shrink: 0;
  overflow: hidden;
}

.sandbox-msg {
  flex: 1;
  color: #94a3b8;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.code-stage {
  flex: 1;
  min-height: 180px;
  background: #0f172a;
  border-radius: 10px;
  overflow: auto;
  margin-bottom: 10px;
  border: 1px solid #1e293b;
}

.code-empty {
  color: #94a3b8;
  font-size: 13px;
  padding: 36px 20px;
  text-align: center;
}

.code-viewer {
  padding: 8px 0;
  font-size: 12.5px;
  line-height: 1.65;
  color: #e2e8f0;
}

.code-line {
  display: flex;
  align-items: stretch;
}

.code-line.paused {
  background: rgba(245, 158, 11, 0.22);
}

.gutter {
  width: 54px;
  padding: 0 10px;
  text-align: right;
  color: #64748b;
  border-right: 1px solid #1e293b;
  cursor: pointer;
  user-select: none;
  flex-shrink: 0;
}

.gutter:hover {
  background: #1e293b;
  color: #e2e8f0;
}

.gutter.has-bp {
  color: #f87171;
  font-weight: 700;
}

.bp-dot {
  margin-right: 4px;
  color: #ef4444;
}

.code-text {
  padding: 0 14px;
  white-space: pre;
  flex: 1;
}

.inspector-split {
  height: 180px;
  flex-shrink: 0;
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}

.inspector-panel {
  border: 1px solid var(--agent-border);
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.inspector-title {
  font-size: 11.5px;
  font-weight: 600;
  padding: 6px 10px;
  background: var(--agent-surface-subtle);
  color: var(--agent-text-secondary);
  border-bottom: 1px solid var(--agent-border);
}

.inspector-pre {
  flex: 1;
  margin: 0;
  padding: 8px 10px;
  font-size: 11.5px;
  overflow: auto;
  background: var(--agent-surface);
  color: var(--agent-text);
}

.terminal-out {
  background: #0f172a;
  color: #34d399;
}
</style>
