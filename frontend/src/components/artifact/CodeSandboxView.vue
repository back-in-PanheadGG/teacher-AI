<template>
  <section class="sandbox-stage">
    <div class="ide-toolbar">
      <el-select :model-value="selectedCodeBlockId" size="small" class="code-select" aria-label="代码块"
        placeholder="选择课时代码块" :teleported="false" @change="emit('update:selectedCodeBlockId', $event)">
        <el-option v-for="block in codeBlocks" :key="block.blockId"
          :label="`${block.blockId} · ${block.title}`" :value="block.blockId" />
      </el-select>
      <el-select v-if="variants.length" v-model="variantIndex" size="small" class="code-select"
        aria-label="代码变体" :teleported="false" :disabled="busy">
        <el-option label="基准代码" :value="-1" />
        <el-option v-for="(option, index) in variants" :key="option.variantId || index" :value="index"
          :label="option.label || '变体 ' + (index + 1)" />
      </el-select>
      <el-button type="primary" size="small" :loading="starting" :disabled="!selectedBlock || busy || !!sessionId || debugStatus === 'UNAVAILABLE'"
        @click="startDebugSession()">启动沙箱</el-button>
      <div class="debug-controls">
        <el-button v-for="action in debugCommands" :key="action.command" size="small"
          :loading="pendingCommand === action.command" :disabled="!sessionId || busy"
          @click="sendDebugCmd(action.command)">{{ action.label }}</el-button>
        <el-button size="small" :loading="closing" :disabled="!sessionId || busy"
          @click="stopAndCloseDebug">结束</el-button>
      </div>
    </div>

    <div class="status-strip">
      <span>会话 {{ sessionId || '未启动' }}</span>
      <strong>{{ debugStatus }}</strong>
      <span>暂停行 {{ currentLine ?? '—' }}</span>
      <span v-if="streamError" class="stream-error">调试事件流连接异常</span>
    </div>
    <p class="debug-message">{{ debugLastMsg || '点击行号设置断点。启动沙箱后，即可运行或单步执行。' }}</p>
    <p v-if="variant?.changedSummary || variant?.expectedDiffNote" class="debug-message">
      {{ [variant.changedSummary, variant.expectedDiffNote].filter(Boolean).join(' · ') }}
    </p>

    <div class="code-stage" :aria-busy="pendingCommand === 'SET_BREAKPOINT'">
      <p v-if="!codeLines.length" class="placeholder">当前版本没有可调试的代码块。</p>
      <div v-else class="code-viewer">
        <div v-for="(line, index) in codeLines" :key="index" class="code-line"
          :class="{ paused: currentLine === index + 1, 'is-modified': modifiedLines.has(index + 1) }">
          <button type="button" class="gutter-btn" :aria-pressed="breakpoints.includes(index + 1)"
            :aria-label="`第 ${index + 1} 行断点`" :aria-disabled="busy" @click="toggleBreakpoint(index + 1)">
            <span v-if="breakpoints.includes(index + 1)" class="bp-dot" aria-hidden="true">●</span>
            {{ index + 1 }}
          </button>
          <span class="execution-arrow" aria-hidden="true">{{ currentLine === index + 1 ? '▶' : '' }}</span>
          <code>{{ line }}</code>
        </div>
      </div>
    </div>

    <div class="inspectors">
      <section class="inspector">
        <header>
          <h3>局部变量 · Watch</h3>
          <button type="button" class="inspector-action" :aria-pressed="rawLocals" @click="rawLocals = !rawLocals">Raw JSON</button>
        </header>
        <pre v-if="rawLocals">{{ JSON.stringify(debugLocals, null, 2) }}</pre>
        <dl v-else-if="localEntries.length" class="local-list">
          <div v-for="row in localEntries" :key="row.key" :class="{ 'is-changed': row.changed }">
            <dt>{{ row.key }}</dt>
            <dd>{{ row.changed && !row.added ? formatLocal(row.prevValue) + ' → ' : '' }}{{ formatLocal(row.value) }}</dd>
          </div>
        </dl>
        <p v-else class="placeholder">暂停执行后，局部变量会显示在这里。</p>
      </section>
      <section class="inspector">
        <header>
          <h3>终端 · stdout</h3>
          <button type="button" class="inspector-action" :disabled="!debugStdout" @click="debugStdout = ''">清空输出</button>
        </header>
        <pre ref="terminal" class="terminal">{{ debugStdout || '等待程序输出…' }}</pre>
      </section>
    </div>
  </section>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { debugCommands, useDebugSession } from '../../composables/useDebugSession'
import { computeLocalsDiff, formatLocal } from '../../kernel/lessonKernel'

const props = defineProps({
  projectId: { type: String, required: true },
  versionId: { type: String, required: true },
  codeBlocks: { type: Array, required: true },
  selectedCodeBlockId: { type: String, required: true },
})
const emit = defineEmits(['update:selectedCodeBlockId'])
const selectedBlock = computed(() => props.codeBlocks.find((block) => block.blockId === props.selectedCodeBlockId))
const variants = computed(() => (selectedBlock.value?.codePayload?.variants || []).filter((option) => option?.sourceCode?.trim()))
const variantIndex = ref(-1)
const variant = computed(() => variants.value[variantIndex.value])
const modifiedLines = computed(() => new Set(variant.value?.modifiedLines))
const rawLocals = ref(false)
const terminal = ref(null)
const { sessionId, debugStatus, breakpoints, currentLine, debugLocals, beforeLocals, debugStdout, debugLastMsg,
  starting, closing, pendingCommand, streamError, busy, codeLines, startDebugSession, sendDebugCmd, toggleBreakpoint,
  stopAndCloseDebug } = useDebugSession(() => ({
  projectId: props.projectId,
  versionId: props.versionId,
  blockId: props.selectedCodeBlockId,
  payload: selectedBlock.value?.codePayload,
  variant: variant.value,
}))
const localEntries = computed(() => computeLocalsDiff(beforeLocals.value, debugLocals.value))
watch(selectedBlock, () => { variantIndex.value = -1 }, { flush: 'sync' })
watch(debugStdout, () => {
  if (terminal.value) terminal.value.scrollTop = terminal.value.scrollHeight
}, { flush: 'post' })
</script>

<style scoped>
.sandbox-stage {
  color-scheme: only dark;
  --ide-bg: #111318;
  --ide-chrome: #161922;
  --ide-panel: #0D0F14;
  --ide-border: rgba(248, 250, 252, 0.10);
  --ide-text: #E6EDF3;
  --ide-muted: #8B949E;
  --ide-accent: #2DD4BF;
  --ide-bp: #FB7185;
  --ide-paused-bg: rgba(45, 212, 191, 0.14);
  --ide-paused-border: #2DD4BF;
  --el-color-primary: var(--ide-accent);
  --el-color-primary-light-3: color-mix(in srgb, var(--ide-accent), var(--ide-chrome) 25%);
  --el-color-primary-light-5: var(--ide-paused-bg);
  --el-color-primary-light-9: var(--ide-paused-bg);
  --el-color-primary-dark-2: var(--el-color-primary-light-3);
  --el-fill-color-blank: var(--ide-chrome);
  --el-fill-color: var(--ide-panel);
  --el-fill-color-light: var(--ide-paused-bg);
  --el-bg-color: var(--ide-chrome);
  --el-bg-color-overlay: var(--ide-chrome);
  --el-text-color-primary: var(--ide-text);
  --el-text-color-regular: var(--ide-text);
  --el-text-color-secondary: var(--ide-muted);
  --el-text-color-placeholder: var(--ide-muted);
  --el-text-color-disabled: var(--ide-muted);
  --el-border-color: var(--ide-border);
  --el-border-color-hover: var(--ide-accent);
  --el-border-color-light: var(--ide-border);
  --el-border-color-lighter: var(--ide-border);
  --el-border-color-extra-light: var(--ide-border);
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
  padding: 14px 16px 16px;
  gap: 10px;
  overflow: auto;
  background: var(--ide-bg);
  color: var(--ide-text);
  accent-color: var(--ide-accent);
}
.sandbox-stage :deep(.el-button) {
  --el-button-bg-color: var(--ide-chrome);
  --el-button-text-color: var(--ide-text);
  --el-button-hover-bg-color: var(--ide-paused-bg);
  --el-button-hover-text-color: var(--ide-accent);
  --el-button-active-bg-color: var(--ide-paused-bg);
  --el-button-active-text-color: var(--ide-accent);
  --el-button-disabled-bg-color: var(--ide-chrome);
  --el-button-disabled-text-color: var(--ide-muted);
  --el-button-disabled-border-color: var(--ide-border);
}
.sandbox-stage :deep(.el-button--primary) { --el-button-text-color: var(--ide-accent); }
.ide-toolbar, .debug-controls, .status-strip {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.ide-toolbar { position: relative; z-index: 1; }
.debug-controls :deep(.el-button + .el-button) { margin-left: 0; }
.code-select { width: min(210px, 100%); }
.status-strip {
  background: var(--ide-chrome);
  border: 1px solid var(--ide-border);
  border-radius: 6px;
  padding: 7px 10px;
  font: 11px var(--font-mono);
  overflow-wrap: anywhere;
}
.status-strip strong, .execution-arrow { color: var(--ide-accent); }
.stream-error { color: var(--ide-bp); }
.debug-message { margin: 0; color: var(--ide-muted); font-size: 12px; }
.code-stage, .inspector {
  border: 1px solid var(--ide-border);
  border-radius: 8px;
  background: var(--ide-panel);
}
.code-stage { flex: 1; min-height: 120px; overflow: auto; }
.code-viewer { min-width: max-content; padding: 6px 0; font: 12px/1.75 var(--font-mono); }
.code-line { display: flex; align-items: stretch; border-left: 2px solid transparent; }
.code-line.paused { border-left-color: var(--ide-paused-border); background: var(--ide-paused-bg); }
.gutter-btn {
  display: flex;
  justify-content: flex-end;
  gap: 4px;
  width: 56px;
  flex: none;
  padding: 0 6px;
  border: 0;
  border-right: 1px solid var(--ide-border);
  background: transparent;
  color: var(--ide-muted);
  font: inherit;
  cursor: pointer;
}
.gutter-btn:hover { background: var(--ide-chrome); color: var(--ide-text); }
.gutter-btn:focus-visible, .inspector-action:focus-visible { outline: 2px solid var(--ide-accent); outline-offset: -2px; }
.gutter-btn[aria-disabled="true"] { cursor: wait; }
.bp-dot { color: var(--ide-bp); }
.execution-arrow { width: 22px; flex: none; text-align: center; }
.code-line code { font: inherit; white-space: pre; padding-right: 12px; }
.inspectors { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; height: 176px; flex: none; }
.inspector { display: flex; flex-direction: column; overflow: hidden; }
.inspector header {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 4px;
  padding: 6px 9px;
  background: var(--ide-chrome);
  border-bottom: 1px solid var(--ide-border);
}
.inspector h3 { margin: 0; font-size: 12px; }
.inspector-action { border: 0; background: transparent; color: var(--ide-accent); cursor: pointer; font-size: 11px; }
.inspector-action:disabled { color: var(--ide-muted); cursor: default; }
.inspector pre, .local-list {
  flex: 1;
  min-height: 0;
  overflow: auto;
  margin: 0;
  padding: 8px 10px;
  font: 11px/1.55 var(--font-mono);
}
.terminal { color: var(--ide-accent); white-space: pre-wrap; overflow-wrap: anywhere; }
.local-list div { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 2fr); gap: 8px; }
.local-list dt { color: var(--ide-accent); }
.local-list dt, .local-list dd { margin: 0; overflow-wrap: anywhere; }
.local-list .is-changed { box-shadow: inset 2px 0 var(--ide-accent); padding-inline-start: 5px; }
.code-line.is-modified:not(.paused) { background: #493926; color: #ffe0a4; }
.placeholder { margin: 0; padding: 12px; color: var(--ide-muted); font-size: 12px; }
@media (max-width: 720px) {
  .inspectors { grid-template-columns: minmax(0, 1fr); height: auto; }
  .inspector { min-height: 120px; max-height: 180px; }
}
</style>
