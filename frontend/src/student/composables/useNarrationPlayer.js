import { computed, getCurrentScope, onScopeDispose, ref, shallowRef } from 'vue'
import { ttsApi } from '../api/studentApi.js'
import { normalizePlaybackRate, PLAYER_STATES, resolveSegmentAndSentence } from '../kernel/narrationEngine.js'
import { toSpeechText } from '../../utils/markdown.js'

function request(text, capability) {
  return { text, voice: capability?.defaultVoice, speed: 1, format: 'mp3' }
}

function timeline(segment) {
  const sentences = segment.sentences?.length
    ? segment.sentences
    : [{ text: segment.spokenText, speechText: segment.speechText }]
  let total = 0
  const entries = sentences.map(({ text = '', speechText = '', estimatedDurationMs }) => {
    const start = total
    total += estimatedDurationMs > 0 ? estimatedDurationMs : Math.max(800, text.length * 240)
    const readable = speechText?.trim() || toSpeechText(text) || text
    return { text, speechText: readable, start, end: total }
  })
  return { entries, total }
}

async function resolveBrowserChineseVoice(signal, waitMs = 450) {
  const synth = globalThis.speechSynthesis
  if (!synth || !globalThis.SpeechSynthesisUtterance) return { supported: false, voice: null }
  const pick = () => {
    const voices = synth.getVoices?.() || []
    return voices.find(v => /^zh[-_]CN$/i.test(v.lang)) || voices.find(v => /^zh/i.test(v.lang)) || null
  }
  let voice = pick()
  if (voice || signal?.aborted) return { supported: true, voice }
  // Chrome/Edge cold-load asynchronously populates getVoices() via voiceschanged
  await new Promise(resolve => {
    let settled = false
    let timer
    const done = () => {
      if (settled) return
      settled = true
      clearTimeout(timer)
      synth.removeEventListener?.('voiceschanged', done)
      signal?.removeEventListener?.('abort', done)
      resolve()
    }
    synth.addEventListener?.('voiceschanged', done, { once: true })
    signal?.addEventListener?.('abort', done, { once: true })
    timer = setTimeout(done, waitMs)
  })
  if (signal?.aborted) return { supported: true, voice: null }
  voice = pick()
  return { supported: true, voice }
}

export function useNarrationPlayer(options = {}) {
  const startTimeoutMs = options.startTimeoutMs ?? 5000
  const voiceLoadWaitMs = options.voiceLoadWaitMs ?? 450
  const audioLoadTimeoutMs = options.audioLoadTimeoutMs ?? 15000
  const ttsClient = options.ttsApi ?? ttsApi

  const ttsCapability = shallowRef(null)
  const ttsMode = ref('browser-fallback')
  const ttsNotice = ref('')
  const playbackEpoch = ref(0)
  const playerState = ref(PLAYER_STATES.IDLE)
  const sourceKind = ref('none') // 'none' | 'lecture' | 'qa'
  // 仅在收到真实语音/媒体启动事件（onstart / playing）后 playing 才为 true
  const playing = computed(() => playerState.value === PLAYER_STATES.SPEAKING)
  const preparing = computed(() => playerState.value === PLAYER_STATES.PREPARING)
  const active = computed(() =>
    playerState.value === PLAYER_STATES.PREPARING || playerState.value === PLAYER_STATES.SPEAKING)
  const subtitle = ref('')
  const cache = new Map()
  let controller
  let cancelOutput
  let script
  let instanceCounter = 0

  function cancelSpeech() {
    try {
      globalThis.speechSynthesis?.cancel()
    } catch {
      // Some embedded browsers expose the API but disable speech services.
    }
  }

  function haltInternal(nextState = PLAYER_STATES.IDLE) {
    playbackEpoch.value++
    controller?.abort()
    controller = null
    const cancel = cancelOutput
    cancelOutput = null
    cancel?.()
    cancelSpeech()
    sourceKind.value = 'none'
    playerState.value = nextState
  }

  function stop() {
    haltInternal(PLAYER_STATES.IDLE)
  }

  function pause() {
    const keepTerminal = playerState.value === PLAYER_STATES.BLOCKED
      || playerState.value === PLAYER_STATES.UNAVAILABLE
    haltInternal(keepTerminal ? playerState.value : PLAYER_STATES.PAUSED)
  }

  function clear() {
    haltInternal(PLAYER_STATES.IDLE)
    cache.clear()
    script = null
    ttsCapability.value = null
    ttsMode.value = 'browser-fallback'
    subtitle.value = ''
    ttsNotice.value = ''
  }
  if (getCurrentScope()) onScopeDispose(clear)

  function fallback(reason) {
    ttsMode.value = 'browser-fallback'
    ttsNotice.value = `${reason}，已切换为浏览器本地语音合成（仅在收到浏览器朗读启动事件后进入讲授中）`
  }

  function markUnavailable(reason, mode = 'unavailable') {
    ttsMode.value = mode
    ttsNotice.value = reason
    sourceKind.value = 'none'
    playerState.value = mode === 'blocked' ? PLAYER_STATES.BLOCKED : PLAYER_STATES.UNAVAILABLE
  }

  async function configure(nextScript, capability) {
    clear()
    script = nextScript
    controller = new AbortController()
    const { signal } = controller
    const status = capability ?? await ttsClient.status(signal).catch(() => null)
    if (signal.aborted) return
    ttsCapability.value = status
    if (status?.configured === true && status?.available !== false) {
      ttsMode.value = 'server'
      ttsNotice.value = ''
    } else {
      const reason = status?.degradedReason || status?.statusMessage || '云端语音服务未配置或暂不可用'
      const hasWebSpeech = !!(globalThis.speechSynthesis && globalThis.SpeechSynthesisUtterance)
      if (hasWebSpeech) fallback(reason)
      else markUnavailable(`${reason}，且当前浏览器不支持本地语音合成，请直接阅读文字课件并手动切换章节`)
    }
  }

  function fetchAudio(req, signal) {
    let item = cache.get(req.text)
    if (!item || (item.signal.aborted && !item.ready)) {
      item = { signal }
      item.promise = ttsClient.synthesize(req, signal).then(result => {
        item.ready = !signal.aborted
        return result
      }).catch(error => {
        if (cache.get(req.text) === item) cache.delete(req.text)
        throw error
      })
      cache.set(req.text, item)
      if (cache.size > 5) cache.delete(cache.keys().next().value)
    }
    return item.promise
  }

  function prefetch(index, signal) {
    const requests = script.segments.slice(index + 1, index + 3)
      .filter(segment => {
        const spoken = segment.speechText || toSpeechText(segment.spokenText)
        const item = cache.get(spoken)
        return spoken && (!item || (!item.ready && item.signal.aborted))
      })
      .map(segment => request(segment.speechText || toSpeechText(segment.spokenText), ttsCapability.value))
    if (!requests.length) return
    ttsClient.preload(requests, signal).catch(() => {})
    for (const req of requests) fetchAudio(req, signal).catch(() => {})
  }

  function output(epoch, signal, start) {
    return new Promise((resolve, reject) => {
      let cleanup
      let settled = false
      const instanceId = ++instanceCounter

      const isActiveInstance = () => !settled && !signal.aborted && epoch === playbackEpoch.value

      function finish(error, { cancelled = false } = {}) {
        if (settled) return
        settled = true
        if (cancelOutput === cancelSelf) cancelOutput = null
        cleanup?.()
        if (cancelled) {
          resolve({ completed: false, cancelled: true, instanceId })
        } else if (error) {
          reject(error)
        } else {
          resolve({ completed: true, cancelled: false, instanceId })
        }
      }

      function cancelSelf() {
        finish(null, { cancelled: true })
      }

      if (signal.aborted || epoch !== playbackEpoch.value) {
        finish(null, { cancelled: true })
        return
      }

      cancelOutput = cancelSelf
      try {
        cleanup = start(finish, isActiveInstance, instanceId)
        if (settled) cleanup?.()
      } catch (error) {
        finish(error)
      }
    })
  }

  function audioOutput(result, offset, rate, report, epoch, signal) {
    return output(epoch, signal, (finish, isActive) => {
      const audio = new Audio()
      const url = URL.createObjectURL(result.blob)
      let hasStarted = false
      let timer

      const duration = () => Number.isFinite(audio.duration) && audio.duration > 0
        ? audio.duration * 1000 : result.durationMs

      function resetTimeout(ms = audioLoadTimeoutMs) {
        clearTimeout(timer)
        timer = setTimeout(() => {
          if (!isActive()) return
          const err = new Error('语音音频加载或播放超时')
          err.code = 'AUDIO_TIMEOUT'
          finish(err)
        }, ms)
      }

      audio.onplaying = () => {
        if (!isActive()) return
        hasStarted = true
        playerState.value = PLAYER_STATES.SPEAKING
        resetTimeout()
      }
      audio.onended = () => {
        if (!isActive()) return
        if (!hasStarted) {
          const err = new Error('语音音频未触发真实播放即结束')
          err.code = 'AUDIO_END_WITHOUT_START'
          finish(err)
          return
        }
        finish()
      }
      audio.onerror = () => {
        if (!isActive()) return
        const err = new Error('语音音频解码或播放失败')
        err.code = 'AUDIO_ERROR'
        finish(err)
      }
      audio.onloadedmetadata = async () => {
        if (!isActive()) return
        try {
          audio.playbackRate = rate
          if (offset > 0) {
            const maxSeekSec = Number.isFinite(audio.duration) && audio.duration > 0.3
              ? Math.max(0, audio.duration - 0.25)
              : offset / 1000
            audio.currentTime = Math.min(offset / 1000, maxSeekSec)
          }
          await audio.play()
        } catch (error) {
          if (!isActive()) return
          finish(error)
        }
      }
      audio.ontimeupdate = () => {
        if (!isActive()) return
        if (audio.currentTime > 0 && !audio.paused && !hasStarted) {
          hasStarted = true
          playerState.value = PLAYER_STATES.SPEAKING
        }
        resetTimeout()
        report(audio.currentTime * 1000, duration())
      }

      resetTimeout()
      try {
        audio.src = url
        audio.preload = 'auto'
      } catch (error) {
        finish(error)
      }

      return () => {
        clearTimeout(timer)
        audio.onplaying = audio.onended = audio.onerror = audio.onloadedmetadata = audio.ontimeupdate = null
        try {
          audio.pause()
          audio.removeAttribute('src')
        } catch {
          // ignore cleanup failure
        }
        URL.revokeObjectURL(url)
      }
    })
  }

  function browserSentence(text, rate, duration, voice, onBoundary, epoch, signal) {
    return output(epoch, signal, (finish, isActive) => {
      const UtteranceCtor = globalThis.SpeechSynthesisUtterance
      const synth = globalThis.speechSynthesis
      const utterance = new UtteranceCtor(text)
      utterance.lang = 'zh-CN'
      if (voice) utterance.voice = voice
      utterance.rate = rate

      let hasStarted = false
      let timer

      const arm = (ms, message, code) => {
        clearTimeout(timer)
        timer = setTimeout(() => {
          if (!isActive()) return
          cancelSpeech()
          const err = new Error(message)
          err.code = code
          finish(err)
        }, ms)
      }

      utterance.onstart = () => {
        if (!isActive()) return
        hasStarted = true
        playerState.value = PLAYER_STATES.SPEAKING
        // 仅作为卡死故障检测超时，绝不用于伪造正常播完
        arm(Math.max(8000, duration * 3 / rate + 4000), '浏览器语音播报中途超时未响应', 'SPEECH_STALL_TIMEOUT')
      }

      utterance.onboundary = event => {
        if (!isActive() || !hasStarted) return
        onBoundary(event?.charIndex)
      }

      utterance.onend = () => {
        if (!isActive()) return
        if (!hasStarted) {
          const err = new Error('浏览器语音未触发启动事件即结束，当前环境可能无可用语音引擎')
          err.code = 'SPEECH_END_WITHOUT_START'
          finish(err)
          return
        }
        finish()
      }

      utterance.onerror = event => {
        if (!isActive()) return
        const code = event?.error
        if (code === 'not-allowed') {
          const err = new Error('浏览器拦截了自动朗读，请点击「播放」按钮开启语音讲授')
          err.name = 'NotAllowedError'
          err.code = 'SPEECH_NOT_ALLOWED'
          finish(err)
          return
        }
        const err = new Error(code ? `浏览器语音合成异常（${code}）` : '浏览器语音合成播放失败')
        err.code = code === 'canceled' || code === 'interrupted' ? 'SPEECH_CANCELED' : 'SPEECH_ERROR'
        finish(err)
      }

      // 初始化等待超时：若未收到 onstart，必须判为故障并停止，绝不推进进度
      arm(startTimeoutMs, '浏览器语音初始化超时未收到启动事件', 'SPEECH_START_TIMEOUT')
      try {
        synth.speak(utterance)
      } catch (error) {
        finish(error)
      }

      return () => {
        clearTimeout(timer)
        utterance.onend = utterance.onerror = utterance.onstart = utterance.onboundary = null
      }
    })
  }

  async function run(segment, index, sentenceIndex, offset, rate, onProgress, kind = 'lecture') {
    haltInternal(PLAYER_STATES.PREPARING)
    const myEpoch = playbackEpoch.value
    controller = new AbortController()
    const { signal } = controller
    sourceKind.value = kind
    const { entries, total } = timeline(segment)
    rate = normalizePlaybackRate(rate)

    const isStillCurrent = () => !signal.aborted && myEpoch === playbackEpoch.value

    function report(sentence, ms) {
      if (!isStillCurrent()) return
      subtitle.value = entries[sentence].text
      onProgress?.(sentence, Math.floor(ms))
    }

    offset ||= entries[sentenceIndex].start
    subtitle.value = entries[sentenceIndex]?.text || ''
    const serverSpeechText = segment.speechText || toSpeechText(segment.spokenText)

    try {
      if (ttsCapability.value?.configured === true && ttsCapability.value?.available !== false && serverSpeechText) {
        ttsMode.value = 'server'
        ttsNotice.value = ''
        try {
          const pending = fetchAudio(request(serverSpeechText, ttsCapability.value), signal)
          if (index >= 0) prefetch(index, signal)
          const result = await pending
          if (!isStillCurrent()) return false
          const outcome = await audioOutput(result, offset, rate, (ms, duration) => {
            offset = ms
            const position = ms * total / (duration || total)
            sentenceIndex = Math.max(0, entries.findLastIndex(entry => entry.start <= position))
            report(sentenceIndex, ms)
          }, myEpoch, signal)
          if (!isStillCurrent() || !outcome?.completed) return false
          playerState.value = PLAYER_STATES.FINISHED
          sourceKind.value = 'none'
          return true
        } catch (err) {
          if (!isStillCurrent()) return false
          if (err?.name === 'NotAllowedError') {
            markUnavailable('浏览器限制了自动播放，请点击「播放」按钮继续语音讲授', 'blocked')
            return false
          }
          fallback('本段云端语音合成失败')
          // 降级到浏览器朗读前恢复为 PREPARING（尚未真正启动浏览器朗读）
          playerState.value = PLAYER_STATES.PREPARING
        }
      } else {
        fallback(ttsCapability.value?.degradedReason || ttsCapability.value?.statusMessage || '云端语音服务未配置')
      }

      const { supported, voice } = await resolveBrowserChineseVoice(signal, voiceLoadWaitMs)
      if (!isStillCurrent()) return false
      if (!supported) {
        markUnavailable('云端语音不可用，且当前浏览器不支持本地语音合成，无法播报音频；请直接阅读课件文字或手动切换章节')
        return false
      }

      for (let i = sentenceIndex; i < entries.length; i++) {
        if (!isStillCurrent()) return false
        const { speechText, start, end } = entries[i]
        const from = i === sentenceIndex ? Math.max(start, Math.min(offset, end - 1)) : start
        subtitle.value = entries[i].text
        // 每一句语音启动前都必须重新回到 PREPARING，绝不沿用上一句的 SPEAKING 状态
        playerState.value = PLAYER_STATES.PREPARING
        try {
          const length = Math.max(1, speechText.length)
          let skip = Math.floor((from - start) * length / (end - start))
          if (skip && /[\uDC00-\uDFFF]/.test(speechText[skip])) skip--
          const outcome = await browserSentence(
            speechText.slice(skip) || speechText,
            rate,
            end - from,
            voice,
            charIndex => {
              if (!Number.isInteger(charIndex) || !isStillCurrent()) return
              report(i, start + Math.ceil((skip + charIndex) * (end - start) / length))
            },
            myEpoch,
            signal,
          )
          if (!isStillCurrent() || !outcome?.completed) return false
          if (i + 1 < entries.length) {
            report(i + 1, entries[i + 1].start)
          } else {
            report(i, end)
          }
        } catch (err) {
          if (!isStillCurrent()) return false
          cancelSpeech()
          if (err?.name === 'NotAllowedError') {
            markUnavailable('浏览器限制了自动播放，请点击「播放」按钮开启语音讲授', 'blocked')
          } else {
            markUnavailable(
              err?.message
                ? `${err.message}，已停止语音播放；请检查系统语音或直接阅读文字课件并手动切换章节`
                : '浏览器语音合成暂不可用（无可用语音引擎或播放失败），已暂停讲授，请检查系统语音或阅读文字课件',
            )
          }
          return false
        }
      }

      if (!isStillCurrent()) return false
      playerState.value = PLAYER_STATES.FINISHED
      sourceKind.value = 'none'
      return true
    } finally {
      if (myEpoch === playbackEpoch.value && playerState.value === PLAYER_STATES.PREPARING) {
        playerState.value = PLAYER_STATES.IDLE
        sourceKind.value = 'none'
      }
    }
  }

  function playSegment(bookmark, onProgress) {
    const pos = resolveSegmentAndSentence(script, bookmark.segmentIndex, bookmark.sentenceIndex)
    if (!pos.segment) return Promise.resolve(false)
    return run(pos.segment, pos.segmentIndex, pos.sentenceIndex, bookmark.offsetMs, bookmark.playbackRate, onProgress, 'lecture')
  }

  function speakOneShot(text, rate = 1) {
    const spoken = toSpeechText(text)
    if (!spoken) return Promise.resolve(false)
    return run({ spokenText: text, speechText: spoken }, -1, 0, 0, rate, undefined, 'qa')
  }

  return {
    ttsCapability, ttsMode, ttsNotice, playbackEpoch,
    playerState, sourceKind, playing, preparing, active, subtitle,
    configure, playSegment, speakOneShot, stop, pause, interrupt: pause, clear,
  }
}
