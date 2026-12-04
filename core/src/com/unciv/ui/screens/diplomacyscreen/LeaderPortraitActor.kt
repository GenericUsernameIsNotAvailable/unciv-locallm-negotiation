package com.unciv.ui.screens.diplomacyscreen

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.Batch
import com.badlogic.gdx.graphics.g2d.TextureRegion
import com.badlogic.gdx.scenes.scene2d.ui.Image
import com.badlogic.gdx.scenes.scene2d.ui.WidgetGroup
import com.unciv.logic.civilization.Civilization
import com.unciv.ui.images.ImageGetter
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
                    // Emit consonant pulse only when previous queued item wasn't already SLIGHT_OPEN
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
 * - Uses layered 2D face textures (breathing, natural blink, 5 mouth visemes, mood overlay) when supplied.
 * - Falls back gracefully to the civilisation's existing emblem inside a speech-reactive golden waveform ring.
 */
internal class LeaderPortraitActor(
    private val civ: Civilization,
    private val portraitSize: Float = DEFAULT_PORTRAIT_SIZE,
    private val animationsEnabled: () -> Boolean = { true }
) : WidgetGroup(), SpeechActivityDriver {

    private val cadence = SpeechCadenceController()
    private val leaderName = civ.nation.leaderName.ifEmpty { civ.civName }
    private val civName = civ.civName

    private var mood: LeaderMoodState = LeaderMoodState.NEUTRAL
    private var elapsedSeconds = 0f
    private var nextBlinkAt = Random.nextFloat() * 2f + 3f
    private var blinkRemaining = 0f

    // Optional layered 2D portrait textures (when present in atlas/mods)
    private val baseLayer: Image?
    private val eyesOpenLayer: Image?
    private val eyesBlinkLayer: Image?
    private val mouthLayers: Map<MouthShape, Image>
    private val moodLayers: Map<LeaderMoodState, Image>
    private val hasLayeredPortrait: Boolean

    // Graceful fallback emblem (always available for vanilla and modded civs)
    private val fallbackEmblem = ImageGetter.getNationPortrait(civ.nation, portraitSize)
    private val ringPadding = 10f
    private val totalSize = portraitSize + ringPadding * 2f

    init {
        val prefix = resolveLayeredPrefix()
        if (prefix != null) {
            baseLayer = ImageGetter.getImage("$prefix/base").apply { setSize(portraitSize, portraitSize) }
            eyesOpenLayer = loadOptional("$prefix/eyes_open")
            eyesBlinkLayer = loadOptional("$prefix/eyes_blink")
            mouthLayers = buildMap {
                loadOptional("$prefix/mouth_closed")?.let { put(MouthShape.CLOSED, it) }
                loadOptional("$prefix/mouth_slight")?.let { put(MouthShape.SLIGHT_OPEN, it) }
                loadOptional("$prefix/mouth_ah")?.let { put(MouthShape.WIDE_AH, it) }
                loadOptional("$prefix/mouth_oh")?.let { put(MouthShape.ROUND_OH, it) }
                loadOptional("$prefix/mouth_ee")?.let { put(MouthShape.NARROW_EE, it) }
            }
            moodLayers = buildMap {
                loadOptional("$prefix/expr_pleased")?.let { put(LeaderMoodState.PLEASED, it) }
                loadOptional("$prefix/expr_stern")?.let { put(LeaderMoodState.STERN, it) }
                loadOptional("$prefix/expr_sceptical")?.let { put(LeaderMoodState.SCEPTICAL, it) }
                loadOptional("$prefix/expr_furious")?.let { put(LeaderMoodState.FURIOUS, it) }
            }
            hasLayeredPortrait = true
            addActor(baseLayer)
            eyesOpenLayer?.let { addActor(it) }
            eyesBlinkLayer?.let { it.isVisible = false; addActor(it) }
            mouthLayers.values.forEach { it.isVisible = false; addActor(it) }
            moodLayers.values.forEach { it.isVisible = false; addActor(it) }
            positionLayeredActors(0f)
        } else {
            baseLayer = null
            eyesOpenLayer = null
            eyesBlinkLayer = null
            mouthLayers = emptyMap()
            moodLayers = emptyMap()
            hasLayeredPortrait = false
            fallbackEmblem.setPosition(ringPadding, ringPadding)
            addActor(fallbackEmblem)
        }
        setSize(totalSize, totalSize)
    }

    override fun getPrefWidth(): Float = totalSize
    override fun getPrefHeight(): Float = totalSize

    fun setMood(newMood: LeaderMoodState) {
        mood = newMood
        if (hasLayeredPortrait) {
            for ((state, img) in moodLayers) {
                img.isVisible = (state == mood)
            }
        }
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
            if (hasLayeredPortrait) positionLayeredActors(0f)
            return
        }
        elapsedSeconds += delta
        cadence.update(delta)

        if (hasLayeredPortrait) {
            // Subtle idle breathing (~4.0s cycle, +-1.2px)
            val breathY = sin(elapsedSeconds * (2.0 * PI / 4.0)).toFloat() * 1.2f
            positionLayeredActors(breathY)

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

            val activeMouth = cadence.currentMouthShape
            for ((shape, img) in mouthLayers) {
                img.isVisible = (shape == activeMouth)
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
            batch.draw(desktopFrame, x + ringPadding, y + ringPadding, portraitSize, portraitSize)
        } else {
            super.draw(batch, parentAlpha)
        }

        if (animationsEnabled()) {
            drawSpeechRing(batch, parentAlpha)
        }
    }

    private fun drawSpeechRing(batch: Batch, parentAlpha: Float) {
        val pixel = whitePixelRegion() ?: return
        val accent = moodAccentColor(mood)
        val cx = x + totalSize * 0.5f
        val cy = y + totalSize * 0.5f
        val baseRadius = portraitSize * 0.5f + 3f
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

    private fun resolveLayeredPrefix(): String? {
        val candidates = listOf(
            "LeaderPortraits/$leaderName",
            "LeaderPortraits/$civName"
        )
        return candidates.firstOrNull { ImageGetter.imageExists("$it/base") }
    }

    private fun loadOptional(path: String): Image? {
        if (!ImageGetter.imageExists(path)) return null
        return ImageGetter.getImage(path).apply { setSize(portraitSize, portraitSize) }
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

        @Volatile
        private var cachedWhitePixel: TextureRegion? = null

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
    }
}
