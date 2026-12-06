package com.unciv.logic.commitments.tts

import com.unciv.logic.negotiation.PlatformLlm
import com.unciv.ui.screens.diplomacyscreen.LeaderMoodState
import java.io.File
import java.util.Locale
import java.util.Properties

/** Available TTS execution backends. */
enum class TtsBackendType(val displayLabel: String) {
    Off("Off"),
    DeviceSystem("Device Voice (Built-in Android TTS)"),
    LocalChatterbox("Local TTS (Chatterbox / Pocket / Custom)"),
    HttpServer("Local / LAN Server (Orpheus / Chatterbox / OpenAI-API)");

    companion object {
        fun fromNameOrDefault(raw: String?): TtsBackendType =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: Off
    }
}

/** Intensity of mood-driven inline paralinguistic cues ([sigh], [chuckle], [gasp]). */
enum class TtsExpressionLevel(val displayLabel: String) {
    Off("Off"),
    Subtle("Subtle"),
    Dramatic("Dramatic");

    companion object {
        fun fromNameOrDefault(raw: String?): TtsExpressionLevel =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: Subtle
    }
}

/** Quantisation tier for Chatterbox Turbo GGUF downloads. */
enum class TtsQuantisationTier(val id: String, val displayLabel: String, val approxSizeMb: Int) {
    Q4_K_M("Q4_K_M", "Q4_K_M (~550 MB)", 550),
    Q8_0("Q8_0", "Q8_0 (~1.04 GB)", 1040);

    companion object {
        fun fromIdOrDefault(raw: String?): TtsQuantisationTier =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) || it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: Q4_K_M
    }
}

/** Architectural family of a local TTS model pack. */
enum class TtsModelFamily {
    Kokoro,
    ChatterboxTurbo,
    Qwen3Tts,
    PocketTts,
    CustomLocal
}

/**
 * Catalogue entry for downloadable or user-supplied local TTS model packs.
 * Includes Chatterbox Turbo (default expressive model), PocketTTS (optional ultra-lightweight mobile model),
 * and Custom TTS packs dropped into `tts-models/` or downloaded via URL.
 */
data class TtsModelSpec(
    val id: String,
    val displayName: String,
    val family: TtsModelFamily,
    val fileName: String,
    val companionFileName: String = "",
    val approxSizeMb: Int,
    val recommendedRamGb: Int,
    val downloadUrl: String,
    val companionDownloadUrl: String = "",
    val expectedSha256: String = "",
    val supportsParalinguisticCues: Boolean = true,
    val supportsZeroShotCloning: Boolean = true,
    val isCustom: Boolean = false,
    val isLightweightMobile: Boolean = false,
    val bestFor: String = "",
    val caveat: String = ""
) {
    companion object {
        const val DEFAULT_MODEL_ID = "chatterbox-turbo-q4"
        const val KOKORO_MODEL_ID = "kokoro-82m"
        const val POCKET_TTS_MODEL_ID = "pocket-tts-q4"
        const val QWEN3_TTS_MODEL_ID = "qwen3-tts-1.7b-q4"

        val CATALOG: List<TtsModelSpec> = listOf(
            TtsModelSpec(
                id = KOKORO_MODEL_ID,
                displayName = "Kokoro 82M (Lightweight Multi-Voice — Recommended)",
                family = TtsModelFamily.Kokoro,
                fileName = "Kokoro-82M-F32.gguf",
                companionFileName = "mmproj-Kokoro-82M-F16.gguf",
                approxSizeMb = 270,
                recommendedRamGb = 4,
                downloadUrl = "https://huggingface.co/ggml-org/Kokoro-82M-GGUF/resolve/main/Kokoro-82M-F32.gguf",
                companionDownloadUrl = "https://huggingface.co/ggml-org/Kokoro-82M-GGUF/resolve/main/mmproj-Kokoro-82M-F16.gguf",
                supportsParalinguisticCues = false,
                supportsZeroShotCloning = false,
                isLightweightMobile = true,
                bestFor = "All devices (4 GB+ RAM): ultra-fast CPU synthesis with 28 built-in distinct English voices mapped across all 33 leaders",
                caveat = "Lightweight (~270 MB total); uses preset neural voices rather than custom .wav cloning"
            ),
            TtsModelSpec(
                id = DEFAULT_MODEL_ID,
                displayName = "Chatterbox Turbo 350M (Q8_0 — Mid-Weight Expressive)",
                family = TtsModelFamily.ChatterboxTurbo,
                fileName = "chatterbox-turbo-Q8_0.gguf",
                companionFileName = "mmproj-chatterbox-turbo-F16.gguf",
                approxSizeMb = 1040,
                recommendedRamGb = 8,
                downloadUrl = "https://huggingface.co/ggml-org/chatterbox-turbo-GGUF/resolve/main/chatterbox-turbo-Q8_0.gguf",
                companionDownloadUrl = "https://huggingface.co/ggml-org/chatterbox-turbo-GGUF/resolve/main/mmproj-chatterbox-turbo-F16.gguf",
                supportsParalinguisticCues = true,
                supportsZeroShotCloning = true,
                bestFor = "Expressive acting ([sigh]/[chuckle] cues) and zero-shot voice cloning on 8 GB+ phones & Desktop",
                caveat = "Downloads model + audio projector (~1.04 GB total); drop per-leader .wav clips in voices/ for cloned voices"
            ),
            TtsModelSpec(
                id = "chatterbox-turbo-bf16",
                displayName = "Chatterbox Turbo 350M (BF16 — Heavyweight)",
                family = TtsModelFamily.ChatterboxTurbo,
                fileName = "chatterbox-turbo-BF16.gguf",
                companionFileName = "mmproj-chatterbox-turbo-F16.gguf",
                approxSizeMb = 1430,
                recommendedRamGb = 12,
                downloadUrl = "https://huggingface.co/ggml-org/chatterbox-turbo-GGUF/resolve/main/chatterbox-turbo-BF16.gguf",
                companionDownloadUrl = "https://huggingface.co/ggml-org/chatterbox-turbo-GGUF/resolve/main/mmproj-chatterbox-turbo-F16.gguf",
                supportsParalinguisticCues = true,
                supportsZeroShotCloning = true,
                bestFor = "Full 16-bit expressive fidelity for Desktop and 12 GB+ flagship phones",
                caveat = "Heavy ~1.43 GB download; slower on mid-range mobile CPUs"
            ),
            TtsModelSpec(
                id = QWEN3_TTS_MODEL_ID,
                displayName = "Qwen3-TTS 1.7B (Q4_K_M — Flagship Heavyweight)",
                family = TtsModelFamily.Qwen3Tts,
                fileName = "Qwen3-TTS-12Hz-1.7B-Base-Q4_K_M.gguf",
                companionFileName = "mmproj-Qwen3-TTS-12Hz-1.7B-Base-Q8_0.gguf",
                approxSizeMb = 1490,
                recommendedRamGb = 12,
                downloadUrl = "https://huggingface.co/ggml-org/Qwen3-TTS-12Hz-1.7B-Base-GGUF/resolve/main/Qwen3-TTS-12Hz-1.7B-Base-Q4_K_M.gguf",
                companionDownloadUrl = "https://huggingface.co/ggml-org/Qwen3-TTS-12Hz-1.7B-Base-GGUF/resolve/main/mmproj-Qwen3-TTS-12Hz-1.7B-Base-Q8_0.gguf",
                supportsParalinguisticCues = false,
                supportsZeroShotCloning = true,
                bestFor = "Flagship 1.7B multilingual neural TTS with zero-shot voice cloning for Desktop & 12 GB+ devices",
                caveat = "Heaviest ~1.49 GB download; recommended with custom per-leader reference clips in voices/"
            )
        )

        fun byIdOrDefault(id: String?): TtsModelSpec {
            val trimmed = id?.trim().orEmpty()
            if (trimmed.equals(POCKET_TTS_MODEL_ID, ignoreCase = true)) {
                return CATALOG.first { it.id == KOKORO_MODEL_ID }
            }
            if (trimmed.equals("chatterbox-turbo-q8", ignoreCase = true)) {
                return CATALOG.first { it.id == DEFAULT_MODEL_ID }
            }
            return CATALOG.firstOrNull {
                it.id.equals(trimmed, ignoreCase = true) ||
                    it.fileName.equals(trimmed, ignoreCase = true)
            } ?: CATALOG.first()
        }

        fun customSpecForFile(file: File): TtsModelSpec {
            val sizeMb = (file.length() / (1024L * 1024L)).toInt().coerceAtLeast(1)
            val cleanName = file.name
                .removeSuffix(".gguf").removeSuffix(".GGUF")
                .removeSuffix(".onnx").removeSuffix(".ONNX")
            val lower = file.name.lowercase(Locale.ROOT)
            val isPocket = lower.contains("pocket")
            return TtsModelSpec(
                id = "custom:${file.name}",
                displayName = "$cleanName (Custom TTS)",
                family = if (isPocket) TtsModelFamily.PocketTts else TtsModelFamily.CustomLocal,
                fileName = file.name,
                approxSizeMb = sizeMb,
                recommendedRamGb = if (sizeMb <= 200) 4 else 8,
                downloadUrl = "",
                supportsParalinguisticCues = lower.contains("chatterbox") || lower.contains("orpheus"),
                supportsZeroShotCloning = true,
                isCustom = true,
                isLightweightMobile = sizeMb <= 200,
                bestFor = "User-supplied local TTS model (e.g. PocketTTS, custom GGUF/ONNX)",
                caveat = "Quality and RAM usage depend on the custom model you chose"
            )
        }
    }
}

/** Per-leader vocal identity used by local zero-shot cloning or HTTP TTS endpoints. */
data class LeaderVoiceProfile(
    val leaderKey: String,
    val archetype: String,
    val speakerClipPath: String? = null,
    val httpVoiceName: String = "tara",
    val pitchHint: Float = 1.0f,
    val speedHint: Float = 1.0f
)

/** A single synthesis job submitted to a [TtsEngine]. */
data class TtsRequest(
    val text: String,
    val voiceProfile: LeaderVoiceProfile,
    val mood: LeaderMoodState,
    val expressionLevel: TtsExpressionLevel,
    val sampleRateHz: Int = 24_000
)

/** Modular, cancellable TTS engine contract implemented by Local and HTTP/LAN backends. */
interface TtsEngine {
    val engineName: String
    fun isAvailable(): Boolean
    fun loadModel(modelPath: String, threads: Int = 0, gpuLayers: Int = 99)
    fun synthesise(
        request: TtsRequest,
        onPcmChunk: (ShortArray) -> Unit,
        onComplete: () -> Unit,
        onError: (Throwable) -> Unit
    )
    fun cancelActive()
    fun unload()
}

/**
 * Persistent TTS settings stored in `llm-settings.properties` alongside LLM preferences.
 * Opt-in by default (`enabled = false`) so base APK size and RAM usage remain unchanged until enabled.
 */
object TtsSettings {
    private const val SETTINGS_FILE_NAME = "llm-settings.properties"
    private const val KEY_ENABLED = "tts.enabled"
    private const val KEY_BACKEND = "tts.backend"
    private const val KEY_MODEL_ID = "tts.modelId"
    private const val KEY_QUANTISATION = "tts.quantisation"
    private const val KEY_EXPRESSION = "tts.expressionLevel"
    private const val KEY_VOLUME = "tts.volume"
    private const val KEY_SERVER_URL = "tts.serverUrl"
    private const val KEY_HTTP_VOICE = "tts.httpVoice"
    private const val KEY_EXPERIMENTAL_OVERRIDE = "tts.experimentalOverride"

    const val DEFAULT_ENABLED = false
    const val DEFAULT_VOLUME = 0.85f
    const val DEFAULT_SERVER_URL = "http://127.0.0.1:8080"
    const val DEFAULT_HTTP_VOICE = "tara"

    private val lock = Any()
    @Volatile private var loadedDir: String? = null

    @Volatile private var enabledVal: Boolean? = null
    @Volatile private var backendVal: TtsBackendType? = null
    @Volatile private var modelIdVal: String? = null
    @Volatile private var quantVal: TtsQuantisationTier? = null
    @Volatile private var expressionVal: TtsExpressionLevel? = null
    @Volatile private var volumeVal: Float? = null
    @Volatile private var serverUrlVal: String? = null
    @Volatile private var httpVoiceVal: String? = null
    @Volatile private var experimentalOverrideVal: Boolean? = null

    private fun ensureLoaded() {
        val dir = try { PlatformLlm.resolveModelsDirectory() } catch (_: Throwable) { return }
        val key = dir.absolutePath
        if (loadedDir == key) return
        synchronized(lock) {
            if (loadedDir == key) return
            loadedDir = key
            val file = File(dir, SETTINGS_FILE_NAME)
            if (!file.isFile) return
            try {
                val props = Properties()
                file.inputStream().use { props.load(it) }
                if (enabledVal == null) {
                    props.getProperty(KEY_ENABLED)?.trim()?.lowercase(Locale.ROOT)?.let {
                        if (it == "true" || it == "false") enabledVal = (it == "true")
                    }
                }
                if (backendVal == null) {
                    props.getProperty(KEY_BACKEND)?.let { backendVal = TtsBackendType.fromNameOrDefault(it) }
                }
                if (modelIdVal == null) {
                    props.getProperty(KEY_MODEL_ID)?.trim()?.takeIf { it.isNotEmpty() }?.let { modelIdVal = it }
                }
                if (quantVal == null) {
                    props.getProperty(KEY_QUANTISATION)?.let { quantVal = TtsQuantisationTier.fromIdOrDefault(it) }
                }
                if (expressionVal == null) {
                    props.getProperty(KEY_EXPRESSION)?.let { expressionVal = TtsExpressionLevel.fromNameOrDefault(it) }
                }
                if (volumeVal == null) {
                    props.getProperty(KEY_VOLUME)?.toFloatOrNull()?.let { volumeVal = it.coerceIn(0f, 1f) }
                }
                if (serverUrlVal == null) {
                    props.getProperty(KEY_SERVER_URL)?.trim()?.takeIf { it.isNotEmpty() }?.let { serverUrlVal = it }
                }
                if (httpVoiceVal == null) {
                    props.getProperty(KEY_HTTP_VOICE)?.trim()?.takeIf { it.isNotEmpty() }?.let { httpVoiceVal = it }
                }
                if (experimentalOverrideVal == null) {
                    props.getProperty(KEY_EXPERIMENTAL_OVERRIDE)?.trim()?.lowercase(Locale.ROOT)?.let {
                        if (it == "true" || it == "false") experimentalOverrideVal = (it == "true")
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun persist(key: String, value: String) {
        try {
            val dir = PlatformLlm.resolveModelsDirectory()
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, SETTINGS_FILE_NAME)
            val props = Properties()
            if (file.isFile) {
                try { file.inputStream().use { props.load(it) } } catch (_: Throwable) {}
            }
            props.setProperty(key, value)
            file.outputStream().use { props.store(it, "Unciv-LLM persistent model preferences") }
            loadedDir = dir.absolutePath
        } catch (_: Throwable) {
        }
    }

    fun isEnabled(): Boolean {
        ensureLoaded()
        return enabledVal ?: DEFAULT_ENABLED
    }

    fun setEnabled(enabled: Boolean) {
        enabledVal = enabled
        persist(KEY_ENABLED, enabled.toString())
        if (enabled && backend() == TtsBackendType.Off) {
            val rec = PlatformHardwareProfile.currentRecommendation()
            val chosen = when {
                AndroidSystemTtsBackend.isAndroidRuntime() -> TtsBackendType.DeviceSystem
                rec.localTtsAllowedByDefault || experimentalOverride() -> TtsBackendType.LocalChatterbox
                else -> TtsBackendType.HttpServer
            }
            setBackend(chosen)
        }
    }

    fun backend(): TtsBackendType {
        ensureLoaded()
        return backendVal ?: TtsBackendType.Off
    }

    fun setBackend(type: TtsBackendType) {
        backendVal = type
        persist(KEY_BACKEND, type.name)
    }

    fun selectedModelId(): String {
        ensureLoaded()
        return modelIdVal ?: defaultModelIdForHardware()
    }

    fun setSelectedModelId(id: String) {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return
        modelIdVal = trimmed
        persist(KEY_MODEL_ID, trimmed)
        when (trimmed) {
            "chatterbox-turbo-q8" -> setQuantisation(TtsQuantisationTier.Q8_0)
            "chatterbox-turbo-q4" -> setQuantisation(TtsQuantisationTier.Q4_K_M)
        }
    }

    fun quantisation(): TtsQuantisationTier {
        ensureLoaded()
        return quantVal ?: TtsQuantisationTier.fromIdOrDefault(
            PlatformHardwareProfile.currentRecommendation().defaultQuantisation
        )
    }

    fun setQuantisation(tier: TtsQuantisationTier) {
        quantVal = tier
        persist(KEY_QUANTISATION, tier.id)
    }

    fun expressionLevel(): TtsExpressionLevel {
        ensureLoaded()
        return expressionVal ?: TtsExpressionLevel.Subtle
    }

    fun setExpressionLevel(level: TtsExpressionLevel) {
        expressionVal = level
        persist(KEY_EXPRESSION, level.name)
    }

    fun volume(): Float {
        ensureLoaded()
        return volumeVal ?: DEFAULT_VOLUME
    }

    fun setVolume(vol: Float) {
        val clamped = (kotlin.math.round(vol.coerceIn(0f, 1f) * 20f) / 20f)
        volumeVal = clamped
        persist(KEY_VOLUME, String.format(Locale.ROOT, "%.2f", clamped))
    }

    fun serverUrl(): String {
        ensureLoaded()
        return serverUrlVal ?: DEFAULT_SERVER_URL
    }

    fun setServerUrl(url: String) {
        val cleaned = url.trim().trimEnd('/').ifEmpty { DEFAULT_SERVER_URL }
        serverUrlVal = cleaned
        persist(KEY_SERVER_URL, cleaned)
    }

    fun httpVoiceName(): String {
        ensureLoaded()
        return httpVoiceVal ?: DEFAULT_HTTP_VOICE
    }

    fun setHttpVoiceName(name: String) {
        val cleaned = name.trim().ifEmpty { DEFAULT_HTTP_VOICE }
        httpVoiceVal = cleaned
        persist(KEY_HTTP_VOICE, cleaned)
    }

    fun experimentalOverride(): Boolean {
        ensureLoaded()
        return experimentalOverrideVal ?: false
    }

    fun setExperimentalOverride(allow: Boolean) {
        experimentalOverrideVal = allow
        persist(KEY_EXPERIMENTAL_OVERRIDE, allow.toString())
    }

    /**
     * Returns true if local synthesis is allowed for the currently selected TTS model on this device.
     * Heavy Chatterbox Turbo is blocked on Constrained Mobile (<=6 GB) unless experimental override is ticked;
     * ultra-light PocketTTS (~110 MB) or compact custom models are permitted on mobile if explicitly chosen.
     */
    fun isLocalTtsPermitted(spec: TtsModelSpec = TtsModelSpec.byIdOrDefault(selectedModelId())): Boolean {
        if (TtsSafetyGuard.isPausedForMemory) return false
        val rec = PlatformHardwareProfile.currentRecommendation()
        if (rec.localTtsAllowedByDefault || experimentalOverride()) return true
        return spec.isLightweightMobile
    }

    fun defaultModelIdForHardware(): String {
        val rec = PlatformHardwareProfile.currentRecommendation()
        return when {
            rec.tier == TtsHardwareTier.ConstrainedMobile -> TtsModelSpec.KOKORO_MODEL_ID
            rec.tier == TtsHardwareTier.Desktop && rec.defaultQuantisation == "Q8_0" -> TtsModelSpec.DEFAULT_MODEL_ID
            else -> TtsModelSpec.KOKORO_MODEL_ID
        }
    }

    fun resetToDefaults() {
        enabledVal = DEFAULT_ENABLED
        backendVal = TtsBackendType.Off
        modelIdVal = defaultModelIdForHardware()
        quantVal = TtsQuantisationTier.fromIdOrDefault(PlatformHardwareProfile.currentRecommendation().defaultQuantisation)
        expressionVal = TtsExpressionLevel.Subtle
        volumeVal = DEFAULT_VOLUME
        serverUrlVal = DEFAULT_SERVER_URL
        httpVoiceVal = DEFAULT_HTTP_VOICE
        experimentalOverrideVal = false
        try {
            val dir = PlatformLlm.resolveModelsDirectory()
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, SETTINGS_FILE_NAME)
            val props = Properties()
            if (file.isFile) {
                try { file.inputStream().use { props.load(it) } } catch (_: Throwable) {}
            }
            props.setProperty(KEY_ENABLED, DEFAULT_ENABLED.toString())
            props.setProperty(KEY_BACKEND, TtsBackendType.Off.name)
            props.setProperty(KEY_MODEL_ID, modelIdVal!!)
            props.setProperty(KEY_QUANTISATION, quantVal!!.id)
            props.setProperty(KEY_EXPRESSION, TtsExpressionLevel.Subtle.name)
            props.setProperty(KEY_VOLUME, String.format(Locale.ROOT, "%.2f", DEFAULT_VOLUME))
            props.setProperty(KEY_SERVER_URL, DEFAULT_SERVER_URL)
            props.setProperty(KEY_HTTP_VOICE, DEFAULT_HTTP_VOICE)
            props.setProperty(KEY_EXPERIMENTAL_OVERRIDE, "false")
            file.outputStream().use { props.store(it, "Unciv-LLM persistent model preferences") }
            loadedDir = dir.absolutePath
        } catch (_: Throwable) {
        }
    }

    /** Clears in-memory cache so unit tests can verify disk reload from llm-settings.properties. */
    fun resetCachedSettingsForTest() {
        loadedDir = null
        enabledVal = null
        backendVal = null
        modelIdVal = null
        quantVal = null
        expressionVal = null
        volumeVal = null
        serverUrlVal = null
        httpVoiceVal = null
        experimentalOverrideVal = null
    }
}
