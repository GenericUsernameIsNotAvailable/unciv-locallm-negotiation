package com.unciv.logic.commitments.tts

import java.util.Locale

/** Hardware compatibility tiers for on-device expressive TTS. */
enum class TtsHardwareTier(val displayName: String, val defaultModeLabel: String) {
    Desktop("Desktop", "Co-Resident Local"),
    FlagshipMobile("Flagship Mobile", "Co-Resident Sequential"),
    MidRangeMobile("Mid-Range Mobile", "Swap Mode (Opt-In)"),
    ConstrainedMobile("Constrained Mobile", "Local TTS Disabled")
}

/** Snapshot of device RAM and CPU capability supplied by AndroidLauncher / DesktopLauncher. */
data class DeviceMemorySnapshot(
    val isDesktop: Boolean,
    val totalRamMb: Long,
    val availableRamMb: Long,
    val cpuCores: Int,
    val hasGpuOffload: Boolean = false
)

/** Computed hardware recommendation governing safe TTS defaults and memory protection. */
data class TtsHardwareRecommendation(
    val tier: TtsHardwareTier,
    val totalRamMb: Long,
    val availableRamMb: Long,
    val localTtsAllowedByDefault: Boolean,
    val useSwapMode: Boolean,
    val allowSentencePipelining: Boolean,
    val recommendedMaxLlmContext: Int,
    val suggestBriefReplies: Boolean,
    val sentenceTimeoutMs: Long,
    val defaultQuantisation: String,
    val badgeText: String,
    val explanation: String
)

object TtsHardwareClassifier {
    private const val DESKTOP_MIN_RAM_MB = 8_000L
    // 12 GB Android phones typically report ~11,200-12,288 MB totalMem via ActivityManager
    private const val FLAGSHIP_TOTAL_RAM_MB = 11_000L
    private const val FLAGSHIP_AVAIL_RAM_MB = 4_500L
    // 8 GB Android phones typically report ~7,300-8,192 MB totalMem
    private const val MIDRANGE_TOTAL_RAM_MB = 7_200L
    private const val MIDRANGE_AVAIL_RAM_MB = 2_500L
    private const val CONSTRAINED_MIN_AVAIL_MB = 2_000L

    fun classify(snapshot: DeviceMemorySnapshot): TtsHardwareRecommendation {
        val ramGbLabel = formatGb(snapshot.totalRamMb)
        if (snapshot.isDesktop) {
            val highRam = snapshot.totalRamMb >= DESKTOP_MIN_RAM_MB
            return TtsHardwareRecommendation(
                tier = TtsHardwareTier.Desktop,
                totalRamMb = snapshot.totalRamMb,
                availableRamMb = snapshot.availableRamMb,
                localTtsAllowedByDefault = true,
                useSwapMode = !highRam,
                allowSentencePipelining = highRam,
                recommendedMaxLlmContext = if (highRam) 4096 else 2048,
                suggestBriefReplies = false,
                sentenceTimeoutMs = 20_000L,
                defaultQuantisation = if (highRam) "Q8_0" else "Q4_K_M",
                badgeText = "Detected: $ramGbLabel Desktop - Co-Resident Local",
                explanation = "LLM and expressive TTS can stay loaded together with sentence-level pipelining."
            )
        }

        if (snapshot.totalRamMb >= FLAGSHIP_TOTAL_RAM_MB && snapshot.availableRamMb >= FLAGSHIP_AVAIL_RAM_MB) {
            return TtsHardwareRecommendation(
                tier = TtsHardwareTier.FlagshipMobile,
                totalRamMb = snapshot.totalRamMb,
                availableRamMb = snapshot.availableRamMb,
                localTtsAllowedByDefault = true,
                useSwapMode = false,
                allowSentencePipelining = true,
                recommendedMaxLlmContext = 2048,
                suggestBriefReplies = false,
                sentenceTimeoutMs = 12_000L,
                defaultQuantisation = "Q4_K_M",
                badgeText = "Detected: $ramGbLabel Mobile - Co-Resident Sequential",
                explanation = "Chatterbox Turbo Q4_K_M runs sequentially after LLM sentences; LLM n_ctx capped at 2048 and TTS unloads on exit."
            )
        }

        if (snapshot.totalRamMb >= MIDRANGE_TOTAL_RAM_MB && snapshot.availableRamMb >= MIDRANGE_AVAIL_RAM_MB) {
            return TtsHardwareRecommendation(
                tier = TtsHardwareTier.MidRangeMobile,
                totalRamMb = snapshot.totalRamMb,
                availableRamMb = snapshot.availableRamMb,
                localTtsAllowedByDefault = true,
                useSwapMode = true,
                allowSentencePipelining = false,
                recommendedMaxLlmContext = 1024,
                suggestBriefReplies = true,
                sentenceTimeoutMs = 12_000L,
                defaultQuantisation = "Q4_K_M",
                badgeText = "Detected: $ramGbLabel Mobile - Swap Mode (Opt-In)",
                explanation = "Waits for full LLM reply, unloads LLM if free RAM < 1.8 GB before TTS, and suggests Brief (75) replies & n_ctx 1024."
            )
        }

        val lowAvailNote = if (snapshot.availableRamMb < CONSTRAINED_MIN_AVAIL_MB) {
            "only ${formatGb(snapshot.availableRamMb)} currently free"
        } else {
            "$ramGbLabel total RAM"
        }
        return TtsHardwareRecommendation(
            tier = TtsHardwareTier.ConstrainedMobile,
            totalRamMb = snapshot.totalRamMb,
            availableRamMb = snapshot.availableRamMb,
            localTtsAllowedByDefault = false,
            useSwapMode = true,
            allowSentencePipelining = false,
            recommendedMaxLlmContext = 1024,
            suggestBriefReplies = true,
            sentenceTimeoutMs = 12_000L,
            defaultQuantisation = "Q4_K_M",
            badgeText = "Detected: $ramGbLabel Mobile - Local TTS Disabled",
            explanation = "Local Chatterbox TTS is disabled ($lowAvailNote) to prevent OOM crashes. Use LAN/HTTP Server, PocketTTS (lightweight), or enable Experimental Override."
        )
    }

    private fun formatGb(mb: Long): String {
        val gb = (mb.coerceAtLeast(512L)) / 1024.0
        return if (gb >= 9.5) {
            String.format(Locale.ROOT, "%.0f GB", gb)
        } else {
            String.format(Locale.ROOT, "%.1f GB", gb)
        }
    }
}

/** Platform hook populated by AndroidLauncher / DesktopLauncher with live device RAM & CPU metrics. */
object PlatformHardwareProfile {
    @Volatile
    var snapshotProvider: (() -> DeviceMemorySnapshot)? = null

    fun currentSnapshot(): DeviceMemorySnapshot {
        snapshotProvider?.let { provider ->
            try {
                return provider()
            } catch (_: Throwable) {
            }
        }
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val isDesktop = osName.contains("win") || osName.contains("mac") ||
            (osName.contains("linux") && System.getProperty("java.vm.name").orEmpty().lowercase(Locale.ROOT).let { !it.contains("dalvik") && !it.contains("art") })
        val maxHeapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
        val approxTotalMb = if (isDesktop) maxHeapMb.coerceAtLeast(8_192L) else maxHeapMb.coerceAtLeast(4_096L)
        val approxAvailMb = (approxTotalMb / 2L).coerceAtLeast(2_048L)
        return DeviceMemorySnapshot(
            isDesktop = isDesktop,
            totalRamMb = approxTotalMb,
            availableRamMb = approxAvailMb,
            cpuCores = cores,
            hasGpuOffload = isDesktop
        )
    }

    fun currentRecommendation(): TtsHardwareRecommendation =
        TtsHardwareClassifier.classify(currentSnapshot())
}
