package com.unciv.logic.commitments.tts

import com.unciv.logic.negotiation.PlatformLlm
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Platform-independent native JNI bridge for on-device TTS synthesis (llama.cpp libmtmd / PocketTTS). */
interface NativeTtsBridge {
    val isLoaded: Boolean
    fun loadModel(modelPath: String, companionPath: String, threads: Int, gpuLayers: Int)
    fun synthesise(text: String, speakerClipPath: String, sampleRateHz: Int): ShortArray
    fun cancelActive()
    fun unloadModel()
}

/**
 * JNI bridge to `libunciv_tts.so` / `unciv_tts` compiled from `core/native/tts_jni.cpp`.
 * Fails cleanly if the optional native TTS library is not linked in the current build.
 */
object JniTtsBridge : NativeTtsBridge {
    @Volatile private var libraryLinked = false
    @Volatile private var handle: Long = 0L

    init {
        try {
            System.loadLibrary("unciv_tts")
            libraryLinked = true
        } catch (_: UnsatisfiedLinkError) {
            libraryLinked = false
        } catch (_: SecurityException) {
            libraryLinked = false
        }
    }

    val isNativeLibraryAvailable: Boolean get() = libraryLinked
    override val isLoaded: Boolean get() = handle != 0L

    override fun loadModel(modelPath: String, companionPath: String, threads: Int, gpuLayers: Int) {
        if (!libraryLinked) throw IllegalStateException("Native TTS library 'unciv_tts' is not linked in this build.")
        if (handle != 0L) unloadModel()
        handle = nativeLoadTtsModel(modelPath, companionPath, threads, gpuLayers)
        if (handle == 0L) throw IllegalStateException("Failed to load local TTS model at $modelPath")
    }

    override fun synthesise(text: String, speakerClipPath: String, sampleRateHz: Int): ShortArray {
        val h = handle
        if (h == 0L || !libraryLinked) throw IllegalStateException("Local TTS model is not loaded.")
        return nativeSynthesisePcm(h, text, speakerClipPath, sampleRateHz) ?: ShortArray(0)
    }

    override fun cancelActive() {
        val h = handle
        if (h != 0L && libraryLinked) {
            try { nativeCancelTts(h) } catch (_: Throwable) {}
        }
    }

    override fun unloadModel() {
        val h = handle
        if (h != 0L && libraryLinked) {
            handle = 0L
            try { nativeFreeTtsModel(h) } catch (_: Throwable) {}
        }
    }

    @JvmStatic private external fun nativeLoadTtsModel(modelPath: String, companionPath: String, threads: Int, gpuLayers: Int): Long
    @JvmStatic private external fun nativeSynthesisePcm(handle: Long, text: String, speakerClipPath: String, sampleRateHz: Int): ShortArray?
    @JvmStatic private external fun nativeCancelTts(handle: Long)
    @JvmStatic private external fun nativeFreeTtsModel(handle: Long)
}

/**
 * Manages on-demand download (with HTTP Range resume + SHA-256 verification), discovery of custom local TTS
 * models (e.g. PocketTTS / custom GGUF/ONNX), and deletion inside `tts-models/`.
 */
class TtsModelManager(private val baseModelsDirProvider: () -> File = { PlatformLlm.resolveModelsDirectory() }) {
    fun ttsModelsDir(): File = File(baseModelsDirProvider(), "tts-models").apply {
        if (!exists()) mkdirs()
    }

    fun modelFile(spec: TtsModelSpec): File = File(ttsModelsDir(), spec.fileName)

    fun companionFile(spec: TtsModelSpec): File? =
        spec.companionFileName.takeIf { it.isNotBlank() }?.let { File(ttsModelsDir(), it) }

    fun isDownloaded(spec: TtsModelSpec): Boolean {
        val mainOk = modelFile(spec).let { it.isFile && it.length() > 1024L * 1024L }
        val comp = companionFile(spec)
        val compOk = comp == null || (comp.isFile && comp.length() > 1024L * 1024L)
        return mainOk && compOk
    }

    fun customModels(): List<TtsModelSpec> {
        val dir = ttsModelsDir()
        val knownFiles = TtsModelSpec.CATALOG.flatMap { listOf(it.fileName, it.companionFileName) }
            .filter { it.isNotBlank() }
            .map { it.lowercase(Locale.ROOT) }
            .toSet()
        val files = dir.listFiles() ?: return emptyList()
        return files
            .filter { it.isFile && (it.name.endsWith(".gguf", ignoreCase = true) || it.name.endsWith(".onnx", ignoreCase = true)) }
            .filter { it.name.lowercase(Locale.ROOT) !in knownFiles }
            .filter { it.length() > 1024L * 1024L }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
            .map { TtsModelSpec.customSpecForFile(it) }
    }

    fun allModels(): List<TtsModelSpec> = TtsModelSpec.CATALOG + customModels()

    fun findById(id: String): TtsModelSpec? =
        allModels().firstOrNull {
            it.id.equals(id, ignoreCase = true) || it.fileName.equals(id, ignoreCase = true)
        }

    fun deleteModel(spec: TtsModelSpec) {
        modelFile(spec).let { if (it.exists()) it.delete() }
        File(ttsModelsDir(), "${spec.fileName}.part").let { if (it.exists()) it.delete() }
        companionFile(spec)?.let { comp ->
            // Only delete shared mmproj if no other downloaded Chatterbox model still needs it
            val othersNeedComp = TtsModelSpec.CATALOG.any { other ->
                other.id != spec.id && other.companionFileName == spec.companionFileName &&
                    modelFile(other).isFile
            }
            if (!othersNeedComp && comp.exists()) comp.delete()
        }
    }

    /** Downloads a catalogue TTS pack (and companion mmproj if needed) with HTTP Range resume & SHA-256 verification. */
    fun download(
        spec: TtsModelSpec,
        onProgress: (downloadedMb: Int, totalMb: Int) -> Unit = { _, _ -> }
    ) {
        require(spec.downloadUrl.startsWith("https://") || spec.downloadUrl.startsWith("http://")) {
            "Invalid TTS download URL"
        }
        if (!AndroidSystemTtsBackend.isAndroidRuntime()) {
            try {
                com.unciv.logic.negotiation.LlmSettings.modelManager.ensureStandaloneLlamaServerIfDesktop(requireTts = true)
            } catch (_: Throwable) {
            }
        }
        downloadSingleFileWithResume(spec.downloadUrl, modelFile(spec), spec.approxSizeMb, spec.expectedSha256, onProgress)
        if (spec.companionDownloadUrl.isNotBlank() && spec.companionFileName.isNotBlank()) {
            val compFile = File(ttsModelsDir(), spec.companionFileName)
            if (!compFile.isFile || compFile.length() < 1024L * 1024L) {
                downloadSingleFileWithResume(spec.companionDownloadUrl, compFile, 120, "", onProgress)
            }
        }
    }

    /** Downloads a user-supplied custom TTS model URL (.gguf or .onnx) into `tts-models/`. */
    fun downloadCustomUrl(
        url: String,
        onProgress: (downloadedMb: Int, totalMb: Int) -> Unit = { _, _ -> }
    ): TtsModelSpec {
        val trimmed = url.trim()
        require(trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            "Custom TTS URL must start with https:// or http://"
        }
        val rawName = trimmed.substringAfterLast('/').substringBefore('?').ifBlank { "custom-tts.gguf" }
        val fileName = if (rawName.endsWith(".gguf", ignoreCase = true) || rawName.endsWith(".onnx", ignoreCase = true)) {
            rawName
        } else {
            "$rawName.gguf"
        }
        val dest = File(ttsModelsDir(), fileName)
        downloadSingleFileWithResume(trimmed, dest, 150, "", onProgress)
        return TtsModelSpec.customSpecForFile(dest)
    }

    fun verifySha256(file: File, expectedHex: String): Boolean {
        if (expectedHex.isBlank()) return file.isFile && file.length() > 1024L * 1024L
        if (!file.isFile) return false
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(65_536)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        val actual = md.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        return actual.equals(expectedHex.trim(), ignoreCase = true)
    }

    private fun openWithRedirects(startUrl: String, existingBytes: Long): HttpURLConnection {
        var currentUrl = startUrl
        repeat(6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Unciv-LLM-TTS/1.4.2")
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
                }
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 || code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("HTTP $code redirect missing Location header")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many HTTP redirects downloading $startUrl")
    }

    private fun downloadSingleFileWithResume(
        urlStr: String,
        destFile: File,
        approxMb: Int,
        expectedSha256: String,
        onProgress: (Int, Int) -> Unit
    ) {
        destFile.parentFile?.mkdirs()
        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        val existingBytes = if (partFile.isFile) partFile.length() else 0L
        val conn = openWithRedirects(urlStr, existingBytes)
        val code = conn.responseCode
        val resuming = (code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L)
        if (code != HttpURLConnection.HTTP_OK && !resuming) {
            conn.disconnect()
            if (code == 416 && partFile.isFile) {
                partFile.delete()
            }
            throw IllegalStateException("HTTP $code downloading ${destFile.name}")
        }
        val contentLen = conn.contentLengthLong
        val totalBytes = if (contentLen > 0L) {
            if (resuming) existingBytes + contentLen else contentLen
        } else {
            approxMb.toLong() * 1024L * 1024L
        }
        val totalMb = (totalBytes / (1024L * 1024L)).toInt().coerceAtLeast(1)

        var downloaded = if (resuming) existingBytes else 0L
        var lastReportedMb = (downloaded / (1024L * 1024L)).toInt()
        onProgress(lastReportedMb, totalMb)
        conn.inputStream.use { input ->
            FileOutputStream(partFile, resuming).use { output ->
                val buf = ByteArray(65_536)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    downloaded += n
                    val doneMb = (downloaded / (1024L * 1024L)).toInt()
                    if (doneMb != lastReportedMb) {
                        lastReportedMb = doneMb
                        onProgress(doneMb, totalMb)
                    }
                }
            }
        }
        onProgress((downloaded / (1024L * 1024L)).toInt().coerceAtLeast(1), totalMb)
        conn.disconnect()

        if (expectedSha256.isNotBlank() && !verifySha256(partFile, expectedSha256)) {
            partFile.delete()
            throw IllegalStateException("SHA-256 verification failed for ${destFile.name}")
        }
        if (destFile.exists()) destFile.delete()
        if (!partFile.renameTo(destFile)) {
            partFile.copyTo(destFile, overwrite = true)
            partFile.delete()
        }
    }
}

/**
 * Local expressive llama.cpp TTS backend supporting Chatterbox Turbo (GGUF + mmproj),
 * PocketTTS (ultra-lightweight mobile), and user-supplied custom local TTS packs.
 * Uses native JNI (`JniTtsBridge`) when linked, or Desktop `llama-tts` CLI if available.
 */
class ChatterboxTurboTtsBackend(
    private val modelManager: TtsModelManager,
    private val nativeBridgeProvider: () -> NativeTtsBridge? = { if (JniTtsBridge.isNativeLibraryAvailable) JniTtsBridge else null },
    private val selectedSpecProvider: () -> TtsModelSpec = {
        modelManager.findById(TtsSettings.selectedModelId()) ?: TtsModelSpec.byIdOrDefault(TtsSettings.selectedModelId())
    }
) : TtsEngine {
    override val engineName: String = "Local-Expressive-TTS"

    private val lock = Any()
    private val cancelled = AtomicBoolean(false)
    @Volatile private var loadedModelPath: String? = null
    @Volatile private var activeProcess: Process? = null

    override fun isAvailable(): Boolean {
        val spec = selectedSpecProvider()
        if (!TtsSettings.isLocalTtsPermitted(spec)) return false
        if (!modelManager.isDownloaded(spec)) return false
        return nativeBridgeProvider() != null || findLlamaTtsBinary() != null
    }

    override fun loadModel(modelPath: String, threads: Int, gpuLayers: Int) = synchronized(lock) {
        val bridge = nativeBridgeProvider() ?: return@synchronized
        val spec = selectedSpecProvider()
        val compPath = modelManager.companionFile(spec)?.takeIf { it.isFile }?.absolutePath.orEmpty()
        if (bridge.isLoaded && loadedModelPath == modelPath) return@synchronized
        bridge.loadModel(modelPath, compPath, threads, gpuLayers)
        loadedModelPath = modelPath
    }

    override fun synthesise(
        request: TtsRequest,
        onPcmChunk: (ShortArray) -> Unit,
        onComplete: () -> Unit,
        onError: (Throwable) -> Unit
    ) {
        cancelled.set(false)
        val spec = selectedSpecProvider()
        if (!TtsSettings.isLocalTtsPermitted(spec)) {
            onError(IllegalStateException("Local TTS is disabled on this hardware tier."))
            return
        }
        val mainFile = modelManager.modelFile(spec)
        if (!modelManager.isDownloaded(spec)) {
            onError(IllegalStateException("TTS model '${spec.displayName}' is not downloaded yet."))
            return
        }

        val rec = PlatformHardwareProfile.currentRecommendation()
        val snap = PlatformHardwareProfile.currentSnapshot()
        val threads = TtsSafetyGuard.effectiveTtsThreads(
            configuredDecodeThreads = com.unciv.logic.negotiation.LlmSettings.decodeThreads(),
            cpuCores = snap.cpuCores,
            isDesktop = snap.isDesktop
        )

        try {
            val bridge = nativeBridgeProvider()
            if (bridge != null) {
                loadModel(mainFile.absolutePath, threads, if (snap.hasGpuOffload) 99 else 0)
                if (cancelled.get()) {
                    onComplete()
                    return
                }
                val pcm = bridge.synthesise(
                    text = request.text,
                    speakerClipPath = request.voiceProfile.speakerClipPath.orEmpty(),
                    sampleRateHz = request.sampleRateHz
                )
                if (!cancelled.get() && pcm.isNotEmpty()) {
                    onPcmChunk(pcm)
                }
                onComplete()
                return
            }

            // Bundled native llama-tts engine (Android nativeLibraryDir/libllama_tts.so or Desktop llama-tts)
            val cli = findLlamaTtsBinary()
                ?: (if (!AndroidSystemTtsBackend.isAndroidRuntime()) {
                    com.unciv.logic.negotiation.LlmSettings.modelManager.ensureStandaloneLlamaServerIfDesktop(requireTts = true)
                } else null)
                ?: throw IllegalStateException("Neither native TTS JNI nor llama-tts binary is available on this device.")
            val tempDir = resolveWritableTempDir()
            val outWav = File.createTempFile("unciv-tts-", ".wav", tempDir)
            val cast = LeaderVoiceCast.resolve(request.voiceProfile)
            val hasCustomClip = !request.voiceProfile.speakerClipPath.isNullOrBlank() &&
                File(request.voiceProfile.speakerClipPath).isFile
            try {
                val cmd = buildList {
                    add(cli.absolutePath)
                    add("-m"); add(mainFile.absolutePath)
                    modelManager.companionFile(spec)?.takeIf { it.isFile }?.let {
                        add("-mm"); add(it.absolutePath)
                    }
                    if (spec.family == TtsModelFamily.Kokoro) {
                        add("--tts-voice"); add(cast.kokoroVoice)
                    } else if (spec.supportsZeroShotCloning && hasCustomClip) {
                        add("--tts-speaker-file"); add(request.voiceProfile.speakerClipPath!!)
                    }
                    if (AndroidSystemTtsBackend.isAndroidRuntime()) {
                        add("-ngl"); add("0")
                    }
                    add("-t"); add(threads.toString())
                    add("-p"); add(request.text)
                    add("-o"); add(outWav.absolutePath)
                }
                val pb = ProcessBuilder(cmd).redirectErrorStream(true)
                cli.parentFile?.takeIf { it.isDirectory }?.let { pb.directory(it) }
                val proc = pb.start()
                activeProcess = proc
                val outputBuf = StringBuilder()
                val drainThread = Thread({
                    try {
                        proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                            val lineBuf = CharArray(1024)
                            while (true) {
                                val n = reader.read(lineBuf)
                                if (n < 0) break
                                if (outputBuf.length < 2048) {
                                    outputBuf.append(lineBuf, 0, n)
                                }
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }, "Unciv-LlamaTts-Drain").apply {
                    isDaemon = true
                    start()
                }
                val timeoutMs = rec.sentenceTimeoutMs.coerceAtLeast(45_000L)
                val finished = proc.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    TtsSafetyGuard.recordSynthesisTimeout(timeoutMs)
                    throw IllegalStateException("Local llama-tts timed out after ${timeoutMs / 1000L}s")
                }
                try { drainThread.join(500L) } catch (_: Throwable) {}
                val exitCode = proc.exitValue()
                if (!cancelled.get() && outWav.isFile && outWav.length() > 44L) {
                    val (rawPcm, srcRate) = AndroidSystemTtsBackend.decodeWavWithSampleRate(outWav.readBytes())
                    val pitchScale = when {
                        spec.family == TtsModelFamily.Kokoro -> cast.kokoroPitchFactor
                        hasCustomClip -> 1.0f
                        else -> cast.singleVoicePitchFactor
                    }.coerceIn(0.84f, 1.18f)
                    val effectiveSrcRate = (srcRate * pitchScale).toInt().coerceIn(8_000, 48_000)
                    val pcm = AndroidSystemTtsBackend.resamplePcm16(rawPcm, effectiveSrcRate, request.sampleRateHz)
                    if (pcm.isNotEmpty()) onPcmChunk(pcm)
                } else if (!cancelled.get()) {
                    val snippet = outputBuf.toString().trim().takeLast(180).replace('\n', ' ')
                    throw IllegalStateException("llama-tts exited ($exitCode) with no audio: $snippet")
                }
                onComplete()
            } finally {
                activeProcess = null
                outWav.delete()
            }
        } catch (t: Throwable) {
            if (!cancelled.get()) onError(t)
        }
    }

    override fun cancelActive() {
        cancelled.set(true)
        nativeBridgeProvider()?.cancelActive()
        try { activeProcess?.destroyForcibly() } catch (_: Throwable) {}
        activeProcess = null
    }

    override fun unload() = synchronized(lock) {
        cancelActive()
        nativeBridgeProvider()?.unloadModel()
        loadedModelPath = null
    }

    /** Diagnostic helper for Settings -> AI Models -> Test Local Voice. */
    fun testLocalNeuralVoice(sampleText: String = "Greetings. Our envoys await your terms."): String {
        val spec = selectedSpecProvider()
        if (!modelManager.isDownloaded(spec)) {
            return "Download '${spec.displayName}' below first."
        }
        val cli = findLlamaTtsBinary()
            ?: (if (!AndroidSystemTtsBackend.isAndroidRuntime()) {
                com.unciv.logic.negotiation.LlmSettings.modelManager.ensureStandaloneLlamaServerIfDesktop(requireTts = true)
            } else null)
        if (nativeBridgeProvider() == null && cli == null) {
            val detail = com.unciv.logic.negotiation.LlmSettings.modelManager.lastBinaryDownloadError
            val suffix = if (!detail.isNullOrBlank()) " Detail: $detail" else ""
            val binPath = modelManager.ttsModelsDir().parentFile?.let { File(it, "bin").absolutePath } ?: "llm-models/bin/"
            return "Native llama-tts engine not found (Android: reinstall GitHub-built APK; Desktop: place llama-tts.exe in $binPath).$suffix"
        }
        var capturedPcm: ShortArray? = null
        var capturedErr: Throwable? = null
        val req = TtsRequest(
            text = sampleText,
            voiceProfile = LeaderVoiceProfile(leaderKey = "Augustus Caesar", archetype = "regal"),
            mood = com.unciv.ui.screens.diplomacyscreen.LeaderMoodState.NEUTRAL,
            expressionLevel = TtsSettings.expressionLevel(),
            sampleRateHz = TtsAudioPlayer.DEFAULT_SAMPLE_RATE_HZ
        )
        synthesise(
            request = req,
            onPcmChunk = { pcm -> capturedPcm = pcm },
            onComplete = {},
            onError = { err -> capturedErr = err }
        )
        capturedErr?.let { err ->
            return "Local neural TTS failed: ${err.message ?: err.javaClass.simpleName}"
        }
        val pcm = capturedPcm
        if (pcm == null || pcm.isEmpty()) {
            return "Local neural TTS produced empty audio."
        }
        val seconds = pcm.size.toFloat() / req.sampleRateHz.toFloat()
        try {
            val audio = com.badlogic.gdx.Gdx.audio
            val device = audio?.newAudioDevice(req.sampleRateHz, true)
            if (device != null) {
                try {
                    val vol = TtsSettings.volume().coerceIn(0f, 1f)
                    val scaled = ShortArray(pcm.size) { i ->
                        (pcm[i] * vol).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    }
                    device.writeSamples(scaled, 0, scaled.size)
                } finally {
                    device.dispose()
                }
            }
        } catch (_: Throwable) {
        }
        return String.format(Locale.ROOT, "Local neural TTS OK: %s (%.1fs audio)", spec.displayName, seconds)
    }

    private fun resolveWritableTempDir(): File {
        try {
            val app = com.badlogic.gdx.Gdx.app
            if (app != null) {
                val ctxClass = Class.forName("android.content.Context")
                val rawCtx = if (ctxClass.isInstance(app)) app else app.javaClass.getMethod("getContext").invoke(app)
                val cacheDir = rawCtx?.javaClass?.getMethod("getCacheDir")?.invoke(rawCtx) as? File
                if (cacheDir != null && (cacheDir.isDirectory || cacheDir.mkdirs())) {
                    return cacheDir
                }
            }
        } catch (_: Throwable) {
        }
        return modelManager.ttsModelsDir().apply { mkdirs() }
    }

    private fun findAndroidNativeLibraryDir(): File? = try {
        val app = com.badlogic.gdx.Gdx.app ?: return null
        val ctxClass = Class.forName("android.content.Context")
        val rawCtx = if (ctxClass.isInstance(app)) app else app.javaClass.getMethod("getContext").invoke(app)
        val appInfo = rawCtx?.javaClass?.getMethod("getApplicationInfo")?.invoke(rawCtx)
        val dirPath = appInfo?.javaClass?.getField("nativeLibraryDir")?.get(appInfo) as? String
        dirPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isDirectory }
    } catch (_: Throwable) {
        null
    }

    internal fun findLlamaTtsBinary(): File? {
        // 1. Android APK nativeLibraryDir (libllama_tts.so extracted with +x)
        findAndroidNativeLibraryDir()?.let { nativeDir ->
            val androidBin = File(nativeDir, "libllama_tts.so")
            if (androidBin.isFile && androidBin.length() > 10_000L) return androidBin
        }
        // 2. Desktop bundled locations
        val names = listOf("llama-tts", "llama-tts.exe")
        val baseDir = modelManager.ttsModelsDir().parentFile
        val searchDirs = listOfNotNull(
            modelManager.ttsModelsDir(),
            baseDir?.let { File(it, "bin") },
            baseDir
        )
        for (dir in searchDirs) {
            for (name in names) {
                val f = File(dir, name)
                if (f.isFile && f.length() > 10_000L) return f
            }
        }
        com.unciv.logic.negotiation.LlmSettings.modelManager.findLlamaTtsBinaryInBin()?.let { return it }
        return com.unciv.logic.commitments.llm.BackgroundLlmRunner.findExecutableOnPath("llama-tts")
            ?: com.unciv.logic.commitments.llm.BackgroundLlmRunner.findExecutableOnPath("llama-tts.exe")
    }

    companion object {
        /** Strips a standard RIFF/WAV header and converts 16-bit little-endian PCM bytes into a [ShortArray]. */
        fun decodeWavToPcm16(bytes: ByteArray): ShortArray {
            if (bytes.size <= 44) return ShortArray(0)
            var dataOffset = 0
            // Scan for "data" chunk if RIFF header is present
            if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()
            ) {
                var pos = 12
                while (pos + 8 <= bytes.size) {
                    val isData = bytes[pos] == 'd'.code.toByte() && bytes[pos + 1] == 'a'.code.toByte() &&
                        bytes[pos + 2] == 't'.code.toByte() && bytes[pos + 3] == 'a'.code.toByte()
                    val chunkSize = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    if (isData) {
                        dataOffset = pos + 8
                        break
                    }
                    pos += 8 + chunkSize.coerceAtLeast(0)
                }
                if (dataOffset == 0) dataOffset = 44
            }
            val pcmByteCount = (bytes.size - dataOffset).coerceAtLeast(0)
            val sampleCount = pcmByteCount / 2
            if (sampleCount <= 0) return ShortArray(0)
            val shorts = ShortArray(sampleCount)
            ByteBuffer.wrap(bytes, dataOffset, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            return shorts
        }
    }
}
