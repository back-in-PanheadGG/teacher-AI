<script setup>
import { computed } from 'vue'
import { describeEffectivePlaybackState, PLAYER_STATES } from '../kernel/narrationEngine'
import { renderInlineMarkdown } from '../../utils/markdown'

const props = defineProps({
  segment: Object, bookmark: Object, total: Number, state: String,
  playing: Boolean, player: Object, locked: Boolean, localPaused: Boolean, effectiveState: Object,
})
defineEmits(['prev', 'toggle', 'next', 'replay', 'rate', 'interrupt'])
const { ttsMode, ttsNotice, subtitle, playing: speaking, preparing, playerState, sourceKind } = props.player
const caption = computed(() => (speaking.value && sourceKind.value === 'lecture' && subtitle.value) ||
  props.segment.sentences?.[props.bookmark.sentenceIndex]?.text || props.segment.spokenText)
const captionHtml = computed(() => renderInlineMarkdown(caption.value))
const effectiveStatus = computed(() =>
  props.effectiveState || describeEffectivePlaybackState(props.state, playerState.value, props.localPaused, {
    sourceKind: sourceKind.value,
  }))
const primaryButtonLabel = computed(() => {
  if (speaking.value && sourceKind.value === 'lecture') return '暂停'
  if (preparing.value && sourceKind.value === 'lecture') return '取消准备'
  return '播放'
})
const audioStatus = computed(() => {
  if (sourceKind.value === 'qa' && playerState.value === PLAYER_STATES.SPEAKING) {
    return { tone: 'ok', text: '正在朗读答疑回答（已收到语音启动事件）' }
  }
  if (sourceKind.value === 'qa' && playerState.value === PLAYER_STATES.PREPARING) {
    return { tone: 'info', text: '正在准备朗读答疑回答…' }
  }
  if (playerState.value === PLAYER_STATES.PREPARING) {
    return { tone: 'info', text: '正在准备语音（等待浏览器/媒体启动事件）…' }
  }
  if (playerState.value === PLAYER_STATES.BLOCKED || ttsMode.value === 'blocked') {
    return { tone: 'warn', text: ttsNotice.value || '浏览器限制了自动播放，请点击「播放」继续讲授' }
  }
  if (playerState.value === PLAYER_STATES.UNAVAILABLE || ttsMode.value === 'unavailable') {
    return { tone: 'error', text: ttsNotice.value || '当前环境语音不可用，已暂停播报，请阅读文字讲稿或手动切换章节' }
  }
  if (playerState.value === PLAYER_STATES.SPEAKING) {
    return ttsMode.value === 'server'
      ? { tone: 'ok', text: '云端语音播报中（已收到媒体播放事件）' }
      : { tone: 'ok', text: '浏览器本地语音播报中（已收到语音启动事件）' }
  }
  if (ttsMode.value === 'server') return { tone: 'ok', text: '云端语音服务已就绪' }
  return { tone: 'info', text: ttsNotice.value || '云端语音未配置，当前使用浏览器本地语音朗读' }
})
</script>

<template>
  <footer aria-label="语音讲授">
    <div class="caption">
      <span class="badge">{{ effectiveStatus.label }}</span>
      <strong>{{ segment.knowledgePoint || segment.title }}</strong>
      <div class="caption-body" aria-live="polite" aria-atomic="true" v-html="captionHtml" />
    </div>
    <div class="controls">
      <button :disabled="locked || !bookmark.segmentIndex" @click="$emit('prev')">上一节</button>
      <button class="primary" :disabled="locked" @click="$emit('toggle')">{{ primaryButtonLabel }}</button>
      <button :disabled="locked || bookmark.segmentIndex >= total - 1" @click="$emit('next')">下一节</button>
      <button :disabled="locked" @click="$emit('replay')">重新讲解</button>
      <select aria-label="播放倍速" :disabled="locked" :value="bookmark.playbackRate"
        @change="$emit('rate', Number($event.target.value))">
        <option v-for="rate in ['0.75','1.0','1.25','1.5','2.0']" :key="rate" :value="Number(rate)">{{ rate }}x</option>
      </select>
      <button class="ask" @click="$emit('interrupt')">实时打断提问</button>
    </div>
    <small role="status" :data-tone="audioStatus.tone">{{ audioStatus.text }}</small>
  </footer>
</template>

<style scoped>
footer { container-type: inline-size; padding: 14px; border-top: 1px solid var(--border-subtle); background: var(--bg-surface); }
strong { margin-inline-start: 8px; }
.caption-body { margin: 8px 0; padding: 8px 12px; background: var(--accent-soft); border-radius: 8px; max-height: 16dvh; overflow: auto; line-height: 1.7; }
.controls { display: flex; flex-wrap: wrap; gap: 6px; }
button, select { flex: auto; }
button.ask { color: var(--accent-contrast); background: var(--accent-hover); font-weight: bold; }
small { display: block; color: var(--text-secondary); margin-top: 6px; }
small[data-tone="warn"] { color: var(--status-warning); }
small[data-tone="error"] { color: var(--status-danger); font-weight: 600; }
@container (max-width: 460px) {
  .controls { display: grid; grid-template-columns: 1fr 1fr 1.35fr; font-size: .85rem; }
  .controls > * { padding-inline: 2px; min-width: 0; }
}
</style>
