package com.unciv.logic.commitments.llm

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Specification for a quantized local neural language model sized for phones and desktops (1.0–2.7 GB).
 * Models can be downloaded on demand into the app's local `llm-models/` directory or run via a background runtime.
 */
data class MobileModelSpec(
    val id: String,
    val displayName: String,
    val fileName: String,
    val approxSizeMb: Int,
    val recommendedRamGb: Int,
    val downloadUrl: String,
    val ollamaTag: String,
    val roleHint: String = "",
    val isCustom: Boolean = false,
    val bestFor: String = "",
    val speedLabel: String = "",
    val caveat: String = "",
    val isLegacy: Boolean = false
) {
    companion object {
        const val RECOMMENDED_DEFAULT_TAG = "lfm2.5:1.2b"
        const val FASTEST_FALLBACK_ID = "lfm2.5-1.2b-q4"

        val CATALOG: List<MobileModelSpec> = listOf(
            MobileModelSpec(
                id = "llama3.2-3b-q4",
                displayName = "Llama 3.2 3B Instruct",
                fileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
                approxSizeMb = 2020,
                recommendedRamGb = 6,
                downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf",
                ollamaTag = "llama3.2:3b",
                roleHint = "Best balanced upgrade (~2-3s) - Richer natural conversation and personality than 1.2B",
                bestFor = "Best all-rounder: natural dialogue, personality, and deal awareness",
                speedLabel = "~2-3s",
                caveat = "Requires ~2.0 GB storage"
            ),
            MobileModelSpec(
                id = FASTEST_FALLBACK_ID,
                displayName = "LiquidAI LFM2.5 1.2B Instruct",
                fileName = "LFM2.5-1.2B-Instruct-Q4_K_M.gguf",
                approxSizeMb = 730,
                recommendedRamGb = 4,
                downloadUrl = "https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/resolve/main/LFM2.5-1.2B-Instruct-Q4_K_M.gguf",
                ollamaTag = "lfm2.5:1.2b",
                roleHint = "Fastest Fallback (~1s) - Only model auto-downloaded on first run (<1 GB RAM)",
                bestFor = "Out-of-the-box Default & Fastest Fallback: instant replies & minimal storage",
                speedLabel = "~1s",
                caveat = "Fast banter, lighter on complex nuance"
            ),
            MobileModelSpec(
                id = "qwen3.5-2b-q4",
                displayName = "Qwen 3.5 2B",
                fileName = "Qwen3.5-2B-Q4_K_M.gguf",
                approxSizeMb = 1280,
                recommendedRamGb = 6,
                downloadUrl = "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf",
                ollamaTag = "qwen3.5:2b",
                roleHint = "Compact upgrade (~1-2s) - Sharper than 1.2B while staying smaller than 3B",
                bestFor = "Compact upgrade: sharper than 1.2B while smaller than 3B",
                speedLabel = "~1-2s",
                caveat = "Non-thinking mode enforced; slightly more formal than Llama 3.2"
            ),
            MobileModelSpec(
                id = "gemma3-4b-q4",
                displayName = "Gemma 3 4B Instruct",
                fileName = "gemma-3-4b-it-Q4_K_M.gguf",
                approxSizeMb = 2490,
                recommendedRamGb = 8,
                downloadUrl = "https://huggingface.co/ggml-org/gemma-3-4b-it-GGUF/resolve/main/gemma-3-4b-it-Q4_K_M.gguf",
                ollamaTag = "gemma3:4b",
                roleHint = "Richest prose & roleplay (~3-4s) - Best on 8 GB+ phones if you want deeper writing over speed",
                bestFor = "Richest historical prose & roleplay on 8 GB+ phones",
                speedLabel = "~3-4s",
                caveat = "Larger download (~2.5 GB) and slower on mid-range CPUs"
            ),
            MobileModelSpec(
                id = "gemma4-e2b-q4",
                displayName = "Gemma 4 E2B Instruct (Legacy)",
                fileName = "gemma-4-e2b-it-Q4_K_M.gguf",
                approxSizeMb = 1520,
                recommendedRamGb = 8,
                downloadUrl = "https://huggingface.co/bartowski/google_gemma-4-E2B-it-GGUF/resolve/main/google_gemma-4-E2B-it-Q4_K_M.gguf",
                ollamaTag = "gemma4:e2b",
                roleHint = "Legacy (~4-6s) - Slower due to internal thinking architecture; prefer Llama 3.2 3B or Gemma 3 4B",
                bestFor = "Legacy compatibility only",
                speedLabel = "~4-6s",
                caveat = "Not recommended for new downloads - slower and occasionally leaks reasoning",
                isLegacy = true
            )
        )

        fun primaryCatalog(): List<MobileModelSpec> = CATALOG.filterNot { it.isLegacy }

        fun legacyCatalog(): List<MobileModelSpec> = CATALOG.filter { it.isLegacy }

        fun fallbackSpec(): MobileModelSpec =
            CATALOG.first { it.id == FASTEST_FALLBACK_ID }

        fun byIdOrDefault(id: String): MobileModelSpec =
            CATALOG.firstOrNull {
                it.id.equals(id, ignoreCase = true) ||
                    it.ollamaTag.equals(id, ignoreCase = true) ||
                    it.fileName.equals(id, ignoreCase = true)
            } ?: CATALOG.first()

        fun customSpecForFile(file: File): MobileModelSpec {
            val sizeMb = (file.length() / (1024L * 1024L)).toInt().coerceAtLeast(1)
            val cleanBase = file.name.removeSuffix(".gguf").removeSuffix(".GGUF")
            return MobileModelSpec(
                id = "custom:${file.name}",
                displayName = "$cleanBase (Custom GGUF)",
                fileName = file.name,
                approxSizeMb = sizeMb,
                recommendedRamGb = 6,
                downloadUrl = "",
                ollamaTag = file.name,
                roleHint = "Custom local GGUF - auto-detects native chat template on load",
                isCustom = true,
                bestFor = "Custom user-supplied local GGUF model",
                speedLabel = "Varies",
                caveat = "Quality and speed depend on the model you chose"
            )
        }
    }
}

/**
 * Platform-independent seam for an in-process on-device inference runtime (llama.cpp JNI / LiteRT-LM on Android,
 * llama.cpp Metal XCFramework on iOS). Because mobile devices share RAM between the OS, GPU, and the game,
 * the model is loaded when diplomacy chat opens and unloaded when diplomacy closes.
 */
interface NativeLlmBridge {
    val runtimeName: String
    val isLoaded: Boolean

    /** Loads the quantized model file at [modelPath] into native memory. */
    fun loadModel(modelPath: String, contextSize: Int = 2048, gpuLayers: Int = 99)

    /** Extended load overload allowing explicit decode thread count (0 = Auto). Defaults to 3-arg [loadModel]. */
    fun loadModel(modelPath: String, contextSize: Int, gpuLayers: Int, decodeThreads: Int) =
        loadModel(modelPath, contextSize, gpuLayers)

    /** Frees native model weights and KV-cache memory when leaving the diplomacy screen. */
    fun unloadModel()

    /** Runs synchronous generation on the loaded native model (called from a background thread). */
    fun generate(request: LlmRequest): LlmResponse

    /** Optionally pre-encodes the static system prompt prefix into the KV cache so turn #1 replies faster. */
    fun prePrefill(systemPrompt: String) {}
}

/**
 * Manages the on-device `llm-models/` directory inside the app's local storage, tracks which `.gguf` models
 * and standalone `llama-server` binaries are downloaded, and streams downloads with progress updates.
 */
class OnDeviceModelManager(private val modelsDirProvider: () -> File) {

    fun modelsDir(): File = modelsDirProvider().apply { if (!exists()) mkdirs() }

    fun binDir(): File = File(modelsDir(), "bin").apply { if (!exists()) mkdirs() }

    fun modelFile(spec: MobileModelSpec): File = File(modelsDir(), spec.fileName)

    fun isValidGgufFile(file: File): Boolean {
        if (!file.isFile || file.length() <= MIN_VALID_MODEL_BYTES) return false
        return try {
            file.inputStream().use { input ->
                val magic = ByteArray(4)
                val read = input.read(magic)
                read == 4 &&
                    magic[0] == 'G'.code.toByte() &&
                    magic[1] == 'G'.code.toByte() &&
                    magic[2] == 'U'.code.toByte() &&
                    magic[3] == 'F'.code.toByte()
            }
        } catch (_: IOException) {
            false
        }
    }

    fun isDownloaded(spec: MobileModelSpec): Boolean {
        val file = modelFile(spec)
        return file.exists() && file.length() > MIN_VALID_MODEL_BYTES
    }

    /** Auto-discovers any valid user-placed or custom-downloaded `.gguf` models inside `llm-models/`. */
    fun customModels(): List<MobileModelSpec> {
        val knownNames = MobileModelSpec.CATALOG.map { it.fileName.lowercase(Locale.ROOT) }.toSet()
        val files = modelsDir().listFiles().orEmpty()
        return files
            .filter { file ->
                file.isFile &&
                    file.name.lowercase(Locale.ROOT).endsWith(".gguf") &&
                    file.name.lowercase(Locale.ROOT) !in knownNames &&
                    isValidGgufFile(file)
            }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
            .map { MobileModelSpec.customSpecForFile(it) }
    }

    fun allModels(): List<MobileModelSpec> = MobileModelSpec.CATALOG + customModels()

    fun findByIdOrTag(idOrTag: String): MobileModelSpec? {
        val trimmed = idOrTag.trim()
        if (trimmed.isEmpty()) return null
        return allModels().firstOrNull {
            it.id.equals(trimmed, ignoreCase = true) ||
                it.ollamaTag.equals(trimmed, ignoreCase = true) ||
                it.fileName.equals(trimmed, ignoreCase = true)
        }
    }

    fun downloadedModels(): List<MobileModelSpec> =
        allModels().filter { isDownloaded(it) }

    fun deleteModel(spec: MobileModelSpec): Boolean =
        modelFile(spec).takeIf { it.exists() }?.delete() ?: false

    /**
     * Downloads a user-provided HTTPS `.gguf` URL into `modelsDir()`, validates the GGUF magic header,
     * and returns the resulting custom [MobileModelSpec].
     */
    fun downloadCustomUrl(
        rawUrl: String,
        onProgress: (downloadedMb: Int, totalMb: Int) -> Unit = { _, _ -> }
    ): MobileModelSpec {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            throw LlmException("Custom model URL must start with https://")
        }
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            throw LlmException("Invalid custom model URL", e)
        }
        val rawName = uri.path?.substringAfterLast('/')?.substringBefore('?')?.trim().orEmpty()
        if (!rawName.lowercase(Locale.ROOT).endsWith(".gguf")) {
            throw LlmException("URL must point directly to a .gguf file (e.g. Hugging Face resolve/main/...gguf).")
        }
        val safeName = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val tempSpec = MobileModelSpec(
            id = "custom:$safeName",
            displayName = safeName,
            fileName = safeName,
            approxSizeMb = 0,
            recommendedRamGb = 6,
            downloadUrl = trimmed,
            ollamaTag = safeName,
            isCustom = true
        )
        val file = download(tempSpec, onProgress)
        if (!isValidGgufFile(file)) {
            file.delete()
            throw LlmException("Downloaded file is not a valid GGUF model (check that the URL is a direct download link).")
        }
        return findByIdOrTag(safeName) ?: MobileModelSpec.customSpecForFile(file)
    }

    /** Locates a standalone `llama-server` executable inside `llm-models/bin/`, `llm-models/`, or on `PATH`. */
    fun findLlamaServerBinary(): File? {
        val isWin = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("win")
        val exeName = if (isWin) "llama-server.exe" else "llama-server"
        val candidates = listOf(
            File(binDir(), exeName),
            File(modelsDir(), exeName)
        )
        for (c in candidates) {
            if (c.isFile && c.length() > 10_000L) return c
        }
        return BackgroundLlmRunner.findExecutableOnPath(exeName)
    }

    /**
     * Downloads [spec] into `modelsDir()` via a `.part` temporary file and renames it atomically on completion.
     * On desktop platforms, if no standalone `llama-server` binary is present in `binDir()`, also downloads and
     * extracts the standalone `llama.cpp` server binary so the `.gguf` model can run with zero external tools.
     */
    fun download(spec: MobileModelSpec, onProgress: (downloadedMb: Int, totalMb: Int) -> Unit = { _, _ -> }): File {
        try {
            if (findLlamaServerBinary() == null) {
                downloadStandaloneLlamaServerIfDesktop()
            }
        } catch (_: Exception) {
            // Non-fatal if offline or on a mobile OS where JNI is used instead
        }

        val dir = modelsDir().apply { mkdirs() }
        val target = File(dir, spec.fileName)
        val part = File(dir, "${spec.fileName}.part")
        part.parentFile?.mkdirs()
        val connection = try {
            URI(spec.downloadUrl).toURL().openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw LlmException("Invalid model download URL '${spec.downloadUrl}'", e)
        }
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = true
            val status = connection.responseCode
            if (status !in 200..299) {
                throw LlmException("Model download failed with HTTP $status")
            }
            val totalBytes = connection.contentLengthLong
            val totalMb = if (totalBytes > 0) (totalBytes / (1024 * 1024)).toInt() else spec.approxSizeMb
            var downloadedBytes = 0L
            var lastReportedMb = -1

            connection.inputStream.use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        val currentMb = (downloadedBytes / (1024 * 1024)).toInt()
                        if (currentMb != lastReportedMb) {
                            lastReportedMb = currentMb
                            onProgress(currentMb, totalMb)
                        }
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                throw LlmException("Could not move downloaded model into ${target.absolutePath}")
            }
            return target
        } catch (e: IOException) {
            throw LlmException("Model download interrupted: ${e.message}", e)
        } finally {
            connection.disconnect()
        }
    }

    fun findLlamaTtsBinaryInBin(): File? {
        val isWin = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("win")
        val exeName = if (isWin) "llama-tts.exe" else "llama-tts"
        val candidates = listOf(
            File(binDir(), exeName),
            File(modelsDir(), exeName)
        )
        for (c in candidates) {
            if (c.isFile && c.length() > 10_000L) return c
        }
        return BackgroundLlmRunner.findExecutableOnPath(exeName)
    }

    @Volatile
    var lastBinaryDownloadError: String? = null
        private set

    internal fun ensureStandaloneLlamaServerIfDesktop(requireTts: Boolean = false): File? {
        val hasServer = findLlamaServerBinary() != null
        val hasTts = !requireTts || findLlamaTtsBinaryInBin() != null
        if (hasServer && hasTts) {
            lastBinaryDownloadError = null
            return if (requireTts) findLlamaTtsBinaryInBin() else findLlamaServerBinary()
        }
        try {
            downloadStandaloneLlamaServerIfDesktop()
        } catch (e: Exception) {
            lastBinaryDownloadError = e.message ?: e.javaClass.simpleName
            return null
        }
        val resolved = if (requireTts) findLlamaTtsBinaryInBin() else findLlamaServerBinary()
        if (resolved == null && lastBinaryDownloadError == null) {
            lastBinaryDownloadError = "Downloaded llama.cpp archive did not contain the expected binary."
        }
        return resolved
    }

    private fun resolveLatestLlamaServerZipUrl(): String? {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
        val isArm = arch.contains("aarch64") || arch.contains("arm")
        val patterns = when {
            os.contains("win") && isArm -> listOf("bin-win-cpu-arm64.zip", "bin-win-cpu-x64.zip")
            os.contains("win") -> listOf("bin-win-cpu-x64.zip", "bin-win-avx2-x64.zip")
            os.contains("mac") && isArm -> listOf("bin-macos-arm64.zip")
            os.contains("mac") -> listOf("bin-macos-x64.zip")
            os.contains("linux") -> listOf("bin-ubuntu-x64.zip")
            else -> return null
        }

        // 1. Try GitHub API releases/latest
        var apiConn: HttpURLConnection? = null
        try {
            apiConn = URI("https://api.github.com/repos/ggml-org/llama.cpp/releases/latest").toURL().openConnection() as HttpURLConnection
            apiConn.connectTimeout = 8_000
            apiConn.readTimeout = 10_000
            apiConn.setRequestProperty("User-Agent", "Unciv-LLM/1.4.9")
            apiConn.setRequestProperty("Accept", "application/vnd.github+json")
            if (apiConn.responseCode in 200..299) {
                val json = apiConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val urls = Regex("\"browser_download_url\"\\s*:\\s*\"([^\"]+)\"").findAll(json)
                    .map { it.groupValues[1] }
                    .toList()
                for (suffix in patterns) {
                    urls.firstOrNull { it.endsWith(suffix, ignoreCase = true) }?.let { return it }
                }
            }
        } catch (_: Exception) {
        } finally {
            apiConn?.disconnect()
        }

        // 2. Fallback: follow HTML redirect on /releases/latest (avoids GitHub API rate limits)
        val primarySuffix = patterns.first()
        var redirConn: HttpURLConnection? = null
        try {
            redirConn = URI("https://github.com/ggml-org/llama.cpp/releases/latest").toURL().openConnection() as HttpURLConnection
            redirConn.connectTimeout = 8_000
            redirConn.readTimeout = 8_000
            redirConn.instanceFollowRedirects = false
            redirConn.setRequestProperty("User-Agent", "Unciv-LLM/1.4.9")
            val loc = redirConn.getHeaderField("Location").orEmpty()
            val tag = loc.substringAfterLast("/tag/", "").trim('/')
            if (tag.startsWith("b") && tag.length in 4..10) {
                return "https://github.com/ggml-org/llama.cpp/releases/download/$tag/llama-$tag-$primarySuffix"
            }
        } catch (_: Exception) {
        } finally {
            redirConn?.disconnect()
        }

        // 3. Verified release fallback (contains llama-server.exe and llama-tts.exe)
        return "https://github.com/ggml-org/llama.cpp/releases/download/b12931/llama-b12931-$primarySuffix"
    }

    private fun downloadStandaloneLlamaServerIfDesktop() {
        lastBinaryDownloadError = null
        val zipUrl = resolveLatestLlamaServerZipUrl()
            ?: throw IOException("Unsupported desktop platform for standalone llama.cpp binaries.")

        // Release any Windows file locks held by our own managed llama-server process before updating bin/
        try {
            BackgroundLlmRunner.stopManagedProcessSync()
        } catch (_: Throwable) {
        }

        val targetDir = binDir()
        val tempZip = File(targetDir, "llama-bin-download.zip.part")
        val conn = URI(zipUrl).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 120_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Unciv-LLM/1.4.9")
        try {
            val status = conn.responseCode
            if (status !in 200..299) {
                throw IOException("GitHub release download failed (HTTP $status) from $zipUrl")
            }
            conn.inputStream.use { input ->
                FileOutputStream(tempZip).use { fos ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r < 0) break
                        fos.write(buf, 0, r)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }

        try {
            ZipFile(tempZip).use { zip ->
                val entries = zip.entries()
                val buf = ByteArray(64 * 1024)
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val simpleName = File(entry.name).name
                    val wantFile = simpleName.startsWith("llama-server") ||
                        simpleName.startsWith("llama-tts") ||
                        simpleName.endsWith(".dll", ignoreCase = true) ||
                        simpleName.endsWith(".dylib", ignoreCase = true) ||
                        simpleName.contains(".so")
                    if (!wantFile) continue

                    val outFile = File(targetDir, simpleName)
                    try {
                        zip.getInputStream(entry).use { input ->
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val r = input.read(buf)
                                    if (r < 0) break
                                    fos.write(buf, 0, r)
                                }
                            }
                        }
                        outFile.setExecutable(true)
                    } catch (e: IOException) {
                        // On Windows, an external process may lock an existing DLL; continue so llama-tts.exe still extracts
                        if (!outFile.isFile || outFile.length() == 0L) {
                            throw e
                        }
                    }
                }
            }
        } finally {
            tempZip.delete()
        }
    }

    companion object {
        private const val MIN_VALID_MODEL_BYTES = 1024L * 1024L // 1 MB minimum sanity check
    }
}

/**
 * Automatically starts, monitors, and stops a local neural language model process in the background when
 * needed by Diplomacy chat, so the player never has to manually start or manage an external server.
 *
 * Supports:
 * 1. Standalone `llama-server` running a downloaded `.gguf` file inside `llm-models/` (port `11435`).
 * 2. Auto-spawned hidden background `ollama serve` process when Ollama is installed on the machine (port `11434`).
 * 3. Automatic model weight unloading (`keep_alive: 0`) and process termination when `DiplomacyScreen` closes.
 */
object BackgroundLlmRunner {
    const val STANDALONE_GGUF_URL = "http://127.0.0.1:11435/v1"

    private val lock = Any()

    @Volatile
    private var managedProcess: Process? = null

    @Volatile
    private var activeManagedUrl: String? = null

    @Volatile
    private var activeManagedLabel: String? = null

    @Volatile
    private var activeResolvedModelName: String? = null

    @Volatile
    private var lastVerifiedAliveMs: Long = 0L

    /** Pluggable hooks for deterministic unit testing without spawning real OS processes in test suites. */
    @Volatile
    var testEndpointProbe: ((String) -> Boolean)? = null

    @Volatile
    var testProcessSpawner: ((List<String>, String) -> Boolean)? = null

    init {
        try {
            Runtime.getRuntime().addShutdownHook(Thread {
                stopManagedProcessSync()
            })
        } catch (_: Throwable) {
        }
    }

    val isManagingBackgroundProcess: Boolean
        get() = isProcessRunning(managedProcess) || (testProcessSpawner != null && activeManagedUrl != null)

    val managedStatusLabel: String?
        get() = activeManagedLabel

    val resolvedModelName: String?
        get() = activeResolvedModelName

    /**
     * Ensures a local neural language model is running in the background and returns the active OpenAI-compatible
     * base URL (`http://127.0.0.1:11435/v1` for standalone `.gguf` or [configuredBaseUrl] for Ollama).
     */
    fun ensureRunning(
        configuredBaseUrl: String,
        spec: MobileModelSpec,
        modelManager: OnDeviceModelManager,
        contextSize: Int = 2048,
        decodeThreads: Int = 0
    ): String = synchronized(lock) {
        val now = System.currentTimeMillis()
        val currentManagedUrl = activeManagedUrl
        if (currentManagedUrl != null && isManagingBackgroundProcess) {
            if (now - lastVerifiedAliveMs < 5_000L || isEndpointAlive(currentManagedUrl)) {
                lastVerifiedAliveMs = System.currentTimeMillis()
                return currentManagedUrl
            }
        }

        // 1. Prefer standalone self-contained GGUF + llama-server in llm-models/ if both are downloaded
        val isRealEnv = testEndpointProbe == null && testProcessSpawner == null
        val llamaBin = modelManager.findLlamaServerBinary()
            ?: if (isRealEnv && modelManager.isDownloaded(spec)) modelManager.ensureStandaloneLlamaServerIfDesktop() else null
        if (llamaBin != null && modelManager.isDownloaded(spec)) {
            if (isEndpointAlive(STANDALONE_GGUF_URL)) {
                activeManagedUrl = STANDALONE_GGUF_URL
                activeManagedLabel = "Local GGUF (${spec.fileName} — running in background)"
                activeResolvedModelName = spec.ollamaTag
                lastVerifiedAliveMs = System.currentTimeMillis()
                return STANDALONE_GGUF_URL
            }
            val modelFile = modelManager.modelFile(spec)
            val cmd = buildList {
                add(llamaBin.absolutePath)
                add("-m"); add(modelFile.absolutePath)
                add("--host"); add("127.0.0.1")
                add("--port"); add("11435")
                add("-c"); add(contextSize.coerceIn(1024, 4096).toString())
                add("-ngl"); add("99")
                if (decodeThreads > 0) {
                    add("-t"); add(decodeThreads.coerceIn(1, 16).toString())
                }
            }
            if (spawnAndAwait(cmd, llamaBin.parentFile, STANDALONE_GGUF_URL, maxWaitMs = 25_000L)) {
                activeManagedUrl = STANDALONE_GGUF_URL
                activeManagedLabel = "Local GGUF (${spec.fileName} — auto-started in background)"
                activeResolvedModelName = spec.ollamaTag
                lastVerifiedAliveMs = System.currentTimeMillis()
                return STANDALONE_GGUF_URL
            }
        }

        // 2. Check if the configured local endpoint (e.g. localhost:11434) is already awake
        if (isEndpointAlive(configuredBaseUrl)) {
            lastVerifiedAliveMs = System.currentTimeMillis()
            updateLabelFromServerModels(configuredBaseUrl, spec.ollamaTag, autoStarted = false)
            return configuredBaseUrl
        }

        // 3. Auto-spawn local `ollama serve` in the background if Ollama is installed on the machine
        val ollamaBin = findOllamaExecutable()
        if (ollamaBin != null) {
            val cmd = listOf(ollamaBin.absolutePath, "serve")
            if (spawnAndAwait(cmd, ollamaBin.parentFile, configuredBaseUrl, maxWaitMs = 20_000L)) {
                activeManagedUrl = configuredBaseUrl
                lastVerifiedAliveMs = System.currentTimeMillis()
                updateLabelFromServerModels(configuredBaseUrl, spec.ollamaTag, autoStarted = true)
                return configuredBaseUrl
            }
        } else if (testProcessSpawner != null) {
            val cmd = listOf("ollama", "serve")
            if (spawnAndAwait(cmd, null, configuredBaseUrl, maxWaitMs = 2_000L)) {
                activeManagedUrl = configuredBaseUrl
                activeManagedLabel = "Local Model (${spec.ollamaTag} — auto-started in background)"
                activeResolvedModelName = spec.ollamaTag
                lastVerifiedAliveMs = System.currentTimeMillis()
                return configuredBaseUrl
            }
        }

        activeManagedLabel = null
        activeResolvedModelName = null
        return configuredBaseUrl
    }

    private fun updateLabelFromServerModels(baseUrl: String, requestedTag: String, autoStarted: Boolean) {
        if (testEndpointProbe != null || testProcessSpawner != null) {
            activeResolvedModelName = requestedTag
            activeManagedLabel = if (autoStarted) {
                "Local Model ($requestedTag — auto-started in background)"
            } else {
                "Local Model ($requestedTag — active)"
            }
            return
        }
        val served = listServedModels(baseUrl)
        val chatModels = served.filterNot { isEmbeddingOrRerankModel(it) }
        val exactMatch = chatModels.firstOrNull {
            it.equals(requestedTag, ignoreCase = true) ||
                it.startsWith("$requestedTag:", ignoreCase = true)
        }
        val familyPrefix = requestedTag.substringBefore(':').lowercase(Locale.ROOT)
        val familyMatch = if (exactMatch == null && familyPrefix.length >= 4) {
            chatModels.firstOrNull { it.lowercase(Locale.ROOT).startsWith(familyPrefix) }
        } else null
        when {
            exactMatch != null -> {
                activeResolvedModelName = exactMatch
                activeManagedLabel = "Local Server ($exactMatch — ready)"
            }
            familyMatch != null -> {
                activeResolvedModelName = familyMatch
                activeManagedLabel = "Local Server ($familyMatch — ready)"
            }
            chatModels.isNotEmpty() -> {
                val fallback = chatModels.first()
                activeResolvedModelName = fallback
                activeManagedLabel = "Local Server ($fallback — ready; '$requestedTag' not installed)"
            }
            else -> {
                activeResolvedModelName = null
                activeManagedLabel = "Local server has no chat models — download a GGUF in AI Model Setup or run 'ollama pull $requestedTag'"
            }
        }
    }

    private fun isEmbeddingOrRerankModel(modelId: String): Boolean {
        val lower = modelId.lowercase(Locale.ROOT)
        return lower.contains("embed") ||
            lower.contains("rerank") ||
            lower.startsWith("bge-") ||
            lower.startsWith("e5-") ||
            lower.contains("minilm") ||
            lower.contains("mxbai")
    }

    /** Queries OpenAI-compatible `GET {baseUrl}/models` and returns installed model IDs. */
    fun listServedModels(baseUrl: String): List<String> {
        val url = "${baseUrl.trimEnd('/')}/models"
        var conn: HttpURLConnection? = null
        return try {
            conn = URI(url).toURL().openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 600
            conn.readTimeout = 1200
            if (conn.responseCode !in 200..299) return emptyList()
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").findAll(body)
                .map { it.groupValues[1].trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn?.disconnect()
        }
    }

    /** Returns true if a local model endpoint is currently responding. */
    fun isEndpointAlive(baseUrl: String): Boolean {
        testEndpointProbe?.let { return it(baseUrl) }
        val trimmed = baseUrl.trimEnd('/')
        val probeUrls = listOf("$trimmed/models", "${trimmed.removeSuffix("/v1")}/health")
        for (url in probeUrls) {
            var conn: HttpURLConnection? = null
            try {
                conn = URI(url).toURL().openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 450
                conn.readTimeout = 800
                val code = conn.responseCode
                if (code in 200..299) return true
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }
        return false
    }

    private fun spawnAndAwait(
        command: List<String>,
        workingDir: File?,
        targetBaseUrl: String,
        maxWaitMs: Long
    ): Boolean {
        testProcessSpawner?.let { spawner ->
            return spawner(command, targetBaseUrl)
        }
        return try {
            stopManagedProcessSync()
            val pb = ProcessBuilder(command)
            if (workingDir != null && workingDir.isDirectory) {
                pb.directory(workingDir)
            }
            pb.redirectErrorStream(true)
            val proc = pb.start()
            managedProcess = proc
            // Drain stdout/stderr on a daemon thread so OS pipe buffers never block the background LLM
            Thread {
                try {
                    val buf = ByteArray(4096)
                    proc.inputStream.use { input ->
                        while (input.read(buf) >= 0) {
                            // discard output
                        }
                    }
                } catch (_: Throwable) {
                }
            }.apply {
                name = "Unciv-Background-LLM-Drain"
                isDaemon = true
                start()
            }

            val deadline = System.currentTimeMillis() + maxWaitMs
            while (System.currentTimeMillis() < deadline) {
                if (isEndpointAlive(targetBaseUrl)) return true
                if (!isProcessRunning(proc)) {
                    // Process exited early (or handed off to an existing instance); check one final time
                    return isEndpointAlive(targetBaseUrl)
                }
                Thread.sleep(250L)
            }
            isEndpointAlive(targetBaseUrl)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Unloads the active model weights from RAM/VRAM and terminates any background server process
     * that Unciv itself spawned when the player closes `DiplomacyScreen`.
     */
    fun stopManagedModelAsync(configuredBaseUrl: String, modelName: String) {
        if (testProcessSpawner != null) {
            stopManagedProcessSync()
            return
        }
        Thread {
            synchronized(lock) {
                unloadOllamaModelWeights(configuredBaseUrl, modelName)
                stopManagedProcessSync()
            }
        }.apply {
            name = "Unciv-Background-LLM-Shutdown"
            isDaemon = true
            start()
        }
    }

    fun stopManagedProcessSync() = synchronized(lock) {
        val proc = managedProcess
        managedProcess = null
        activeManagedUrl = null
        activeManagedLabel = null
        activeResolvedModelName = null
        lastVerifiedAliveMs = 0L
        if (proc != null) {
            try {
                proc.destroy()
                for (i in 0 until 8) {
                    if (!isProcessRunning(proc)) break
                    Thread.sleep(100L)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun unloadOllamaModelWeights(baseUrl: String, modelName: String) {
        val rootUrl = baseUrl.trimEnd('/').removeSuffix("/v1")
        var conn: HttpURLConnection? = null
        try {
            conn = URI("$rootUrl/api/generate").toURL().openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 800
            conn.readTimeout = 1500
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            val payload = """{"model":${MiniJson.quote(modelName)},"keep_alive":0}"""
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            conn.responseCode
        } catch (_: Throwable) {
        } finally {
            conn?.disconnect()
        }
    }

    fun findOllamaExecutable(): File? {
        val isWin = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("win")
        val exeName = if (isWin) "ollama.exe" else "ollama"
        val explicitPaths = ArrayList<File>()
        if (isWin) {
            System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let {
                explicitPaths += File(it, "Programs\\Ollama\\ollama.exe")
            }
            System.getProperty("user.home")?.takeIf { it.isNotBlank() }?.let {
                explicitPaths += File(it, "AppData\\Local\\Programs\\Ollama\\ollama.exe")
            }
            System.getenv("ProgramFiles")?.takeIf { it.isNotBlank() }?.let {
                explicitPaths += File(it, "Ollama\\ollama.exe")
            }
        } else {
            explicitPaths += File("/opt/homebrew/bin/ollama")
            explicitPaths += File("/usr/local/bin/ollama")
            explicitPaths += File("/usr/bin/ollama")
        }
        for (f in explicitPaths) {
            if (f.isFile) return f
        }
        return findExecutableOnPath(exeName)
    }

    fun findExecutableOnPath(exeName: String): File? {
        val pathEnv = System.getenv("PATH") ?: return null
        for (dirStr in pathEnv.split(File.pathSeparatorChar)) {
            if (dirStr.isBlank()) continue
            val candidate = File(dirStr.trim(), exeName)
            if (candidate.isFile) return candidate
        }
        return null
    }

    private fun isProcessRunning(process: Process?): Boolean {
        if (process == null) return false
        return try {
            process.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }
    }
}

/**
 * An [LlmBackend] that runs entirely inside the app via a [NativeLlmBridge].
 * Automatically loads the selected [MobileModelSpec] when a chat message is sent, and unloads it
 * when [unload] is called (for example, when closing the diplomacy screen on a phone).
 */
class OnDeviceLlmBackend(
    private val bridgeProvider: () -> NativeLlmBridge?,
    private val modelManager: OnDeviceModelManager,
    private val selectedSpec: () -> MobileModelSpec,
    private val fallbackSpecProvider: () -> MobileModelSpec = { MobileModelSpec.fallbackSpec() },
    private val contextSizeProvider: () -> Int = { 2048 },
    private val decodeThreadsProvider: () -> Int = { 0 }
) : LlmBackend {
    private val lock = Any()
    private var loadedPath: String? = null
    private var loadedContextSize: Int = 2048
    private var loadedDecodeThreads: Int = 0

    /**
     * Resolves which downloaded model should actually run:
     * 1. User's chosen Default model if downloaded.
     * 2. Fastest Fallback model (`LFM2.5 1.2B`) if downloaded.
     * 3. Smallest already-downloaded model on disk (smooth transition for existing players).
     * Never mutates the user's Default preference.
     */
    fun resolveActiveSpec(): Pair<MobileModelSpec, Boolean> {
        val preferred = selectedSpec()
        if (modelManager.isDownloaded(preferred)) return preferred to false
        val fallback = fallbackSpecProvider()
        if (modelManager.isDownloaded(fallback)) return fallback to true
        val smallestDownloaded = modelManager.downloadedModels().minByOrNull { it.approxSizeMb }
        if (smallestDownloaded != null) return smallestDownloaded to true
        return preferred to false
    }

    override val isAvailable: Boolean
        get() {
            if (bridgeProvider() == null) return false
            val (spec, _) = resolveActiveSpec()
            return modelManager.isDownloaded(spec)
        }

    /** Pre-loads the effective GGUF model into native RAM when ChatTable opens so the first reply has zero cold-start delay. */
    fun warmUp() = synchronized(lock) {
        val bridge = bridgeProvider() ?: return@synchronized
        val (spec, _) = resolveActiveSpec()
        if (!modelManager.isDownloaded(spec)) return@synchronized
        loadWithFallback(bridge, spec)
    }

    /** Pre-encodes a leader's static system prompt into the KV cache on chat open so the first reply is fast. */
    fun prePrefill(systemPrompt: String) = synchronized(lock) {
        val bridge = bridgeProvider() ?: return@synchronized
        if (!bridge.isLoaded || systemPrompt.isBlank()) return@synchronized
        bridge.prePrefill(systemPrompt)
    }

    override fun generate(request: LlmRequest): LlmResponse = synchronized(lock) {
        val bridge = bridgeProvider()
            ?: throw LlmException("No on-device native LLM runtime is registered on this platform.")
        val (spec, _) = resolveActiveSpec()
        if (!modelManager.isDownloaded(spec)) {
            throw LlmException("On-device model '${spec.displayName}' is not downloaded yet. Open AI Model Setup to download your Default or Fastest Fallback model.")
        }
        loadWithFallback(bridge, spec)
        bridge.generate(request)
    }

    private fun loadWithFallback(bridge: NativeLlmBridge, spec: MobileModelSpec) {
        val path = modelManager.modelFile(spec).absolutePath
        val ctxSize = contextSizeProvider().coerceIn(1024, 4096)
        val threads = decodeThreadsProvider().coerceIn(0, 16)
        if (bridge.isLoaded && loadedPath == path && loadedContextSize == ctxSize && loadedDecodeThreads == threads) return
        try {
            if (bridge.isLoaded) bridge.unloadModel()
            bridge.loadModel(path, ctxSize, 99, threads)
            loadedPath = path
            loadedContextSize = ctxSize
            loadedDecodeThreads = threads
        } catch (primaryError: Exception) {
            val fallback = fallbackSpecProvider()
            val fallbackPath = modelManager.modelFile(fallback).absolutePath
            if (fallbackPath != path && modelManager.isDownloaded(fallback)) {
                if (bridge.isLoaded) bridge.unloadModel()
                bridge.loadModel(fallbackPath, ctxSize, 99, threads)
                loadedPath = fallbackPath
                loadedContextSize = ctxSize
                loadedDecodeThreads = threads
            } else {
                throw primaryError
            }
        }
    }

    /** Returns true when a native GGUF model is currently resident in RAM. */
    val isModelLoaded: Boolean
        get() = bridgeProvider()?.isLoaded == true

    /** Frees the native model from mobile RAM when the player leaves the diplomacy screen. */
    fun unload() {
        synchronized(lock) {
            val bridge = bridgeProvider()
            if (bridge != null && bridge.isLoaded) {
                bridge.unloadModel()
            }
            loadedPath = null
        }
    }

    /** Called by Swap-Mode TTS on 8 GB mobile devices when free RAM is below threshold before loading TTS. */
    fun unloadForSwapMode() = unload()
}

/**
 * Native JNI bridge to in-process `llama.cpp` (`libunciv_llama.so` on Android arm64, `unciv_llama` static/dynamic
 * library on iOS/Desktop). Runs quantized `.gguf` models 100% locally inside the app process.
 */
object JniLlamaCppBridge : NativeLlmBridge {
    override val runtimeName: String = "llama.cpp-jni"

    @Volatile
    private var libraryLinked: Boolean = false

    @Volatile
    private var modelHandle: Long = 0L

    @Volatile
    private var activeModelPath: String = ""

    @Volatile
    private var activeChatTemplate: String = ""

    init {
        try {
            System.loadLibrary("unciv_llama")
            libraryLinked = true
        } catch (_: UnsatisfiedLinkError) {
            libraryLinked = false
        } catch (_: SecurityException) {
            libraryLinked = false
        }
    }

    val isNativeLibraryAvailable: Boolean get() = libraryLinked

    override val isLoaded: Boolean get() = modelHandle != 0L

    override fun loadModel(modelPath: String, contextSize: Int, gpuLayers: Int) {
        loadModel(modelPath, contextSize, gpuLayers, decodeThreads = 0)
    }

    override fun loadModel(modelPath: String, contextSize: Int, gpuLayers: Int, decodeThreads: Int) {
        if (!libraryLinked) throw LlmException("Native on-device library 'unciv_llama' is not linked in this build.")
        if (modelHandle != 0L) unloadModel()
        activeModelPath = modelPath
        activeChatTemplate = ""
        val lower = modelPath.lowercase(Locale.ROOT)
        val isHybridOrIswa = lower.contains("gemma-4") || lower.contains("gemma4") ||
            lower.contains("lfm") || lower.contains("qwen3.5") || lower.contains("qwen-3.5")
        val quantizeKv = !isHybridOrIswa
        modelHandle = try {
            nativeLoadModelConfigured(modelPath, contextSize, gpuLayers, decodeThreads, quantizeKv)
        } catch (_: UnsatisfiedLinkError) {
            nativeLoadModel(modelPath, contextSize, gpuLayers)
        }
        if (modelHandle == 0L) throw LlmException("Failed to load on-device GGUF model at $modelPath")
        activeChatTemplate = try { nativeGetChatTemplate(modelHandle) } catch (_: Throwable) { "" }
    }

    override fun unloadModel() {
        val h = modelHandle
        if (h != 0L && libraryLinked) {
            modelHandle = 0L
            activeChatTemplate = ""
            nativeFreeModel(h)
        }
    }

    override fun generate(request: LlmRequest): LlmResponse {
        val h = modelHandle
        if (h == 0L || !libraryLinked) throw LlmException("On-device GGUF model is not loaded.")
        val prompt = buildChatMlPrompt(request)
        val lower = activeModelPath.lowercase(Locale.ROOT)
        val isHybridOrIswa = lower.contains("gemma-4") || lower.contains("gemma4") ||
            lower.contains("lfm") || lower.contains("qwen3.5") || lower.contains("qwen-3.5")
        val suppressThought = request.reasoningEffort == null || request.reasoningEffort.equals("none", ignoreCase = true)
        // Reuse KV prefix on standard full-attention caches (Llama 3.2, Gemma 3, Qwen 2.5); clean reset on hybrid/iSWA caches.
        val allowPrefixReuse = !isHybridOrIswa
        val sink = LlmStreamContext.currentSink()
        val out = nativeGenerateStream(h, prompt, request.maxTokens, request.temperature, suppressThought, allowPrefixReuse, sink)
        return LlmResponse(out)
    }

    override fun prePrefill(systemPrompt: String) {
        val h = modelHandle
        if (h == 0L || !libraryLinked || systemPrompt.isBlank()) return
        val lower = activeModelPath.lowercase(Locale.ROOT)
        val isHybridOrIswa = lower.contains("gemma-4") || lower.contains("gemma4") ||
            lower.contains("lfm") || lower.contains("qwen3.5") || lower.contains("qwen-3.5")
        if (isHybridOrIswa) return
        val prefix = buildSystemPrefixForModel(systemPrompt, activeModelPath, activeChatTemplate)
        if (prefix.isNotEmpty()) {
            try { nativePrePrefill(h, prefix) } catch (_: Throwable) {}
        }
    }

    fun buildSystemPrefixForModel(system: String, modelPath: String, nativeTemplate: String = ""): String {
        val lowerPath = modelPath.lowercase(Locale.ROOT)
        val tmpl = nativeTemplate
        val isGemma4 = tmpl.contains("<|turn>") || lowerPath.contains("gemma-4") || lowerPath.contains("gemma4")
        val isLlama3 = !isGemma4 && (tmpl.contains("<|start_header_id|>") || lowerPath.contains("llama-3") || lowerPath.contains("llama3"))
        val isGemma23 = !isGemma4 && !isLlama3 && (tmpl.contains("<start_of_turn>") || lowerPath.contains("gemma"))
        val isMistral = !isGemma4 && !isLlama3 && !isGemma23 && (tmpl.contains("[INST]") || lowerPath.contains("mistral"))
        return when {
            isGemma4 -> "<|turn>system\n${system.trim()}<turn|>\n"
            isLlama3 -> "<|start_header_id|>system<|end_header_id|>\n\n${system.trim()}<|eot_id|>"
            isGemma23 -> "<start_of_turn>user\n${system.trim()}\n\n"
            isMistral -> "[INST] ${system.trim()}\n\n"
            else -> "<|im_start|>system\n${system.trim()}<|im_end|>\n"
        }
    }

    private fun buildChatMlPrompt(request: LlmRequest): String =
        buildPromptForModel(request, activeModelPath, activeChatTemplate)

    /**
     * Formats [request] using the exact native chat template detected from the GGUF's embedded
     * `tokenizer.chat_template` metadata ([nativeTemplate]) with filename fallback:
     * - Gemma 4 (`<|turn>`): pre-closes `<|channel>thought\nThinking skipped.\n<channel|>` when thinking is off.
     * - Llama 3 / 3.2 (`<|start_header_id|>`): native header/eot_id turns (no duplicate BOS).
     * - Gemma 2 / 3 (`<start_of_turn>`): alternating `<start_of_turn>user` / `<start_of_turn>model` turns.
     * - Mistral (`[INST]`): `[INST] ... [/INST]` format.
     * - Qwen 3 / 3.5 (`<think>`): ChatML with `<think>\n\n</think>\n` pre-closed when thinking is off.
     * - ChatML (LFM2.5, Qwen 2.5, SmolLM3, generic): `<|im_start|>system/user/assistant`.
     */
    fun buildPromptForModel(request: LlmRequest, modelPath: String, nativeTemplate: String = ""): String = buildString {
        val lowerPath = modelPath.lowercase(Locale.ROOT)
        val tmpl = nativeTemplate
        val suppressThinking = request.reasoningEffort == null || request.reasoningEffort.equals("none", ignoreCase = true)

        val isGemma4 = tmpl.contains("<|turn>") || lowerPath.contains("gemma-4") || lowerPath.contains("gemma4")
        val isLlama3 = !isGemma4 && (tmpl.contains("<|start_header_id|>") || lowerPath.contains("llama-3") || lowerPath.contains("llama3"))
        val isGemma23 = !isGemma4 && !isLlama3 && (tmpl.contains("<start_of_turn>") || lowerPath.contains("gemma"))
        val isMistral = !isGemma4 && !isLlama3 && !isGemma23 && (tmpl.contains("[INST]") || lowerPath.contains("mistral"))
        val isQwenThinking = !isGemma4 && !isLlama3 && !isGemma23 && !isMistral &&
            (tmpl.contains("<think>") || lowerPath.contains("qwen3") || lowerPath.contains("qwen-3"))

        val recentHistory = request.history.takeLast(6)
        when {
            isGemma4 -> {
                append("<|turn>system\n").append(request.system.trim()).append("<turn|>\n")
                for (msg in recentHistory) {
                    val role = if (msg.role == "assistant") "model" else "user"
                    append("<|turn>").append(role).append("\n").append(msg.content.trim()).append("<turn|>\n")
                }
                append("<|turn>user\n").append(request.user.trim()).append("<turn|>\n")
                if (suppressThinking) {
                    append("<|turn>model\n<|channel>thought\nThinking skipped.\n<channel|>")
                } else {
                    append("<|turn>model\n")
                }
            }
            isLlama3 -> {
                append("<|start_header_id|>system<|end_header_id|>\n\n").append(request.system.trim()).append("<|eot_id|>")
                for (msg in recentHistory) {
                    val role = if (msg.role == "assistant") "assistant" else "user"
                    append("<|start_header_id|>").append(role).append("<|end_header_id|>\n\n")
                        .append(msg.content.trim()).append("<|eot_id|>")
                }
                append("<|start_header_id|>user<|end_header_id|>\n\n").append(request.user.trim()).append("<|eot_id|>")
                append("<|start_header_id|>assistant<|end_header_id|>\n\n")
            }
            isGemma23 -> {
                var systemInjected = false
                for (msg in recentHistory) {
                    val role = if (msg.role == "assistant") "model" else "user"
                    append("<start_of_turn>").append(role).append("\n")
                    if (!systemInjected && role == "user") {
                        append(request.system.trim()).append("\n\n")
                        systemInjected = true
                    }
                    append(msg.content.trim()).append("<end_of_turn>\n")
                }
                append("<start_of_turn>user\n")
                if (!systemInjected) {
                    append(request.system.trim()).append("\n\n")
                }
                append(request.user.trim()).append("<end_of_turn>\n<start_of_turn>model\n")
            }
            isMistral -> {
                var systemInjected = false
                for (msg in recentHistory) {
                    if (msg.role == "assistant") {
                        append(" ").append(msg.content.trim()).append("</s>")
                    } else {
                        append("[INST] ")
                        if (!systemInjected) {
                            append(request.system.trim()).append("\n\n")
                            systemInjected = true
                        }
                        append(msg.content.trim()).append(" [/INST]")
                    }
                }
                append("[INST] ")
                if (!systemInjected) {
                    append(request.system.trim()).append("\n\n")
                }
                append(request.user.trim()).append(" [/INST]")
            }
            else -> {
                append("<|im_start|>system\n").append(request.system.trim()).append("<|im_end|>\n")
                for (msg in recentHistory) {
                    append("<|im_start|>").append(msg.role).append("\n").append(msg.content.trim()).append("<|im_end|>\n")
                }
                append("<|im_start|>user\n").append(request.user.trim()).append("<|im_end|>\n<|im_start|>assistant\n")
                if (isQwenThinking && suppressThinking) {
                    append("<think>\n\n</think>\n")
                }
            }
        }
    }

    @JvmStatic private external fun nativeLoadModel(modelPath: String, contextSize: Int, gpuLayers: Int): Long
    @JvmStatic private external fun nativeLoadModelConfigured(
        modelPath: String,
        contextSize: Int,
        gpuLayers: Int,
        decodeThreads: Int,
        quantizeKv: Boolean
    ): Long
    @JvmStatic private external fun nativeGetChatTemplate(handle: Long): String
    @JvmStatic private external fun nativePrePrefill(handle: Long, promptPrefix: String)
    @JvmStatic private external fun nativeFreeModel(handle: Long)
    @JvmStatic private external fun nativeGenerate(handle: Long, prompt: String, maxTokens: Int, temperature: Float): String
    @JvmStatic private external fun nativeGenerateStream(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        suppressThoughtChannel: Boolean,
        allowPrefixReuse: Boolean,
        streamSink: LlmTokenSink?
    ): String
}

/** Callback invoked from native `llama_jni.cpp` as each valid UTF-8 token chunk is decoded. */
interface LlmTokenSink {
    fun onToken(chunk: String)
}

/** Thread-local binding so [ChatSession] can receive live tokens without changing [LlmBackend] signatures. */
object LlmStreamContext {
    private val activeSink = ThreadLocal<LlmTokenSink?>()

    fun currentSink(): LlmTokenSink? = activeSink.get()

    fun <T> withSink(sink: LlmTokenSink?, block: () -> T): T {
        val prev = activeSink.get()
        activeSink.set(sink)
        return try {
            block()
        } finally {
            activeSink.set(prev)
        }
    }
}
