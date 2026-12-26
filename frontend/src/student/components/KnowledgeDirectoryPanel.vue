<script setup>
import { computed } from 'vue'

const props = defineProps({ segments: Array, session: Object, index: Number, locked: Boolean })
defineEmits(['select-segment'])
const roles = {
  OPENING: '开场', EXPLANATION: '讲解', EXAMPLE: '案例',
  TRANSITION: '过渡', INTERACTIVE_QUESTION: '互动', SUMMARY: '总结',
}
const statuses = {
  NOT_STARTED: '未开始', IN_PROGRESS: '学习中', NEEDS_REVIEW: '待复习', MASTERED: '已掌握',
}
const points = computed(() => new Map(props.session.masteryList.map(item => [item.blockId, item])))
const rows = computed(() => props.segments.map(segment => ({
  segment, point: points.value.get(segment.blockId) || { status: 'NOT_STARTED' },
  done: props.session.completedSegmentIds.includes(segment.segmentId),
})))
function count(status) {
  return props.session.masteryList.filter(item => item.status === status).length
}
</script>

<template>
  <aside aria-label="知识点进度">
    <header>
      <strong>学习进度　{{ session.progressPercent }}%</strong>
      <progress aria-label="课程进度" max="100" :value="session.progressPercent" />
      <div>当前第 {{ index + 1 }} / {{ segments.length }} 节 · 已完播 {{ session.completedSegmentIds.length }} / {{ segments.length }} 段</div>
      <small class="rule-hint">进度按完整听完的分段计算，仅跳转预览不会计入已完成</small>
      <div class="stats">
        <span v-for="key in ['MASTERED', 'IN_PROGRESS', 'NEEDS_REVIEW']" :key="key">
          {{ statuses[key] }} <b>{{ count(key) }}</b>
        </span>
      </div>
    </header>
    <nav aria-label="知识点目录">
      <button v-for="({ segment, point, done }, i) in rows" :key="segment.segmentId"
        :aria-current="index === i ? 'step' : undefined" :disabled="locked"
        @click="$emit('select-segment', i)">
        <span>{{ i + 1 }} · {{ roles[segment.role] }} <b v-if="done" aria-label="已完成">✓</b></span>
        <strong>{{ segment.knowledgePoint || segment.title }}</strong>
        <span class="badge" :data-status="point.status">{{ statuses[point.status] }} {{ point.masteryScore || 0 }}%</span>
        <progress :aria-label="segment.title + '掌握度'" max="100" :value="point.masteryScore || 0" />
        <small>打断 {{ point.interruptCount || 0 }} 次　小测 {{ point.quizAttempts || 0 }} 次</small>
      </button>
    </nav>
  </aside>
</template>

<style scoped>
aside { font-size: .875rem; color: var(--text-secondary); }
header { padding: 18px; background: var(--bg-subtle); }
.stats { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
progress { display: block; width: 100%; height: 7px; margin: 8px 0; accent-color: var(--accent); }
nav button { width: 100%; text-align: start; padding: 14px 18px; border: 0; border-radius: 0; border-bottom: 1px solid var(--border-subtle); }
nav button[aria-current] { background: var(--accent-soft); box-shadow: inset 4px 0 var(--accent); }
strong { display: block; font-size: 1rem; color: var(--text-primary); margin-block: 5px; }
b { color: var(--accent); }
[data-status="NEEDS_REVIEW"] { color: var(--status-warning); background: var(--status-warning-soft); }
</style>
