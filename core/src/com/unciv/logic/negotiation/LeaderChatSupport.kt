package com.unciv.logic.negotiation

import com.unciv.logic.civilization.Civilization
import com.unciv.logic.civilization.diplomacy.DiplomacyFlags
import com.unciv.logic.civilization.diplomacy.DiplomacyManager
import com.unciv.logic.civilization.diplomacy.DiplomaticModifiers
import com.unciv.logic.commitments.DealDraft
import com.unciv.logic.commitments.llm.ChatSession
import com.unciv.logic.commitments.llm.ClassicTradeDraft
import com.unciv.logic.commitments.llm.LeaderProfile
import com.unciv.logic.commitments.llm.LlmBackend
import com.unciv.logic.commitments.llm.PersonalityDescriber
import com.unciv.logic.commitments.llm.LlmEndpoint
import com.unciv.logic.commitments.llm.ChatSnapshotCodec
import com.unciv.logic.commitments.llm.ManipulationTracker
import com.unciv.logic.commitments.llm.SavedLeaderChat
import com.unciv.logic.commitments.llm.BackgroundLlmRunner
import com.unciv.logic.commitments.llm.JniLlamaCppBridge
import com.unciv.logic.commitments.llm.OpenAiCompatibleBackend
import com.unciv.logic.commitments.llm.MobileModelSpec
import com.unciv.logic.commitments.llm.NativeLlmBridge
import com.unciv.logic.commitments.llm.OnDeviceLlmBackend
import com.unciv.logic.commitments.llm.OnDeviceModelManager
import java.io.File
import com.unciv.models.ruleset.nation.Nation
import com.unciv.models.ruleset.nation.Personality
import com.unciv.models.ruleset.nation.PersonalityValue
import com.unciv.models.translations.tr
import com.unciv.ui.screens.victoryscreen.RankingType
import kotlin.math.abs

/** Turns a leader's real game state into the plain data the chat code works with. */
internal object LeaderProfiles {
    private const val STRONG_TRAIT = 7f // personality values run 0..10, 5 is neutral

    private const val MAX_REASONS = 4
    private const val MAX_ENEMIES = 3

    fun of(
        ai: Civilization,
        human: Civilization,
        recordedChronicle: List<String> = emptyList(),
        playerText: String = ""
    ): LeaderProfile {
        val personality = ai.getPersonality()
        val traits = PersonalityValue.entries
            .filter { personality[it] >= STRONG_TRAIT }
            .map { it.description.lowercase() }
            .toMutableList()
        if (personality[PersonalityValue.Loyal] <= 3f) traits += "fickle"
        if (personality[PersonalityValue.DeclareWar] <= 2f) traits += "peaceful"

        val diplomacy = ai.getDiplomacyManager(human)
        val relationship = diplomacy?.relationshipLevel()?.name ?: "Neutral"
        val atWar = ai.isAtWarWith(human)
        val history = buildHistory(ai, human, diplomacy, recordedChronicle)
        val hasRecentWarOrTension = atWar ||
            (diplomacy?.turnsToPeaceTreaty() ?: 0) > 0 ||
            diplomacy?.hasModifier(DiplomaticModifiers.DeclaredWarOnUs) == true ||
            diplomacy?.hasModifier(DiplomaticModifiers.BetrayedDeclarationOfFriendship) == true ||
            diplomacy?.hasModifier(DiplomaticModifiers.WarMongerer) == true ||
            recordedChronicle.any { it.contains("declared war", ignoreCase = true) || it.contains("peace treaty", ignoreCase = true) }

        return LeaderProfile(
            leaderName = ai.nation.leaderName,
            nationName = ai.civName,
            traits = traits,
            relationship = relationship,
            atWar = atWar,
            giftCredit = diplomacy?.getGoldGifts()?.coerceAtLeast(0) ?: 0,
            strength = LeaderProfile.describeStrength(
                ai.getStatForRanking(RankingType.Force).toFloat(), human.getStatForRanking(RankingType.Force).toFloat()
            ),
            voiceSamples = voiceSamples(ai.nation, hostile = atWar || relationship == "Enemy" || relationship == "Unforgivable"),
            background = LeaderProfile.backgroundFromIntro(ai.nation.startIntroPart1.tr(hideIcons = true)),
            temperament = PersonalityDescriber.describe(PersonalityValue.entries.associate { it.name to personality[it] }),
            reasons = reasons(diplomacy),
            situation = LeaderProfile.describeSituation(atWar, enemiesKnownTo(ai, human)),
            sheet = NationSheets.of(ai, human),
            playerLeaderName = human.nation.leaderName.ifBlank { human.civName }.tr(hideIcons = true),
            playerNationName = human.civName.tr(hideIcons = true),
            history = history,
            voiceStyle = describeVoiceStyle(personality, relationship, atWar, hasRecentWarOrTension),
            thirdPartyOpinions = buildThirdPartyOpinions(ai, human, playerText),
            ponderingLines = buildPonderingLines(personality, relationship, atWar, hasRecentWarOrTension),
            isDeceitful = personality[PersonalityValue.Loyal] <= 3f && !atWar
        )
    }

    /**
     * Combines live-recorded diplomatic chronicle events with facts derived directly from current game state
     * (active peace treaty cooldown, conquered cities held by the player, fallen civilizations), so even
     * existing saves immediately give leaders concrete lore to react to.
     */
    private fun buildHistory(
        ai: Civilization,
        human: Civilization,
        diplomacy: DiplomacyManager?,
        recordedChronicle: List<String>
    ): List<String> = buildList {
        for (entry in recordedChronicle.takeLast(5)) {
            add(entry)
        }
        val turnsToPeace = diplomacy?.turnsToPeaceTreaty() ?: 0
        if (turnsToPeace > 0 && none { it.contains("peace treaty", ignoreCase = true) }) {
            add("You and ${human.civName} recently fought a war and signed a peace treaty ($turnsToPeace turns remain on the truce).")
        }
        if (diplomacy?.hasFlag(DiplomacyFlags.DeclarationOfFriendship) == true) {
            add("You and ${human.civName} currently share a public Declaration of Friendship.")
        } else if (diplomacy?.hasFlag(DiplomacyFlags.DefensivePact) == true) {
            add("You and ${human.civName} are bound by a Defensive Pact.")
        }
        val conqueredOriginNames = human.cities
            .mapNotNull { it.foundingCivObject }
            .filter { it != human && it.isMajorCiv }
            .map { it.civName.tr(hideIcons = true) }
            .distinct()
            .take(4)
        if (conqueredOriginNames.isNotEmpty()) {
            add("${human.civName} holds conquered cities originally belonging to ${conqueredOriginNames.joinToString(", ")}.")
        }
        val fallenNations = ai.gameInfo.civilizations
            .filter { it.isMajorCiv && it.isDefeated() && (ai.knows(it) || human.knows(it)) }
            .map { it.civName.tr(hideIcons = true) }
            .distinct()
            .take(4)
        if (fallenNations.isNotEmpty()) {
            add("Fallen civilizations wiped from the map: ${fallenNations.joinToString(", ")}.")
        }
    }.distinct().take(6)

    /**
     * Translates Unciv's numeric [Personality] plus current relationship and recent tension into a distinct,
     * character-faithful speaking style that shifts naturally with circumstances.
     */
    internal fun describeVoiceStyle(
        personality: Personality,
        relationship: String,
        atWar: Boolean,
        hasRecentWarOrTension: Boolean
    ): String {
        val isWarm = !atWar && (relationship == "Ally" || relationship == "Friend" || relationship == "Favorable")
        val isHostile = atWar || relationship == "Enemy" || relationship == "Unforgivable"
        val isAfraid = !atWar && relationship == "Afraid"

        val persona = when {
            personality[PersonalityValue.DeclareWar] >= 7f || personality[PersonalityValue.Aggressive] >= 7f ->
                when {
                    isHostile -> "fierce, proud, and taunting, speaking with the steel of a conqueror"
                    isWarm -> "bold, commanding, and admiring of strength, speaking like a proud warlord to a worthy equal"
                    isAfraid -> "tense and bristling, hiding unease behind pride"
                    else -> "commanding, watchful, and testing the player's nerve"
                }
            personality[PersonalityValue.Commerce] >= 7f || personality[PersonalityValue.Gold] >= 7f || personality[PersonalityValue.Diplomacy] >= 7f ->
                when {
                    isHostile -> "haughty, icy, and cutting, wielding courtly disdain rather than crude insults"
                    isWarm -> "gracious, courtly, and composed, with an eye for shared wealth and grand strategy"
                    isAfraid -> "carefully poised and calculating, masking concern behind formal courtesy"
                    hasRecentWarOrTension -> "cool, formal, and sharp-tongued, keeping regal composure while making suspicion unmistakably clear"
                    else -> "refined, shrewd, and measured, speaking like a seasoned monarch or merchant prince"
                }
            personality[PersonalityValue.Faith] >= 7f ->
                when {
                    isHostile -> "solemn and condemning, judging the player's deeds with righteous disapproval"
                    isWarm -> "serene, dignified, and warm, invoking fellowship and higher purpose"
                    else -> "solemn, deliberate, and watchful of the player's moral conduct"
                }
            personality[PersonalityValue.Science] >= 7f ->
                when {
                    isHostile -> "dry, incisive, and quietly contemptuous of folly or aggression"
                    isWarm -> "thoughtful, articulate, and intellectually engaged"
                    else -> "calm, observant, and dryly sceptical, weighing facts over flattery"
                }
            personality[PersonalityValue.Culture] >= 7f ->
                when {
                    isHostile -> "aristocratic and disdainful, looking down on brute conquest as uncultured"
                    isWarm -> "eloquent, appreciative, and proud of grand heritage"
                    else -> "poised, expressive, and proud of your civilization's refinement"
                }
            personality[PersonalityValue.Loyal] >= 7f ->
                when {
                    isHostile || hasRecentWarOrTension -> "stung and reproachful, speaking with the weight of broken trust and hard-earned caution"
                    isWarm -> "steadfast, sincere, and honourable, valuing kept word above cleverness"
                    else -> "earnest, principled, and cautious until trust is earned"
                }
            personality[PersonalityValue.Loyal] <= 3f ->
                when {
                    isHostile -> "cynical, unsentimental, and dismissive of old promises"
                    isWarm -> "charming and smooth, yet subtly self-interested"
                    else -> "pragmatic, sly, and unsentimental, keeping every option open"
                }
            else ->
                when {
                    isHostile -> "stern, resentful, and unforgiving"
                    isWarm -> "cordial, dignified, and open"
                    isAfraid -> "guarded and wary of the player's power"
                    else -> "dignified, watchful, and realistic"
                }
        }

        val situationalNote = if (!atWar && hasRecentWarOrTension) {
            " Because of recent war or tension between you, do not pretend everything is normal — let that history colour your words in keeping with your character."
        } else ""
        return "Speak in a way that is $persona.$situationalNote"
    }

    /**
     * Builds the AI leader's actual in-game opinion of other major civilizations (prioritising any nation
     * mentioned in [playerText]) so leaders never recite real-world Wikipedia essays about Carthage, Siam, etc.
     */
    private fun buildThirdPartyOpinions(ai: Civilization, human: Civilization, playerText: String): List<String> {
        val lowerText = playerText.lowercase()
        val otherMajors = ai.gameInfo.civilizations.filter { it.isMajorCiv && !it.isDefeated() && it != ai && it != human }
        val mentioned = otherMajors.filter { other ->
            val civName = other.civName.tr(hideIcons = true).lowercase()
            val leaderName = other.nation.leaderName.tr(hideIcons = true).lowercase()
            lowerText.isNotBlank() &&
                ((civName.length >= 3 && lowerText.contains(civName)) ||
                    (leaderName.length >= 3 && lowerText.contains(leaderName)))
        }
        val mutuallyKnown = otherMajors.filter { ai.knows(it) && human.knows(it) && it !in mentioned }
        val ordered = (mentioned + mutuallyKnown).take(4)

        return ordered.mapNotNull { other ->
            val name = other.civName.tr(hideIcons = true)
            val leader = other.nation.leaderName.tr(hideIcons = true)
            if (!ai.knows(other)) {
                if (other in mentioned) "$name: You have not yet met $name and know nothing of them."
                else null
            } else {
                val dm = ai.getDiplomacyManager(other)
                val status = when {
                    ai.isAtWarWith(other) -> "At War"
                    dm?.hasFlag(DiplomacyFlags.DefensivePact) == true -> "Defensive Pact Ally"
                    dm?.hasFlag(DiplomacyFlags.DeclarationOfFriendship) == true -> "Declared Friend"
                    dm?.hasFlag(DiplomacyFlags.Denunciation) == true -> "Denounced Rival"
                    else -> dm?.relationshipLevel()?.name ?: "Neutral"
                }
                val topReason = dm?.diplomaticModifiers?.entries.orEmpty()
                    .filter { abs(it.value) >= 5f }
                    .maxByOrNull { abs(it.value) }
                    ?.let { DiplomaticModifiers.safeValueOf(it.key)?.text?.tr(hideIcons = true) }
                    ?.takeIf { '[' !in it }
                if (topReason != null) {
                    "$name ($leader): $status (key feeling: ${LeaderProfile.perspectiveReason(topReason)})."
                } else {
                    "$name ($leader): $status."
                }
            }
        }
    }

    /**
     * Brief personality- and relationship-matched pondering beats shown transiently ONLY if generation takes >1.5s.
     * Never saved to transcript or fed back into LLM context.
     */
    internal fun buildPonderingLines(
        personality: Personality,
        relationship: String,
        atWar: Boolean,
        hasRecentWarOrTension: Boolean
    ): List<String> {
        val isWarm = !atWar && (relationship == "Ally" || relationship == "Friend" || relationship == "Favorable")
        val isHostile = atWar || relationship == "Enemy" || relationship == "Unforgivable"
        return when {
            isHostile -> listOf(
                "You speak boldly... give me a moment to decide how to answer that.",
                "Hmm... hold your tongue a moment while I weigh your nerve."
            )
            personality[PersonalityValue.DeclareWar] >= 7f || personality[PersonalityValue.Aggressive] >= 7f -> listOf(
                "Hold a moment - let me take the measure of what you just said.",
                "Hmm... let me weigh your words before I answer."
            )
            personality[PersonalityValue.Science] >= 7f -> listOf(
                "An interesting remark... give me a moment to consider it.",
                "Hmm... let me examine what you are really asking."
            )
            personality[PersonalityValue.Faith] >= 7f -> listOf(
                "Pause a moment... let me reflect on your words.",
                "Give me a quiet moment to weigh your meaning."
            )
            personality[PersonalityValue.Commerce] >= 7f || personality[PersonalityValue.Gold] >= 7f || personality[PersonalityValue.Diplomacy] >= 7f ->
                if (hasRecentWarOrTension) listOf(
                    "Hmm... let me weigh your words carefully, given our recent history.",
                    "A moment, please - I prefer to measure my answer carefully."
                ) else listOf(
                    "Hmm... let me weigh your words a moment.",
                    "Give me a moment to consider what you bring to my court."
                )
            isWarm -> listOf(
                "Give me a moment, my friend - let me think on that.",
                "Hmm... an interesting thought. Let me weigh it a moment."
            )
            else -> listOf(
                "Hmm... give me a moment to weigh your words.",
                "Let me consider that for a moment before I answer."
            )
        }
    }

    /**
     * Why the leader feels as it does: the game's own opinion modifiers, strongest first. Their texts are already
     * written in the leader's voice ("You declared war on us!", "We appreciate your gifts"), as the diplomacy screen shows.
     */
    private fun reasons(diplomacy: DiplomacyManager?): List<String> =
        diplomacy?.diplomaticModifiers?.entries.orEmpty()
            .sortedByDescending { abs(it.value) }
            .filter { abs(it.value) >= 1f }
            .mapNotNull { DiplomaticModifiers.safeValueOf(it.key)?.text }
            .filter { '[' !in it }
            .map { LeaderProfile.perspectiveReason(it.tr(hideIcons = true)) }
            .take(MAX_REASONS)

    /** The leader's other enemies. Only civs the player knows are named, so nothing hidden leaks. */
    fun enemiesKnownTo(ai: Civilization, human: Civilization): List<String> =
        ai.getCivsAtWarWith().filter { it != human && human.knows(it) }.map { it.civName }.take(MAX_ENEMIES)

    /**
     * The leader's own lines from the game's nation data, so the model hears how this particular leader speaks
     * (e.g. Nobunaga's "Oh, it's you..."). Lines with placeholders are skipped.
     */
    private fun voiceSamples(nation: Nation, hostile: Boolean): List<String> {
        val lines = if (hostile) listOf(nation.hateHello, nation.attacked) else listOf(nation.neutralHello)
        return LeaderProfile.pickVoiceSamples(lines.filter { it.isNotBlank() }.map { it.tr(hideIcons = true) })
            .filter { it.split(' ').size >= 2 } // skip bare 1-word "Hello." so small models do not copy 1-word replies
    }
}

/**
 * Where the language model lives. Defaults suit a local Ollama server. Each setting can come from, in order:
 * the console (`negotiation model <name>`), an environment variable set before the game starts, or the default.
 *   UNCIV_LLM_URL   (default http://localhost:11434/v1)
 *   UNCIV_LLM_MODEL (default qwen2.5:1.5b)
 *   UNCIV_LLM_KEY   (optional)
 */
/**
 * Holds the optional on-device native bridge (registered by AndroidLauncher / iOS launcher) and
 * switches seamlessly between On-Device execution and OpenAI-compatible HTTP server execution (Ollama).
 */
/** Controls screen orientation behaviour while inside the leader chat screen on mobile devices. */
/** Preset token budgets for leader replies (chat banter vs formal deal responses). */
enum class ReplyLengthPreset(
    val chatTokens: Int,
    val dealTokens: Int,
    val displayLabel: String
) {
    Brief(75, 110, "Brief (75)"),
    Balanced(115, 155, "Balanced (115)"),
    Detailed(180, 220, "Detailed (180)");

    companion object {
        fun fromNameOrDefault(raw: String?): ReplyLengthPreset =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: Balanced
    }
}

enum class ChatOrientationMode(val displayLabel: String) {
    Auto("Rotate: Auto"),
    Portrait("Rotate: Portrait"),
    Landscape("Rotate: Landscape");

    fun next(): ChatOrientationMode = when (this) {
        Auto -> Portrait
        Portrait -> Landscape
        Landscape -> Auto
    }
}

object PlatformLlm {
    /** Registered by the mobile launcher when a native JNI/Metal runtime (llama.cpp / LiteRT-LM) is linked. */
    @Volatile var nativeBridge: NativeLlmBridge? = if (JniLlamaCppBridge.isNativeLibraryAvailable) JniLlamaCppBridge else null

    /** Directory where on-device `.gguf` models are stored; set by AndroidLauncher or resolved via Gdx.files. */
    @Volatile var modelsDirectory: File? = null

    /**
     * Optional platform hook registered by AndroidLauncher / iOS launcher to switch activity orientation
     * when entering or leaving the leader chat screen (`inChat = true` / `inChat = false`).
     */
    @Volatile var orientationHandler: ((mode: ChatOrientationMode, inChat: Boolean) -> Unit)? = null

    fun applyChatOrientation(inChat: Boolean) {
        val mode = LlmSettings.chatOrientationMode()
        try {
            orientationHandler?.invoke(mode, inChat)
        } catch (_: Throwable) {
        }
    }

    fun resolveModelsDirectory(): File {
        modelsDirectory?.let { dir -> if (dir.exists() || dir.mkdirs()) return dir }
        try {
            val gdxFiles = com.badlogic.gdx.Gdx.files
            if (gdxFiles != null && gdxFiles.localStoragePath != null) {
                val dir = gdxFiles.local("llm-models").file()
                if (dir.exists() || dir.mkdirs()) return dir
            }
        } catch (_: Throwable) {}
        val localDir = File("llm-models")
        if (localDir.exists() || localDir.mkdirs()) return localDir
        return File(System.getProperty("java.io.tmpdir", "."), "unciv-llm-models").apply { mkdirs() }
    }
}

object LlmSettings {
    const val DEFAULT_URL = "http://localhost:11434/v1"
    const val DEFAULT_MODEL = MobileModelSpec.RECOMMENDED_DEFAULT_TAG
    private const val SETTINGS_FILE_NAME = "llm-settings.properties"
    private const val KEY_SELECTED_MODEL = "selectedModel"
    private const val KEY_CHAT_ORIENTATION = "chatOrientationMode"
    private const val KEY_REPLY_LENGTH = "replyLengthPreset"
    private const val KEY_TEMPERATURE = "temperature"
    private const val KEY_CONTEXT_WINDOW = "contextWindow"
    private const val KEY_DECODE_THREADS = "decodeThreads"
    private const val KEY_IDLE_UNLOAD_SEC = "idleUnloadDelaySeconds"
    private const val KEY_ANIMATED_PORTRAITS = "animatedPortraits"
    private const val KEY_LORE_DIPLOMACY_UI = "loreDiplomacyUi"
    private const val KEY_CUSTOM_LEADER_ARTWORK = "customLeaderArtwork"

    const val DEFAULT_TEMPERATURE = 0.70f
    const val DEFAULT_CONTEXT_WINDOW = 2048
    const val DEFAULT_DECODE_THREADS = 0
    const val DEFAULT_IDLE_UNLOAD_SEC = 15
    const val DEFAULT_ANIMATED_PORTRAITS = true
    const val DEFAULT_LORE_DIPLOMACY_UI = true
    const val DEFAULT_CUSTOM_LEADER_ARTWORK = true

    val ALLOWED_CONTEXT_WINDOWS = listOf(1024, 2048, 4096)
    val ALLOWED_DECODE_THREADS = listOf(0, 2, 4, 6, 8)
    val ALLOWED_IDLE_UNLOAD_SECONDS = listOf(0, 15, 60, -1)

    private val settingsLock = Any()
    private val autoDownloadLock = Any()
    @Volatile private var loadedSettingsDir: String? = null
    @Volatile private var autoDownloadAttemptedDir: String? = null
    @Volatile private var autoDownloadingNow: Boolean = false
    @Volatile private var lastAutoDownloadError: String? = null
    private val unloadSeq = java.util.concurrent.atomic.AtomicInteger(0)

    /** Set from the console, Settings -> AI Models, or the in-game Model popup. Persisted via [selectModel]. */
    @Volatile var modelOverride: String? = null

    /** Default mobile chat orientation mode (Auto = turn phone upright for portrait, landscape on exit). */
    @Volatile var orientationOverride: ChatOrientationMode? = null

    @Volatile var replyLengthOverride: ReplyLengthPreset? = null
    @Volatile var temperatureOverride: Float? = null
    @Volatile var contextWindowOverride: Int? = null
    @Volatile var decodeThreadsOverride: Int? = null
    @Volatile var idleUnloadSecondsOverride: Int? = null
    @Volatile var animatedPortraitsOverride: Boolean? = null
    @Volatile var loreDiplomacyUiOverride: Boolean? = null
    @Volatile var customLeaderArtworkOverride: Boolean? = null

    /** Set from the console or the in-game Model popup so mobile/iPad devices can point to a PC on Wi-Fi. */
    @Volatile var urlOverride: String? = null

    /** Default to "none" so thinking models skip hidden reasoning and answer quickly on mobile and desktop. */
    @Volatile var reasoningEffort: String? = "none"

    /** When true, free-form messages that do not match a fast regex are interpreted semantically by the LLM. */
    @Volatile var semanticParsingEnabled: Boolean = true

    /** When true, StrategicAiDirector guides AI tech choices, city production, and proactive diplomacy. */
    @Volatile var strategicAiEnabled: Boolean = true

    /** When true and a [PlatformLlm.nativeBridge] is available (or forced for testing), uses [OnDeviceLlmBackend]. */
    @Volatile var preferOnDevice: Boolean = true

    val modelManager = OnDeviceModelManager { PlatformLlm.resolveModelsDirectory() }

    val onDeviceBackend = OnDeviceLlmBackend(
        bridgeProvider = { PlatformLlm.nativeBridge },
        modelManager = modelManager,
        selectedSpec = { defaultModelSpec() },
        fallbackSpecProvider = { fallbackModelSpec() },
        contextSizeProvider = { contextWindow() },
        decodeThreadsProvider = { decodeThreads() }
    )

    private fun ensurePersistedSettingsLoaded() {
        val dir = try { PlatformLlm.resolveModelsDirectory() } catch (_: Throwable) { return }
        val dirKey = dir.absolutePath
        if (loadedSettingsDir == dirKey) return
        synchronized(settingsLock) {
            if (loadedSettingsDir == dirKey) return
            loadedSettingsDir = dirKey
            val file = File(dir, SETTINGS_FILE_NAME)
            if (!file.isFile) return
            try {
                val props = java.util.Properties()
                file.inputStream().use { props.load(it) }
                val saved = props.getProperty(KEY_SELECTED_MODEL)?.trim()
                if (!saved.isNullOrEmpty() && modelOverride == null) {
                    modelOverride = saved
                }
                val savedOrient = props.getProperty(KEY_CHAT_ORIENTATION)?.trim()
                if (!savedOrient.isNullOrEmpty() && orientationOverride == null) {
                    ChatOrientationMode.entries.firstOrNull { it.name.equals(savedOrient, ignoreCase = true) }?.let {
                        orientationOverride = it
                    }
                }
                if (replyLengthOverride == null) {
                    props.getProperty(KEY_REPLY_LENGTH)?.let {
                        replyLengthOverride = ReplyLengthPreset.fromNameOrDefault(it)
                    }
                }
                if (temperatureOverride == null) {
                    props.getProperty(KEY_TEMPERATURE)?.toFloatOrNull()?.let {
                        temperatureOverride = clampTemperature(it)
                    }
                }
                if (contextWindowOverride == null) {
                    props.getProperty(KEY_CONTEXT_WINDOW)?.toIntOrNull()?.let {
                        contextWindowOverride = clampContextWindow(it)
                    }
                }
                if (decodeThreadsOverride == null) {
                    props.getProperty(KEY_DECODE_THREADS)?.toIntOrNull()?.let {
                        decodeThreadsOverride = clampDecodeThreads(it)
                    }
                }
                if (idleUnloadSecondsOverride == null) {
                    props.getProperty(KEY_IDLE_UNLOAD_SEC)?.toIntOrNull()?.let {
                        idleUnloadSecondsOverride = clampIdleUnloadSeconds(it)
                    }
                }
                if (animatedPortraitsOverride == null) {
                    props.getProperty(KEY_ANIMATED_PORTRAITS)?.trim()?.lowercase()?.let {
                        if (it == "true" || it == "false") animatedPortraitsOverride = (it == "true")
                    }
                }
                if (loreDiplomacyUiOverride == null) {
                    props.getProperty(KEY_LORE_DIPLOMACY_UI)?.trim()?.lowercase()?.let {
                        if (it == "true" || it == "false") loreDiplomacyUiOverride = (it == "true")
                    }
                }
                if (customLeaderArtworkOverride == null) {
                    props.getProperty(KEY_CUSTOM_LEADER_ARTWORK)?.trim()?.lowercase()?.let {
                        if (it == "true" || it == "false") customLeaderArtworkOverride = (it == "true")
                    }
                }
            } catch (_: Throwable) {
                // Ignore corrupt or unreadable properties file
            }
        }
    }

    /** Selects [modelTagOrId] as the user's persistent ★ Default model (separate from the ⚡ Fastest Fallback). */
    fun selectModel(modelTagOrId: String) {
        val trimmed = modelTagOrId.trim()
        if (trimmed.isEmpty()) return
        val previous = current().model
        modelOverride = trimmed
        try {
            val dir = PlatformLlm.resolveModelsDirectory()
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, SETTINGS_FILE_NAME)
            val props = java.util.Properties()
            if (file.isFile) {
                try { file.inputStream().use { props.load(it) } } catch (_: Throwable) {}
            }
            props.setProperty(KEY_SELECTED_MODEL, trimmed)
            file.outputStream().use { props.store(it, "Unciv-LLM persistent model preferences") }
            loadedSettingsDir = dir.absolutePath
        } catch (_: Throwable) {
            // Keep in-memory override even if disk write fails
        }
        if (!previous.equals(trimmed, ignoreCase = true)) {
            onDeviceBackend.unload()
        }
    }

    fun chatOrientationMode(): ChatOrientationMode {
        ensurePersistedSettingsLoaded()
        return orientationOverride ?: ChatOrientationMode.Auto
    }

    fun setChatOrientationMode(mode: ChatOrientationMode) {
        orientationOverride = mode
        try {
            val dir = PlatformLlm.resolveModelsDirectory()
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, SETTINGS_FILE_NAME)
            val props = java.util.Properties()
            if (file.isFile) {
                try { file.inputStream().use { props.load(it) } } catch (_: Throwable) {}
            }
            props.setProperty(KEY_CHAT_ORIENTATION, mode.name)
            file.outputStream().use { props.store(it, "Unciv-LLM persistent model preferences") }
            loadedSettingsDir = dir.absolutePath
        } catch (_: Throwable) {
        }
    }

    private fun persistProperty(key: String, value: String) {
        try {
            val dir = PlatformLlm.resolveModelsDirectory()
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, SETTINGS_FILE_NAME)
            val props = java.util.Properties()
            if (file.isFile) {
                try { file.inputStream().use { props.load(it) } } catch (_: Throwable) {}
            }
            props.setProperty(key, value)
            file.outputStream().use { props.store(it, "Unciv-LLM persistent model preferences") }
            loadedSettingsDir = dir.absolutePath
        } catch (_: Throwable) {
        }
    }

    private fun unloadModelInBackground() {
        Thread({
            try { onDeviceBackend.unload() } catch (_: Throwable) {}
        }, "Unciv-LLM-Config-Reload").apply {
            isDaemon = true
            start()
        }
    }

    fun clampTemperature(value: Float): Float {
        val clamped = value.coerceIn(0.20f, 1.00f)
        return (kotlin.math.round(clamped * 20f) / 20f)
    }

    fun clampContextWindow(value: Int): Int =
        ALLOWED_CONTEXT_WINDOWS.minByOrNull { abs(it - value) } ?: DEFAULT_CONTEXT_WINDOW

    fun clampDecodeThreads(value: Int): Int =
        if (value <= 0) 0 else ALLOWED_DECODE_THREADS.filter { it > 0 }.minByOrNull { abs(it - value) } ?: DEFAULT_DECODE_THREADS

    fun clampIdleUnloadSeconds(value: Int): Int = when {
        value < 0 -> -1
        value == 0 -> 0
        else -> ALLOWED_IDLE_UNLOAD_SECONDS.filter { it > 0 }.minByOrNull { abs(it - value) } ?: DEFAULT_IDLE_UNLOAD_SEC
    }

    fun replyLengthPreset(): ReplyLengthPreset {
        ensurePersistedSettingsLoaded()
        return replyLengthOverride ?: ReplyLengthPreset.Balanced
    }

    fun setReplyLengthPreset(preset: ReplyLengthPreset) {
        replyLengthOverride = preset
        persistProperty(KEY_REPLY_LENGTH, preset.name)
    }

    fun temperature(): Float {
        ensurePersistedSettingsLoaded()
        return temperatureOverride ?: DEFAULT_TEMPERATURE
    }

    fun setTemperature(value: Float) {
        val clamped = clampTemperature(value)
        temperatureOverride = clamped
        persistProperty(KEY_TEMPERATURE, String.format(java.util.Locale.ROOT, "%.2f", clamped))
    }

    fun contextWindow(): Int {
        ensurePersistedSettingsLoaded()
        return contextWindowOverride ?: DEFAULT_CONTEXT_WINDOW
    }

    fun setContextWindow(value: Int) {
        val clamped = clampContextWindow(value)
        val changed = contextWindow() != clamped
        contextWindowOverride = clamped
        persistProperty(KEY_CONTEXT_WINDOW, clamped.toString())
        if (changed) unloadModelInBackground()
    }

    fun decodeThreads(): Int {
        ensurePersistedSettingsLoaded()
        return decodeThreadsOverride ?: DEFAULT_DECODE_THREADS
    }

    fun setDecodeThreads(value: Int) {
        val clamped = clampDecodeThreads(value)
        val changed = decodeThreads() != clamped
        decodeThreadsOverride = clamped
        persistProperty(KEY_DECODE_THREADS, clamped.toString())
        if (changed) unloadModelInBackground()
    }

    fun idleUnloadDelaySeconds(): Int {
        ensurePersistedSettingsLoaded()
        return idleUnloadSecondsOverride ?: DEFAULT_IDLE_UNLOAD_SEC
    }

    fun setIdleUnloadDelaySeconds(seconds: Int) {
        val clamped = clampIdleUnloadSeconds(seconds)
        idleUnloadSecondsOverride = clamped
        persistProperty(KEY_IDLE_UNLOAD_SEC, clamped.toString())
    }

    fun animatedPortraitsEnabled(): Boolean {
        ensurePersistedSettingsLoaded()
        return animatedPortraitsOverride ?: DEFAULT_ANIMATED_PORTRAITS
    }

    fun setAnimatedPortraitsEnabled(enabled: Boolean) {
        animatedPortraitsOverride = enabled
        persistProperty(KEY_ANIMATED_PORTRAITS, enabled.toString())
    }

    fun loreDiplomacyUiEnabled(): Boolean {
        ensurePersistedSettingsLoaded()
        return loreDiplomacyUiOverride ?: DEFAULT_LORE_DIPLOMACY_UI
    }

    fun setLoreDiplomacyUiEnabled(enabled: Boolean) {
        loreDiplomacyUiOverride = enabled
        persistProperty(KEY_LORE_DIPLOMACY_UI, enabled.toString())
    }

    fun customLeaderArtworkEnabled(): Boolean {
        ensurePersistedSettingsLoaded()
        return customLeaderArtworkOverride ?: DEFAULT_CUSTOM_LEADER_ARTWORK
    }

    fun setCustomLeaderArtworkEnabled(enabled: Boolean) {
        customLeaderArtworkOverride = enabled
        persistProperty(KEY_CUSTOM_LEADER_ARTWORK, enabled.toString())
    }

    /** Restores all 5 LLM tuning parameters (and animated portraits) to their recommended defaults. */
    fun resetTuningToDefaults() {
        val needsReload = contextWindow() != DEFAULT_CONTEXT_WINDOW || decodeThreads() != DEFAULT_DECODE_THREADS
        replyLengthOverride = ReplyLengthPreset.Balanced
        temperatureOverride = DEFAULT_TEMPERATURE
        contextWindowOverride = DEFAULT_CONTEXT_WINDOW
        decodeThreadsOverride = DEFAULT_DECODE_THREADS
        idleUnloadSecondsOverride = DEFAULT_IDLE_UNLOAD_SEC
        animatedPortraitsOverride = DEFAULT_ANIMATED_PORTRAITS
        loreDiplomacyUiOverride = DEFAULT_LORE_DIPLOMACY_UI
        customLeaderArtworkOverride = DEFAULT_CUSTOM_LEADER_ARTWORK
        try {
            val dir = PlatformLlm.resolveModelsDirectory()
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, SETTINGS_FILE_NAME)
            val props = java.util.Properties()
            if (file.isFile) {
                try { file.inputStream().use { props.load(it) } } catch (_: Throwable) {}
            }
            props.setProperty(KEY_REPLY_LENGTH, ReplyLengthPreset.Balanced.name)
            props.setProperty(KEY_TEMPERATURE, String.format(java.util.Locale.ROOT, "%.2f", DEFAULT_TEMPERATURE))
            props.setProperty(KEY_CONTEXT_WINDOW, DEFAULT_CONTEXT_WINDOW.toString())
            props.setProperty(KEY_DECODE_THREADS, DEFAULT_DECODE_THREADS.toString())
            props.setProperty(KEY_IDLE_UNLOAD_SEC, DEFAULT_IDLE_UNLOAD_SEC.toString())
            props.setProperty(KEY_ANIMATED_PORTRAITS, DEFAULT_ANIMATED_PORTRAITS.toString())
            props.setProperty(KEY_LORE_DIPLOMACY_UI, DEFAULT_LORE_DIPLOMACY_UI.toString())
            props.setProperty(KEY_CUSTOM_LEADER_ARTWORK, DEFAULT_CUSTOM_LEADER_ARTWORK.toString())
            file.outputStream().use { props.store(it, "Unciv-LLM persistent model preferences") }
            loadedSettingsDir = dir.absolutePath
        } catch (_: Throwable) {
        }
        if (needsReload) unloadModelInBackground()
    }

    /** Clears in-memory cached settings so tests can verify disk reload from llm-settings.properties. */
    fun resetCachedSettingsForTest() {
        loadedSettingsDir = null
        replyLengthOverride = null
        temperatureOverride = null
        contextWindowOverride = null
        decodeThreadsOverride = null
        idleUnloadSecondsOverride = null
        animatedPortraitsOverride = null
        loreDiplomacyUiOverride = null
        customLeaderArtworkOverride = null
    }

    fun current(): LlmEndpoint {
        ensurePersistedSettingsLoaded()
        return LlmEndpoint(
            baseUrl = urlOverride ?: System.getenv("UNCIV_LLM_URL") ?: DEFAULT_URL,
            model = modelOverride ?: System.getenv("UNCIV_LLM_MODEL") ?: DEFAULT_MODEL,
            apiKey = System.getenv("UNCIV_LLM_KEY")
        )
    }

    /** The user's chosen ★ Default model spec (built-in or custom local GGUF). */
    fun defaultModelSpec(): MobileModelSpec {
        val configured = current().model
        return modelManager.findByIdOrTag(configured) ?: MobileModelSpec.byIdOrDefault(configured)
    }

    /** The fastest lightweight model (~730 MB) used automatically if the user's ★ Default is not downloaded or fails. */
    fun fallbackModelSpec(): MobileModelSpec = MobileModelSpec.fallbackSpec()

    fun isDefaultModel(spec: MobileModelSpec): Boolean {
        val def = defaultModelSpec()
        return def.id.equals(spec.id, ignoreCase = true) ||
            def.fileName.equals(spec.fileName, ignoreCase = true) ||
            def.ollamaTag.equals(spec.ollamaTag, ignoreCase = true)
    }

    fun isFallbackModel(spec: MobileModelSpec): Boolean =
        spec.id.equals(MobileModelSpec.FASTEST_FALLBACK_ID, ignoreCase = true)

    fun isUsingOnDevice(): Boolean = preferOnDevice && PlatformLlm.nativeBridge != null

    /**
     * Automatically downloads ONLY the fastest fallback model (`LFM2.5 1.2B`, ~730 MB) when ZERO models are
     * currently downloaded on disk, keeping storage footprint minimal. Never auto-downloads larger models.
     */
    fun ensureFastestFallbackDownloadedIfNone(
        onProgress: (downloadedMb: Int, totalMb: Int) -> Unit = { _, _ -> }
    ): Boolean {
        if (modelManager.downloadedModels().isNotEmpty()) return false
        val dirKey = try { modelManager.modelsDir().absolutePath } catch (_: Throwable) { "" }
        synchronized(autoDownloadLock) {
            if (modelManager.downloadedModels().isNotEmpty()) return false
            if (autoDownloadAttemptedDir == dirKey && dirKey.isNotEmpty()) return false
            autoDownloadAttemptedDir = dirKey
            autoDownloadingNow = true
            lastAutoDownloadError = null
            return try {
                modelManager.download(fallbackModelSpec(), onProgress)
                true
            } catch (e: Throwable) {
                lastAutoDownloadError = e.message ?: e.javaClass.simpleName
                false
            } finally {
                autoDownloadingNow = false
            }
        }
    }

    /** Starts or verifies the local background neural language model when ChatTable opens. */
    fun warmUpBackgroundModel(): String {
        // Cancel any pending delayed unload from a recently closed diplomacy screen
        unloadSeq.incrementAndGet()
        if (isUsingOnDevice()) {
            try { onDeviceBackend.warmUp() } catch (_: Throwable) {}
            return statusDescription()
        }
        val cfg = current()
        val (effectiveSpec, _) = onDeviceBackend.resolveActiveSpec()
        BackgroundLlmRunner.ensureRunning(
            configuredBaseUrl = cfg.baseUrl,
            spec = effectiveSpec,
            modelManager = modelManager
        )
        return statusDescription()
    }

    fun statusDescription(): String {
        val (activeSpec, usingFallback) = onDeviceBackend.resolveActiveSpec()
        val downloaded = modelManager.isDownloaded(activeSpec)
        val bridge = PlatformLlm.nativeBridge
        val hasLlamaServer = modelManager.findLlamaServerBinary() != null
        val roleTag = if (usingFallback) "Fastest Fallback" else "Default"
        return when {
            autoDownloadingNow ->
                "Downloading fastest model (${fallbackModelSpec().ollamaTag})..."
            !downloaded && !lastAutoDownloadError.isNullOrBlank() ->
                "Auto-download failed ($lastAutoDownloadError) - open AI Model Setup"
            preferOnDevice && bridge != null ->
                "On-Device (${activeSpec.ollamaTag} [$roleTag], ${if (downloaded) "ready" else "not downloaded"})"
            BackgroundLlmRunner.managedStatusLabel != null ->
                BackgroundLlmRunner.managedStatusLabel!!
            downloaded && hasLlamaServer ->
                "Local GGUF (${activeSpec.ollamaTag} [$roleTag] - ready)"
            downloaded && bridge == null ->
                "GGUF downloaded (${activeSpec.fileName}), but native engine (libunciv_llama) is not bundled in this build"
            else ->
                "No local model active (${current().model} not downloaded - open AI Model Setup)"
        }
    }

    /**
     * Routes to the in-process native JNI bridge when linked, or automatically ensures the local neural
     * language model is running in the background (`llama-server` on `.gguf` or `ollama serve`) before generating.
     */
    fun createBackend(): LlmBackend = object : LlmBackend {
        override val isAvailable: Boolean
            get() = if (isUsingOnDevice()) onDeviceBackend.isAvailable else true

        override fun generate(request: com.unciv.logic.commitments.llm.LlmRequest): com.unciv.logic.commitments.llm.LlmResponse {
            if (isUsingOnDevice()) return onDeviceBackend.generate(request)
            val cfg = current()
            val (effectiveSpec, _) = onDeviceBackend.resolveActiveSpec()
            val activeUrl = BackgroundLlmRunner.ensureRunning(
                configuredBaseUrl = cfg.baseUrl,
                spec = effectiveSpec,
                modelManager = modelManager,
                contextSize = contextWindow(),
                decodeThreads = decodeThreads()
            )
            val isRealEnv = BackgroundLlmRunner.testEndpointProbe == null && BackgroundLlmRunner.testProcessSpawner == null
            if (isRealEnv &&
                modelManager.isDownloaded(effectiveSpec) &&
                PlatformLlm.nativeBridge == null &&
                modelManager.findLlamaServerBinary() == null &&
                !BackgroundLlmRunner.isEndpointAlive(activeUrl)
            ) {
                throw com.unciv.logic.commitments.llm.LlmException(
                    "Model '${effectiveSpec.fileName}' is downloaded, but the native on-device engine (libunciv_llama) is not bundled in this build and no local server is running at $activeUrl."
                )
            }
            val modelToSend = BackgroundLlmRunner.resolvedModelName ?: effectiveSpec.ollamaTag
            return OpenAiCompatibleBackend(activeUrl, modelToSend, cfg.apiKey).generate(request)
        }
    }

    /** Pre-encodes a leader's static system prompt into the native KV cache on chat open for instant message #1. */
    fun prePrefillSystemPrompt(systemPrompt: String) {
        if (isUsingOnDevice() && systemPrompt.isNotBlank()) {
            try { onDeviceBackend.prePrefill(systemPrompt) } catch (_: Throwable) {}
        }
    }

    /**
     * Called when DiplomacyScreen closes so background models release their RAM/VRAM without freezing the UI thread.
     * Waits briefly (15s) on a background daemon thread so quickly switching leaders or checking the map keeps the model warm.
     */
    fun onDiplomacyClosed(immediate: Boolean = false) {
        val seq = unloadSeq.incrementAndGet()
        val cfg = current()
        if (immediate) {
            BackgroundLlmRunner.stopManagedModelAsync(cfg.baseUrl, cfg.model)
            onDeviceBackend.unload()
            return
        }
        val delaySec = idleUnloadDelaySeconds()
        if (delaySec < 0) {
            // Keep Loaded (-1): retain model in RAM until model switch, deletion, or low-memory callback
            return
        }
        BackgroundLlmRunner.stopManagedModelAsync(cfg.baseUrl, cfg.model)
        Thread({
            if (delaySec > 0) {
                try {
                    Thread.sleep(delaySec * 1000L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
            if (unloadSeq.get() == seq) {
                onDeviceBackend.unload()
            }
        }, "Unciv-LLM-Deferred-Unload").apply {
            isDaemon = true
            start()
        }
    }
}

/**
 * Conversations must outlive GameInfo clones (the game plays each turn on a clone), so they are kept
 * here, per running game, instead of in the NegotiationSystem. Not saved: they are lost when the game is closed.
 */
internal data class TurnScopedDeal(val draft: DealDraft, val createdTurn: Int)
internal data class TurnScopedClassicTrade(
    val trade: com.unciv.logic.trade.Trade,
    val accepted: Boolean,
    val createdTurn: Int
)

internal object ChatStore {
    private var gameId = ""
    private var loadedData = ""
    private val sessions = HashMap<String, ChatSession>()
    private val trackers = HashMap<String, ManipulationTracker>()
    private val lastTradeDrafts = HashMap<String, ClassicTradeDraft>()
    private val pendingProactiveDeals = HashMap<String, TurnScopedDeal>()
    private val activePendingDeals = HashMap<String, TurnScopedDeal>()
    private val activePendingClassicTrades = HashMap<String, TurnScopedClassicTrade>()
    private val lastProactiveTurns = HashMap<String, Int>()
    private val chronicles = HashMap<String, MutableList<String>>()
    private val persuasionBonuses = HashMap<String, Pair<Int, Float>>()
    private val trackedVerbalBluffs = HashMap<String, String>()
    private var lastGlobalProactiveTurn: Int = -1000
    private const val MAX_CHRONICLE_ENTRIES = 8

    @Synchronized
    private fun syncGame(gameId: String, chatData: String, createSession: () -> ChatSession) {
        if (gameId != this.gameId) {
            this.gameId = gameId
            this.loadedData = ""
            sessions.clear()
            trackers.clear()
            lastTradeDrafts.clear()
            pendingProactiveDeals.clear()
            activePendingDeals.clear()
            activePendingClassicTrades.clear()
            lastProactiveTurns.clear()
            chronicles.clear()
            persuasionBonuses.clear()
            trackedVerbalBluffs.clear()
            lastGlobalProactiveTurn = -1000
        }
        if (chatData.isNotEmpty() && chatData != loadedData && sessions.isEmpty()) {
            loadedData = chatData
            for (saved in ChatSnapshotCodec.decode(chatData)) {
                val s = createSession()
                s.restoreMessages(saved.messages)
                sessions[saved.key] = s
                val t = ManipulationTracker()
                t.restoreFlags(saved.recentFlatteries, saved.recentFlatteryAsks, saved.hostileStrikes)
                trackers[saved.key] = t
                saved.lastProactiveTurn?.let { turn ->
                    lastProactiveTurns[saved.key] = turn
                    if (turn > lastGlobalProactiveTurn) lastGlobalProactiveTurn = turn
                }
                if (saved.chronicle.isNotEmpty()) {
                    chronicles[saved.key] = saved.chronicle.toMutableList()
                }
            }
        }
    }

    @Synchronized
    fun sessionFor(gameId: String, chatData: String, key: String, create: () -> ChatSession): ChatSession {
        syncGame(gameId, chatData, create)
        return sessions.getOrPut(key, create)
    }

    @Synchronized
    fun trackerFor(gameId: String, chatData: String, key: String, createSession: () -> ChatSession): ManipulationTracker {
        syncGame(gameId, chatData, createSession)
        return trackers.getOrPut(key) { ManipulationTracker() }
    }

    @Synchronized
    fun lastTradeDraftFor(key: String): ClassicTradeDraft? = lastTradeDrafts[key]

    @Synchronized
    fun setLastTradeDraft(key: String, draft: ClassicTradeDraft?) {
        if (draft == null) lastTradeDrafts.remove(key) else lastTradeDrafts[key] = draft
    }

    @Synchronized
    fun pendingProactiveDealFor(key: String, currentTurn: Int): DealDraft? {
        val scoped = pendingProactiveDeals[key] ?: return null
        if (scoped.createdTurn < currentTurn) {
            pendingProactiveDeals.remove(key)
            return null
        }
        return scoped.draft
    }

    @Synchronized
    fun setPendingProactiveDeal(key: String, draft: DealDraft?, turn: Int = 0) {
        if (draft == null) pendingProactiveDeals.remove(key)
        else pendingProactiveDeals[key] = TurnScopedDeal(draft, turn)
    }

    @Synchronized
    fun activePendingDealFor(key: String, currentTurn: Int): DealDraft? {
        val scoped = activePendingDeals[key] ?: return null
        if (scoped.createdTurn < currentTurn) {
            activePendingDeals.remove(key)
            return null
        }
        return scoped.draft
    }

    @Synchronized
    fun setActivePendingDeal(key: String, draft: DealDraft?, turn: Int) {
        if (draft == null) activePendingDeals.remove(key)
        else activePendingDeals[key] = TurnScopedDeal(draft, turn)
    }

    @Synchronized
    fun activePendingClassicTradeFor(key: String, currentTurn: Int): Pair<com.unciv.logic.trade.Trade, Boolean>? {
        val scoped = activePendingClassicTrades[key] ?: return null
        if (scoped.createdTurn < currentTurn) {
            activePendingClassicTrades.remove(key)
            return null
        }
        return scoped.trade to scoped.accepted
    }

    @Synchronized
    fun setActivePendingClassicTrade(
        key: String,
        trade: com.unciv.logic.trade.Trade?,
        accepted: Boolean,
        turn: Int
    ) {
        if (trade == null) activePendingClassicTrades.remove(key)
        else activePendingClassicTrades[key] = TurnScopedClassicTrade(trade, accepted, turn)
    }

    @Synchronized
    fun hasAnyPendingDealFor(key: String, currentTurn: Int): Boolean =
        activePendingDealFor(key, currentTurn) != null ||
            activePendingClassicTradeFor(key, currentTurn) != null ||
            pendingProactiveDealFor(key, currentTurn) != null

    /** Clears all unconfirmed proactive deals and stale trade drafts from earlier turns so expired cards never linger in chat. */
    @Synchronized
    fun clearExpiredOnNewTurn(currentTurn: Int) {
        val expiredKeys = pendingProactiveDeals.entries.filter { it.value.createdTurn < currentTurn }.map { it.key }
        for (k in expiredKeys) pendingProactiveDeals.remove(k)
        val expiredActiveDeals = activePendingDeals.entries.filter { it.value.createdTurn < currentTurn }.map { it.key }
        for (k in expiredActiveDeals) activePendingDeals.remove(k)
        val expiredClassicTrades = activePendingClassicTrades.entries.filter { it.value.createdTurn < currentTurn }.map { it.key }
        for (k in expiredClassicTrades) activePendingClassicTrades.remove(k)
        lastTradeDrafts.clear()
        val stalePersuasion = persuasionBonuses.entries.filter { it.value.first < currentTurn }.map { it.key }
        for (k in stalePersuasion) persuasionBonuses.remove(k)
    }

    @Synchronized
    fun persuasionBonusFor(key: String, currentTurn: Int): Float {
        val entry = persuasionBonuses[key] ?: return 0f
        return if (entry.first == currentTurn) entry.second else 0f
    }

    @Synchronized
    fun addPersuasionBonus(key: String, currentTurn: Int, delta: Float, cap: Float = 0.25f): Float {
        val prev = persuasionBonusFor(key, currentTurn)
        val updated = (prev + delta).coerceIn(0f, cap)
        persuasionBonuses[key] = currentTurn to updated
        return updated
    }

    @Synchronized
    fun recordVerbalBluff(key: String, summary: String) {
        trackedVerbalBluffs[key] = summary
    }

    @Synchronized
    fun unresolvedVerbalBluffFor(key: String): String? = trackedVerbalBluffs[key]

    @Synchronized
    fun clearVerbalBluff(key: String) {
        trackedVerbalBluffs.remove(key)
    }

    @Synchronized
    fun lastProactiveTurnFor(key: String): Int? = lastProactiveTurns[key]

    @Synchronized
    fun setLastProactiveTurn(key: String, turn: Int) {
        lastProactiveTurns[key] = turn
        if (turn > lastGlobalProactiveTurn) lastGlobalProactiveTurn = turn
    }

    @Synchronized
    fun lastGlobalProactiveTurn(): Int = lastGlobalProactiveTurn

    @Synchronized
    fun recordChronicle(gameId: String, chatData: String, key: String, entry: String, createSession: () -> ChatSession) {
        syncGame(gameId, chatData, createSession)
        val list = chronicles.getOrPut(key) { ArrayList() }
        if (list.lastOrNull() == entry) return
        list.add(entry)
        while (list.size > MAX_CHRONICLE_ENTRIES) list.removeAt(0)
    }

    @Synchronized
    fun chronicleFor(gameId: String, chatData: String, key: String, createSession: () -> ChatSession): List<String> {
        syncGame(gameId, chatData, createSession)
        return chronicles[key]?.toList().orEmpty()
    }

    @Synchronized
    fun encodeCurrent(gameId: String): String {
        if (gameId != this.gameId) return ""
        val keys = (sessions.keys + trackers.keys + lastProactiveTurns.keys + chronicles.keys).distinct()
        val list = keys.mapNotNull { key ->
            val msgs = sessions[key]?.messages.orEmpty()
            val tracker = trackers[key]
            val (flat, asks) = tracker?.snapshotFlags() ?: (emptyList<Boolean>() to emptyList())
            val strikes = tracker?.hostileStrikes ?: 0
            val proTurn = lastProactiveTurns[key]
            val chron = chronicles[key]?.toList().orEmpty()
            if (msgs.isEmpty() && flat.isEmpty() && asks.isEmpty() && strikes == 0 && proTurn == null && chron.isEmpty()) null
            else SavedLeaderChat(key, msgs, flat, asks, strikes, proTurn, chron)
        }
        val encoded = ChatSnapshotCodec.encode(list)
        loadedData = encoded
        return encoded
    }
}
