<template>
  <article ref="presentationTarget" class="lesson-view" :class="{ 'is-presenting': presenting }" :hidden="!active">
    <div ref="scrollPane" class="lesson-scroll" @scroll.passive="updateScroll" @keydown.esc="dismissTerm">
      <div class="reading-progress" role="progressbar" aria-label="阅读进度" :aria-valuenow="progress">
        <div :style="{ width: progress + '%' }" />
      </div>
      <div ref="sheet" class="lesson-sheet">
        <header class="lesson-heading">
          <p class="eyebrow">{{ model.header.subject || subject || '互动课时' }}</p>
          <h1>{{ model.header.title }}</h1>
          <div class="lesson-metadata">
            <span v-if="model.header.versionNo != null" class="lesson-chip">v{{ model.header.versionNo }}</span>
            <span v-if="model.header.durationMinutes" class="lesson-chip">{{ model.header.durationMinutes }} 分钟</span>
          </div>
          <div class="lesson-actions lab-controls">
            <button type="button" class="lab-btn" @click="togglePresentation">
              {{ presenting ? '退出投屏' : '全屏投屏' }}
            </button>
            <button type="button" class="lab-btn" @click="printLesson">打印讲义</button>
            <button type="button" class="lab-btn" :disabled="!model.glossary.length" @click="glossaryOpen = true">名词笔记</button>
          </div>
        </header>

        <div class="quality-gate" :data-status="model.gateStatus">
          <span v-if="model.gateStatus === 'PASS'" class="gate-pill">✓ 质量检查通过</span>
          <details v-else>
            <summary>
              <span class="gate-pill">{{ model.gateStatus === 'FAIL' ? '质量检查未通过' : '质量检查有提示' }}</span>
              <span>{{ outstandingGateItems.length }} 项待查看</span>
            </summary>
            <ul>
              <li v-for="(item, index) in model.gateItems" :key="item.ruleId || index">
                <strong :data-status="item.status">{{ item.status }}</strong>
                {{ item.message }}
                <p v-if="item.fixHint">{{ item.fixHint }}</p>
              </li>
            </ul>
            <button v-if="model.sections.length" type="button" class="lab-btn lab-controls" @click="emit('revise')">去块级改写修复</button>
          </details>
        </div>

        <section v-if="model.outcomes.length" class="outcomes" aria-labelledby="outcomes-heading">
          <h2 id="outcomes-heading">学习目标</h2>
          <ul>
            <li v-for="(outcome, index) in model.outcomes" :key="index" v-html="renderInlineMarkdown(outcome)" />
          </ul>
        </section>

        <div class="doc">
          <div class="lesson-sections">
            <section v-for="section in model.sections" :id="section.id" :key="section.id" class="lesson-section">
              <header class="section-heading">
                <div>
                  <span class="sec-no">{{ section.label }}</span>
                  <h2>{{ section.title }}</h2>
                </div>
                <button type="button" class="revise-block lab-controls" @click="emit('revise', section.blockId)">修订本块</button>
              </header>

              <div v-if="section.markdownContent" class="md-prose" :class="{ callout: callouts[section.calloutType] }"
                :data-tone="section.calloutType">
                <strong v-if="callouts[section.calloutType]" class="callout-label">{{ callouts[section.calloutType] }}</strong>
                <div v-html="sectionMarkdown.get(section.id)" @click="handleProseClick"
                  @mouseover="showTerm" @mouseout="leaveTerm" @focusin="showTerm" @focusout="leaveTerm" />
              </div>

              <InlineDebugLab v-if="section.blockType === 'CODE' && section.codePayload?.sourceCode?.trim()"
                :block="section" :project-id="projectId" :version-id="snapshot.versionId" />

              <div v-if="section.blockType === 'EXERCISE' && section.exercisePayload" class="quiz">
                <h3 v-html="renderInlineMarkdown(section.exercisePayload.question)" />
                <p v-if="section.exercisePayload.triggerHint" class="quiz-hint" v-html="renderInlineMarkdown(section.exercisePayload.triggerHint)" />
                <div class="quiz-options" role="group" :aria-label="section.exercisePayload.question">
                  <button v-for="option in section.exercisePayload.options" :key="option.key" type="button" class="quiz-option"
                    :aria-pressed="answers[section.id] === option.key"
                    :disabled="answers[section.id] != null" :class="optionClass(section, option)"
                    @click="answers[section.id] = option.key">
                    <strong>{{ option.key }}</strong><span v-html="renderInlineMarkdown(option.text)" />
                    <span class="quiz-mark" aria-hidden="true">{{ optionMark(section, option) }}</span>
                  </button>
                </div>
                <div class="quiz-explanation" :class="{ 'is-unanswered': answers[section.id] == null }" aria-live="polite">
                  <strong v-if="answers[section.id] != null">
                    {{ answers[section.id] === section.exercisePayload.correctKey ? '回答正确' : '回答有误' }}
                  </strong>
                  <p v-html="renderInlineMarkdown(section.exercisePayload.explanation)" />
                  <button type="button" class="lab-btn lab-controls" @click="delete answers[section.id]">重置重测</button>
                </div>
              </div>

              <div v-if="section.citations.length" class="lesson-citations" aria-label="引用证据">
                <span>引用</span>
                <button v-for="chunkId in section.citations" :key="chunkId" type="button" class="citation-chip"
                  :aria-label="'查看证据 ' + chunkId" @click="openCitation(chunkId)">
                  {{ model.citedMaterials.get(chunkId).sourceLocator || chunkId }}
                </button>
              </div>
            </section>
          </div>

          <nav v-if="model.tocItems.length" class="lesson-toc" aria-label="课程目录">
            <h2>课程目录</h2>
            <ol>
              <li v-for="item in model.tocItems" :key="item.id">
                <a :href="'#' + encodeURIComponent(item.id)" :aria-current="activeSection === item.id ? 'location' : undefined"
                  @click.prevent="goToSection(item.id)">{{ item.title }}</a>
              </li>
            </ol>
          </nav>
        </div>

        <section v-if="model.glossary.length" class="print-only">
          <h2>名词笔记</h2>
          <dl>
            <template v-for="entry in model.glossary" :key="entry.term">
              <dt>{{ entry.term }}</dt>
              <dd>{{ entry.formalDef }}</dd>
              <dd v-if="entry.plainAnalogy">{{ entry.plainAnalogy }}</dd>
            </template>
          </dl>
        </section>
      </div>
    </div>

    <aside v-if="termPopover" :id="termTooltipId" class="term-tooltip" role="tooltip"
      :style="{ left: termPopover.left + 'px', top: termPopover.top + 'px' }">
      <strong>{{ termPopover.entry.term }}</strong>
      <p v-html="renderInlineMarkdown(termPopover.entry.formalDef)" />
      <p v-if="termPopover.entry.plainAnalogy" v-html="renderInlineMarkdown(termPopover.entry.plainAnalogy)" />
    </aside>

    <el-drawer v-model="glossaryOpen" title="名词笔记" size="min(420px, 92vw)">
      <dl class="glossary-list">
        <div v-for="entry in model.glossary" :key="entry.term">
          <dt>{{ entry.term }}</dt>
          <dd v-html="renderInlineMarkdown(entry.formalDef)" />
          <dd v-if="entry.plainAnalogy" v-html="renderInlineMarkdown(entry.plainAnalogy)" />
        </div>
      </dl>
    </el-drawer>
    <el-drawer v-model="citationOpen" title="引用证据" size="min(520px, 92vw)">
      <div v-if="citation" v-loading="citationLoading" class="evidence-card" :aria-busy="citationLoading">
        <h3>{{ citation.fileName || citation.chunkId }}</h3>
        <p v-if="citation.sourceLocator" class="eyebrow">{{ citation.sourceLocator }}</p>
        <p v-if="citation.count > 1">被 {{ citation.count }} 个章节引用</p>
        <p v-if="citation.content" class="evidence-text">{{ citation.content }}</p>
        <p v-else-if="!citationLoading">{{ citationError ? '切片加载失败，请重试。' : '当前项目资料中未找到这条切片。' }}</p>
      </div>
    </el-drawer>
  </article>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, useId, watch } from 'vue'
import { materialApi } from '../../api/endpoints'
import { usePresentation } from '../../composables/usePresentation'
import { useRevisionGuard } from '../../composables/useRevisionGuard'
import { buildLessonViewModel } from '../../kernel/lessonKernel'
import { copyCode } from '../../utils/copyCode'
import { renderInlineMarkdown, renderMarkdown } from '../../utils/markdown'
import InlineDebugLab from './InlineDebugLab.vue'

const props = defineProps({
  projectId: { type: String, required: true },
  snapshot: { type: Object, required: true },
  subject: { type: String, default: '' },
  materials: { type: Array, default: () => [] },
  active: Boolean,
})
const emit = defineEmits(['revise'])
const model = computed(() => buildLessonViewModel(props.snapshot, props.materials))
const outstandingGateItems = computed(() => model.value.gateItems.filter(({ status }) => status !== 'PASS'))
const sectionMarkdown = computed(() => new Map(model.value.sections.map((section) =>
  [section.id, renderMarkdown(section.markdownContent, model.value.glossary)])))
const callouts = { INFO: '提示', TIP: '教学建议', GOTCHA: '易错点' }
const answers = reactive({})
const { presentationTarget, presenting, togglePresentation } = usePresentation()
const scrollPane = ref(null)
const sheet = ref(null)
const progress = ref(0)
const activeSection = ref('')
const glossaryOpen = ref(false)
const termPopover = ref(null)
const termTooltipId = useId()
let termButton
let pinnedTerm = false

const citationOpen = ref(false)
const citationLoading = ref(false)
const citationError = ref(false)
const citation = ref(null)
const evidenceCache = new Map()
const citationGuard = useRevisionGuard()
watch(citationOpen, (open) => { if (!open) citationGuard.invalidate() })
watch(() => props.materials, () => evidenceCache.clear())
watch(() => props.active, async (active) => {
  if (active) {
    await nextTick()
    updateScroll()
  } else {
    dismissTerm()
    glossaryOpen.value = false
    citationOpen.value = false
  }
})
let resizeObserver
onMounted(() => {
  updateScroll()
  resizeObserver = new ResizeObserver(updateScroll)
  resizeObserver.observe(scrollPane.value)
  resizeObserver.observe(sheet.value)
  window.addEventListener('beforeprint', preparePrint)
  window.addEventListener('afterprint', finishPrint)
})
onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  window.removeEventListener('beforeprint', preparePrint)
  window.removeEventListener('afterprint', finishPrint)
  finishPrint()
})

function updateScroll() {
  const pane = scrollPane.value
  if (!pane?.clientHeight) return
  const travel = pane.scrollHeight - pane.clientHeight
  progress.value = travel > 0 ? Math.min(100, Math.round(pane.scrollTop / travel * 100)) : 100
  const readingLine = pane.getBoundingClientRect().top + 60
  const sections = [...pane.querySelectorAll('.lesson-section')]
  activeSection.value = sections.findLast((section) => section.getBoundingClientRect().top <= readingLine)?.id ||
    sections[0]?.id || ''
  dismissTerm()
}

function goToSection(id) {
  const pane = scrollPane.value
  const section = document.getElementById(id)
  if (section && pane.contains(section)) {
    pane.scrollTo({ top: pane.scrollTop + section.getBoundingClientRect().top - pane.getBoundingClientRect().top - 12 })
  }
}

function showTerm(event) {
  const button = event.target.closest('[data-term-index]')
  if (!button || (pinnedTerm && button !== termButton)) return
  const entry = model.value.glossary[Number(button.dataset.termIndex)]
  if (!entry) return
  const bounds = button.getBoundingClientRect()
  if (termButton && termButton !== button) termButton.removeAttribute('aria-describedby')
  termButton = button
  button.setAttribute('aria-describedby', termTooltipId)
  termPopover.value = {
    entry,
    left: Math.max(8, Math.min(bounds.left, window.innerWidth - 320)),
    top: Math.max(8, Math.min(bounds.bottom + 8, window.innerHeight - 164)),
  }
}

function leaveTerm(event) {
  if (!pinnedTerm && !termButton?.contains(event.relatedTarget)) dismissTerm()
}

function dismissTerm() {
  termButton?.removeAttribute('aria-describedby')
  termButton = undefined
  pinnedTerm = false
  termPopover.value = null
}

function handleProseClick(event) {
  const button = event.target.closest('[data-term-index]')
  if (!button) return copyCode(event)
  if (pinnedTerm && button === termButton) return dismissTerm()
  pinnedTerm = false
  showTerm(event)
  pinnedTerm = true
}

async function openCitation(chunkId) {
  const request = citationGuard.next()
  const reference = model.value.citedMaterials.get(chunkId)
  citation.value = { ...reference, ...evidenceCache.get(chunkId) }
  citationOpen.value = true
  citationError.value = false
  citationLoading.value = !citation.value.content
  if (!citationLoading.value) return
  try {
    const sources = props.materials.filter((material) =>
      reference.materialId ? material.materialId === reference.materialId : material.status === 'READY')
    const size = 50
    for (const source of sources) {
      for (let page = 0; citationGuard.isCurrent(request); page++) {
        const response = await materialApi.chunks(source.materialId, page, size)
        if (!citationGuard.isCurrent(request)) return
        const chunk = response?.items?.find((item) => item.chunkId === chunkId)
        if (chunk) {
          const evidence = { ...chunk, fileName: source.fileName }
          evidenceCache.set(chunkId, evidence)
          citation.value = { ...reference, ...evidence }
          return
        }
        const received = response?.items?.length || 0
        const pageSize = response?.size || size
        if (!received || (page + 1) * pageSize >= (response?.total ?? received)) break
      }
    }
  } catch {
    if (citationGuard.isCurrent(request)) citationError.value = true
  } finally {
    if (citationGuard.isCurrent(request)) citationLoading.value = false
  }
}

function optionClass(section, option) {
  if (answers[section.id] == null) return ''
  if (option.key === section.exercisePayload.correctKey) return 'is-right'
  return option.key === answers[section.id] ? 'is-wrong' : ''
}

function optionMark(section, option) {
  const status = optionClass(section, option)
  return status === 'is-right' ? '✓' : status === 'is-wrong' ? '✗' : ''
}

function printLesson() {
  preparePrint()
  window.print()
}

function preparePrint() {
  if (props.active) document.documentElement.setAttribute('data-print-lesson', '')
}

function finishPrint() {
  document.documentElement.removeAttribute('data-print-lesson')
}
</script>

<style scoped>
.lesson-view { display: flex; flex: 1; min-height: 0; min-width: 0; background: var(--bg-canvas); color: var(--text-primary); }
.lesson-view[hidden] { display: none; }
.lesson-scroll { flex: 1; overflow: auto; container-type: inline-size; }
.reading-progress { position: sticky; z-index: 2; top: 0; height: 2px; background: var(--border-subtle); }
.reading-progress > div { height: 100%; background: var(--accent); }
.lesson-sheet { max-width: 1120px; margin-inline: auto; padding: 22px clamp(16px, 4cqi, 44px) 42px; }
.lesson-heading > .eyebrow { margin: 0 0 8px; color: var(--accent); }
.lesson-heading h1 { margin: 0; max-width: 26ch; font: 700 clamp(1.6rem, 5cqi, 3rem)/1.18 var(--font-serif); letter-spacing: -0.035em; overflow-wrap: anywhere; }
.lesson-metadata, .lesson-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
.lesson-chip, .gate-pill, .citation-chip { border-radius: 999px; background: var(--accent-soft); color: var(--accent); font: 600 0.75rem/1.4 var(--font-mono); padding: 4px 8px; }
.quality-gate { margin-block: 18px; font-size: 0.86rem; color: var(--text-secondary); }
.quality-gate summary { cursor: pointer; }
.gate-pill { display: inline-block; }
.quality-gate[data-status="WARN"] .gate-pill, strong[data-status="WARN"] { background: var(--status-warning-soft); color: var(--amber); }
.quality-gate[data-status="FAIL"] .gate-pill, strong[data-status="FAIL"] { background: var(--status-danger-soft); color: var(--danger); }
.quality-gate li { padding-block: 3px; }
.quality-gate li strong { padding: 1px 4px; border-radius: 4px; }
.quality-gate li p { margin: 3px 0 0; }
.outcomes { padding: 16px 20px; margin-block: 18px 26px; border-radius: var(--agent-radius); color: #fff; background: var(--outcomes-bg); }
.outcomes h2 { margin: 0; font: 700 1.05rem var(--font-serif); }
.outcomes ul { padding: 0; margin: 8px 0 0; list-style: none; }
.outcomes li { display: flex; gap: 10px; margin-block: 4px; }
.outcomes li::before { content: '→'; color: #bdeacb; }
.doc { display: grid; grid-template-columns: minmax(0, 1fr); gap: 20px; }
.lesson-sections { display: grid; min-width: 0; gap: 14px; }
.lesson-section { min-width: 0; padding: clamp(13px, 3cqi, 22px); background: var(--bg-surface); border: 1px solid var(--border-subtle); border-radius: var(--agent-radius); }
.section-heading { display: flex; align-items: flex-start; justify-content: space-between; gap: 8px; margin-bottom: 12px; }
.section-heading h2 { margin: 4px 0 0; font: 700 clamp(1.1rem, 3cqi, 1.45rem)/1.4 var(--font-serif); overflow-wrap: anywhere; }
.sec-no { color: var(--accent); }
.revise-block { flex: none; border: 0; padding: 3px; background: transparent; color: var(--accent); font: 0.75rem var(--font-sans); cursor: pointer; }
.revise-block:hover { text-decoration: underline; }
.lesson-toc { display: none; }
@container (min-width: 760px) {
  .doc { grid-template-columns: minmax(0, 1fr) 168px; }
  .lesson-toc { display: block; position: sticky; top: 18px; align-self: start; max-height: calc(100dvh - 120px); overflow: auto; border-left: 1px solid var(--border-subtle); padding-left: 12px; }
  .lesson-toc h2 { margin: 0; color: var(--text-muted); font-size: 0.84rem; }
  .lesson-toc ol { margin: 8px 0; padding-left: 1.4rem; font-size: 0.8rem; }
  .lesson-toc li { margin: 5px 0; }
  .lesson-toc a { color: var(--text-secondary); text-decoration: none; }
  .lesson-toc a:hover, .lesson-toc a[aria-current] { text-decoration: underline; color: var(--accent); }
}
.callout { border-inline-start: 3px solid var(--accent-line); border-radius: 8px; padding: 10px 13px; background: var(--accent-soft); }
.callout[data-tone="TIP"] { border-color: var(--amber); background: var(--status-warning-soft); }
.callout[data-tone="GOTCHA"] { border-color: var(--danger); background: var(--status-danger-soft); }
.callout-label { display: block; font-size: 0.83rem; }
.lesson-citations { display: flex; flex-wrap: wrap; align-items: baseline; gap: 6px; margin-top: 12px; color: var(--text-muted); font-size: 0.77rem; }
.citation-chip { border: 1px solid var(--accent-line); cursor: pointer; max-width: 100%; overflow-wrap: anywhere; }
.lesson-view :deep(.term) { padding: 0; border: 0; background: transparent; color: var(--accent); font: inherit; text-decoration: underline dotted; text-underline-offset: 3px; cursor: help; }
.term-tooltip { position: fixed; z-index: 10; width: min(308px, calc(100vw - 16px)); padding: 12px; border-radius: 9px; color: #fff; background: var(--term-bg); box-shadow: var(--agent-shadow-md); pointer-events: none; overflow-wrap: anywhere; }
.term-tooltip p { margin: 5px 0 0; }
.glossary-list { display: grid; gap: 12px; margin: 0; }
.glossary-list > div, .evidence-card { min-height: 70px; padding: 13px; border: 1px solid var(--border-subtle); border-radius: var(--agent-radius); }
.glossary-list dt { font-weight: 700; }
.glossary-list dd { margin: 6px 0 0; }
.evidence-card h3 { margin: 0; }
.evidence-text { white-space: pre-wrap; overflow-wrap: anywhere; }
.quiz { margin-top: 16px; padding: 14px; border: 1px solid var(--accent-line); border-radius: var(--agent-radius); background: var(--bg-canvas); }
.quiz h3 { margin: 0 0 8px; font-size: 1rem; }
.quiz-hint { margin-block: 0 10px; color: var(--text-secondary); }
.quiz-options { display: grid; gap: 6px; }
.quiz-option { display: grid; grid-template-columns: auto minmax(0, 1fr) auto; gap: 9px; padding: 8px; text-align: start; border: 1px solid var(--border-strong); border-radius: 8px; background: var(--bg-surface); color: var(--text-primary); cursor: pointer; }
.quiz-option:disabled { cursor: default; }
.quiz-option:is(:focus-visible, :hover):not(:disabled) { border-color: var(--accent); }
.quiz-option.is-right { border-color: var(--status-success); background: var(--status-success-soft); }
.quiz-option.is-wrong { border-color: var(--danger); background: var(--status-danger-soft); }
.quiz-mark { font-weight: 900; }
.is-right .quiz-mark { color: var(--status-success); }
.is-wrong .quiz-mark { color: var(--danger); }
.quiz-explanation { margin-top: 10px; }
.quiz-explanation p { margin: 4px 0 8px; }
.quiz-explanation.is-unanswered, .print-only { display: none; }
.lesson-view:fullscreen { font-size: clamp(1.1rem, 2vw, 1.5rem); }
.lesson-view:fullscreen .lesson-sheet { max-width: 1320px; }

@media print {
  .lesson-view, .lesson-scroll, .lesson-sheet, .doc, .lesson-sections { display: block !important; overflow: visible !important; height: auto !important; max-width: none; }
  .lesson-view { font-size: 10.5pt; background: #fff !important; color: #000 !important; }
  .lesson-sheet { padding: 0; }
  .lesson-scroll { container-type: normal; }
  .lesson-heading h1 { max-width: none; font-size: 20pt; }
  .lesson-metadata, .quality-gate { margin-block: 5pt; }
  .lesson-chip, .gate-pill { background: #fff !important; color: #000 !important; border: 1px solid #aaa; }
  .lesson-toc, .reading-progress, .term-tooltip, .lesson-citations { display: none !important; }
  .print-only, .quiz-explanation.is-unanswered { display: block; }
  .lesson-section, .outcomes, .quiz, .quiz-option, .callout { background: #fff !important; color: #000 !important; border-color: #aaa; }
  .callout[data-tone] { border-color: #aaa; }
  .lesson-section { margin-bottom: 7pt; padding: 8pt 10pt; }
  .outcomes, .quiz { margin-block: 7pt; padding: 8pt 10pt; }
  .section-heading { margin-bottom: 4pt; }
  .section-heading, .quiz h3 { break-after: avoid; }
  .quiz-option, .print-only { break-inside: avoid; }
  .outcomes li::before, .lesson-view :deep(.term), .lesson-heading > .eyebrow, .quiz-hint, .sec-no { color: #000; }
}
</style>
