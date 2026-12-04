package com.unciv.logic.commitments.tts

import com.unciv.logic.negotiation.PlatformLlm
import com.unciv.ui.screens.diplomacyscreen.LeaderMoodState
import java.io.File
import java.util.Locale

/** Recent high-impact diplomatic event used for subtle paralinguistic delivery direction. */
enum class DiplomacyVoiceEvent {
    None,
    DealAccepted,
    ReluctantConcession,
    PersuasionFailed,
    BetrayedOrWar
}

/**
 * Resolves per-leader voice profiles from moddable `leader-voices.json` + `voices/` reference clips,
 * falling back cleanly to 5 personality archetypes, and injects rate-limited paralinguistic cues (max 1/turn).
 */
object LeaderVoiceDirector {
    private val cuePattern = Regex("""\[(?:laugh|chuckle|sigh|cough|gasp)\]""", RegexOption.IGNORE_CASE)
    private val jsonEntryRegex = Regex(""""([^"]+)"\s*:\s*\{([^}]*)\}""")
    private val jsonFieldRegex = Regex(""""([^"]+)"\s*:\s*"([^"]*)"""")

    private val femaleLeaderHints = setOf(
        "elizabeth", "isabella", "catherine", "wu zetian", "theodora", "boudicca", "dido", "maria", "cleopatra"
    )
    private val sternGeneralHints = setOf(
        "attila", "genghis", "montezuma", "shaka", "oda nobunaga", "bismarck", "alexander", "napoleon", "askia", "harald"
    )
    private val revolutionaryHints = setOf(
        "washington", "bolivar", "napoleon", "boudicca", "montezuma"
    )

    fun voicesDirectory(): File = File(PlatformLlm.resolveModelsDirectory(), "voices")

    fun resolveProfile(
        civName: String,
        leaderName: String,
        declareWarTrait: Float = 5f,
        diplomacyTrait: Float = 5f
    ): LeaderVoiceProfile {
        val baseDir = try { PlatformLlm.resolveModelsDirectory() } catch (_: Throwable) { null }
        val voicesDir = baseDir?.let { File(it, "voices") }

        // 1. Check moddable leader-voices.json if present
        val jsonOverrides = baseDir?.let { loadVoiceJsonOverrides(File(it, "leader-voices.json")) }.orEmpty()
        val matchedOverride = jsonOverrides[leaderName.lowercase(Locale.ROOT)]
            ?: jsonOverrides[civName.lowercase(Locale.ROOT)]

        // 2. Determine archetype fallback
        val lowerLeader = leaderName.lowercase(Locale.ROOT)
        val archetype = matchedOverride?.get("archetype") ?: when {
            femaleLeaderHints.any { lowerLeader.contains(it) } -> "Regal Female"
            sternGeneralHints.any { lowerLeader.contains(it) } || declareWarTrait >= 7.5f -> "Stern General"
            revolutionaryHints.any { lowerLeader.contains(it) } -> "Fiery Revolutionary"
            diplomacyTrait >= 7f -> "Measured Diplomat"
            else -> "Imperial Male"
        }

        // 3. Locate zero-shot reference clip (.wav / .mp3) in voices/
        val explicitClip = matchedOverride?.get("clip")?.let { clipName ->
            voicesDir?.let { File(it, clipName) }?.takeIf { it.isFile }?.absolutePath
        }
        val autoClip = explicitClip ?: findSpeakerClip(voicesDir, leaderName, civName, archetype)

        // 4. Default HTTP voice name (Orpheus / OpenAI-compatible)
        val httpVoice = matchedOverride?.get("httpVoice")
            ?: defaultHttpVoiceForArchetype(archetype)

        return LeaderVoiceProfile(
            leaderKey = leaderName.ifBlank { civName },
            archetype = archetype,
            speakerClipPath = autoClip,
            httpVoiceName = httpVoice
        )
    }

    /**
     * Translates [mood] and [event] into at most ONE grounded paralinguistic cue per turn
     * when [expressionLevel] != Off and the active TTS model supports inline cues.
     */
    fun directText(
        sanitisedText: String,
        mood: LeaderMoodState,
        event: DiplomacyVoiceEvent,
        expressionLevel: TtsExpressionLevel,
        supportsParalinguisticCues: Boolean
    ): String {
        val trimmed = sanitisedText.trim()
        if (trimmed.isEmpty()) return ""

        if (expressionLevel == TtsExpressionLevel.Off || !supportsParalinguisticCues) {
            return cuePattern.replace(trimmed, "").replace(Regex("""\s+"""), " ").trim()
        }

        // Rate limit: never emit more than one paralinguistic cue per turn
        val existingCues = cuePattern.findAll(trimmed).toList()
        if (existingCues.isNotEmpty()) {
            val firstRange = existingCues.first().range
            var idx = 0
            val sb = StringBuilder()
            for (m in existingCues) {
                sb.append(trimmed.substring(idx, m.range.first))
                if (m.range == firstRange) sb.append(m.value.lowercase(Locale.ROOT))
                idx = m.range.last + 1
            }
            sb.append(trimmed.substring(idx))
            return sb.toString().replace(Regex("""\s+"""), " ").trim()
        }

        val cue: String? = when (event) {
            DiplomacyVoiceEvent.BetrayedOrWar -> "[gasp]"
            DiplomacyVoiceEvent.ReluctantConcession -> "[sigh]"
            DiplomacyVoiceEvent.PersuasionFailed -> "[chuckle]"
            DiplomacyVoiceEvent.DealAccepted -> if (expressionLevel == TtsExpressionLevel.Dramatic) "[chuckle]" else null
            DiplomacyVoiceEvent.None -> when {
                expressionLevel == TtsExpressionLevel.Dramatic && mood == LeaderMoodState.SCEPTICAL -> "[sigh]"
                expressionLevel == TtsExpressionLevel.Dramatic && mood == LeaderMoodState.PLEASED -> "[chuckle]"
                else -> null
            }
        }

        return if (cue != null) "$cue $trimmed" else trimmed
    }

    private fun defaultHttpVoiceForArchetype(archetype: String): String = when (archetype) {
        "Regal Female" -> "tara"
        "Stern General" -> "zac"
        "Fiery Revolutionary" -> "dan"
        "Measured Diplomat" -> "leo"
        else -> "dan"
    }

    private fun findSpeakerClip(
        voicesDir: File?,
        leaderName: String,
        civName: String,
        archetype: String
    ): String? {
        if (voicesDir == null || !voicesDir.isDirectory) return null
        val candidates = listOf(
            slugify(leaderName),
            slugify(civName),
            slugify(archetype)
        ).filter { it.isNotEmpty() }
        for (slug in candidates) {
            for (ext in listOf("wav", "mp3")) {
                val f = File(voicesDir, "$slug.$ext")
                if (f.isFile && f.length() > 1024L) return f.absolutePath
            }
        }
        return null
    }

    private fun slugify(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), "_").trim('_')

    private fun loadVoiceJsonOverrides(file: File): Map<String, Map<String, String>> {
        if (!file.isFile) return emptyMap()
        return try {
            val content = file.readText()
            val out = HashMap<String, Map<String, String>>()
            for (entry in jsonEntryRegex.findAll(content)) {
                val key = entry.groupValues[1].trim().lowercase(Locale.ROOT)
                val body = entry.groupValues[2]
                val fields = HashMap<String, String>()
                for (f in jsonFieldRegex.findAll(body)) {
                    fields[f.groupValues[1]] = f.groupValues[2]
                }
                if (key.isNotEmpty()) out[key] = fields
            }
            out
        } catch (_: Throwable) {
            emptyMap()
        }
    }
}
