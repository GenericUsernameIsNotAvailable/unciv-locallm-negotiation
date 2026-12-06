package com.unciv.logic.commitments.tts

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.audio.AudioDevice
import com.unciv.logic.negotiation.LlmSettings
import com.unciv.ui.screens.diplomacyscreen.LeaderMoodState
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/**
 * Coordinates sentence-level TTS pipelining (Desktop / Flagship Mobile) vs Swap Mode (8 GB Mobile),
 * streams 24 kHz mono PCM through libGDX [AudioDevice] on a dedicated daemon thread, and emits
 * real-time 20 Hz RMS amplitude directly into Phase 1's `LeaderPortraitActor.onAudioAmplitude(rms)`.
 */
class TtsAudioPlayer(
    private val onAmplitude: (Float) -> Unit,
    private val onStatusChanged: (String?) -> Unit = {}
) {
    private data class QueuedSentence(
        val generationId: Int,
        val text: String,
        val profile: LeaderVoiceProfile,
        val mood: LeaderMoodState,
        val event: DiplomacyVoiceEvent,
        val isFirstInTurn: Boolean
    )

    val modelManager = TtsModelManager()
    private val deviceSystemBackend = AndroidSystemTtsBackend()
    private val localBackend = ChatterboxTurboTtsBackend(modelManager)
    private val httpBackend = HttpTtsBackend()

    private val queue = LinkedBlockingQueue<QueuedSentence>()
    private val generationSeq = AtomicInteger(0)
    private val muted = AtomicBoolean(false)
    private val speakingNow = AtomicBoolean(false)
    private val workerRunning = AtomicBoolean(false)

    @Volatile private var activeAudioDevice: AudioDevice? = null
    @Volatile private var streamedCursor = 0
    @Volatile private var firstSentenceQueued = false
    @Volatile private var lastErrorNotice: String? = null

    val isMuted: Boolean get() = muted.get()
    val isSpeaking: Boolean get() = speakingNow.get()

    init {
        TtsSafetyGuard.emergencyUnloadCallback = {
            stopAndFlush()
            localBackend.unload()
        }
    }

    fun toggleMute(): Boolean {
        val nowMuted = !muted.get()
        muted.set(nowMuted)
        if (nowMuted) stopAndFlush()
        return nowMuted
    }

    /** Resets the per-turn sentence-streaming cursor when a new LLM turn starts. */
    fun beginNewTurn() {
        lastErrorNotice = null
        stopAndFlush()
        streamedCursor = 0
        firstSentenceQueued = false
    }

    /**
     * Called on streamed LLM partial text: on Desktop and Flagship Mobile (where pipelining is enabled),
     * detects completed sentences (., !, ?) and queues them for synthesis immediately while the LLM continues.
     */
    fun onStreamedPartialText(
        fullPartial: String,
        profile: LeaderVoiceProfile,
        mood: LeaderMoodState
    ) {
        if (!canSpeakNow()) return
        val rec = PlatformHardwareProfile.currentRecommendation()
        // Process-based local llama-tts reloads weights per invocation; wait for full reply so LLM & TTS never fight for CPU cores
        if (activeEngine() === localBackend && !JniTtsBridge.isNativeLibraryAvailable) return
        if (!rec.allowSentencePipelining && TtsSettings.backend() == TtsBackendType.LocalChatterbox) return

        if (fullPartial.length <= streamedCursor) return
        val unseen = fullPartial.substring(streamedCursor)
        val endIdx = unseen.lastIndexOfAny(charArrayOf('.', '!', '?'))
        if (endIdx < 0) return

        val completed = unseen.substring(0, endIdx + 1).trim()
        streamedCursor += endIdx + 1
        if (completed.length >= 6) {
            enqueueText(completed, profile, mood, DiplomacyVoiceEvent.None)
        }
    }

    /** Called when the full leader reply finishes (handles Swap Mode, remaining tail sentences, and ⚡ hybrid replies). */
    fun onFinalReplyText(
        fullText: String,
        profile: LeaderVoiceProfile,
        mood: LeaderMoodState,
        event: DiplomacyVoiceEvent
    ) {
        if (!canSpeakNow()) return
        val tail = if (streamedCursor in 1 until fullText.length) {
            fullText.substring(streamedCursor).trim()
        } else if (streamedCursor >= fullText.length && firstSentenceQueued) {
            ""
        } else {
            fullText.trim()
        }
        streamedCursor = fullText.length
        if (tail.isNotEmpty()) {
            enqueueText(tail, profile, mood, event)
        }
    }

    /** Immediately halts playback, cancels active synthesis, and clears any queued sentences. */
    fun stopAndFlush() {
        generationSeq.incrementAndGet()
        queue.clear()
        deviceSystemBackend.cancelActive()
        localBackend.cancelActive()
        httpBackend.cancelActive()
        speakingNow.set(false)
        onAmplitude(0f)
        onStatusChanged(TtsSafetyGuard.statusNotice)
        try {
            activeAudioDevice?.dispose()
        } catch (_: Throwable) {
        }
        activeAudioDevice = null
    }

    /** Called when leaving DiplomacyScreen to release local TTS buffers cleanly. */
    fun onDiplomacyClosed() {
        stopAndFlush()
        val rec = PlatformHardwareProfile.currentRecommendation()
        if (!rec.tier.name.equals("Desktop", ignoreCase = true)) {
            Thread({
                try { localBackend.unload() } catch (_: Throwable) {}
                try { deviceSystemBackend.unload() } catch (_: Throwable) {}
            }, "Unciv-TTS-Unload").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun testHttpConnection(url: String, voice: String): String =
        httpBackend.testConnection(url, voice)

    private fun canSpeakNow(): Boolean {
        if (!TtsSettings.isEnabled() || muted.get()) return false
        if (TtsSettings.backend() == TtsBackendType.Off) return false
        if (TtsSettings.backend() == TtsBackendType.LocalChatterbox && TtsSafetyGuard.isPausedForMemory) return false
        return activeEngine()?.isAvailable() == true
    }

    private fun activeEngine(): TtsEngine? = when (TtsSettings.backend()) {
        TtsBackendType.DeviceSystem -> deviceSystemBackend
        TtsBackendType.LocalChatterbox -> if (localBackend.isAvailable()) localBackend else deviceSystemBackend.takeIf { it.isAvailable() }
        TtsBackendType.HttpServer -> httpBackend
        TtsBackendType.Off -> null
    }

    private fun enqueueText(
        rawText: String,
        profile: LeaderVoiceProfile,
        mood: LeaderMoodState,
        event: DiplomacyVoiceEvent
    ) {
        val spec = modelManager.findById(TtsSettings.selectedModelId())
            ?: TtsModelSpec.byIdOrDefault(TtsSettings.selectedModelId())
        val usingDeviceVoice = activeEngine() === deviceSystemBackend
        val supportsCues = !usingDeviceVoice &&
            (TtsSettings.backend() == TtsBackendType.HttpServer || spec.supportsParalinguisticCues)
        val isProcessLocalTts = activeEngine() === localBackend && !JniTtsBridge.isNativeLibraryAvailable
        val rawChunks = TtsTextSanitiser.chunkForSynthesis(rawText, keepParalinguisticCues = supportsCues)
        if (rawChunks.isEmpty()) return
        // Combine into a single invocation for process-based llama-tts (avoids reloading 270MB-1GB weights per sentence)
        val chunks = if (isProcessLocalTts && rawChunks.size > 1) {
            val merged = rawChunks.joinToString(" ").trim()
            if (merged.length <= 420) listOf(merged) else rawChunks
        } else {
            rawChunks
        }

        val gen = generationSeq.get()
        for (chunk in chunks) {
            val isFirst = !firstSentenceQueued
            firstSentenceQueued = true
            val directed = if (isFirst) {
                LeaderVoiceDirector.directText(chunk, mood, event, TtsSettings.expressionLevel(), supportsCues)
            } else {
                chunk
            }
            if (directed.isNotBlank()) {
                queue.offer(QueuedSentence(gen, directed, profile, mood, event, isFirst))
            }
        }
        ensureWorkerStarted()
    }

    private fun ensureWorkerStarted() {
        if (!workerRunning.compareAndSet(false, true)) return
        Thread({
            try {
                while (true) {
                    val item = queue.poll(300L, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (item == null) {
                        if (queue.isEmpty()) break
                        continue
                    }
                    if (item.generationId != generationSeq.get() || muted.get()) continue
                    processSentence(item)
                }
            } finally {
                speakingNow.set(false)
                onAmplitude(0f)
                onStatusChanged(lastErrorNotice ?: TtsSafetyGuard.statusNotice)
                workerRunning.set(false)
                if (queue.isNotEmpty()) ensureWorkerStarted()
            }
        }, "Unciv-TTS-Worker").apply {
            isDaemon = true
            start()
        }
    }

    private fun processSentence(item: QueuedSentence) {
        val engine = activeEngine() ?: return
        val rec = PlatformHardwareProfile.currentRecommendation()
        val snap = PlatformHardwareProfile.currentSnapshot()

        // Swap-Mode protection (8 GB Mobile): unload LLM before local TTS if free RAM < 1.8 GB
        val isLocal = engine === localBackend
        if (isLocal && TtsSafetyGuard.shouldUnloadLlmBeforeTts(rec, snap.availableRamMb)) {
            LlmSettings.onDeviceBackend.unloadForSwapMode()
        }

        onStatusChanged("Synthesising voice...")
        val req = TtsRequest(
            text = item.text,
            voiceProfile = item.profile,
            mood = item.mood,
            expressionLevel = TtsSettings.expressionLevel(),
            sampleRateHz = DEFAULT_SAMPLE_RATE_HZ
        )
        engine.synthesise(
            request = req,
            onPcmChunk = { pcm ->
                if (item.generationId == generationSeq.get() && !muted.get()) {
                    TtsSafetyGuard.recordSynthesisSuccess()
                    playPcmWithRmsLipSync(pcm, req.sampleRateHz, item.generationId)
                }
            },
            onComplete = {
                if (isLocal && rec.useSwapMode && queue.isEmpty()) {
                    localBackend.unload()
                }
            },
            onError = { err ->
                val notice = TtsSafetyGuard.statusNotice ?: "Voice unavailable: ${err.message?.take(60) ?: "error"}"
                lastErrorNotice = notice
                onStatusChanged(notice)
            }
        )
    }

    private fun playPcmWithRmsLipSync(pcm: ShortArray, sampleRateHz: Int, generationId: Int) {
        if (pcm.isEmpty()) return
        val audio = try { Gdx.audio } catch (_: Throwable) { null } ?: return
        val device = try { audio.newAudioDevice(sampleRateHz, true) } catch (_: Throwable) { null } ?: return
        activeAudioDevice = device
        speakingNow.set(true)
        onStatusChanged("Speaking")
        try {
            // 50 ms chunks = 20 Hz RMS amplitude updates for LeaderPortraitActor
            val chunkSamples = (sampleRateHz / 20).coerceAtLeast(256)
            val vol = TtsSettings.volume().coerceIn(0f, 1f)
            val scaled = ShortArray(chunkSamples)
            var offset = 0
            while (offset < pcm.size && generationId == generationSeq.get() && !muted.get()) {
                val count = minOf(chunkSamples, pcm.size - offset)
                var sumSq = 0.0
                for (i in 0 until count) {
                    val s = (pcm[offset + i] * vol).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    scaled[i] = s
                    val norm = s / 32768.0
                    sumSq += norm * norm
                }
                val rms = (sqrt(sumSq / count) * 3.2).toFloat().coerceIn(0f, 1f)
                onAmplitude(rms)
                device.writeSamples(scaled, 0, count)
                offset += count
            }
        } finally {
            speakingNow.set(false)
            onAmplitude(0f)
            try { device.dispose() } catch (_: Throwable) {}
            if (activeAudioDevice === device) activeAudioDevice = null
        }
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ = 24_000
    }
}
