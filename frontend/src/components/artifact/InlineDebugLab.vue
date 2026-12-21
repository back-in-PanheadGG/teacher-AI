<template>
  <div ref="presentationTarget" class="lab-ws" :class="{ 'is-presenting': presenting }">
    <section class="dbg-card" :aria-label="block.title">
      <header class="dbg-heading">
        <div>
          <span class="eyebrow">{{ payload.language || '代码' }}{{ simulated ? ' · 模拟调试' : '' }}</span>
          <h3>断点实验室</h3>
        </div>
        <button type="button" class="lab-btn lab-controls" @click="togglePresentation">
          {{ presenting ? '收起投屏' : '展开投屏讲解' }}
        </button>
      </header>

      <div v-if="variants.length" class="dbg-compare">
        <div class="variant-tabs lab-controls" role="group" aria-label="单变量对照">
          <button type="button" class="lab-btn" :aria-pressed="!variant" @click="variantIndex = -1">基准代码</button>
          <button v-for="(option, index) in variants" :key="option.variantId || index"
            type="button" class="lab-btn" :aria-pressed="variantIndex === index" @click="variantIndex = index">
            {{ option.label || '变体 ' + (index + 1) }}
          </button>
        </div>
        <p v-if="variant?.changedSummary"><strong>改动</strong> {{ variant.changedSummary }}</p>
        <p v-if="variant?.expectedDiffNote"><strong>预期</strong> {{ variant.expectedDiffNote }}</p>
      </div>

      <div class="lab-controls dbg-actions">
        <button v-if="!sessionId" type="button" class="lab-btn lab-primary" :disabled="busy || debugStatus === 'UNAVAILABLE'" @click="startDebugSession(true)">
          {{ starting ? '正在启动…' : variant ? '运行此变体' : '运行基准代码' }}
        </button>
        <template v-else>
          <button v-for="action in debugCommands" :key="action.command" type="button" class="lab-btn"
            :disabled="busy" @click="sendDebugCmd(action.command)">{{ action.label }}</button>
          <button type="button" class="lab-btn" :disabled="busy" @click="stopAndCloseDebug">结束</button>
        </template>
      </div>
      <p v-if="payload.runCommandHint" class="run-hint">本地运行 <code>{{ payload.runCommandHint }}</code></p>
      <div class="dbg-body">
        <div class="dbg-source" aria-label="实验源代码">
          <div v-for="(line, index) in codeLines" :key="index" class="dbg-line"
            :class="{ 'is-bp': breakpoints.includes(index + 1), 'is-exec': currentLine === index + 1,
              'is-modified': modifiedLines.has(index + 1) }">
            <button type="button" :disabled="busy || !line.trim()" :aria-pressed="breakpoints.includes(index + 1)"
              :aria-label="'第 ' + (index + 1) + ' 行断点'" @click="toggleBreakpoint(index + 1)">{{ index + 1 }}</button>
            <code>{{ line || ' ' }}</code>
          </div>
        </div>
        <div class="dbg-inspect">
          <section aria-label="局部变量">
            <h4>局部变量 <span>Watch</span></h4>
            <dl v-if="locals.length" class="dbg-locals" aria-live="polite">
              <div v-for="row in locals" :key="row.key" :class="{ 'is-changed': row.changed }">
                <dt>{{ row.key }}</dt>
                <dd :key="formatLocal(row.value)">
                  <span v-if="row.changed && !row.added" class="before-local">{{ formatLocal(row.prevValue) }} → </span>
                  {{ formatLocal(row.value) }}
                </dd>
              </div>
            </dl>
            <p v-else>{{ simulated ? '局部变量来自内置示例的演示轨迹。' : '运行到断点后可查看变量。' }}</p>
          </section>
          <section v-if="debugStdout" aria-label="运行输出">
            <h4>{{ simulated ? '模拟输出' : '运行输出' }}</h4>
            <pre>{{ debugStdout }}</pre>
          </section>
        </div>
      </div>
      <p class="dbg-status lab-controls" role="status">
        {{ streamError ? '调试事件流连接异常' : debugLastMsg || (sessionId ? debugStatus : '点击行号可以设置或移除断点。') }}
      </p>
    </section>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { debugCommands, useDebugSession } from '../../composables/useDebugSession'
import { usePresentation } from '../../composables/usePresentation'
import { computeLocalsDiff, formatLocal } from '../../kernel/lessonKernel'

const props = defineProps({
  projectId: { type: String, required: true },
  versionId: { type: String, required: true },
  block: { type: Object, required: true },
})
const payload = computed(() => props.block.codePayload)
const variants = computed(() => (payload.value.variants || []).filter((option) => option?.sourceCode?.trim()))
const variantIndex = ref(-1)
const variant = computed(() => variants.value[variantIndex.value])
const modifiedLines = computed(() => new Set(variant.value?.modifiedLines))
const { presentationTarget, presenting, togglePresentation } = usePresentation()
const { sessionId, debugStatus, simulated, breakpoints, currentLine, debugLocals, beforeLocals, debugStdout, debugLastMsg,
  starting, streamError, busy, codeLines, startDebugSession, sendDebugCmd, toggleBreakpoint, stopAndCloseDebug } =
  useDebugSession(() => ({
    projectId: props.projectId,
    versionId: props.versionId,
    blockId: props.block.blockId,
    payload: payload.value,
    variant: variant.value,
  }))
const locals = computed(() => computeLocalsDiff(beforeLocals.value, debugLocals.value))
</script>

<style scoped>
.lab-ws { min-width: 0; }
.dbg-card {
  container-type: inline-size;
  min-width: 0;
  margin-top: 18px;
  border: 1px solid #35604b;
  border-radius: var(--agent-radius);
  background: var(--stage-deep);
  color: #eaf4eb;
  padding: 14px;
}
.dbg-heading, .variant-tabs, .dbg-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.dbg-heading { justify-content: space-between; }
.dbg-heading h3 { margin: 3px 0 0; font-size: 1.15em; }
.dbg-heading .eyebrow, .dbg-status, .run-hint { color: #bad8c6; }
.dbg-card .lab-btn { --btn-drop: #061c14; border-color: #49745d; color: #eaf4eb; background: #1b4233; }
.dbg-card .lab-btn:is([aria-pressed="true"], .lab-primary) { background: #a2dfbc; color: #123b28; }
.dbg-compare { margin-top: 12px; padding: 10px; border-radius: 9px; background: #1c392d; }
.dbg-compare p, .run-hint, .dbg-status { margin: 8px 0 0; font-size: 0.86em; }
.dbg-compare strong { color: #ffe0a4; }
.dbg-actions { margin-top: 12px; }
.dbg-body { display: grid; grid-template-columns: minmax(0, 1fr); gap: 10px; margin-top: 12px; }
.dbg-source, .dbg-inspect section { border: 1px solid #305643; border-radius: 9px; background: #0a2119; }
.dbg-source { overflow: auto; max-height: 360px; padding-block: 6px; }
.dbg-line { display: flex; min-width: max-content; border-left: 3px solid transparent; }
.dbg-line code { white-space: pre; padding-inline: 6px 14px; }
.dbg-line, .dbg-line button { font: 0.9rem/1.7 var(--font-mono); }
.dbg-line button { position: relative; min-width: 3em; padding-left: 12px; border: 0; background: transparent; color: #a9c8b7; cursor: pointer; }
.dbg-line button:disabled { opacity: 0.65; cursor: default; }
.dbg-line button:focus-visible { outline: 2px solid #a2dfbc; outline-offset: -2px; }
.dbg-line.is-bp button::before { content: ''; position: absolute; left: 3px; top: 40%; width: 7px; height: 7px; border-radius: 50%; background: #ff8f93; }
.dbg-line.is-modified { background: #53421e; color: #ffebb2; }
.dbg-line.is-exec { border-left-color: #8aefb4; background: #235740; }
.dbg-line.is-exec.is-modified { box-shadow: inset 0 -1px #ffcf6f; }
.dbg-inspect { display: grid; align-content: start; gap: 8px; }
.dbg-inspect h4 { padding: 8px 10px; margin: 0; font-size: 0.88em; border-bottom: 1px solid #305643; }
.dbg-inspect h4 span, .dbg-inspect p { color: #a9c8b7; }
.dbg-inspect p, .dbg-locals, .dbg-inspect pre { padding: 6px 10px; margin: 0; font-size: 0.83em; }
.dbg-inspect pre { max-height: 160px; overflow: auto; white-space: pre-wrap; }
.dbg-locals > div { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 2fr); gap: 8px; padding: 3px 5px; border: 1px solid transparent; border-radius: 6px; font-family: var(--font-mono); }
.dbg-locals .is-changed { border-color: #60ad87; }
.dbg-locals .is-changed dd { animation: lab-pulse 420ms ease-out; }
.dbg-locals dd { margin: 0; overflow-wrap: anywhere; }
.dbg-locals dt { color: #a2dfbc; overflow-wrap: anywhere; }
.before-local { color: #ffdc9e; }
.lab-ws:fullscreen { display: grid; align-items: start; overflow: auto; padding: clamp(16px, 4vw, 64px); background: var(--stage-deep); }
.lab-ws:fullscreen .dbg-card { width: min(1260px, 100%); margin: auto; font-size: 1.2rem; }
.lab-ws:fullscreen .dbg-source { max-height: 68vh; }
.lab-ws:fullscreen .dbg-line, .lab-ws:fullscreen .dbg-line button { font-size: clamp(1rem, 2vw, 1.55rem); }
@container (min-width: 610px) {
  .dbg-body { grid-template-columns: minmax(0, 2fr) minmax(0, 1fr); }
}
@keyframes lab-pulse {
  from { background: #235740; }
}
@media (prefers-reduced-motion: reduce) {
  .dbg-locals .is-changed dd { animation: none; }
}
@media print {
  .dbg-card, .dbg-line, .dbg-source, .dbg-compare { background: white !important; color: black !important; border-color: #bbb; }
  .dbg-card { margin-top: 5pt; padding: 6pt; }
  .dbg-body { display: block; }
  .dbg-line, .dbg-line button { font-size: 9pt; line-height: 1.45; }
  .dbg-heading .eyebrow, .run-hint, .dbg-compare strong, .dbg-line button { color: black; }
  .dbg-source { overflow: visible; max-height: none; }
  .dbg-line { min-width: 0; break-inside: avoid; }
  .dbg-line code { white-space: pre-wrap; overflow-wrap: anywhere; }
  .dbg-line button::before, .dbg-inspect { display: none; }
}
</style>
