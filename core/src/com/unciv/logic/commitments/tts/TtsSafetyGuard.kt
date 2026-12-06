package com.unciv.logic.commitments.tts

import java.util.concurrent.atomic.AtomicInteger

/**
 * Runtime memory & latency watchdog protecting Android and Desktop stability during TTS synthesis.
 * - Hooks Android ComponentCallbacks2.onTrimMemory(level) to cancel synthesis and unload native buffers immediately.
 * - Tracks consecutive synthesis timeouts and surfaces a non-intrusive suggestion to switch to Brief (75) or disable local TTS.
 * - Enforces Swap-Mode RAM thresholds and safe sequential CPU thread limits.
 */
object TtsSafetyGuard {
    // Standard Android ComponentCallbacks2 constants (duplicated in :core to keep :core Android-free)
    const val TRIM_MEMORY_RUNNING_LOW = 10
    const val TRIM_MEMORY_RUNNING_CRITICAL = 15
    const val TRIM_MEMORY_COMPLETE = 80
    const val SWAP_MODE_FREE_RAM_THRESHOLD_MB = 1_800L

    @Volatile
    var isPausedForMemory: Boolean = false
        private set

    @Volatile
    var statusNotice: String? = null
        private set

    private val consecutiveTimeouts = AtomicInteger(0)

    @Volatile
    var emergencyUnloadCallback: (() -> Unit)? = null

    /** Called by AndroidLauncher.onTrimMemory(level) or iOS didReceiveMemoryWarning. */
    fun onTrimMemory(level: Int) {
        if (level == TRIM_MEMORY_RUNNING_LOW ||
            level == TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= TRIM_MEMORY_COMPLETE
        ) {
            isPausedForMemory = true
            statusNotice = "Voice paused to preserve device memory"
            try {
                emergencyUnloadCallback?.invoke()
            } catch (_: Throwable) {
            }
        }
    }

    /** Records a per-sentence synthesis timeout; after 2 consecutive timeouts, advises lighter settings. */
    fun recordSynthesisTimeout(timeoutMs: Long): String {
        val count = consecutiveTimeouts.incrementAndGet()
        val msg = if (count >= 2) {
            "Voice synthesis timed out (${timeoutMs / 1000L}s x$count) - try Brief (75) replies, PocketTTS, or disable local voice."
        } else {
            "Voice synthesis timed out (${timeoutMs / 1000L}s) - skipped sentence."
        }
        statusNotice = msg
        return msg
    }

    fun recordSynthesisSuccess() {
        consecutiveTimeouts.set(0)
        if (!isPausedForMemory) {
            statusNotice = null
        }
    }

    fun consecutiveTimeoutCount(): Int = consecutiveTimeouts.get()

    /** Returns true when 8 GB Swap Mode should unload the LLM before loading TTS to avoid OOM. */
    fun shouldUnloadLlmBeforeTts(
        recommendation: TtsHardwareRecommendation,
        availableRamMb: Long
    ): Boolean = recommendation.useSwapMode && availableRamMb < SWAP_MODE_FREE_RAM_THRESHOLD_MB

    /** Computes safe CPU thread count for TTS synthesis without starving the libGDX render thread. */
    fun effectiveTtsThreads(
        configuredDecodeThreads: Int,
        cpuCores: Int,
        isDesktop: Boolean
    ): Int {
        val safeMax = when {
            isDesktop -> (cpuCores - 1).coerceIn(2, 8)
            cpuCores >= 8 -> (cpuCores - 2).coerceIn(4, 6)
            else -> (cpuCores / 2).coerceIn(2, 4)
        }
        return if (configuredDecodeThreads > 0) {
            configuredDecodeThreads.coerceIn(1, safeMax)
        } else {
            safeMax
        }
    }

    fun clearSessionPause() {
        isPausedForMemory = false
        consecutiveTimeouts.set(0)
        statusNotice = null
    }
}
