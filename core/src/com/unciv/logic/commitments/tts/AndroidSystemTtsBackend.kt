package com.unciv.logic.commitments.tts

import com.badlogic.gdx.Application
import com.badlogic.gdx.Gdx
import com.unciv.ui.screens.diplomacyscreen.LeaderMoodState
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-dependency Android built-in Text-to-Speech backend (`android.speech.tts.TextToSpeech`)
 * accessed via reflection so `:core` stays platform-agnostic while every Android APK works
 * offline out of the box with no external server or GGUF model downloads.
 *
 * Prefers `synthesizeToFile` -> RIFF/WAV decode -> resampled 24 kHz PCM16 so playback goes
 * through libGDX's `AudioDevice` and drives real-time 20 Hz RMS lip-sync on `LeaderPortraitActor`.
 * Falls back cleanly to direct `TextToSpeech.speak(...)` if file synthesis is unavailable.
 */
class AndroidSystemTtsBackend : TtsEngine {
    override val engineName: String = "Android-System-TTS"

    private val lock = Any()
    private val cancelled = AtomicBoolean(false)
    private val pendingUtterances = ConcurrentHashMap<String, CountDownLatch>()

    @Volatile private var ttsInstance: Any? = null
    @Volatile private var initAttempted = false
    @Volatile private var initSucceeded = false
    @Volatile private var lastInitError: String? = null

    override fun isAvailable(): Boolean = isAndroidRuntime()

    override fun loadModel(modelPath: String, threads: Int, gpuLayers: Int) {
        ensureInitialised()
    }

    override fun synthesise(
        request: TtsRequest,
        onPcmChunk: (ShortArray) -> Unit,
        onComplete: () -> Unit,
        onError: (Throwable) -> Unit
    ) {
        cancelled.set(false)
        if (!isAndroidRuntime()) {
            onError(IllegalStateException("Android Device Voice is only available on Android devices."))
            return
        }
        val tts = ensureInitialised()
        if (tts == null) {
            val detail = lastInitError ?: "Android TextToSpeech engine did not initialise (check device TTS settings)."
            onError(IllegalStateException(detail))
            return
        }

        val cleanText = request.text.trim()
        if (cleanText.isEmpty()) {
            onComplete()
            return
        }

        try {
            val (pitch, speed) = resolvePitchAndSpeed(request)
            applyVoiceParams(tts, pitch, speed)

            val wavFile = createTempWavFile()
            val utteranceId = "unciv-${UUID.randomUUID()}"
            val synthesisedToFile = trySynthesiseToFile(tts, cleanText, wavFile, utteranceId)

            if (cancelled.get()) {
                wavFile.delete()
                onComplete()
                return
            }

            if (synthesisedToFile && wavFile.isFile && wavFile.length() > 44L) {
                try {
                    val wavBytes = wavFile.readBytes()
                    val decoded = decodeWavWithSampleRate(wavBytes)
                    val resampled = resamplePcm16(decoded.first, decoded.second, request.sampleRateHz)
                    if (!cancelled.get() && resampled.isNotEmpty()) {
                        onPcmChunk(resampled)
                    }
                    onComplete()
                    return
                } finally {
                    wavFile.delete()
                }
            } else {
                wavFile.delete()
            }

            // Fallback: direct Android speaker playback if OEM ROM blocks synthesizeToFile
            if (!cancelled.get()) {
                val spoke = trySpeakDirect(tts, cleanText, utteranceId)
                if (!spoke && !cancelled.get()) {
                    onError(IllegalStateException("Android TTS failed to speak utterance."))
                    return
                }
            }
            onComplete()
        } catch (t: Throwable) {
            if (!cancelled.get()) onError(t)
        }
    }

    /** Quick self-test invoked from Settings -> AI Models -> Test Device Voice. */
    fun testDeviceVoice(sampleText: String = "Greetings. Our diplomats are ready to negotiate."): String {
        if (!isAndroidRuntime()) {
            return "Device Voice is only available on Android devices."
        }
        val tts = ensureInitialised()
            ?: return "Device Voice unavailable: ${lastInitError ?: "TTS engine failed to initialise."}"
        return try {
            applyVoiceParams(tts, 1.0f, 1.0f)
            val utteranceId = "unciv-test-${UUID.randomUUID()}"
            val ok = trySpeakDirect(tts, sampleText, utteranceId)
            if (ok) "Device Voice OK: spoke test line." else "Device Voice failed to speak (check Android TTS language data)."
        } catch (t: Throwable) {
            "Device Voice error: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    override fun cancelActive() {
        cancelled.set(true)
        pendingUtterances.values.forEach { it.countDown() }
        pendingUtterances.clear()
        val tts = ttsInstance ?: return
        try {
            tts.javaClass.getMethod("stop").invoke(tts)
        } catch (_: Throwable) {
        }
    }

    override fun unload() = synchronized(lock) {
        cancelActive()
        val tts = ttsInstance
        ttsInstance = null
        initAttempted = false
        initSucceeded = false
        if (tts != null) {
            try {
                tts.javaClass.getMethod("shutdown").invoke(tts)
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureInitialised(): Any? = synchronized(lock) {
        if (initSucceeded && ttsInstance != null) return ttsInstance
        if (initAttempted && !initSucceeded) {
            // Allow retry if the previous attempt failed
            initAttempted = false
        }
        initAttempted = true
        lastInitError = null

        val context = resolveAndroidContext()
        if (context == null) {
            lastInitError = "Android Context not available."
            return null
        }

        return try {
            val ttsClass = Class.forName("android.speech.tts.TextToSpeech")
            val contextClass = Class.forName("android.content.Context")
            val initListenerClass = Class.forName("android.speech.tts.TextToSpeech\$OnInitListener")
            val latch = CountDownLatch(1)
            val initOk = AtomicBoolean(false)

            val initListener = Proxy.newProxyInstance(
                initListenerClass.classLoader,
                arrayOf(initListenerClass)
            ) { _, method, args ->
                if (method.name == "onInit" && args != null && args.isNotEmpty()) {
                    val status = (args[0] as? Int) ?: -1
                    initOk.set(status == 0) // TextToSpeech.SUCCESS == 0
                    latch.countDown()
                }
                null
            }

            val ctor = ttsClass.getConstructor(contextClass, initListenerClass)
            val instance = ctor.newInstance(context, initListener)

            val completed = latch.await(5L, TimeUnit.SECONDS)
            if (!completed || !initOk.get()) {
                lastInitError = if (!completed) {
                    "Android TTS timed out during initialisation."
                } else {
                    "Android TTS reported init error (install or enable a speech engine in Android Settings)."
                }
                try { ttsClass.getMethod("shutdown").invoke(instance) } catch (_: Throwable) {}
                return null
            }

            attachUtteranceCompletedListener(instance)
            configureLanguage(instance)
            ttsInstance = instance
            initSucceeded = true
            instance
        } catch (t: Throwable) {
            lastInitError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            null
        }
    }

    private fun attachUtteranceCompletedListener(tts: Any) {
        try {
            val completedClass = Class.forName("android.speech.tts.TextToSpeech\$OnUtteranceCompletedListener")
            val listener = Proxy.newProxyInstance(
                completedClass.classLoader,
                arrayOf(completedClass)
            ) { _, method, args ->
                if (method.name == "onUtteranceCompleted" && args != null && args.isNotEmpty()) {
                    val id = args[0] as? String
                    if (id != null) {
                        pendingUtterances.remove(id)?.countDown()
                    }
                }
                null
            }
            tts.javaClass.getMethod("setOnUtteranceCompletedListener", completedClass).invoke(tts, listener)
        } catch (_: Throwable) {
        }
    }

    private fun configureLanguage(tts: Any) {
        val setLang = try {
            tts.javaClass.getMethod("setLanguage", Locale::class.java)
        } catch (_: Throwable) {
            return
        }
        val candidates = listOf(Locale.UK, Locale.US, Locale.ENGLISH, Locale.getDefault())
        for (loc in candidates) {
            try {
                val res = (setLang.invoke(tts, loc) as? Int) ?: -2
                if (res >= 0) return // LANG_AVAILABLE (0), LANG_COUNTRY_AVAILABLE (1), LANG_COUNTRY_VAR_AVAILABLE (2)
            } catch (_: Throwable) {
            }
        }
    }

    private fun resolvePitchAndSpeed(request: TtsRequest): Pair<Float, Float> {
        val moodPitchDelta = when (request.mood) {
            LeaderMoodState.FURIOUS -> -0.08f
            LeaderMoodState.STERN -> -0.04f
            LeaderMoodState.SCEPTICAL -> 0.02f
            LeaderMoodState.PLEASED -> 0.04f
            LeaderMoodState.NEUTRAL -> 0f
        }
        val moodSpeedDelta = when (request.mood) {
            LeaderMoodState.FURIOUS -> 0.06f
            LeaderMoodState.STERN -> -0.04f
            LeaderMoodState.SCEPTICAL -> -0.03f
            LeaderMoodState.PLEASED -> 0.03f
            LeaderMoodState.NEUTRAL -> 0f
        }
        val pitch = (request.voiceProfile.pitchHint + moodPitchDelta).coerceIn(0.65f, 1.50f)
        val speed = (request.voiceProfile.speedHint + moodSpeedDelta).coerceIn(0.75f, 1.35f)
        return pitch to speed
    }

    private fun applyVoiceParams(tts: Any, pitch: Float, speed: Float) {
        try {
            tts.javaClass.getMethod("setPitch", Float::class.javaPrimitiveType).invoke(tts, pitch)
        } catch (_: Throwable) {
        }
        try {
            tts.javaClass.getMethod("setSpeechRate", Float::class.javaPrimitiveType).invoke(tts, speed)
        } catch (_: Throwable) {
        }
    }

    private fun trySynthesiseToFile(tts: Any, text: String, outFile: File, utteranceId: String): Boolean {
        return try {
            val bundleClass = Class.forName("android.os.Bundle")
            val bundle = bundleClass.getDeclaredConstructor().newInstance()
            val latch = CountDownLatch(1)
            pendingUtterances[utteranceId] = latch

            val method = tts.javaClass.getMethod(
                "synthesizeToFile",
                CharSequence::class.java,
                bundleClass,
                File::class.java,
                String::class.java
            )
            val result = (method.invoke(tts, text, bundle, outFile, utteranceId) as? Int) ?: -1
            if (result != 0) {
                pendingUtterances.remove(utteranceId)
                return false
            }
            // Wait up to ~4.5s via listener OR WAV file-size stabilisation
            var finished = latch.await(1200L, TimeUnit.MILLISECONDS)
            if (!finished) {
                var prevLen = -1L
                var stableTicks = 0
                val deadline = System.currentTimeMillis() + 3_500L
                while (!cancelled.get() && System.currentTimeMillis() < deadline) {
                    if (latch.count == 0L) {
                        finished = true
                        break
                    }
                    val len = if (outFile.isFile) outFile.length() else 0L
                    if (len > 44L && len == prevLen) {
                        stableTicks++
                        if (stableTicks >= 2) {
                            finished = true
                            break
                        }
                    } else {
                        stableTicks = 0
                    }
                    prevLen = len
                    Thread.sleep(200L)
                }
            }
            pendingUtterances.remove(utteranceId)
            finished && !cancelled.get() && outFile.isFile && outFile.length() > 44L
        } catch (_: Throwable) {
            pendingUtterances.remove(utteranceId)
            false
        }
    }

    private fun trySpeakDirect(tts: Any, text: String, utteranceId: String): Boolean {
        return try {
            val bundleClass = Class.forName("android.os.Bundle")
            val bundle = bundleClass.getDeclaredConstructor().newInstance()
            try {
                bundleClass.getMethod("putFloat", String::class.java, Float::class.javaPrimitiveType)
                    .invoke(bundle, "volume", TtsSettings.volume().coerceIn(0f, 1f))
            } catch (_: Throwable) {
            }
            val latch = CountDownLatch(1)
            pendingUtterances[utteranceId] = latch

            val method = tts.javaClass.getMethod(
                "speak",
                CharSequence::class.java,
                Int::class.javaPrimitiveType,
                bundleClass,
                String::class.java
            )
            // QUEUE_FLUSH == 0
            val result = (method.invoke(tts, text, 0, bundle, utteranceId) as? Int) ?: -1
            if (result != 0) {
                pendingUtterances.remove(utteranceId)
                return false
            }
            // Wait via isSpeaking() polling + listener so modern Android never stalls on deprecated callbacks
            val isSpeakingMethod = try { tts.javaClass.getMethod("isSpeaking") } catch (_: Throwable) { null }
            val startDeadline = System.currentTimeMillis() + 1_500L
            var sawSpeaking = false
            while (!cancelled.get() && System.currentTimeMillis() < startDeadline) {
                if (latch.count == 0L) break
                val speaking = (isSpeakingMethod?.invoke(tts) as? Boolean) == true
                if (speaking) {
                    sawSpeaking = true
                    break
                }
                Thread.sleep(100L)
            }
            val endDeadline = System.currentTimeMillis() + 18_000L
            while (!cancelled.get() && System.currentTimeMillis() < endDeadline) {
                if (latch.count == 0L) break
                val speaking = (isSpeakingMethod?.invoke(tts) as? Boolean) == true
                if (sawSpeaking && !speaking) break
                if (!sawSpeaking && System.currentTimeMillis() > startDeadline + 2_000L) break
                Thread.sleep(150L)
            }
            pendingUtterances.remove(utteranceId)
            true
        } catch (_: Throwable) {
            pendingUtterances.remove(utteranceId)
            false
        }
    }

    private fun createTempWavFile(): File {
        val ctx = resolveAndroidContext()
        val cacheDir = try {
            ctx?.javaClass?.getMethod("getCacheDir")?.invoke(ctx) as? File
        } catch (_: Throwable) {
            null
        }
        return if (cacheDir != null && (cacheDir.isDirectory || cacheDir.mkdirs())) {
            File.createTempFile("unciv-attts-", ".wav", cacheDir)
        } else {
            File.createTempFile("unciv-attts-", ".wav")
        }
    }

    private fun resolveAndroidContext(): Any? {
        val app = try { Gdx.app } catch (_: Throwable) { null } ?: return null
        return try {
            val ctxClass = Class.forName("android.content.Context")
            val rawCtx = if (ctxClass.isInstance(app)) {
                app
            } else {
                app.javaClass.getMethod("getContext").invoke(app)
            } ?: return null
            try {
                ctxClass.getMethod("getApplicationContext").invoke(rawCtx) ?: rawCtx
            } catch (_: Throwable) {
                rawCtx
            }
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        fun isAndroidRuntime(): Boolean = try {
            Gdx.app?.type == Application.ApplicationType.Android
        } catch (_: Throwable) {
            false
        }

        /** Extracts 16-bit mono PCM samples and actual sample rate from a RIFF/WAV file. */
        fun decodeWavWithSampleRate(bytes: ByteArray): Pair<ShortArray, Int> {
            var sampleRate = TtsAudioPlayer.DEFAULT_SAMPLE_RATE_HZ
            if (bytes.size >= 28 &&
                bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()
            ) {
                val parsed = ByteBuffer.wrap(bytes, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (parsed in 8_000..48_000) sampleRate = parsed
            }
            val pcm = ChatterboxTurboTtsBackend.decodeWavToPcm16(bytes)
            return pcm to sampleRate
        }

        /** Linearly resamples mono PCM16 from [srcRate] to [dstRate] so pitch/speed stay exact. */
        fun resamplePcm16(pcm: ShortArray, srcRate: Int, dstRate: Int): ShortArray {
            if (pcm.isEmpty() || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) return pcm
            val ratio = srcRate.toDouble() / dstRate.toDouble()
            val outLen = (pcm.size / ratio).toInt().coerceAtLeast(1)
            val out = ShortArray(outLen)
            for (i in 0 until outLen) {
                val srcPos = i * ratio
                val idx = srcPos.toInt()
                val frac = srcPos - idx
                val s0 = pcm[idx.coerceIn(0, pcm.lastIndex)].toDouble()
                val s1 = pcm[(idx + 1).coerceIn(0, pcm.lastIndex)].toDouble()
                val interp = (s0 + (s1 - s0) * frac).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out[i] = interp.toShort()
            }
            return out
        }
    }
}
