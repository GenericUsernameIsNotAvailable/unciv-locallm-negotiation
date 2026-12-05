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

            // Desktop CLI fallback: invoke `llama-tts` when present alongside models
            val cli = findLlamaTtsBinary()
                ?: throw IllegalStateException("Neither native TTS JNI nor llama-tts binary is available on this device.")
            val outWav = File.createTempFile("unciv-tts-", ".wav")
            try {
                val cmd = buildList {
                    add(cli.absolutePath)
                    add("-m"); add(mainFile.absolutePath)
                    modelManager.companionFile(spec)?.takeIf { it.isFile }?.let {
                        add("--mmproj"); add(it.absolutePath)
                    }
                    request.voiceProfile.speakerClipPath?.takeIf { it.isNotBlank() }?.let {
                        add("--tts-speaker-file"); add(it)
                    }
                    add("-t"); add(threads.toString())
                    add("-p"); add(request.text)
                    add("-o"); add(outWav.absolutePath)
                }
                val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
                activeProcess = proc
                val finished = proc.waitFor(rec.sentenceTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    TtsSafetyGuard.recordSynthesisTimeout(rec.sentenceTimeoutMs)
                    throw IllegalStateException("Local llama-tts timed out after ${rec.sentenceTimeoutMs / 1000L}s")
                }
                if (!cancelled.get() && outWav.isFile && outWav.length() > 44L) {
                    val pcm = decodeWavToPcm16(outWav.readBytes())
                    if (pcm.isNotEmpty()) onPcmChunk(pcm)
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

    private fun findLlamaTtsBinary(): File? {
        val names = listOf("llama-tts", "llama-tts.exe")
        val searchDirs = listOfNotNull(
            modelManager.ttsModelsDir(),
            modelManager.ttsModelsDir().parentFile
        )
        for (dir in searchDirs) {
            for (name in names) {
                val f = File(dir, name)
                if (f.isFile) return f
            }
        }
        return null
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
