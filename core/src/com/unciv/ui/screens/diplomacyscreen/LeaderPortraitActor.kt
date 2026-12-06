package com.unciv.ui.screens.diplomacyscreen

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.files.FileHandle
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.Batch
import com.badlogic.gdx.graphics.g2d.TextureRegion
import com.badlogic.gdx.scenes.scene2d.Actor
import com.badlogic.gdx.scenes.scene2d.ui.Image
import com.badlogic.gdx.scenes.scene2d.ui.WidgetGroup
import com.unciv.logic.civilization.Civilization
import com.unciv.logic.negotiation.PlatformLlm
import com.unciv.ui.images.ImageGetter
import java.io.File
import java.util.ArrayDeque
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Mouth viseme shapes used for 15-20 Hz audio/cadence-driven lip sync. */
enum class MouthShape {
    CLOSED,
    SLIGHT_OPEN,
    WIDE_AH,
    ROUND_OH,
    NARROW_EE
}

/** Diplomatic mood state driving expression overlays and portrait accent ring glow. */
enum class LeaderMoodState {
    PLEASED,
    NEUTRAL,
    STERN,
    SCEPTICAL,
    FURIOUS
}

/**
 * Clean speech-activity driver interface bridging both Phase 1 (live LLM token-stream cadence)
 * and Phase 2 (real-time TTS audio RMS amplitude + phoneme viseme hints).
 */
interface SpeechActivityDriver {
    /** Called by Phase 2 TTS playback at 15-20 Hz with normalized RMS amplitude (0..1) and optional viseme. */
    fun onAudioAmplitude(rms: Float, visemeHint: MouthShape? = null)

    /** Called as live LLM tokens stream into ChatTable to enqueue natural syllable/vowel viseme pulses. */
    fun onTokenChunk(chunk: String)

    /** Called for instant hybrid replies so the portrait animates naturally over the spoken sentence. */
    fun onFullUtterance(text: String)

    /** Immediately settles the portrait back to idle CLOSED state. */
    fun stopSpeaking()

    val currentMouthShape: MouthShape
    val currentAmplitude: Float
    val isSpeaking: Boolean
}

/**
 * Optional Desktop high-end media hook allowing multi-frame idle/talking portrait packs
 * without adding binary bloat or RAM pressure to mobile builds.
 */
interface DesktopPortraitMediaProvider {
    fun frameFor(
        civName: String,
        leaderName: String,
        mood: LeaderMoodState,
        speaking: Boolean,
        elapsedSeconds: Float
    ): TextureRegion?
}

object PlatformPortraitMedia {
    @Volatile var desktopProvider: DesktopPortraitMediaProvider? = null
}

/**
 * Normalised [0..1] facial landmark config (origin top-left, standard image coordinates)
 * used when a leader folder supplies a single `base.png`/`base.jpg` without pre-painted
 * transparent mouth/eye overlay PNGs.
 */
data class FaceLandmarkConfig(
    val mouthX: Float = 0.50f,
    val mouthY: Float = 0.50f,
    val mouthWidth: Float = 0.115f,
    val mouthHeight: Float = 0.045f,
    val leftEyeX: Float = 0.43f,
    val leftEyeY: Float = 0.36f,
    val rightEyeX: Float = 0.57f,
    val rightEyeY: Float = 0.36f,
    val eyeWidth: Float = 0.085f,
    val eyeHeight: Float = 0.036f,
    val skinHex: String = "#DFB28E",
    val lipHex: String = "#B86E5A"
) {
    companion object {
        private val numRx = Regex(""""([a-zA-Z0-9_]+)"\s*:\s*([0-9]+(?:\.[0-9]+)?)""")
        private val strRx = Regex(""""([a-zA-Z0-9_]+)"\s*:\s*"([^"]+)"""")

        fun parseJson(raw: String): FaceLandmarkConfig {
            val nums = buildMap {
                numRx.findAll(raw).forEach { m ->
                    m.groupValues[2].toFloatOrNull()?.let { put(m.groupValues[1], it) }
                }
            }
            val strs = buildMap {
                strRx.findAll(raw).forEach { m ->
                    put(m.groupValues[1], m.groupValues[2])
                }
            }
            return FaceLandmarkConfig(
                mouthX = (nums["mouthX"] ?: 0.50f).coerceIn(0.2f, 0.8f),
                mouthY = (nums["mouthY"] ?: 0.50f).coerceIn(0.2f, 0.85f),
                mouthWidth = (nums["mouthWidth"] ?: 0.115f).coerceIn(0.05f, 0.30f),
                mouthHeight = (nums["mouthHeight"] ?: 0.045f).coerceIn(0.02f, 0.15f),
                leftEyeX = (nums["leftEyeX"] ?: 0.43f).coerceIn(0.2f, 0.55f),
                leftEyeY = (nums["leftEyeY"] ?: 0.36f).coerceIn(0.15f, 0.65f),
                rightEyeX = (nums["rightEyeX"] ?: 0.57f).coerceIn(0.45f, 0.8f),
                rightEyeY = (nums["rightEyeY"] ?: 0.36f).coerceIn(0.15f, 0.65f),
                eyeWidth = (nums["eyeWidth"] ?: 0.085f).coerceIn(0.04f, 0.18f),
                eyeHeight = (nums["eyeHeight"] ?: 0.036f).coerceIn(0.015f, 0.09f),
                skinHex = strs["skinHex"]?.takeIf { it.startsWith("#") && it.length >= 7 } ?: "#DFB28E",
                lipHex = strs["lipHex"]?.takeIf { it.startsWith("#") && it.length >= 7 } ?: "#B86E5A"
            )
        }
    }
}

/**
 * Resolves external moddable or bundled leader portrait packs from `leader-portraits/`
 * (supporting both `leader-portraits/<Leader>/base.png` folders and flat `leader-portraits/<Leader><Civ>.png` files)
 * without requiring Unciv texture-atlas recompilation.
 */
object LeaderPortraitPack {
    private val cleanKeyRx = Regex("[^a-z0-9]")
    private val imageExtensions = setOf("png", "jpg", "jpeg")

    fun resolvePortraitsDirectory(): File {
        val baseDir = PlatformLlm.resolveModelsDirectory().parentFile ?: PlatformLlm.resolveModelsDirectory()
        return File(baseDir, "leader-portraits").apply { mkdirs() }
    }

    /** Returns all candidate root folders searched in priority order. */
    fun searchRoots(customRoot: File? = null): List<File> {
        if (customRoot != null) return listOf(customRoot)
        return buildList {
            add(resolvePortraitsDirectory())
            val cwdPortraits = File("leader-portraits")
            if (cwdPortraits.exists() && cwdPortraits.isDirectory) add(cwdPortraits)
            val parentPortraits = File("../leader-portraits")
            if (parentPortraits.exists() && parentPortraits.isDirectory) add(parentPortraits)
        }.distinctBy { it.canonicalPathOrAbsolute() }
    }

    private fun File.canonicalPathOrAbsolute(): String = try {
        canonicalPath
    } catch (_: Throwable) {
        absolutePath
    }

    /** Counts how many leader portraits (directory packs or flat PNG/JPG files) are installed. */
    fun countInstalledPortraits(customRoot: File? = null): Int {
        val seen = LinkedHashSet<String>()
        for (root in searchRoots(customRoot)) {
            root.listFiles()?.forEach { entry ->
                if (entry.isDirectory && findBaseFile(entry) != null) {
                    seen.add(normalizeKey(entry.name))
                } else if (isPortraitImageFile(entry)) {
                    seen.add(normalizeKey(entry.nameWithoutExtension))
                }
            }
        }
        return seen.size
    }

    /** Finds a matching leader portrait directory on disk by leader name or civilisation name. */
    fun findLeaderDirectory(
        leaderName: String,
        civName: String,
        customRoot: File? = null
    ): File? {
        val wantedKeys = listOf(leaderName, civName)
            .map { normalizeKey(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (wantedKeys.isEmpty()) return null

        for (root in searchRoots(customRoot)) {
            if (!root.exists() || !root.isDirectory) continue
            val direct = listOf(leaderName, civName)
                .filter { it.isNotBlank() }
                .map { File(root, it) }
                .firstOrNull { it.isDirectory && findBaseFile(it) != null }
            if (direct != null) return direct

            val fuzzy = root.listFiles()?.firstOrNull { dir ->
                dir.isDirectory && findBaseFile(dir) != null && normalizeKey(dir.name) in wantedKeys
            }
            if (fuzzy != null) return fuzzy
        }
        return null
    }

    /** Finds a matching flat single-file portrait (e.g. `AlexanderGreece.png` or `AugustusCaesar.png`) on disk. */
    fun findFlatLeaderFile(
        leaderName: String,
        civName: String,
        customRoot: File? = null
    ): File? {
        for (root in searchRoots(customRoot)) {
            if (!root.exists() || !root.isDirectory) continue
            val files = root.listFiles()?.filter { isPortraitImageFile(it) } ?: continue
            val match = files.firstOrNull { matchesNameStem(it.nameWithoutExtension, leaderName, civName) }
            if (match != null) return match
        }
        return null
    }

    /** Matches a portrait filename stem against leader name, civ name, or `LeaderCiv` combinations. */
    fun matchesNameStem(stem: String, leaderName: String, civName: String): Boolean {
        val s = normalizeKey(stem)
        if (s.isEmpty()) return false
        val lk = normalizeKey(leaderName)
        val ck = normalizeKey(civName)
        val exactCandidates = buildSet {
            if (lk.isNotEmpty()) add(lk)
            if (ck.isNotEmpty()) add(ck)
            if (lk.isNotEmpty() && ck.isNotEmpty()) {
                add(lk + ck)
                add(ck + lk)
            }
        }
        if (s in exactCandidates) return true
        return lk.length >= 4 && s.startsWith(lk)
    }

    private fun isPortraitImageFile(file: File): Boolean =
        file.exists() && file.isFile && file.length() > 0L &&
            file.extension.lowercase() in imageExtensions

    fun findBaseFile(dir: File): File? =
        listOf("base.png", "base.jpg", "base.jpeg")
            .map { File(dir, it) }
            .firstOrNull { it.exists() && it.isFile && it.length() > 0L }

    fun findLayerFile(dir: File, stem: String): File? =
        listOf("$stem.png", "$stem.jpg", "$stem.jpeg")
            .map { File(dir, it) }
            .firstOrNull { it.exists() && it.isFile && it.length() > 0L }

    fun loadFaceConfig(dir: File): FaceLandmarkConfig {
        val jsonFile = File(dir, "face.json")
        if (!jsonFile.exists() || !jsonFile.isFile) return FaceLandmarkConfig()
        return runCatching { FaceLandmarkConfig.parseJson(jsonFile.readText(Charsets.UTF_8)) }
            .getOrDefault(FaceLandmarkConfig())
    }

    fun hasCustomFaceConfig(dir: File): Boolean {
        val jsonFile = File(dir, "face.json")
        return jsonFile.exists() && jsonFile.isFile
    }

    private fun normalizeKey(value: String): String =
        cleanKeyRx.replace(value.lowercase(), "")
}

/** Pure helper mapping Unciv diplomatic state and recent negotiation events to [LeaderMoodState]. */
object LeaderMoodResolver {
    fun resolve(
        relationship: String,
        atWar: Boolean,
        recentPersuasionBackfired: Boolean = false,
        recentTrackedBluff: Boolean = false,
        recentBetrayalOrWalkout: Boolean = false
    ): LeaderMoodState = when {
        recentBetrayalOrWalkout || relationship.equals("Unforgivable", ignoreCase = true) -> LeaderMoodState.FURIOUS
        atWar -> LeaderMoodState.FURIOUS
        recentTrackedBluff || recentPersuasionBackfired -> LeaderMoodState.SCEPTICAL
        relationship.equals("Enemy", ignoreCase = true) ||
            relationship.equals("Competitor", ignoreCase = true) ||
            relationship.equals("Afraid", ignoreCase = true) -> LeaderMoodState.STERN
        relationship.equals("Ally", ignoreCase = true) ||
            relationship.equals("Friend", ignoreCase = true) ||
            relationship.equals("Favorable", ignoreCase = true) -> LeaderMoodState.PLEASED
        else -> LeaderMoodState.NEUTRAL
    }
}

/**
 * Pure, headless-testable 15-20 Hz speech cadence & amplitude controller.
 * Drives viseme pulses from streamed text tokens today and accepts direct RMS audio overrides for Phase 2 TTS.
 */
class SpeechCadenceController : SpeechActivityDriver {
    private data class Pulse(val shape: MouthShape, val amplitude: Float)

    private val queue = ArrayDeque<Pulse>()
    private var stepAccumulator = 0f
    private var externalAudioHoldSeconds = 0f
    @Volatile var ttsAudioPriorityActive: Boolean = false

    override var currentMouthShape: MouthShape = MouthShape.CLOSED
        private set

    override var currentAmplitude: Float = 0f
        private set

    override val isSpeaking: Boolean
        get() = externalAudioHoldSeconds > 0f || queue.isNotEmpty() || currentAmplitude > 0.05f

    override fun onAudioAmplitude(rms: Float, visemeHint: MouthShape?) {
        val clamped = rms.coerceIn(0f, 1f)
        currentAmplitude = clamped
        externalAudioHoldSeconds = if (clamped > 0.04f) 0.14f else 0f
        currentMouthShape = visemeHint ?: when {
            clamped < 0.08f -> MouthShape.CLOSED
            clamped < 0.30f -> MouthShape.SLIGHT_OPEN
            clamped < 0.60f -> MouthShape.NARROW_EE
            clamped < 0.82f -> MouthShape.ROUND_OH
            else -> MouthShape.WIDE_AH
        }
    }

    override fun onTokenChunk(chunk: String) {
        if (chunk.isEmpty() || ttsAudioPriorityActive) return
        enqueueTextPulses(chunk, maxQueued = MAX_QUEUED_PULSES)
    }

    override fun onFullUtterance(text: String) {
        if (ttsAudioPriorityActive) return
        queue.clear()
        // Cap hybrid instant utterance animation to ~3.2s so it feels crisp and natural
        enqueueTextPulses(text.take(140), maxQueued = 58)
    }

    override fun stopSpeaking() {
        queue.clear()
        externalAudioHoldSeconds = 0f
        currentAmplitude = 0f
        currentMouthShape = MouthShape.CLOSED
    }

    /** Advances animation state by [deltaSeconds] (called from libGDX `act(delta)` or unit tests). */
    fun update(deltaSeconds: Float) {
        if (deltaSeconds <= 0f) return
        if (externalAudioHoldSeconds > 0f) {
            externalAudioHoldSeconds = (externalAudioHoldSeconds - deltaSeconds).coerceAtLeast(0f)
            if (externalAudioHoldSeconds == 0f && queue.isEmpty()) {
                currentAmplitude = (currentAmplitude - deltaSeconds * 6f).coerceAtLeast(0f)
                if (currentAmplitude < 0.05f) currentMouthShape = MouthShape.CLOSED
            }
            return
        }

        stepAccumulator += deltaSeconds
        while (stepAccumulator >= CADENCE_STEP_SECONDS) {
            stepAccumulator -= CADENCE_STEP_SECONDS
            val next = queue.pollFirst()
            if (next != null) {
                currentMouthShape = next.shape
                currentAmplitude = next.amplitude
            } else {
                currentAmplitude = (currentAmplitude * 0.65f).let { if (it < 0.04f) 0f else it }
                if (currentAmplitude == 0f) {
                    currentMouthShape = MouthShape.CLOSED
                }
            }
        }
    }

    private fun enqueueTextPulses(text: String, maxQueued: Int) {
        var i = 0
        while (i < text.length && queue.size < maxQueued) {
            val c = text[i].lowercaseChar()
            when {
                c == '.' || c == '!' || c == '?' -> {
                    queue.addLast(Pulse(MouthShape.CLOSED, 0f))
                    queue.addLast(Pulse(MouthShape.CLOSED, 0f))
                }
                c == ',' || c == ';' || c == ':' -> {
                    queue.addLast(Pulse(MouthShape.CLOSED, 0.05f))
                }
                c == 'a' -> queue.addLast(Pulse(MouthShape.WIDE_AH, 0.90f))
                c == 'o' || c == 'u' -> queue.addLast(Pulse(MouthShape.ROUND_OH, 0.78f))
                c == 'e' || c == 'i' || c == 'y' -> queue.addLast(Pulse(MouthShape.NARROW_EE, 0.62f))
                c.isLetter() -> {
                    if (queue.peekLast()?.shape != MouthShape.SLIGHT_OPEN) {
                        queue.addLast(Pulse(MouthShape.SLIGHT_OPEN, 0.36f))
                    }
                }
                c == ' ' -> {
                    if (queue.isNotEmpty() && queue.peekLast()?.shape != MouthShape.CLOSED) {
                        queue.addLast(Pulse(MouthShape.CLOSED, 0.12f))
                    }
                }
            }
            i++
        }
    }

    companion object {
        /** ~18 Hz viseme update rate (between 15-20 Hz). */
        const val CADENCE_STEP_SECONDS = 0.055f
        private const val MAX_QUEUED_PULSES = 90
    }
}

/**
 * Lightweight 60 FPS animated leader portrait for Diplomacy chat (<0.1% CPU).
 * Supports three automatic tiers:
 * 1. Full layered same-canvas PNG packs (`leader-portraits/<Leader>/base.png` + `eyes_blink.png` + `mouth_*.png`).
 * 2. Single-image face packs (`leader-portraits/<Leader>/base.png` or `base.jpg` + optional `face.json`),
 *    automatically animating natural eyelid blinks and moving lips over the leader's actual face.
 * 3. Graceful emblem fallback for civs without a face portrait installed.
 */
internal class LeaderPortraitActor(
    private val civ: Civilization,
    portraitSize: Float = DEFAULT_PORTRAIT_SIZE,
    private val animationsEnabled: () -> Boolean = { true }
) : WidgetGroup(), SpeechActivityDriver {

    private val cadence = SpeechCadenceController()
    private val leaderName = civ.nation.leaderName.ifEmpty { civ.civName }
    private val civName = civ.civName

    private var mood: LeaderMoodState = LeaderMoodState.NEUTRAL
    private var elapsedSeconds = 0f
    private var nextBlinkAt = Random.nextFloat() * 2f + 3f
    private var blinkRemaining = 0f
    private var currentBreathOffsetY = 0f

    // Dynamically loaded textures owned by this actor (disposed cleanly on exit)
    private val ownedTextures = mutableListOf<Texture>()

    // Layered or loose-disk face portrait assets
    private var baseLayer: Image? = null
    private var eyesOpenLayer: Image? = null
    private var eyesBlinkLayer: Image? = null
    private val mouthLayers = mutableMapOf<MouthShape, Image>()
    private val moodLayers = mutableMapOf<LeaderMoodState, Image>()
    private var faceConfig: FaceLandmarkConfig = FaceLandmarkConfig()

    val hasFacePortrait: Boolean
    private val hasExplicitMouthLayers: Boolean
    private val hasExplicitBlinkLayer: Boolean
    private var isPixelArtSingleLayer: Boolean = false

    private val activePortraitSize: Float
    private val ringPadding: Float
    private val totalSize: Float
    private val fallbackEmblem: Actor?

    init {
        val allowCustomArt = com.unciv.logic.negotiation.LlmSettings.customLeaderArtworkEnabled()
        val loadedFromDisk = if (allowCustomArt) tryLoadFromDisk() else false
        val loadedFromInternal = if (allowCustomArt && !loadedFromDisk) tryLoadFromInternalAssets() else false
        val loadedFromAtlas = if (allowCustomArt && !loadedFromDisk && !loadedFromInternal) tryLoadFromAtlas() else false
        hasFacePortrait = loadedFromDisk || loadedFromInternal || loadedFromAtlas
        hasExplicitMouthLayers = mouthLayers.isNotEmpty()
        hasExplicitBlinkLayer = eyesBlinkLayer != null

        activePortraitSize = if (hasFacePortrait) FACE_PORTRAIT_SIZE.coerceAtLeast(portraitSize) else portraitSize
        ringPadding = if (hasFacePortrait) 5f else 10f
        totalSize = activePortraitSize + ringPadding * 2f

        if (hasFacePortrait) {
            fallbackEmblem = null
            baseLayer?.let { it.setSize(activePortraitSize, activePortraitSize); this@LeaderPortraitActor.addActor(it) }
            eyesOpenLayer?.let { it.setSize(activePortraitSize, activePortraitSize); this@LeaderPortraitActor.addActor(it) }
            eyesBlinkLayer?.let { it.setSize(activePortraitSize, activePortraitSize); it.isVisible = false; this@LeaderPortraitActor.addActor(it) }
            mouthLayers.values.forEach { it.setSize(activePortraitSize, activePortraitSize); it.isVisible = false; this@LeaderPortraitActor.addActor(it) }
            moodLayers.values.forEach { it.setSize(activePortraitSize, activePortraitSize); it.isVisible = false; this@LeaderPortraitActor.addActor(it) }
            positionLayeredActors(0f)
        } else {
            val emblem = ImageGetter.getNationPortrait(civ.nation, activePortraitSize)
            emblem.setPosition(ringPadding, ringPadding)
            this@LeaderPortraitActor.addActor(emblem)
            fallbackEmblem = emblem
        }
        setSize(totalSize, totalSize)
    }

    override fun getPrefWidth(): Float = totalSize
    override fun getPrefHeight(): Float = totalSize

    private var inSetStage = false

    override fun setStage(newStage: com.badlogic.gdx.scenes.scene2d.Stage?) {
        if (inSetStage || stage === newStage) return
        inSetStage = true
        try {
            super.setStage(newStage)
        } finally {
            inSetStage = false
        }
    }

    fun setMood(newMood: LeaderMoodState) {
        mood = newMood
        if (hasFacePortrait) {
            for ((state, img) in moodLayers) {
                img.isVisible = (state == mood)
            }
        }
    }

    private var disposed = false

    fun dispose() {
        if (disposed) return
        disposed = true
        ownedTextures.forEach { runCatching { it.dispose() } }
        ownedTextures.clear()
    }

    override fun onAudioAmplitude(rms: Float, visemeHint: MouthShape?) = cadence.onAudioAmplitude(rms, visemeHint)
    override fun onTokenChunk(chunk: String) = cadence.onTokenChunk(chunk)
    override fun onFullUtterance(text: String) = cadence.onFullUtterance(text)
    override fun stopSpeaking() = cadence.stopSpeaking()

    fun setTtsAudioPriority(active: Boolean) {
        cadence.ttsAudioPriorityActive = active
        if (active) cadence.stopSpeaking()
    }

    override val currentMouthShape: MouthShape get() = cadence.currentMouthShape
    override val currentAmplitude: Float get() = cadence.currentAmplitude
    override val isSpeaking: Boolean get() = cadence.isSpeaking

    override fun act(delta: Float) {
        super.act(delta)
        if (!animationsEnabled()) {
            cadence.stopSpeaking()
            currentBreathOffsetY = 0f
            if (hasFacePortrait) positionLayeredActors(0f)
            return
        }
        elapsedSeconds += delta
        cadence.update(delta)

        if (hasFacePortrait) {
            // Subtle idle breathing (~4.0s cycle, +-1.1px)
            currentBreathOffsetY = sin(elapsedSeconds * (2.0 * PI / 4.0)).toFloat() * 1.1f
            positionLayeredActors(currentBreathOffsetY)

            // Natural blink every 3-5 seconds
            if (blinkRemaining > 0f) {
                blinkRemaining = (blinkRemaining - delta).coerceAtLeast(0f)
            } else if (elapsedSeconds >= nextBlinkAt) {
                blinkRemaining = 0.13f
                nextBlinkAt = elapsedSeconds + 3f + Random.nextFloat() * 2f
            }
            val blinking = blinkRemaining > 0f
            eyesOpenLayer?.isVisible = !blinking
            eyesBlinkLayer?.isVisible = blinking

            if (hasExplicitMouthLayers) {
                val activeMouth = cadence.currentMouthShape
                for ((shape, img) in mouthLayers) {
                    img.isVisible = (shape == activeMouth)
                }
            }
        }
    }

    override fun draw(batch: Batch, parentAlpha: Float) {
        val desktopFrame = if (animationsEnabled()) {
            PlatformPortraitMedia.desktopProvider?.frameFor(
                civName = civName,
                leaderName = leaderName,
                mood = mood,
                speaking = cadence.isSpeaking,
                elapsedSeconds = elapsedSeconds
            )
        } else null

        if (desktopFrame != null) {
            batch.setColor(1f, 1f, 1f, color.a * parentAlpha)
            batch.draw(desktopFrame, x + ringPadding, y + ringPadding, activePortraitSize, activePortraitSize)
        } else {
            super.draw(batch, parentAlpha)
        }

        if (hasFacePortrait && animationsEnabled()) {
            if (!isPixelArtSingleLayer && !hasExplicitBlinkLayer && blinkRemaining > 0f) {
                drawProceduralBlink(batch, parentAlpha)
            }
            if (!isPixelArtSingleLayer && !hasExplicitMouthLayers && cadence.currentMouthShape != MouthShape.CLOSED) {
                drawProceduralMouth(batch, parentAlpha)
            }
            drawMoodFrameBorder(batch, parentAlpha)
        } else if (!hasFacePortrait && animationsEnabled()) {
            drawSpeechRing(batch, parentAlpha)
        }
    }

    /** Draws clean skin-toned upper-eyelid blink curtains directly over the face's eyes. */
    private fun drawProceduralBlink(batch: Batch, parentAlpha: Float) {
        val circle = softCircleRegion() ?: return
        val skin = parseHexColor(faceConfig.skinHex, Color(0.87f, 0.70f, 0.56f, 1f))
        val prevColor = batch.color.cpy()

        val px = x + ringPadding
        val py = y + ringPadding + currentBreathOffsetY
        val ew = faceConfig.eyeWidth * activePortraitSize
        val eh = faceConfig.eyeHeight * activePortraitSize

        fun drawLid(nx: Float, ny: Float) {
            val cx = px + nx * activePortraitSize
            val cy = py + (1f - ny) * activePortraitSize
            batch.setColor(skin.r, skin.g, skin.b, 0.94f * color.a * parentAlpha)
            batch.draw(circle, cx - ew * 0.52f, cy - eh * 0.55f, ew * 1.04f, eh * 1.10f)
            // Subtle lash crease
            batch.setColor(skin.r * 0.42f, skin.g * 0.36f, skin.b * 0.32f, 0.75f * color.a * parentAlpha)
            batch.draw(circle, cx - ew * 0.48f, cy - eh * 0.18f, ew * 0.96f, eh * 0.28f)
        }

        drawLid(faceConfig.leftEyeX, faceConfig.leftEyeY)
        drawLid(faceConfig.rightEyeX, faceConfig.rightEyeY)
        batch.color = prevColor
    }

    /**
     * Draws a natural, painterly animated mouth directly over the face's mouth landmark
     * when a leader pack only provides a single `base.png`/`base.jpg` + `face.json`.
     */
    private fun drawProceduralMouth(batch: Batch, parentAlpha: Float) {
        val circle = softCircleRegion() ?: return
        val lip = parseHexColor(faceConfig.lipHex, Color(0.72f, 0.43f, 0.35f, 1f))
        val prevColor = batch.color.cpy()

        val px = x + ringPadding
        val py = y + ringPadding + currentBreathOffsetY
        val cx = px + faceConfig.mouthX * activePortraitSize
        val cy = py + (1f - faceConfig.mouthY) * activePortraitSize
        val baseW = faceConfig.mouthWidth * activePortraitSize
        val baseH = faceConfig.mouthHeight * activePortraitSize
        val ampBoost = 0.85f + cadence.currentAmplitude * 0.30f

        val (wScale, hScale, showTeeth) = when (cadence.currentMouthShape) {
            MouthShape.CLOSED -> Triple(0f, 0f, false)
            MouthShape.SLIGHT_OPEN -> Triple(0.78f, 0.48f * ampBoost, false)
            MouthShape.NARROW_EE -> Triple(1.06f, 0.58f * ampBoost, true)
            MouthShape.ROUND_OH -> Triple(0.62f, 0.92f * ampBoost, false)
            MouthShape.WIDE_AH -> Triple(0.95f, 1.05f * ampBoost, true)
        }
        if (wScale <= 0f || hScale <= 0f) return

        val mw = baseW * wScale
        val mh = (baseH * hScale).coerceAtLeast(2.2f)
        val a = color.a * parentAlpha

        // Soft lip border around the opening
        batch.setColor(lip.r * 0.92f, lip.g * 0.88f, lip.b * 0.86f, 0.88f * a)
        batch.draw(circle, cx - mw * 0.60f, cy - mh * 0.68f, mw * 1.20f, mh * 1.25f)

        // Warm dark interior cavity
        batch.setColor(0.18f, 0.08f, 0.08f, 0.94f * a)
        batch.draw(circle, cx - mw * 0.48f, cy - mh * 0.50f, mw * 0.96f, mh * 0.92f)

        // Subtle warm upper-teeth glint for EE / AH shapes
        if (showTeeth && mh >= 3.2f) {
            batch.setColor(0.95f, 0.92f, 0.86f, 0.72f * a)
            batch.draw(circle, cx - mw * 0.34f, cy + mh * 0.06f, mw * 0.68f, mh * 0.28f)
        }

        // Subtle lower-lip highlight shifting down with jaw drop
        batch.setColor(
            (lip.r * 1.12f).coerceAtMost(1f),
            (lip.g * 1.08f).coerceAtMost(1f),
            (lip.b * 1.05f).coerceAtMost(1f),
            0.85f * a
        )
        batch.draw(circle, cx - mw * 0.44f, cy - mh * 0.78f, mw * 0.88f, mh * 0.34f)
        batch.color = prevColor
    }

    /** Crisp mood-tinted frame around real illustrated portraits (replaces busy yellow bars). */
    private fun drawMoodFrameBorder(batch: Batch, parentAlpha: Float) {
        val pixel = whitePixelRegion() ?: return
        val accent = moodAccentColor(mood)
        val amp = cadence.currentAmplitude
        val alpha = (0.55f + amp * 0.40f).coerceIn(0.45f, 0.95f) * color.a * parentAlpha
        val thickness = if (cadence.isSpeaking) 2.8f else 2.0f

        val prevColor = batch.color.cpy()
        batch.setColor(accent.r, accent.g, accent.b, alpha)
        val fx = x + ringPadding - thickness
        val fy = y + ringPadding - thickness
        val fw = activePortraitSize + thickness * 2f
        val fh = activePortraitSize + thickness * 2f
        batch.draw(pixel, fx, fy + fh - thickness, fw, thickness) // top
        batch.draw(pixel, fx, fy, fw, thickness) // bottom
        batch.draw(pixel, fx, fy, thickness, fh) // left
        batch.draw(pixel, fx + fw - thickness, fy, thickness, fh) // right
        batch.color = prevColor
    }

    private fun drawSpeechRing(batch: Batch, parentAlpha: Float) {
        val pixel = whitePixelRegion() ?: return
        val accent = moodAccentColor(mood)
        val cx = x + totalSize * 0.5f
        val cy = y + totalSize * 0.5f
        val baseRadius = activePortraitSize * 0.5f + 3f
        val amp = cadence.currentAmplitude
        val idlePulse = 0.12f + 0.06f * sin(elapsedSeconds * 2.2f)
        val segments = 16

        val prevColor = batch.color.cpy()
        for (i in 0 until segments) {
            val angleRad = (i.toFloat() / segments) * (2f * PI.toFloat())
            val wave = sin(elapsedSeconds * 11f + i * 0.9f) * 0.5f + 0.5f
            val barHeight = 2.5f + (amp * 6.5f * (0.45f + 0.55f * wave)) + (if (amp < 0.05f) idlePulse * 3f else 0f)
            val barWidth = 3.2f
            val alpha = (0.35f + amp * 0.60f).coerceIn(0.25f, 0.95f) * color.a * parentAlpha

            val rx = cx + cos(angleRad) * (baseRadius + barHeight * 0.5f)
            val ry = cy + sin(angleRad) * (baseRadius + barHeight * 0.5f)
            val deg = angleRad * (180f / PI.toFloat()) - 90f

            batch.setColor(accent.r, accent.g, accent.b, alpha)
            batch.draw(
                pixel,
                rx - barWidth * 0.5f,
                ry - barHeight * 0.5f,
                barWidth * 0.5f,
                barHeight * 0.5f,
                barWidth,
                barHeight,
                1f,
                1f,
                deg
            )
        }
        batch.color = prevColor
    }

    private fun positionLayeredActors(breathOffsetY: Float) {
        val px = ringPadding
        val py = ringPadding + breathOffsetY
        baseLayer?.setPosition(px, py)
        eyesOpenLayer?.setPosition(px, py)
        eyesBlinkLayer?.setPosition(px, py)
        mouthLayers.values.forEach { it.setPosition(px, py) }
        moodLayers.values.forEach { it.setPosition(px, py) }
    }

    private fun tryLoadFromDisk(): Boolean {
        val dir = LeaderPortraitPack.findLeaderDirectory(leaderName, civName)
        if (dir != null) {
            val baseFile = LeaderPortraitPack.findBaseFile(dir) ?: return false
            baseLayer = loadDiskImage(baseFile) ?: return false
            faceConfig = LeaderPortraitPack.loadFaceConfig(dir)

            eyesOpenLayer = LeaderPortraitPack.findLayerFile(dir, "eyes_open")?.let { loadDiskImage(it) }
            eyesBlinkLayer = LeaderPortraitPack.findLayerFile(dir, "eyes_blink")?.let { loadDiskImage(it) }
            LeaderPortraitPack.findLayerFile(dir, "mouth_closed")?.let { loadDiskImage(it)?.let { img -> mouthLayers[MouthShape.CLOSED] = img } }
            LeaderPortraitPack.findLayerFile(dir, "mouth_slight")?.let { loadDiskImage(it)?.let { img -> mouthLayers[MouthShape.SLIGHT_OPEN] = img } }
            LeaderPortraitPack.findLayerFile(dir, "mouth_ah")?.let { loadDiskImage(it)?.let { img -> mouthLayers[MouthShape.WIDE_AH] = img } }
            LeaderPortraitPack.findLayerFile(dir, "mouth_oh")?.let { loadDiskImage(it)?.let { img -> mouthLayers[MouthShape.ROUND_OH] = img } }
            LeaderPortraitPack.findLayerFile(dir, "mouth_ee")?.let { loadDiskImage(it)?.let { img -> mouthLayers[MouthShape.NARROW_EE] = img } }
            LeaderPortraitPack.findLayerFile(dir, "expr_pleased")?.let { loadDiskImage(it)?.let { img -> moodLayers[LeaderMoodState.PLEASED] = img } }
            LeaderPortraitPack.findLayerFile(dir, "expr_stern")?.let { loadDiskImage(it)?.let { img -> moodLayers[LeaderMoodState.STERN] = img } }
            LeaderPortraitPack.findLayerFile(dir, "expr_sceptical")?.let { loadDiskImage(it)?.let { img -> moodLayers[LeaderMoodState.SCEPTICAL] = img } }
            LeaderPortraitPack.findLayerFile(dir, "expr_furious")?.let { loadDiskImage(it)?.let { img -> moodLayers[LeaderMoodState.FURIOUS] = img } }
            val tex = ownedTextures.firstOrNull()
            isPixelArtSingleLayer = tex != null && tex.width <= 128 && tex.height <= 128 &&
                eyesBlinkLayer == null && mouthLayers.isEmpty() && !LeaderPortraitPack.hasCustomFaceConfig(dir)
            return true
        }

        val flatFile = LeaderPortraitPack.findFlatLeaderFile(leaderName, civName) ?: return false
        baseLayer = loadDiskImage(flatFile) ?: return false
        val tex = ownedTextures.firstOrNull()
        isPixelArtSingleLayer = tex != null && tex.width <= 128 && tex.height <= 128
        return true
    }

    /** Loads portraits bundled inside APK `assets/leader-portraits/` or Desktop JAR resources. */
    private fun tryLoadFromInternalAssets(): Boolean {
        val filesApi = try { Gdx.files } catch (_: Throwable) { null } ?: return false

        // 1. Check build-generated index.txt for flat or nested filenames
        val indexHandle = filesApi.internal("leader-portraits/index.txt")
        if (indexHandle.exists()) {
            val entries = runCatching { indexHandle.readString("UTF-8").lines() }
                .getOrDefault(emptyList())
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
            val matchedEntry = entries.firstOrNull { relPath ->
                val fileName = relPath.substringAfterLast('/')
                val stem = fileName.substringBeforeLast('.')
                LeaderPortraitPack.matchesNameStem(stem, leaderName, civName)
            }
            if (matchedEntry != null) {
                val handle = filesApi.internal("leader-portraits/$matchedEntry")
                if (handle.exists()) {
                    baseLayer = loadHandleImage(handle) ?: return false
                    val tex = ownedTextures.firstOrNull()
                    isPixelArtSingleLayer = tex != null && tex.width <= 128 && tex.height <= 128
                    return true
                }
            }
        }

        // 2. Fallback direct probe for standard internal paths
        val cleanLeader = leaderName.replace(" ", "")
        val cleanCiv = civName.replace(" ", "")
        val directPaths = listOf(
            "leader-portraits/$leaderName/base.png",
            "leader-portraits/$civName/base.png",
            "leader-portraits/$leaderName.png",
            "leader-portraits/$cleanLeader$cleanCiv.png",
            "leader-portraits/$cleanLeader.png"
        ).distinct()
        for (path in directPaths) {
            val handle = filesApi.internal(path)
            if (handle.exists()) {
                baseLayer = loadHandleImage(handle) ?: continue
                val tex = ownedTextures.firstOrNull()
                isPixelArtSingleLayer = tex != null && tex.width <= 128 && tex.height <= 128
                return true
            }
        }
        return false
    }

    private fun loadDiskImage(file: File): Image? = try {
        val handle = Gdx.files?.absolute(file.absolutePath) ?: FileHandle(file)
        loadHandleImage(handle)
    } catch (_: Throwable) {
        null
    }

    private fun loadHandleImage(handle: FileHandle): Image? = try {
        val texture = Texture(handle).apply {
            val filter = if (width <= 128 && height <= 128) {
                Texture.TextureFilter.Nearest
            } else {
                Texture.TextureFilter.Linear
            }
            setFilter(filter, filter)
        }
        ownedTextures.add(texture)
        Image(TextureRegion(texture))
    } catch (_: Throwable) {
        null
    }

    private fun tryLoadFromAtlas(): Boolean {
        val candidates = listOf("LeaderPortraits/$leaderName", "LeaderPortraits/$civName")
        val prefix = candidates.firstOrNull { ImageGetter.imageExists("$it/base") } ?: return false
        baseLayer = ImageGetter.getImage("$prefix/base")
        eyesOpenLayer = loadAtlasOptional("$prefix/eyes_open")
        eyesBlinkLayer = loadAtlasOptional("$prefix/eyes_blink")
        loadAtlasOptional("$prefix/mouth_closed")?.let { mouthLayers[MouthShape.CLOSED] = it }
        loadAtlasOptional("$prefix/mouth_slight")?.let { mouthLayers[MouthShape.SLIGHT_OPEN] = it }
        loadAtlasOptional("$prefix/mouth_ah")?.let { mouthLayers[MouthShape.WIDE_AH] = it }
        loadAtlasOptional("$prefix/mouth_oh")?.let { mouthLayers[MouthShape.ROUND_OH] = it }
        loadAtlasOptional("$prefix/mouth_ee")?.let { mouthLayers[MouthShape.NARROW_EE] = it }
        loadAtlasOptional("$prefix/expr_pleased")?.let { moodLayers[LeaderMoodState.PLEASED] = it }
        loadAtlasOptional("$prefix/expr_stern")?.let { moodLayers[LeaderMoodState.STERN] = it }
        loadAtlasOptional("$prefix/expr_sceptical")?.let { moodLayers[LeaderMoodState.SCEPTICAL] = it }
        loadAtlasOptional("$prefix/expr_furious")?.let { moodLayers[LeaderMoodState.FURIOUS] = it }
        return true
    }

    private fun loadAtlasOptional(path: String): Image? {
        if (!ImageGetter.imageExists(path)) return null
        return ImageGetter.getImage(path)
    }

    private fun parseHexColor(hex: String, fallback: Color): Color = try {
        Color.valueOf(hex.removePrefix("#"))
    } catch (_: Throwable) {
        fallback
    }

    private fun moodAccentColor(state: LeaderMoodState): Color = when (state) {
        LeaderMoodState.PLEASED -> Color(0.95f, 0.85f, 0.35f, 1f)   // Warm gold
        LeaderMoodState.NEUTRAL -> Color(0.85f, 0.72f, 0.32f, 1f)   // Classic gold
        LeaderMoodState.STERN -> Color(0.95f, 0.55f, 0.25f, 1f)     // Amber-orange
        LeaderMoodState.SCEPTICAL -> Color(0.45f, 0.80f, 0.95f, 1f) // Cool cyan
        LeaderMoodState.FURIOUS -> Color(0.95f, 0.28f, 0.25f, 1f)   // Crimson
    }

    companion object {
        const val DEFAULT_PORTRAIT_SIZE = 54f
        const val FACE_PORTRAIT_SIZE = 92f

        @Volatile
        private var cachedWhitePixel: TextureRegion? = null

        @Volatile
        private var cachedSoftCircle: TextureRegion? = null

        private fun whitePixelRegion(): TextureRegion? {
            cachedWhitePixel?.let { return it }
            return try {
                val pixmap = Pixmap(1, 1, Pixmap.Format.RGBA8888).apply {
                    setColor(Color.WHITE)
                    fill()
                }
                val texture = Texture(pixmap)
                pixmap.dispose()
                TextureRegion(texture).also { cachedWhitePixel = it }
            } catch (_: Throwable) {
                null
            }
        }

        /** 32x32 soft-feathered white circle for smooth anti-aliased procedural mouth & eyelids. */
        private fun softCircleRegion(): TextureRegion? {
            cachedSoftCircle?.let { return it }
            return try {
                val size = 32
                val half = size * 0.5f
                val pixmap = Pixmap(size, size, Pixmap.Format.RGBA8888)
                for (py in 0 until size) {
                    for (px in 0 until size) {
                        val dx = (px + 0.5f - half) / half
                        val dy = (py + 0.5f - half) / half
                        val dist = kotlin.math.sqrt(dx * dx + dy * dy)
                        val alpha = ((1f - dist) / 0.28f).coerceIn(0f, 1f)
                        if (alpha > 0f) {
                            pixmap.setColor(1f, 1f, 1f, alpha)
                            pixmap.drawPixel(px, py)
                        }
                    }
                }
                val texture = Texture(pixmap).apply {
                    setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear)
                }
                pixmap.dispose()
                TextureRegion(texture).also { cachedSoftCircle = it }
            } catch (_: Throwable) {
                null
            }
        }
    }
}
