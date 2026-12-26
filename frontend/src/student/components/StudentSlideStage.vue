<script setup>
import { computed, ref, watch } from 'vue'
import InlineDebugLab from '../../components/artifact/InlineDebugLab.vue'
import { buildLessonViewModel } from '../../kernel/lessonKernel'
import { renderInlineMarkdown, renderMarkdown } from '../../utils/markdown'
import { copyCode } from '../../utils/copyCode'

const props = defineProps({
  snapshot: Object, publication: Object, segment: Object, segments: Array,
  locked: Boolean, feedback: Object,
})
const emit = defineEmits(['select-segment', 'submit-exercise'])
const lesson = computed(() => buildLessonViewModel(props.snapshot))
const preview = ref(null)
const block = computed(() => lesson.value.sections.find(item =>
  item.blockId === (preview.value || props.segment.blockId)))
const selected = ref('')
const term = ref(null)
const stage = ref(null)
const callouts = { INFO: '提示', TIP: '学习建议', GOTCHA: '易错点' }
watch(() => props.segment, () => { preview.value = null })
watch(block, () => {
  selected.value = ''
  term.value = null
  stage.value.scrollTop = 0
}, { flush: 'post' })

function switchBlock(id) {
  const index = props.segments.findIndex(item => item.blockId === id)
  preview.value = index < 0 ? id : null
  if (index >= 0) emit('select-segment', index)
}

function handleProseClick(event) {
  copyCode(event)
  const button = event.target.closest('[data-term-index]')
  if (button) term.value = lesson.value.glossary[button.dataset.termIndex]
}
</script>

<template>
  <section ref="stage" class="stage" aria-label="课件展示">
    <nav aria-label="课件区块">
      <label for="student-block">课件</label>
      <select id="student-block" :value="block?.blockId" :disabled="locked" @change="switchBlock($event.target.value)">
        <option v-for="item in lesson.sections" :key="item.id" :value="item.blockId">
          {{ item.label }} · {{ item.title }}
        </option>
      </select>
    </nav>
    <details v-if="lesson.outcomes.length" open>
      <summary>学习目标</summary>
      <ul><li v-for="goal in lesson.outcomes" :key="goal" v-html="renderInlineMarkdown(goal)" /></ul>
    </details>
    <article v-if="block" :key="block.id" :class="{ current: block.blockId === segment.blockId }">
      <small>{{ block.label }} · {{ preview ? '预览' : '当前讲授' }}</small>
      <h2>{{ block.title }}</h2>
      <div :class="{ callout: callouts[block.calloutType] }">
        <strong>{{ callouts[block.calloutType] }}</strong>
        <div class="md-prose" @click="handleProseClick" v-html="renderMarkdown(block.markdownContent, lesson.glossary)" />
      </div>
      <p v-if="term" class="callout" role="status">
        <b>{{ term.term }}</b>　<span v-html="renderInlineMarkdown(term.formalDef)" /> <span v-html="renderInlineMarkdown(term.plainAnalogy)" />
        <button @click="term = null">收起解释</button>
      </p>
      <template v-if="publication.allowCodeSandbox && block.blockType === 'CODE' && block.codePayload?.sourceCode?.trim()">
        <p v-if="!preview && segment.focusCodeLines?.length" class="callout">
          重点关注第 {{ segment.focusCodeLines.join('、') }} 行
        </p>
        <InlineDebugLab :project-id="publication.projectId" :version-id="publication.versionId" :block="block" />
      </template>
      <form v-if="block.blockType === 'EXERCISE' && block.exercisePayload"
        @submit.prevent="emit('submit-exercise', { blockId: block.blockId, selectedKey: selected })">
        <fieldset :disabled="locked">
          <legend v-html="renderInlineMarkdown(block.exercisePayload.question)" />
          <p v-if="block.exercisePayload.triggerHint" v-html="renderInlineMarkdown(block.exercisePayload.triggerHint)" />
          <label v-for="option in block.exercisePayload.options" :key="option.key">
            <input v-model="selected" type="radio" name="exercise" :value="option.key">
            <span>{{ option.key }} · <span v-html="renderInlineMarkdown(option.text)" /></span>
          </label>
          <button type="submit" class="primary" :disabled="!selected">提交随堂练习</button>
        </fieldset>
        <p v-if="feedback?.blockId === block.blockId" role="status">
          选择 {{ feedback.selectedKey }}，{{ feedback.correct ? '回答正确' : '回答有误，正确答案为 ' + feedback.correctKey }}。
          <span v-html="renderInlineMarkdown(feedback.explanation)" />
        </p>
      </form>
      <small v-if="block.citations.length">已关联 {{ block.citations.length }} 条知识库依据</small>
    </article>
    <p v-else>{{ segment.title }} · 暂无对应课件，请跟随字幕学习。</p>
  </section>
</template>

<style scoped>
.stage { container-type: inline-size; overflow: auto; padding: clamp(14px, 3cqi, 36px); line-height: 1.8; }
nav { display: flex; gap: 10px; align-items: center; }
select { flex: 1; min-width: 0; }
details, article { margin-top: 18px; }
summary, small { color: var(--accent); }
summary { cursor: pointer; }
article { border-top: 3px solid var(--border-subtle); padding-block: 16px; }
.current { border-color: var(--accent); }
h2 { font: bold 1.8rem/1.4 var(--font-serif); margin: 8px 0; }
.callout { background: var(--accent-soft); padding: 12px; border-radius: 10px; }
.md-prose :deep(pre) { overflow: auto; font-family: var(--font-mono); }
.md-prose :deep(.term) { color: var(--accent); text-decoration: underline dotted; padding: 0 3px; }
@media (prefers-reduced-motion: no-preference) {
  article { animation: reveal .24s ease-out; }
  @keyframes reveal { from { opacity: .4; transform: translateY(5px); } }
}
@container (max-width: 430px) { h2 { font-size: 1.35rem; } }
</style>
