import { getCurrentScope, onScopeDispose, ref, shallowRef } from 'vue'
import { ttsApi } from '../api/studentApi'
import { normalizePlaybackRate, resolveSegmentAndSentence } from '../kernel/narrationEngine'

function request(text, capability) {
  return { text, voice: capability?.defaultVoice, speed: 1, format: 'mp3' }
}

function timeline(segment) {
  const sentences = segment.sentences?.length ? segment.sentences : [{ text: segment.spokenText }]
  let total = 0
  const entries = sentences.map(({ text = '', estimatedDurationMs }) => {
    const start = total
    total += estimatedDurationMs > 0 ? estimatedDurationMs : Math.max(800, text.length * 240)
    return { text, start, end: total }
  })
  return { entries, total }
}

export function useNarrationPlayer() {
  const ttsCapability = shallowRef(null)
  const ttsMode = ref('browser-fallback')
  const ttsNotice = ref('')
  const playbackEpoch = ref(0)
  const playing = ref(false)
  const subtitle = ref('')
  const cache = new Map()
  let controller
  let cancelOutput
  let script

  function cancelSpeech() {
    try {
      globalThis.speechSynthesis?.cancel()
    } catch {
      // Some embedded browsers expose the API but disable speech services.
    }
  }

  function stop() {
    playbackEpoch.value++
    controller?.abort()
    cancelOutput?.()
    cancelSpeech()
    playing.value = false
  }

  function clear() {
    stop()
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
    ttsNotice.value = reason + '，已切换到浏览器中文朗读'
  }

  async function configure(nextScript, capability) {
    clear()
    script = nextScript
    controller = new AbortController()
    const { signal } = controller
    const status = capability ?? await ttsApi.status(signal).catch(() => null)
    if (signal.aborted) return
    ttsCapability.value = status
    if (status?.configured === true) ttsMode.value = 'server'
    else fallback(status?.statusMessage || '服务端语音不可用')
  }

  // Only cache Blobs. Each active audio element owns exactly one short-lived URL.
  function fetchAudio(req, signal) {
    let item = cache.get(req.text)
    if (!item || (item.signal.aborted && !item.ready)) {
      item = { signal }
      item.promise = ttsApi.synthesize(req, signal).then(result => {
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
        const item = cache.get(segment.spokenText)
        return segment.spokenText && (!item || (!item.ready && item.signal.aborted))
      })
      .map(segment => request(segment.spokenText, ttsCapability.value))
    if (!requests.length) return
    ttsApi.preload(requests, signal).catch(() => {})
    for (const req of requests) fetchAudio(req, signal).catch(() => {})
  }

  function output(start) {
    return new Promise((resolve, reject) => {
      let cleanup
      let settled = false
      function finish(error) {
        if (settled) return
        settled = true
        cancelOutput = null
        cleanup?.()
        if (error) reject(error)
        else resolve()
      }
      cancelOutput = () => finish()
      try {
        cleanup = start(finish)
        if (settled) cleanup?.()
      } catch (error) {
        finish(error)
      }
    })
  }

  function audioOutput(result, offset, rate, report, signal) {
    return output(finish => {
      const audio = new Audio()
      const url = URL.createObjectURL(result.blob)
      const duration = () => Number.isFinite(audio.duration) && audio.duration > 0
        ? audio.duration * 1000 : result.durationMs
      audio.onended = () => finish()
      audio.onerror = () => finish(new Error('语音解码失败'))
      audio.onloadedmetadata = async () => {
        if (signal.aborted) return
        try {
          audio.playbackRate = rate
          if (offset) audio.currentTime = offset / 1000
          await audio.play()
        } catch (error) {
          finish(error)
        }
      }
      // Detect stalled transfers without limiting the length of a healthy recording.
      let timer
      function resetTimeout() {
        clearTimeout(timer)
        timer = setTimeout(() => finish(new Error('音频加载超时')), 15000)
      }
      resetTimeout()
      audio.ontimeupdate = () => {
        if (signal.aborted) return
        resetTimeout()
        report(audio.currentTime * 1000, duration())
      }
      try {
        audio.src = url
        audio.preload = 'auto'
      } catch (error) {
        finish(error)
      }
      return () => {
        clearTimeout(timer)
        audio.onended = audio.onerror = audio.onloadedmetadata = audio.ontimeupdate = null
        audio.pause()
        audio.removeAttribute('src')
        URL.revokeObjectURL(url)
      }
    })
  }

  function browserSentence(text, rate, duration, voice, onBoundary) {
    return output(finish => {
      const utterance = new SpeechSynthesisUtterance(text)
      utterance.lang = 'zh-CN'
      utterance.voice = voice
      utterance.rate = rate
      utterance.onboundary = event => onBoundary(event.charIndex)
      utterance.onend = () => finish()
      utterance.onerror = () => finish(new Error('浏览器朗读失败'))
      let timer
      const arm = ms => {
        clearTimeout(timer)
        timer = setTimeout(() => finish(new Error('浏览器朗读超时')), ms)
      }
      utterance.onstart = () => arm(duration * 3 / rate + 3000)
      arm(4000)
      try {
        speechSynthesis.speak(utterance)
      } catch (error) {
        finish(error)
      }
      return () => {
        clearTimeout(timer)
        utterance.onend = utterance.onerror = utterance.onstart = utterance.onboundary = null
      }
    })
  }

  async function run(segment, index, sentenceIndex, offset, rate, onProgress) {
    stop()
    controller = new AbortController()
    const { signal } = controller
    const { entries, total } = timeline(segment)
    rate = normalizePlaybackRate(rate)
    playing.value = true
    function report(sentence, ms) {
      if (signal.aborted) return
      subtitle.value = entries[sentence].text
      onProgress?.(sentence, Math.floor(ms))
    }
    offset ||= entries[sentenceIndex].start
    report(sentenceIndex, offset)
    try {
      if (ttsCapability.value?.configured === true && segment.spokenText) {
        ttsMode.value = 'server'
        ttsNotice.value = ''
        try {
          const pending = fetchAudio(request(segment.spokenText, ttsCapability.value), signal)
          if (index >= 0) prefetch(index, signal)
          const result = await pending
          if (signal.aborted) return false
          await audioOutput(result, offset, rate, (ms, duration) => {
            offset = ms
            const position = ms * total / (duration || total)
            sentenceIndex = Math.max(0, entries.findLastIndex(entry => entry.start <= position))
            report(sentenceIndex, ms)
          }, signal)
          return !signal.aborted
        } catch {
          if (signal.aborted) return false
          fallback('本段服务端语音合成或播放失败')
        }
      } else fallback(ttsCapability.value?.statusMessage || '服务端语音不可用')

      let voice
      try {
        const voices = globalThis.speechSynthesis?.getVoices() || []
        voice = voices.find(v => /^zh[-_]CN$/i.test(v.lang)) || voices.find(v => /^zh/i.test(v.lang))
      } catch {
        // Speech services may be disabled by the host browser.
      }
      for (let i = sentenceIndex; i < entries.length && !signal.aborted; i++) {
        const { text, start, end } = entries[i]
        const from = i === sentenceIndex ? Math.max(start, Math.min(offset, end - 1)) : start
        report(i, from)
        if (voice) {
          try {
            // Web Speech exposes character positions, not seekable audio.
            const length = Math.max(1, text.length)
            let skip = Math.floor((from - start) * length / (end - start))
            if (skip && /[\uDC00-\uDFFF]/.test(text[skip])) skip--
            await browserSentence(text.slice(skip), rate, end - from, voice, charIndex => {
              if (!Number.isInteger(charIndex)) return
              report(i, start + Math.ceil((skip + charIndex) * (end - start) / length))
            })
            continue
          } catch {
            if (signal.aborted) return false
            cancelSpeech()
            voice = null
          }
        }
        if (ttsMode.value !== 'subtitle-timer') {
          ttsMode.value = 'subtitle-timer'
          ttsNotice.value = ttsNotice.value.split('，已切换')[0] + '，浏览器中文语音不可用，已切换到定时字幕'
        }
        await output(finish => {
          const began = Date.now()
          const tick = setInterval(() => report(i, Math.min(end, from + (Date.now() - began) * rate)), 250)
          const timer = setTimeout(finish, (end - from) / rate)
          return () => { clearInterval(tick); clearTimeout(timer) }
        })
      }
      return !signal.aborted
    } finally {
      if (!signal.aborted) playing.value = false
    }
  }

  function playSegment(bookmark, onProgress) {
    const pos = resolveSegmentAndSentence(script, bookmark.segmentIndex, bookmark.sentenceIndex)
    if (!pos.segment) return Promise.resolve(false)
    return run(pos.segment, pos.segmentIndex, pos.sentenceIndex, bookmark.offsetMs, bookmark.playbackRate, onProgress)
  }

  function speakOneShot(text, rate = 1) {
    return text?.trim() ? run({ spokenText: text }, -1, 0, 0, rate) : Promise.resolve(true)
  }

  return {
    ttsCapability, ttsMode, ttsNotice, playbackEpoch, playing, subtitle,
    configure, playSegment, speakOneShot, stop, pause: stop, interrupt: stop, clear,
  }
}
