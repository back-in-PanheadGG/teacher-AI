<script setup>
import { computed, onScopeDispose, reactive } from 'vue'
import { studentHttp } from '../api/studentApi'
import { describeLearningState } from '../kernel/narrationEngine'

const props = defineProps({
  segment: Object, bookmark: Object, total: Number, state: String,
  playing: Boolean, player: Object, locked: Boolean,
})
defineEmits(['prev', 'toggle', 'next', 'replay', 'rate', 'interrupt'])
const { ttsMode, ttsNotice, ttsCapability, subtitle, playing: speaking } = props.player
const caption = computed(() => speaking.value && subtitle.value ||
  props.segment.sentences?.[props.bookmark.sentenceIndex]?.text || props.segment.spokenText)

// Preloads can finish out of order. Associate response headers with their own text.
const caches = reactive(new Map())
const interceptor = studentHttp.interceptors.response.use(response => {
  if (response?.config?.url === '/tts/synthesize' && response.headers['x-tts-cache']) {
    try {
      const { text } = JSON.parse(response.config.data)
      if (text) caches.set(text, response.headers['x-tts-cache'])
    } catch { /* A custom adapter may omit the serialized request. */ }
  }
  return response
})
onScopeDispose(() => studentHttp.interceptors.response.eject(interceptor))
const hasSpeech = !!(globalThis.speechSynthesis && globalThis.SpeechSynthesisUtterance)
</script>

<template>
  <footer aria-label="语音讲授">
    <div class="caption">
      <span class="badge">{{ describeLearningState(state).label }}</span>
      <strong>{{ segment.knowledgePoint || segment.title }}</strong>
      <p aria-live="polite" aria-atomic="true">{{ caption }}</p>
    </div>
    <div class="controls">
      <button :disabled="locked || !bookmark.segmentIndex" @click="$emit('prev')">上一节</button>
      <button class="primary" :disabled="locked" @click="$emit('toggle')">{{ playing ? '暂停' : '播放' }}</button>
      <button :disabled="locked || bookmark.segmentIndex >= total - 1" @click="$emit('next')">下一节</button>
      <button :disabled="locked" @click="$emit('replay')">重新讲解</button>
      <select aria-label="播放倍速" :disabled="locked" :value="bookmark.playbackRate"
        @change="$emit('rate', Number($event.target.value))">
        <option v-for="rate in ['0.75','1.0','1.25','1.5','2.0']" :key="rate" :value="Number(rate)">{{ rate }}x</option>
      </select>
      <button class="ask" @click="$emit('interrupt')">实时打断提问</button>
    </div>
    <small role="status">
      <template v-if="ttsMode === 'server'">服务端 TTS · {{ ttsCapability?.provider }} · 本节缓存 {{ caches.get(segment.spokenText) || '未知' }}</template>
      <template v-else-if="ttsMode === 'subtitle-timer'">{{ ttsNotice || '语音不可用，使用定时字幕' }}</template>
      <template v-else-if="!hasSpeech">语音不可用，使用定时字幕</template>
      <template v-else-if="ttsCapability?.configured === false">服务端 TTS 未配置，已自动降级为浏览器原生语音合成（Web Speech API）</template>
      <template v-else>{{ ttsNotice }}（Web Speech API）</template>
    </small>
  </footer>
</template>

<style scoped>
footer { container-type: inline-size; padding: 14px; border-top: 1px solid var(--border-subtle); background: var(--bg-surface); }
strong { margin-inline-start: 8px; }
p { margin: 8px 0; padding: 8px 12px; background: var(--accent-soft); border-radius: 8px; max-height: 14dvh; overflow: auto; }
.controls { display: flex; flex-wrap: wrap; gap: 6px; }
button, select { flex: auto; }
button.ask { color: var(--accent-contrast); background: var(--accent-hover); font-weight: bold; }
small { display: block; color: var(--text-secondary); margin-top: 6px; }
@container (max-width: 460px) {
  .controls { display: grid; grid-template-columns: 1fr 1fr 1.35fr; font-size: .85rem; }
  .controls > * { padding-inline: 2px; min-width: 0; }
}
</style>
