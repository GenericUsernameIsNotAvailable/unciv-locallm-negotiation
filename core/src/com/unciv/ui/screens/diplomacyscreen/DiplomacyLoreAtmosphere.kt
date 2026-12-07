package com.unciv.ui.screens.diplomacyscreen

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.files.FileHandle
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.TextureRegion
import com.badlogic.gdx.scenes.scene2d.utils.Drawable
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable
import com.unciv.logic.civilization.Civilization
import com.unciv.logic.civilization.diplomacy.DiplomacyFlags
import com.unciv.logic.civilization.diplomacy.DiplomacyManager
import com.unciv.logic.civilization.diplomacy.DiplomaticStatus
import com.unciv.logic.civilization.diplomacy.RelationshipLevel
import com.unciv.logic.negotiation.LlmSettings
import com.unciv.logic.negotiation.PlatformLlm
import com.unciv.ui.screens.basescreen.BaseScreen
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/** Broad emotional/diplomatic lighting state driving backdrop palettes and lore scene narration. */
enum class DiplomacySceneMood(val label: String, val accentColor: Color) {
    WAR("At War", Color(0.95f, 0.30f, 0.24f, 1f)),
    HOSTILE("Hostile", Color(0.92f, 0.48f, 0.24f, 1f)),
    NEUTRAL("Guarded Peace", Color(0.84f, 0.74f, 0.44f, 1f)),
    FRIENDLY("Cordial", Color(0.55f, 0.86f, 0.56f, 1f)),
    ALLIED("Allied Pact", Color(0.52f, 0.80f, 0.96f, 1f))
}

/**
 * Generates concise, grounded narrative scene lines from live game state:
 * civilisation architecture, era, war/peace status, relationship level, and active treaties.
 */
object DiplomacyLoreWriter {
    private val cleanRx = Regex("[^a-z0-9]")

    private val CIV_SETTINGS: Map<String, Pair<String, String>> = mapOf(
        "rome" to ("the colonnaded marble forum" to "beneath crimson senatorial standards"),
        "england" to ("an oak-panelled Tudor council chamber" to "lit by tallow candles and leaded glass"),
        "sweden" to ("a vaulted Nordic stone hall" to "draped in blue and gold royal banners"),
        "thehuns" to ("a smoke-wreathed steppe war pavilion" to "ringed by tethered horses and iron braziers"),
        "japan" to ("a cedar-screened castle audience room" to "under softly glowing paper lanterns"),
        "spain" to ("a sunlit limestone courtyard" to "framed by carved arches and royal tapestries"),
        "egypt" to ("a sandstone temple colonnade" to "washed in warm desert sunlight and incense"),
        "china" to ("a vermilion imperial palace hall" to "lined with jade screens and silk lanterns"),
        "france" to ("a gilded neoclassical state gallery" to "hung with campaign maps and tricolour standards"),
        "germany" to ("a dark timber chancellery study" to "lined with brass instruments and military charts"),
        "greece" to ("an open-air Aegean marble stoa" to "overlooking sunlit hills and bronze statues"),
        "russia" to ("a grand gilded winter palace salon" to "warmed by hearthfire against the frost"),
        "arabia" to ("a tiled courtyard of arches and fountains" to "scented with cedar and desert spice"),
        "america" to ("a sunlit timber and brick assembly room" to "lined with charters and coastal maps"),
        "india" to ("a serene stone verandah" to "shaded by woven cloth and quiet gardens"),
        "theottomans" to ("a domed silk-draped divan chamber" to "gleaming with brass lamps and painted tiles"),
        "korea" to ("a timber pavilion of scrolls and screens" to "arranged with astronomical charts"),
        "iroquois" to ("a cedar longhouse council fire" to "fringed with wampum belts and pine boughs"),
        "persia" to ("a carved sandstone audience terrace" to "flanked by reliefs and gilded braziers"),
        "polynesia" to ("a sea-breeze council pavilion" to "overlooking volcanic shores and outriggers"),
        "siam" to ("a gilded temple pavilion" to "adorned with carved spires and lotus banners"),
        "songhai" to ("an earthen citadel courtyard" to "beneath banners of gold and desert ochre"),
        "mongolia" to ("a vast felt imperial ger" to "surrounded by wind-swept steppe standards"),
        "aztecs" to ("a terraced stone temple plaza" to "lit by copal smoke and obsidian braziers"),
        "inca" to ("a high Andean stonework hall" to "wrapped in mountain mist and woven gold"),
        "denmark" to ("a fire-lit timber mead hall" to "hung with painted shields and iron spears"),
        "thenetherlands" to ("a canal-side merchant council room" to "filled with sea charts and spice ledgers"),
        "austria" to ("a mirrored baroque court salon" to "lit by crystal chandeliers and gilded panelling"),
        "carthage" to ("a harbour-facing sandstone peristyle" to "draped in Tyrian purple sails and awnings"),
        "byzantium" to ("a gold-mosaic imperial basilica chamber" to "glowing with purple silk and incense"),
        "celts" to ("a mist-shrouded hillfort hearth hall" to "carved with knots and bronze shields"),
        "ethiopia" to ("a highland stone court chamber" to "hung with woven banners and lion emblems"),
        "themaya" to ("a mossy limestone palace terrace" to "carved with glyphs under the jungle canopy")
    )

    fun resolveMood(otherCiv: Civilization, viewingCiv: Civilization, diplomacyManager: DiplomacyManager): DiplomacySceneMood {
        if (viewingCiv.isAtWarWith(otherCiv)) return DiplomacySceneMood.WAR
        if (diplomacyManager.diplomaticStatus == DiplomaticStatus.DefensivePact ||
            diplomacyManager.relationshipLevel() == RelationshipLevel.Ally
        ) {
            return DiplomacySceneMood.ALLIED
        }
        val otherToUs = otherCiv.getDiplomacyManager(viewingCiv)
        val denounced = diplomacyManager.hasFlag(DiplomacyFlags.Denunciation) ||
            otherToUs?.hasFlag(DiplomacyFlags.Denunciation) == true
        if (denounced || otherToUs?.isRelationshipLevelLE(RelationshipLevel.Enemy) == true) {
            return DiplomacySceneMood.HOSTILE
        }
        if (diplomacyManager.hasFlag(DiplomacyFlags.DeclarationOfFriendship) ||
            otherToUs?.relationshipLevel() == RelationshipLevel.Friend ||
            otherToUs?.relationshipLevel() == RelationshipLevel.Favorable
        ) {
            return DiplomacySceneMood.FRIENDLY
        }
        return DiplomacySceneMood.NEUTRAL
    }

    fun eraDescriptor(otherCiv: Civilization): String {
        val eraName = try { otherCiv.getEra().name } catch (_: Throwable) { "Ancient era" }
        val lower = eraName.lowercase(Locale.ROOT)
        return when {
            lower.contains("ancient") -> "Ancient Era"
            lower.contains("classical") -> "Classical Era"
            lower.contains("medieval") -> "Medieval Era"
            lower.contains("renaissance") -> "Renaissance"
            lower.contains("industrial") -> "Industrial Age"
            lower.contains("modern") -> "Modern Era"
            lower.contains("atomic") -> "Atomic Age"
            lower.contains("information") -> "Information Age"
            lower.contains("future") -> "Future Era"
            else -> eraName.replaceFirstChar { it.uppercase(Locale.ROOT) }
        }
    }

    fun describeScene(
        otherCiv: Civilization,
        viewingCiv: Civilization,
        diplomacyManager: DiplomacyManager,
        audienceEnded: Boolean
    ): String {
        val mood = resolveMood(otherCiv, viewingCiv, diplomacyManager)
        val leader = otherCiv.nation.leaderName.ifEmpty { otherCiv.civName }
        val capital = otherCiv.getCapital()?.name ?: otherCiv.civName
        val key = cleanRx.replace(otherCiv.civName.lowercase(Locale.ROOT), "")
        val (place, detail) = CIV_SETTINGS[key] ?: defaultSettingForEra(otherCiv)

        val opening = when (mood) {
            DiplomacySceneMood.WAR ->
                "Embers and urgent war dispatches hang over $place of $capital."
            DiplomacySceneMood.HOSTILE ->
                "Armed guards line $place of $capital, $detail."
            DiplomacySceneMood.ALLIED ->
                "Allied banners fly beside $place of $capital, $detail."
            DiplomacySceneMood.FRIENDLY ->
                "Warm hospitality fills $place of $capital, $detail."
            DiplomacySceneMood.NEUTRAL ->
                "Envoys gather inside $place of $capital, $detail."
        }

        val action = when {
            audienceEnded ->
                "$leader turns away from your delegation — the court will hear no more until the next turn."
            mood == DiplomacySceneMood.WAR ->
                "$leader weighs whether blood or parchment will settle this conflict."
            mood == DiplomacySceneMood.HOSTILE ->
                "$leader watches your envoys with cold suspicion and little patience."
            mood == DiplomacySceneMood.ALLIED ->
                "$leader welcomes your delegation as trusted partners of the realm."
            mood == DiplomacySceneMood.FRIENDLY ->
                "$leader receives your envoys warmly, open to counsel and trade."
            else ->
                "$leader studies your delegation carefully, awaiting your terms."
        }
        return "$opening $action"
    }

    private fun defaultSettingForEra(otherCiv: Civilization): Pair<String, String> {
        val eraNum = try { otherCiv.getEraNumber() } catch (_: Throwable) { 0 }
        return when {
            eraNum <= 1 -> "the stone council court" to "lit by bronze braziers and woven banners"
            eraNum <= 3 -> "the grand diplomatic hall" to "lined with gilded tapestries and parchment maps"
            eraNum <= 5 -> "the state foreign ministry" to "panelled in dark oak and lined with strategic charts"
            else -> "the high diplomatic summit chamber" to "framed by glass and glowing world maps"
        }
    }
}

/**
 * Resolves optional pixel-art or illustrated scene backdrops from `diplomacy-scenes/`
 * (supporting both external disk overrides and APK-bundled `assets/diplomacy-scenes/`).
 *
 * Lookup priority:
 * 1. `<CivName>_war.png` or `<LeaderName>_war.png` (when at war)
 * 2. `<CivName>.png` or `<LeaderName>.png`
 * 3. `era_<era>_war.png` (when at war) or `era_<era>.png` (e.g. `era_medieval.png`)
 * 4. `war.png` (when at war) or `default.png`
 */
object DiplomacySceneLoader {
    private val cleanRx = Regex("[^a-z0-9]")
    private val imageExts = setOf("png", "jpg", "jpeg")

    private val cultureFamilies = mapOf(
        // European
        "england" to "european", "france" to "european", "germany" to "european",
        "austria" to "european", "sweden" to "european", "russia" to "european",
        "america" to "european", "netherlands" to "european", "spain" to "european",
        "poland" to "european", "portugal" to "european", "brazil" to "european",
        "venice" to "european",
        // Mediterranean
        "rome" to "mediterranean", "greece" to "mediterranean",
        "byzantium" to "mediterranean", "carthage" to "mediterranean",
        // Middle Eastern / African
        "egypt" to "mena", "arabia" to "mena", "persia" to "mena",
        "babylon" to "mena", "ottoman" to "mena", "ottomans" to "mena",
        "ethiopia" to "mena", "songhai" to "mena", "assyria" to "mena",
        "morocco" to "mena", "zulu" to "mena",
        // East & South Asian
        "china" to "eastasian", "japan" to "eastasian", "korea" to "eastasian",
        "siam" to "eastasian", "india" to "eastasian", "indonesia" to "eastasian",
        // Indigenous / Mesoamerican / Northern Timber
        "aztec" to "indigenous", "aztecs" to "indigenous", "maya" to "indigenous",
        "inca" to "indigenous", "iroquois" to "indigenous", "polynesia" to "indigenous",
        "celts" to "indigenous", "denmark" to "indigenous", "shoshone" to "indigenous",
        // Steppe / Nomadic
        "mongolia" to "nomadic", "huns" to "nomadic"
    )

    fun resolveScenesDirectory(): File {
        val baseDir = PlatformLlm.resolveModelsDirectory().parentFile ?: PlatformLlm.resolveModelsDirectory()
        return File(baseDir, "diplomacy-scenes")
    }

    private fun resolveEpoch(eraKey: String): String = when {
        eraKey.contains("ancient") || eraKey.contains("classical") ||
            eraKey.contains("prehistoric") || eraKey.contains("bronze") || eraKey.contains("iron") -> "early"
        eraKey.contains("medieval") || eraKey.contains("renaissance") ||
            eraKey.contains("enlightenment") -> "mid"
        eraKey.contains("industrial") || eraKey.contains("modern") ||
            eraKey.contains("victorian") -> "late"
        eraKey.contains("atomic") || eraKey.contains("information") ||
            eraKey.contains("future") || eraKey.contains("digital") || eraKey.contains("space") -> "future"
        else -> "early"
    }

    private fun resolveCultureFamily(civKey: String): String? {
        cultureFamilies[civKey]?.let { return it }
        val trimmed = civKey.removePrefix("the")
        return cultureFamilies[trimmed]
    }

    fun findSceneHandle(otherCiv: Civilization, isAtWar: Boolean): FileHandle? {
        if (!LlmSettings.customLeaderArtworkEnabled()) return null
        val civKey = normalize(otherCiv.civName)
        val leaderKey = normalize(otherCiv.nation.leaderName)
        val eraKey = normalize(
            try { otherCiv.getEra().name.substringBefore(" ") } catch (_: Throwable) { "ancient" }
        )
        val epoch = resolveEpoch(eraKey)
        val culture = resolveCultureFamily(civKey)

        val candidateKeys = buildList {
            if (isAtWar) {
                if (civKey.isNotEmpty()) {
                    add("${civKey}${epoch}war")
                    add("${civKey}war")
                }
                if (leaderKey.isNotEmpty()) add("${leaderKey}war")
                add("war$epoch")
                if (eraKey.isNotEmpty()) add("era${eraKey}war")
                add("war")
            }
            if (civKey.isNotEmpty()) {
                add("${civKey}$epoch")
                add(civKey)
            }
            if (leaderKey.isNotEmpty()) add(leaderKey)
            if (culture != null) add("${culture}$epoch")
            if (eraKey.isNotEmpty()) add("era$eraKey")
            add("era$epoch")
            add("default")
        }.distinct()

        // 1. Check external disk directories
        val roots = listOf(resolveScenesDirectory(), File("diplomacy-scenes"), File("../diplomacy-scenes"))
            .filter { it.exists() && it.isDirectory }
            .distinctBy { it.absolutePath }
        for (root in roots) {
            val files = root.listFiles()?.filter { it.isFile && it.extension.lowercase(Locale.ROOT) in imageExts } ?: continue
            for (wanted in candidateKeys) {
                val match = files.firstOrNull { normalize(it.nameWithoutExtension) == wanted }
                if (match != null) {
                    return try { Gdx.files?.absolute(match.absolutePath) } catch (_: Throwable) { null }
                        ?: FileHandle(match)
                }
            }
        }

        // 2. Check bundled APK / Desktop JAR assets via diplomacy-scenes/index.txt
        val filesApi = try { Gdx.files } catch (_: Throwable) { null } ?: return null
        val indexHandle = filesApi.internal("diplomacy-scenes/index.txt")
        if (indexHandle.exists()) {
            val entries = runCatching { indexHandle.readString("UTF-8").lines() }
                .getOrDefault(emptyList())
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
            for (wanted in candidateKeys) {
                val match = entries.firstOrNull { rel ->
                    normalize(rel.substringAfterLast('/').substringBeforeLast('.')) == wanted
                }
                if (match != null) {
                    val h = filesApi.internal("diplomacy-scenes/$match")
                    if (h.exists()) return h
                }
            }
        }
        return null
    }

    private fun normalize(raw: String): String = cleanRx.replace(raw.lowercase(Locale.ROOT), "")
}

/**
 * Aspect-preserving cover drawable that centre-crops outer wings on narrow screens
 * and trims the dark floor first on ultra-wide screens so the upper-centre focal arch stays visible.
 */
private class AspectCoverDrawable(
    private val texture: Texture,
    private val tint: Color
) : com.badlogic.gdx.scenes.scene2d.utils.BaseDrawable() {
    private val region = TextureRegion(texture)

    override fun draw(
        batch: com.badlogic.gdx.graphics.g2d.Batch,
        x: Float,
        y: Float,
        width: Float,
        height: Float
    ) {
        if (width <= 0f || height <= 0f || texture.width <= 0 || texture.height <= 0) return

        val texAspect = texture.width.toFloat() / texture.height.toFloat()
        val targetAspect = width / height

        val u: Float
        val u2: Float
        val vTop: Float
        val vBottom: Float

        if (texAspect > targetAspect) {
            // Narrower than 16:9 (e.g. split pane or mobile portrait): crop left/right wings symmetrically
            val visibleFrac = (targetAspect / texAspect).coerceIn(0.05f, 1f)
            val margin = (1f - visibleFrac) * 0.5f
            u = margin
            u2 = 1f - margin
            vTop = 0f
            vBottom = 1f
        } else {
            // Wider than 16:9: crop vertically, trimming the dark lower floor more than the upper focal arch
            val visibleFrac = (texAspect / targetAspect).coerceIn(0.05f, 1f)
            val excess = 1f - visibleFrac
            u = 0f
            u2 = 1f
            vTop = excess * 0.35f
            vBottom = 1f - excess * 0.65f
        }

        region.setRegion(u, vTop, u2, vBottom)

        val prevPacked = batch.packedColor
        val cur = batch.color
        batch.setColor(cur.r * tint.r, cur.g * tint.g, cur.b * tint.b, cur.a * tint.a)
        batch.draw(region, x, y, width, height)
        batch.packedColor = prevPacked
    }
}

/**
 * Generates cohesive, readable atmospheric backdrops for DiplomacyScreen without requiring external files,
 * and seamlessly blends any custom pixel-art scene found in `diplomacy-scenes/` behind a readable scrim.
 */
object DiplomacyBackdropBuilder {
    data class BackdropResult(
        val drawable: Drawable,
        val ownedTexture: Texture?
    )

    fun createForCiv(
        otherCiv: Civilization,
        mood: DiplomacySceneMood
    ): BackdropResult {
        val outer = otherCiv.nation.getOuterColor().cpy()
        val inner = otherCiv.nation.getInnerColor().cpy()

        // Check for optional custom pixel-art scene in diplomacy-scenes/
        val sceneHandle = DiplomacySceneLoader.findSceneHandle(otherCiv, mood == DiplomacySceneMood.WAR)
        if (sceneHandle != null) {
            try {
                val rawTex = Texture(sceneHandle).apply {
                    val filter = if (width <= 320 && height <= 320) Texture.TextureFilter.Nearest else Texture.TextureFilter.Linear
                    setFilter(filter, filter)
                }
                val scrimTint = when (mood) {
                    DiplomacySceneMood.WAR -> Color(0.68f, 0.46f, 0.44f, 1f)
                    DiplomacySceneMood.HOSTILE -> Color(0.58f, 0.48f, 0.46f, 1f)
                    DiplomacySceneMood.FRIENDLY -> Color(0.62f, 0.60f, 0.54f, 1f)
                    DiplomacySceneMood.ALLIED -> Color(0.56f, 0.60f, 0.68f, 1f)
                    DiplomacySceneMood.NEUTRAL -> Color(0.56f, 0.58f, 0.62f, 1f)
                }
                return BackdropResult(AspectCoverDrawable(rawTex, scrimTint), rawTex)
            } catch (_: Throwable) {
            }
        }

        // Procedural atmospheric chamber gradient tinted by nation colours & diplomatic mood
        val w = 96
        val h = 96
        val pixmap = Pixmap(w, h, Pixmap.Format.RGBA8888)
        try {
            val baseDark = Color(0.06f, 0.08f, 0.14f, 1f)
            val moodGlow = when (mood) {
                DiplomacySceneMood.WAR -> Color(0.42f, 0.11f, 0.09f, 1f)
                DiplomacySceneMood.HOSTILE -> Color(0.32f, 0.14f, 0.11f, 1f)
                DiplomacySceneMood.FRIENDLY -> Color(0.28f, 0.24f, 0.13f, 1f)
                DiplomacySceneMood.ALLIED -> Color(0.14f, 0.24f, 0.36f, 1f)
                DiplomacySceneMood.NEUTRAL -> Color(0.14f, 0.17f, 0.25f, 1f)
            }
            val topTone = baseDark.cpy().lerp(outer, 0.22f).lerp(moodGlow, 0.38f)
            val midTone = baseDark.cpy().lerp(outer, 0.14f).lerp(moodGlow, 0.22f)
            val botTone = Color(0.04f, 0.05f, 0.09f, 1f).lerp(moodGlow, 0.14f)
            val heraldGlow = inner.cpy().lerp(mood.accentColor, 0.55f)

            val pxColor = Color()
            for (y in 0 until h) {
                val ny = y.toFloat() / (h - 1).toFloat()
                for (x in 0 until w) {
                    val nx = x.toFloat() / (w - 1).toFloat()
                    if (ny < 0.45f) {
                        pxColor.set(topTone).lerp(midTone, ny / 0.45f)
                    } else {
                        pxColor.set(midTone).lerp(botTone, (ny - 0.45f) / 0.55f)
                    }
                    val dx = (nx - 0.50f) * 1.15f
                    val dy = (ny - 0.20f) * 1.45f
                    val dist = sqrt(dx * dx + dy * dy)
                    val glowStrength = (1f - (dist / 0.85f)).coerceIn(0f, 1f)
                    if (glowStrength > 0f) {
                        pxColor.lerp(heraldGlow, glowStrength * glowStrength * 0.18f)
                    }
                    val edgeDist = abs(nx - 0.5f)
                    if (edgeDist > 0.42f) {
                        val edgeShade = ((edgeDist - 0.42f) / 0.08f).coerceIn(0f, 1f)
                        pxColor.lerp(Color.BLACK, edgeShade * 0.32f)
                    }
                    if (y == 0) {
                        pxColor.set(mood.accentColor).lerp(Color.BLACK, 0.35f)
                    }
                    pxColor.a = 1f
                    pixmap.setColor(pxColor)
                    pixmap.drawPixel(x, y)
                }
            }
            val tex = Texture(pixmap).apply {
                setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear)
            }
            return BackdropResult(TextureRegionDrawable(TextureRegion(tex)), tex)
        } catch (_: Throwable) {
            return BackdropResult(dispatchCardBackground(mood.accentColor), null)
        } finally {
            pixmap.dispose()
        }
    }
    fun dispatchCardBackground(accent: Color, emphasis: Boolean = false): Drawable {
        val base = if (emphasis) Color(0.11f, 0.13f, 0.20f, 0.90f) else Color(0.08f, 0.10f, 0.16f, 0.86f)
        val tinted = base.cpy().lerp(accent, if (emphasis) 0.14f else 0.08f)
        tinted.a = if (emphasis) 0.92f else 0.88f
        return BaseScreen.skinStrings.getUiBackground("General/Border", tintColor = tinted)
    }
}
