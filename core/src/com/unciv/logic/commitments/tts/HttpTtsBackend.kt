package com.unciv.logic.commitments.tts

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local / LAN HTTP TTS backend supporting:
 * - Standard OpenAI-compatible `/v1/audio/speech` (Orpheus TTS 3B/400M/150M + SNAC, Chatterbox, Qwen3-TTS, PocketTTS HTTP)
 * - `llama-server /tts` (Chatterbox Turbo GGUF)
 * Allows 4-6 GB phones to enjoy full expressive acting over Wi-Fi with near-zero mobile RAM overhead.
 */
class HttpTtsBackend(
    private val serverUrlProvider: () -> String = { TtsSettings.serverUrl() },
    private val defaultVoiceProvider: () -> String = { TtsSettings.httpVoiceName() }
) : TtsEngine {
    override val engineName: String = "HTTP-Expressive-TTS"

    private val cancelled = AtomicBoolean(false)
    @Volatile private var activeConnection: HttpURLConnection? = null

    override fun isAvailable(): Boolean {
        val url = serverUrlProvider().trim()
        return url.startsWith("http://") || url.startsWith("https://")
    }

    override fun loadModel(modelPath: String, threads: Int, gpuLayers: Int) {
        // Remote/LAN server manages its own model lifecycle.
    }

    override fun synthesise(
        request: TtsRequest,
        onPcmChunk: (ShortArray) -> Unit,
        onComplete: () -> Unit,
        onError: (Throwable) -> Unit
    ) {
        cancelled.set(false)
        val baseUrl = serverUrlProvider().trim().trimEnd('/')
        if (baseUrl.isEmpty()) {
            onError(IllegalStateException("TTS server URL is empty."))
            return
        }
        val rec = PlatformHardwareProfile.currentRecommendation()
        val timeoutMs = rec.sentenceTimeoutMs.toInt()
        val voice = request.voiceProfile.httpVoiceName.ifBlank { defaultVoiceProvider() }

        val endpoint = when {
            baseUrl.endsWith("/audio/speech") || baseUrl.endsWith("/tts") -> baseUrl
            else -> "$baseUrl/v1/audio/speech"
        }

        try {
            val bytes = postSpeechRequest(endpoint, request.text, voice, timeoutMs)
            if (cancelled.get()) {
                onComplete()
                return
            }
            val pcm = ChatterboxTurboTtsBackend.decodeWavToPcm16(bytes)
            if (pcm.isNotEmpty()) onPcmChunk(pcm)
            onComplete()
        } catch (primaryError: Throwable) {
            if (cancelled.get()) {
                onComplete()
                return
            }
            // Fallback: if /v1/audio/speech returned 404, try llama-server's /tts endpoint automatically
            if (!baseUrl.endsWith("/tts") && primaryError.message?.contains("404") == true) {
                try {
                    val bytes = postSpeechRequest("$baseUrl/tts", request.text, voice, timeoutMs)
                    if (!cancelled.get()) {
                        val pcm = ChatterboxTurboTtsBackend.decodeWavToPcm16(bytes)
                        if (pcm.isNotEmpty()) onPcmChunk(pcm)
                    }
                    onComplete()
                    return
                } catch (fallbackErr: Throwable) {
                    if (!cancelled.get()) onError(fallbackErr)
                    return
                }
            }
            onError(primaryError)
        }
    }

    fun testConnection(serverUrl: String = serverUrlProvider(), voice: String = defaultVoiceProvider()): String {
        val base = serverUrl.trim().trimEnd('/')
        val endpoint = if (base.endsWith("/tts") || base.endsWith("/audio/speech")) base else "$base/v1/audio/speech"
        val bytes = postSpeechRequest(endpoint, "Greetings, friend. Our halls welcome you.", voice, 8_000)
        val pcm = ChatterboxTurboTtsBackend.decodeWavToPcm16(bytes)
        return if (pcm.isNotEmpty()) {
            "Connected! Received ${pcm.size} PCM samples (${pcm.size / 24_000f}s audio)."
        } else {
            "Connected, but server returned empty audio."
        }
    }

    override fun cancelActive() {
        cancelled.set(true)
        try { activeConnection?.disconnect() } catch (_: Throwable) {}
        activeConnection = null
    }

    override fun unload() {
        cancelActive()
    }

    private fun postSpeechRequest(endpoint: String, text: String, voice: String, timeoutMs: Int): ByteArray {
        val escapedText = escapeJson(text)
        val escapedVoice = escapeJson(voice)
        val body = """{"model":"tts-1","input":"$escapedText","voice":"$escapedVoice","response_format":"wav"}"""

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5_000
            readTimeout = timeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "audio/wav, application/octet-stream")
        }
        activeConnection = conn
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = try { conn.errorStream?.bufferedReader()?.readText()?.take(180).orEmpty() } catch (_: Throwable) { "" }
                throw IllegalStateException("TTS server HTTP $code at $endpoint ${if (errBody.isNotBlank()) "($errBody)" else ""}")
            }
            return conn.inputStream.use { it.readBytes() }
        } finally {
            activeConnection = null
            conn.disconnect()
        }
    }

    private fun escapeJson(raw: String): String = buildString(raw.length + 16) {
        for (c in raw) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
    }
}
