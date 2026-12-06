package com.unciv.logic.commitments.tts

import java.util.Locale
import kotlin.math.abs

/**
 * Per-leader vocal casting for on-device neural TTS (`llama-tts`).
 *
 * - For **Kokoro-82M**, `kokoroVoice` selects one of the 28 built-in English neural voices
 *   (`af_*`, `am_*`, `bf_*`, `bm_*`), giving every leader a gender-accurate, accent-matched voice.
 * - `kokoroPitchFactor` applies fine vocal differentiation when two male leaders share a base
 *   Kokoro speaker so all 33 Vanilla + Gods & Kings leaders sound distinct.
 * - `singleVoicePitchFactor` gives distinct register/gravitas on single-voice models
 *   (Chatterbox Turbo / Qwen3-TTS) when no custom speaker cloning `.wav` clip is installed.
 */
data class LeaderVoiceCasting(
    val kokoroVoice: String,
    val kokoroPitchFactor: Float = 1.0f,
    val singleVoicePitchFactor: Float = 1.0f
)

object LeaderVoiceCast {
    private val cleanRx = Regex("[^a-z0-9]")

    private val CAST: Map<String, LeaderVoiceCasting> = mapOf(
        // --- Female Leaders (8/8 have 100% unique Kokoro neural voices) ---
        "elizabeth" to LeaderVoiceCasting("bf_isabella", 1.00f, 1.14f),
        "england" to LeaderVoiceCasting("bf_isabella", 1.00f, 1.14f),
        "catherine" to LeaderVoiceCasting("bf_emma", 1.00f, 1.12f),
        "russia" to LeaderVoiceCasting("bf_emma", 1.00f, 1.12f),
        "boudicca" to LeaderVoiceCasting("bf_alice", 1.00f, 1.08f),
        "celts" to LeaderVoiceCasting("bf_alice", 1.00f, 1.08f),
        "mariatheresa" to LeaderVoiceCasting("bf_lily", 1.00f, 1.10f),
        "austria" to LeaderVoiceCasting("bf_lily", 1.00f, 1.10f),
        "wuzetian" to LeaderVoiceCasting("af_bella", 1.00f, 1.16f),
        "china" to LeaderVoiceCasting("af_bella", 1.00f, 1.16f),
        "isabella" to LeaderVoiceCasting("af_aoede", 1.00f, 1.13f),
        "spain" to LeaderVoiceCasting("af_aoede", 1.00f, 1.13f),
        "theodora" to LeaderVoiceCasting("af_heart", 1.00f, 1.15f),
        "byzantium" to LeaderVoiceCasting("af_heart", 1.00f, 1.15f),
        "dido" to LeaderVoiceCasting("af_kore", 1.00f, 1.11f),
        "carthage" to LeaderVoiceCasting("af_kore", 1.00f, 1.11f),

        // --- Male Leaders (25 leaders across all 13 English male Kokoro voices + fine pitch tiers) ---
        "augustuscaesar" to LeaderVoiceCasting("bm_george", 1.00f, 0.96f),
        "rome" to LeaderVoiceCasting("bm_george", 1.00f, 0.96f),
        "napoleon" to LeaderVoiceCasting("bm_daniel", 1.00f, 1.02f),
        "france" to LeaderVoiceCasting("bm_daniel", 1.00f, 1.02f),
        "ottovonbismarck" to LeaderVoiceCasting("bm_lewis", 0.96f, 0.88f),
        "bismarck" to LeaderVoiceCasting("bm_lewis", 0.96f, 0.88f),
        "germany" to LeaderVoiceCasting("bm_lewis", 0.96f, 0.88f),
        "gustavusadolphus" to LeaderVoiceCasting("bm_fable", 1.00f, 0.98f),
        "sweden" to LeaderVoiceCasting("bm_fable", 1.00f, 0.98f),
        "attilathehun" to LeaderVoiceCasting("am_onyx", 0.94f, 0.85f),
        "attila" to LeaderVoiceCasting("am_onyx", 0.94f, 0.85f),
        "thehuns" to LeaderVoiceCasting("am_onyx", 0.94f, 0.85f),
        "odanobunaga" to LeaderVoiceCasting("am_fenrir", 0.98f, 0.92f),
        "japan" to LeaderVoiceCasting("am_fenrir", 0.98f, 0.92f),
        "ramessesii" to LeaderVoiceCasting("am_adam", 0.98f, 0.94f),
        "egypt" to LeaderVoiceCasting("am_adam", 0.98f, 0.94f),
        "alexander" to LeaderVoiceCasting("am_puck", 1.03f, 1.05f),
        "greece" to LeaderVoiceCasting("am_puck", 1.03f, 1.05f),
        "harunalrashid" to LeaderVoiceCasting("am_michael", 1.00f, 0.99f),
        "arabia" to LeaderVoiceCasting("am_michael", 1.00f, 0.99f),
        "georgewashington" to LeaderVoiceCasting("am_eric", 0.98f, 0.95f),
        "america" to LeaderVoiceCasting("am_eric", 0.98f, 0.95f),
        "gandhi" to LeaderVoiceCasting("am_santa", 1.04f, 1.06f),
        "india" to LeaderVoiceCasting("am_santa", 1.04f, 1.06f),
        "suleimani" to LeaderVoiceCasting("am_echo", 0.95f, 0.89f),
        "theottomans" to LeaderVoiceCasting("am_echo", 0.95f, 0.89f),
        "sejong" to LeaderVoiceCasting("am_liam", 1.02f, 1.03f),
        "korea" to LeaderVoiceCasting("am_liam", 1.02f, 1.03f),

        // Remaining 12 male leaders: distinct voice + pitch pairings
        "hiawatha" to LeaderVoiceCasting("am_michael", 0.94f, 0.93f),
        "iroquois" to LeaderVoiceCasting("am_michael", 0.94f, 0.93f),
        "dariusi" to LeaderVoiceCasting("bm_george", 0.94f, 0.91f),
        "persia" to LeaderVoiceCasting("bm_george", 0.94f, 0.91f),
        "kamehamehai" to LeaderVoiceCasting("am_adam", 0.92f, 0.87f),
        "polynesia" to LeaderVoiceCasting("am_adam", 0.92f, 0.87f),
        "ramkhamhaeng" to LeaderVoiceCasting("am_liam", 0.96f, 1.00f),
        "siam" to LeaderVoiceCasting("am_liam", 0.96f, 1.00f),
        "askia" to LeaderVoiceCasting("am_onyx", 1.03f, 0.90f),
        "songhai" to LeaderVoiceCasting("am_onyx", 1.03f, 0.90f),
        "genghiskhan" to LeaderVoiceCasting("am_fenrir", 0.92f, 0.84f),
        "mongolia" to LeaderVoiceCasting("am_fenrir", 0.92f, 0.84f),
        "montezumai" to LeaderVoiceCasting("am_echo", 1.04f, 0.97f),
        "aztecs" to LeaderVoiceCasting("am_echo", 1.04f, 0.97f),
        "pachacuti" to LeaderVoiceCasting("am_eric", 1.04f, 1.01f),
        "inca" to LeaderVoiceCasting("am_eric", 1.04f, 1.01f),
        "haraldbluetooth" to LeaderVoiceCasting("bm_lewis", 1.04f, 0.86f),
        "denmark" to LeaderVoiceCasting("bm_lewis", 1.04f, 0.86f),
        "williamoforange" to LeaderVoiceCasting("bm_daniel", 0.95f, 0.96f),
        "thenetherlands" to LeaderVoiceCasting("bm_daniel", 0.95f, 0.96f),
        "haileselassie" to LeaderVoiceCasting("bm_fable", 0.94f, 0.93f),
        "ethiopia" to LeaderVoiceCasting("bm_fable", 0.94f, 0.93f),
        "pacal" to LeaderVoiceCasting("am_puck", 0.95f, 1.04f),
        "themaya" to LeaderVoiceCasting("am_puck", 0.95f, 1.04f)
    )

    private val FALLBACK_MALE_VOICES = listOf(
        "bm_george", "am_michael", "bm_daniel", "am_adam", "bm_lewis",
        "am_eric", "bm_fable", "am_echo", "am_fenrir", "am_liam", "am_puck"
    )
    private val FALLBACK_FEMALE_VOICES = listOf(
        "bf_emma", "af_bella", "bf_isabella", "af_heart", "bf_lily", "af_aoede", "bf_alice", "af_kore"
    )

    fun resolve(profile: LeaderVoiceProfile): LeaderVoiceCasting {
        val key = cleanRx.replace(profile.leaderKey.lowercase(Locale.ROOT), "")
        CAST[key]?.let { return it }
        // Substring match for composite keys like "rome_augustus" or "augustus_caesar"
        for ((knownKey, casting) in CAST) {
            if (knownKey.length >= 4 && key.contains(knownKey)) return casting
        }
        // Deterministic fallback for modded / custom civilisations
        val isLikelyFemale = profile.pitchHint >= 1.08f
        val pool = if (isLikelyFemale) FALLBACK_FEMALE_VOICES else FALLBACK_MALE_VOICES
        val idx = abs(key.hashCode()) % pool.size
        val fineShift = 0.95f + ((abs(key.hashCode() / 7) % 11) * 0.01f)
        return LeaderVoiceCasting(
            kokoroVoice = pool[idx],
            kokoroPitchFactor = fineShift.coerceIn(0.93f, 1.07f),
            singleVoicePitchFactor = profile.pitchHint.coerceIn(0.86f, 1.16f)
        )
    }
}
