package com.unciv.ui.popups.options

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.scenes.scene2d.ui.Table
import com.unciv.logic.commitments.llm.MobileModelSpec
import com.unciv.logic.negotiation.LlmSettings
import com.unciv.logic.negotiation.ReplyLengthPreset
import com.unciv.logic.commitments.tts.AndroidSystemTtsBackend
import com.unciv.logic.commitments.tts.HttpTtsBackend
import com.unciv.logic.commitments.tts.LeaderVoiceDirector
import com.unciv.logic.commitments.tts.PlatformHardwareProfile
import com.unciv.logic.commitments.tts.TtsBackendType
import com.unciv.logic.commitments.tts.TtsExpressionLevel
import com.unciv.logic.commitments.tts.TtsHardwareTier
import com.unciv.logic.commitments.tts.TtsModelManager
import com.unciv.logic.commitments.tts.TtsModelSpec
import com.unciv.logic.commitments.tts.TtsSettings
import com.unciv.ui.components.extensions.addSeparator
import com.unciv.ui.components.extensions.disable
import com.unciv.ui.components.extensions.enable
import com.unciv.ui.components.extensions.toLabel
import com.unciv.ui.components.extensions.toTextButton
import com.unciv.ui.components.input.onClick
import com.unciv.ui.components.widgets.UncivTextField
import com.unciv.ui.screens.basescreen.BaseScreen
import com.unciv.utils.Concurrency
import com.unciv.utils.launchOnGLThread
import java.util.Locale

internal class AiModelsTab(
    optionsPopup: OptionsPopup
) : OptionsPopupTab(optionsPopup) {

    private val statusLabel = "Active: ${LlmSettings.statusDescription()}".toLabel(Color.GOLD, 16)
    private val folderLabel = "Storage: ${LlmSettings.modelManager.modelsDir().absolutePath}".toLabel(Color.GRAY, 12)
    private val customUrlField = UncivTextField("https://huggingface.co/.../resolve/main/model.gguf")
    private val customStatusLabel = "".toLabel(Color.LIGHT_GRAY, 13)
    private var showLegacyModels = false
    private var showTuningSection = true
    private var showTtsSection = true
    private val ttsModelManager = TtsModelManager()
    private val ttsServerUrlField = UncivTextField("http://127.0.0.1:8080").apply { text = TtsSettings.serverUrl() }
    private val ttsVoiceNameField = UncivTextField("tara").apply { text = TtsSettings.httpVoiceName() }
    private val ttsCustomUrlField = UncivTextField("https://huggingface.co/.../resolve/main/tts-model.gguf")
    private val ttsStatusLabel = "".toLabel(Color.LIGHT_GRAY, 13)

    override fun lateInitialize() {
        rebuildContent()
        super.lateInitialize()
    }

    private fun rebuildContent() {
        clear()
        addHeader("On-Device AI Language Models")
        statusLabel.setText("Active: ${LlmSettings.statusDescription()}")
        folderLabel.setText("Storage: ${LlmSettings.modelManager.modelsDir().absolutePath}")
        add(statusLabel).colspan(2).center().row()
        add(folderLabel).colspan(2).center().padBottom(6f).row()

        val guideText = "How models work:\n" +
            "- Models are downloaded on demand — nothing is auto-downloaded behind your back.\n" +
            "- Download any model below and press 'Set as ★ Default' to use it for diplomacy chat.\n" +
            "- LiquidAI LFM2.5 1.2B (~730 MB) is the fastest lightweight option; larger models (Llama 3.2 3B, Qwen 3.5 2B, Gemma 3 4B) offer richer prose."
        val guideLabel = guideText.toLabel(Color.LIGHT_GRAY, 13).apply { wrap = true }
        add(guideLabel).colspan(2).width(CARD_WIDTH).left().padBottom(8f).row()
        addSeparator()

        val primaryAndCustom = MobileModelSpec.primaryCatalog() + LlmSettings.modelManager.customModels()
        for (spec in primaryAndCustom) {
            addModelCard(spec)
        }

        val legacyModels = MobileModelSpec.legacyCatalog()
        if (legacyModels.isNotEmpty()) {
            val anyLegacyActive = legacyModels.any { LlmSettings.isDefaultModel(it) }
            val toggleText = if (showLegacyModels || anyLegacyActive) {
                "Hide Legacy Models (${legacyModels.size})"
            } else {
                "Show Legacy Models (${legacyModels.size}) - Not Recommended"
            }
            val toggleBtn = toggleText.toTextButton().apply {
                onClick {
                    showLegacyModels = !showLegacyModels
                    rebuildContent()
                }
            }
            add(toggleBtn).colspan(2).left().padTop(6f).padBottom(6f).row()
            if (showLegacyModels || anyLegacyActive) {
                for (spec in legacyModels) {
                    addModelCard(spec)
                }
            }
        }

        addVisualStyleSection()
        addTuningSection()
        addTtsSection()

        addHeader("Add Custom GGUF Model (Bring Your Own)")
        val customNote = "Paste a direct Hugging Face .gguf link (e.g. bartowski, ggml-org, unsloth, LiquidAI) or drop any .gguf into the Storage folder above. Chat templates are auto-detected."
            .toLabel(Color.LIGHT_GRAY, 13).apply { wrap = true }
        add(customNote).colspan(2).width(CARD_WIDTH).left().padBottom(6f).row()

        add(customUrlField).colspan(2).width(CARD_WIDTH).padBottom(6f).row()
        val downloadCustomBtn = "Download Custom GGUF".toTextButton().apply {
            onClick {
                val url = customUrlField.text.trim()
                if (url.isEmpty()) {
                    customStatusLabel.setText("Paste a direct https://...gguf URL first.")
                    return@onClick
                }
                disable()
                setText("Downloading custom model...")
                customStatusLabel.setText("Starting download...")
                Concurrency.run("Download Custom GGUF") {
                    try {
                        val added = LlmSettings.modelManager.downloadCustomUrl(url) { doneMb, totalMb ->
                            launchOnGLThread {
                                val label = if (totalMb > 0) "Downloading $doneMb / $totalMb MB" else "Downloading $doneMb MB..."
                                setText(label)
                            }
                        }
                        LlmSettings.selectModel(added.ollamaTag)
                        launchOnGLThread {
                            customUrlField.text = ""
                            customStatusLabel.setText("Added & set as ★ Default: ${added.fileName}")
                            rebuildContent()
                        }
                    } catch (e: Exception) {
                        launchOnGLThread {
                            enable()
                            setText("Download Custom GGUF")
                            customStatusLabel.setText("Custom download failed: ${e.message}")
                        }
                    }
                }
            }
        }
        add(downloadCustomBtn).colspan(2).center().padBottom(4f).row()
        if (customStatusLabel.text.length > 0) {
            customStatusLabel.wrap = true
            add(customStatusLabel).colspan(2).width(CARD_WIDTH).center().padBottom(6f).row()
        }
    }

    private fun addModelCard(spec: MobileModelSpec) {
        val isDownloaded = LlmSettings.modelManager.isDownloaded(spec)
        val isDefault = LlmSettings.isDefaultModel(spec)
        val isFallback = LlmSettings.isFallbackModel(spec)

        val card = Table(BaseScreen.skin).apply {
            pad(8f)
            defaults().left().pad(2f)
        }

        val badges = buildString {
            if (isDefault) append("[★ DEFAULT] ")
            if (isFallback) append("[⚡ FASTEST FALLBACK] ")
            if (spec.isLegacy) append("[LEGACY] ")
        }
        val titleColor = when {
            isDefault -> Color.GOLD
            isFallback -> Color.CYAN
            spec.isLegacy -> Color.ORANGE
            else -> Color.WHITE
        }
        val sizeStr = if (spec.approxSizeMb >= 1000) {
            String.format(Locale.ROOT, "%.1f GB", spec.approxSizeMb / 1000f)
        } else {
            "${spec.approxSizeMb} MB"
        }
        val speedStr = spec.speedLabel.ifBlank { "Varies" }

        val titleLabel = "$badges${spec.displayName}".toLabel(titleColor, 16).apply { wrap = true }
        card.add(titleLabel).colspan(2).width(CARD_WIDTH - 24f).left().row()

        val metaLabel = "Speed: $speedStr   |   Size: ~$sizeStr   |   RAM: ${spec.recommendedRamGb} GB+".toLabel(Color.SKY, 13)
        card.add(metaLabel).colspan(2).left().padBottom(2f).row()

        if (spec.bestFor.isNotBlank()) {
            val bestForLabel = "Best for: ${spec.bestFor}".toLabel(Color.WHITE, 13).apply { wrap = true }
            card.add(bestForLabel).colspan(2).width(CARD_WIDTH - 24f).left().row()
        }
        if (spec.caveat.isNotBlank()) {
            val caveatColor = if (spec.isLegacy) Color.SALMON else Color.LIGHT_GRAY
            val caveatLabel = "Note: ${spec.caveat}".toLabel(caveatColor, 12).apply { wrap = true }
            card.add(caveatLabel).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(4f).row()
        }

        val selectLabel = if (isDefault) "★ Current Default" else "Set as ★ Default"
        val selectBtn = selectLabel.toTextButton().apply {
            if (isDefault) disable()
            onClick {
                LlmSettings.selectModel(spec.ollamaTag)
                if (isDownloaded) {
                    Concurrency.run("Preload selected LLM") {
                        LlmSettings.warmUpBackgroundModel()
                        launchOnGLThread { rebuildContent() }
                    }
                } else {
                    rebuildContent()
                }
            }
        }

        val dlBtn = if (spec.isCustom) {
            "Local Custom ($sizeStr)".toTextButton().apply { disable() }
        } else {
            val dlText = if (isDownloaded) "Downloaded ($sizeStr)" else "Download ($sizeStr)"
            dlText.toTextButton().apply {
                if (isDownloaded) disable()
                onClick {
                    disable()
                    setText("Starting download...")
                    Concurrency.run("Settings Download LLM") {
                        try {
                            LlmSettings.modelManager.download(spec) { doneMb, totalMb ->
                                launchOnGLThread { setText("Downloading $doneMb / $totalMb MB") }
                            }
                            launchOnGLThread { rebuildContent() }
                        } catch (e: Exception) {
                            launchOnGLThread {
                                enable()
                                setText("Retry Download ($sizeStr)")
                                statusLabel.setText("Download failed: ${e.message}")
                            }
                        }
                    }
                }
            }
        }

        val actionsRow = Table().apply { defaults().padRight(8f) }
        actionsRow.add(selectBtn).left()
        actionsRow.add(dlBtn).left()
        if (isDownloaded) {
            val deleteBtn = "Delete".toTextButton().apply {
                onClick {
                    LlmSettings.onDiplomacyClosed(immediate = true)
                    LlmSettings.modelManager.deleteModel(spec)
                    rebuildContent()
                }
            }
            actionsRow.add(deleteBtn).left()
        }
        card.add(actionsRow).colspan(2).left().padTop(4f).row()

        add(card).colspan(2).width(CARD_WIDTH).left().padBottom(4f).row()
        addSeparator()
    }

    private fun addVisualStyleSection() {
        addHeader("Diplomacy UI & Artwork Style")
        val card = Table(BaseScreen.skin).apply {
            background = BaseScreen.skinStrings.getUiBackground("General/Border", tintColor = Color(0.11f, 0.14f, 0.21f, 0.92f))
            pad(10f)
            defaults().left().pad(3f)
        }

        val loreOn = LlmSettings.loreDiplomacyUiEnabled()
        val loreBtn = (if (loreOn) "Lore Diplomacy UI & Atmosphere: ON" else "Lore Diplomacy UI & Atmosphere: OFF (Classic Unciv)").toTextButton().apply {
            onClick {
                LlmSettings.setLoreDiplomacyUiEnabled(!loreOn)
                rebuildContent()
            }
        }
        card.add(loreBtn).colspan(2).left().row()
        card.add(
            "Frames Diplomacy with nation-themed atmospheric lighting, dynamic era/war scene narration, and grouped diplomatic dispatches. Turn OFF to keep classic Unciv menus while keeping LLM Talk."
                .toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }
        ).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(6f).row()

        val artOn = LlmSettings.customLeaderArtworkEnabled()
        val artBtn = (if (artOn) "Custom Pixel Leader Portraits & Scenes: ON" else "Custom Pixel Leader Portraits & Scenes: OFF (Nation Emblems)").toTextButton().apply {
            onClick {
                LlmSettings.setCustomLeaderArtworkEnabled(!artOn)
                rebuildContent()
            }
        }
        card.add(artBtn).colspan(2).left().row()
        card.add(
            "Displays the 64x64 pixel-art leader portraits and any optional diplomacy-scenes/ backdrops. Turn OFF to use Unciv's built-in Nation Emblems."
                .toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }
        ).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(4f).row()

        add(card).colspan(2).width(CARD_WIDTH).left().padBottom(4f).row()
        addSeparator()
    }

    private fun addTuningSection() {
        addHeader("Performance & Reply Tuning")
        val toggleLabel = if (showTuningSection) "Hide Tuning Controls" else "Show Tuning Controls (Speed, Length, RAM & Portraits)"
        val toggleBtn = toggleLabel.toTextButton().apply {
            onClick {
                showTuningSection = !showTuningSection
                rebuildContent()
            }
        }
        add(toggleBtn).colspan(2).left().padBottom(6f).row()
        if (!showTuningSection) {
            addSeparator()
            return
        }

        val card = Table(BaseScreen.skin).apply {
            pad(8f)
            defaults().left().pad(3f)
        }

        // 1. Max Reply Length (Tokens)
        val currentLen = LlmSettings.replyLengthPreset()
        card.add("Max Reply Length (Tokens)   [Default: Balanced (115)]".toLabel(Color.GOLD, 14)).colspan(2).left().row()
        val lenRow = Table().apply { defaults().padRight(6f) }
        for (preset in ReplyLengthPreset.entries) {
            val isSelected = preset == currentLen
            val label = if (isSelected) "* ${preset.displayLabel}" else preset.displayLabel
            val btn = label.toTextButton().apply {
                if (isSelected) disable()
                onClick {
                    LlmSettings.setReplyLengthPreset(preset)
                    rebuildContent()
                }
            }
            lenRow.add(btn)
        }
        card.add(lenRow).colspan(2).left().row()
        card.add(
            "Shorter replies finish faster on older devices; longer replies allow richer 2-3 sentence dialogue."
                .toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }
        ).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(6f).row()

        // 2. Creativity (Temperature)
        val currentTemp = LlmSettings.temperature()
        val tempStr = String.format(Locale.ROOT, "%.2f", currentTemp)
        card.add("Creativity (Temperature): $tempStr   [Default: 0.70]".toLabel(Color.GOLD, 14)).colspan(2).left().row()
        val tempRow = Table().apply { defaults().padRight(6f) }
        tempRow.add("-0.05".toTextButton().apply {
            if (currentTemp <= 0.201f) disable()
            onClick {
                LlmSettings.setTemperature(currentTemp - 0.05f)
                rebuildContent()
            }
        })
        tempRow.add("0.70 (Default)".toTextButton().apply {
            if (kotlin.math.abs(currentTemp - LlmSettings.DEFAULT_TEMPERATURE) < 0.01f) disable()
            onClick {
                LlmSettings.setTemperature(LlmSettings.DEFAULT_TEMPERATURE)
                rebuildContent()
            }
        })
        tempRow.add("+0.05".toTextButton().apply {
            if (currentTemp >= 0.999f) disable()
            onClick {
                LlmSettings.setTemperature(currentTemp + 0.05f)
                rebuildContent()
            }
        })
        card.add(tempRow).colspan(2).left().row()
        card.add(
            "Lower = direct and consistent; higher = more dramatic, varied wording (above 0.90 may drift off-character)."
                .toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }
        ).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(6f).row()

        // 3. Context Window (n_ctx)
        val currentCtx = LlmSettings.contextWindow()
        card.add("Context Window (n_ctx)   [Default: 2048]".toLabel(Color.GOLD, 14)).colspan(2).left().row()
        val ctxRow = Table().apply { defaults().padRight(6f) }
        for (ctxOpt in LlmSettings.ALLOWED_CONTEXT_WINDOWS) {
            val isSelected = ctxOpt == currentCtx
            val btn = (if (isSelected) "* $ctxOpt" else "$ctxOpt").toTextButton().apply {
                if (isSelected) disable()
                onClick {
                    LlmSettings.setContextWindow(ctxOpt)
                    rebuildContent()
                }
            }
            ctxRow.add(btn)
        }
        card.add(ctxRow).colspan(2).left().row()
        card.add(
            "Smaller uses less RAM and speeds up prompt processing on 4 GB phones; larger remembers more turns. (Reloads model)"
                .toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }
        ).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(6f).row()

        // 4. CPU Threads (Decode)
        val currentThreads = LlmSettings.decodeThreads()
        card.add("CPU Threads (Decode)   [Default: Auto]".toLabel(Color.GOLD, 14)).colspan(2).left().row()
        val threadRow = Table().apply { defaults().padRight(6f) }
        for (tOpt in LlmSettings.ALLOWED_DECODE_THREADS) {
            val isSelected = tOpt == currentThreads
            val text = if (tOpt == 0) "Auto" else "$tOpt"
            val btn = (if (isSelected) "* $text" else text).toTextButton().apply {
                if (isSelected) disable()
                onClick {
                    LlmSettings.setDecodeThreads(tOpt)
                    rebuildContent()
                }
            }
            threadRow.add(btn)
        }
        card.add(threadRow).colspan(2).left().row()
        card.add(
            "Auto uses performance cores only. Lowering by 1-2 threads reduces heat and battery drain. (Reloads model)"
                .toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }
        ).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(6f).row()

        // 5. Idle Unload Delay
        val currentIdle = LlmSettings.idleUnloadDelaySeconds()
        card.add("Idle Unload Delay   [Default: 15s]".toLabel(Color.GOLD, 14)).colspan(2).left().row()
        val idleRow = Table().apply { defaults().padRight(6f) }
        for (idleOpt in LlmSettings.ALLOWED_IDLE_UNLOAD_SECONDS) {
            val isSelected = idleOpt == currentIdle
            val text = when (idleOpt) {
                0 -> "Immediate (0s)"
                -1 -> "Keep Loaded"
                else -> "${idleOpt}s"
            }
            val btn = (if (isSelected) "* $text" else text).toTextButton().apply {
                if (isSelected) disable()
                onClick {
                    LlmSettings.setIdleUnloadDelaySeconds(idleOpt)
                    rebuildContent()
                }
            }
            idleRow.add(btn)
        }
        card.add(idleRow).colspan(2).left().row()
        card.add(
            "Shorter frees RAM right after leaving Diplomacy; longer avoids reload delays if you reopen chat often."
                .toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }
        ).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(6f).row()

        // 6. Animated Leader Portraits toggle
        val animOn = LlmSettings.animatedPortraitsEnabled()
        val animBtn = (if (animOn) "Animated Leader Portraits: ON" else "Animated Leader Portraits: OFF").toTextButton().apply {
            onClick {
                LlmSettings.setAnimatedPortraitsEnabled(!animOn)
                rebuildContent()
            }
        }
        card.add(animBtn).colspan(2).left().padTop(2f).row()
        card.add(
            "Shows animated talking leader portraits (breathing, blinking, moving lips) in Diplomacy chat. Installed face packs: ${com.unciv.ui.screens.diplomacyscreen.LeaderPortraitPack.countInstalledPortraits()}. Folder: ${com.unciv.ui.screens.diplomacyscreen.LeaderPortraitPack.resolvePortraitsDirectory().absolutePath}"
                .toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }
        ).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(8f).row()

        // Reset button
        val resetBtn = "Reset to Recommended Defaults".toTextButton().apply {
            onClick {
                LlmSettings.resetTuningToDefaults()
                rebuildContent()
            }
        }
        card.add(resetBtn).colspan(2).left().padTop(2f).row()

        add(card).colspan(2).width(CARD_WIDTH).left().padBottom(4f).row()
        addSeparator()
    }

    private fun addTtsSection() {
        addHeader("Leader Voice (Expressive TTS)")
        val toggleText = if (showTtsSection) "Hide Leader Voice Settings" else "Show Leader Voice Settings (Chatterbox / Orpheus / PocketTTS / Custom)"
        val toggleBtn = toggleText.toTextButton().apply {
            onClick {
                showTtsSection = !showTtsSection
                rebuildContent()
            }
        }
        add(toggleBtn).colspan(2).left().padBottom(6f).row()
        if (!showTtsSection) {
            addSeparator()
            return
        }

        val rec = PlatformHardwareProfile.currentRecommendation()
        val card = Table(BaseScreen.skin).apply {
            pad(8f)
            defaults().left().pad(3f)
        }

        // Hardware Compatibility Badge
        val badgeColor = when (rec.tier) {
            TtsHardwareTier.Desktop, TtsHardwareTier.FlagshipMobile -> Color.LIME
            TtsHardwareTier.MidRangeMobile -> Color.GOLD
            TtsHardwareTier.ConstrainedMobile -> Color.SALMON
        }
        card.add(rec.badgeText.toLabel(badgeColor, 14).apply { wrap = true }).colspan(2).width(CARD_WIDTH - 24f).left().row()
        card.add(rec.explanation.toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(6f).row()

        // Master Enable Toggle
        val enabled = TtsSettings.isEnabled()
        val masterBtn = (if (enabled) "Enable Leader Voices: ON" else "Enable Leader Voices: OFF (Opt-In)").toTextButton().apply {
            onClick {
                TtsSettings.setEnabled(!enabled)
                rebuildContent()
            }
        }
        card.add(masterBtn).colspan(2).left().padBottom(4f).row()

        // Experimental Override on Constrained Mobile
        if (rec.tier == TtsHardwareTier.ConstrainedMobile) {
            val exp = TtsSettings.experimentalOverride()
            val expBtn = (if (exp) "Allow Experimental Local Override: ON" else "Allow Experimental Local Override: OFF").toTextButton().apply {
                onClick {
                    TtsSettings.setExperimentalOverride(!exp)
                    rebuildContent()
                }
            }
            card.add(expBtn).colspan(2).left().padBottom(4f).row()
        }

        // Backend Selector
        val currentBackend = TtsSettings.backend()
        card.add("Voice Backend:".toLabel(Color.GOLD, 14)).colspan(2).left().row()
        val backendRow = Table().apply { defaults().padRight(6f) }
        for (bType in TtsBackendType.entries) {
            val isSel = bType == currentBackend
            val shortLabel = when (bType) {
                TtsBackendType.Off -> "Off"
                TtsBackendType.DeviceSystem -> "Device Voice"
                TtsBackendType.LocalChatterbox -> "Local TTS"
                TtsBackendType.HttpServer -> "LAN / HTTP"
            }
            val btn = (if (isSel) "* $shortLabel" else shortLabel).toTextButton().apply {
                if (isSel) disable()
                onClick {
                    TtsSettings.setBackend(bType)
                    rebuildContent()
                }
            }
            backendRow.add(btn)
        }
        card.add(backendRow).colspan(2).left().padBottom(6f).row()

        // Expression Cues & Volume
        val currentExpr = TtsSettings.expressionLevel()
        card.add("Expression Cues ([sigh], [chuckle], [gasp]):".toLabel(Color.GOLD, 14)).colspan(2).left().row()
        val exprRow = Table().apply { defaults().padRight(6f) }
        for (lvl in TtsExpressionLevel.entries) {
            val isSel = lvl == currentExpr
            val btn = (if (isSel) "* ${lvl.displayLabel}" else lvl.displayLabel).toTextButton().apply {
                if (isSel) disable()
                onClick {
                    TtsSettings.setExpressionLevel(lvl)
                    rebuildContent()
                }
            }
            exprRow.add(btn)
        }
        card.add(exprRow).colspan(2).left().padBottom(6f).row()

        val volPct = (TtsSettings.volume() * 100f).toInt()
        card.add("Voice Volume: $volPct%".toLabel(Color.GOLD, 14)).colspan(2).left().row()
        val volRow = Table().apply { defaults().padRight(6f) }
        volRow.add("-10%".toTextButton().apply {
            if (TtsSettings.volume() <= 0.05f) disable()
            onClick { TtsSettings.setVolume(TtsSettings.volume() - 0.10f); rebuildContent() }
        })
        volRow.add("85% (Default)".toTextButton().apply {
            onClick { TtsSettings.setVolume(TtsSettings.DEFAULT_VOLUME); rebuildContent() }
        })
        volRow.add("+10%".toTextButton().apply {
            if (TtsSettings.volume() >= 0.99f) disable()
            onClick { TtsSettings.setVolume(TtsSettings.volume() + 0.10f); rebuildContent() }
        })
        card.add(volRow).colspan(2).left().padBottom(6f).row()

        // Built-in Android Device Voice Info & Test (when DeviceSystem selected)
        if (currentBackend == TtsBackendType.DeviceSystem) {
            card.add(
                "Uses Android's built-in offline Text-to-Speech engine with per-leader pitch & speed profiles (0 MB download)."
                    .toLabel(Color.LIME, 12).apply { wrap = true }
            ).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(4f).row()
            card.add("Test Device Voice".toTextButton().apply {
                onClick {
                    disable()
                    setText("Testing...")
                    ttsStatusLabel.color = Color.CYAN
                    ttsStatusLabel.setText("Testing built-in Android Device Voice...")
                    Concurrency.run("Test Device TTS") {
                        val tester = AndroidSystemTtsBackend()
                        val msg = try {
                            tester.testDeviceVoice()
                        } finally {
                            tester.unload()
                        }
                        launchOnGLThread {
                            enable()
                            setText("Test Device Voice")
                            ttsStatusLabel.color = if (msg.startsWith("Device Voice OK")) Color.LIME else Color.SALMON
                            ttsStatusLabel.setText(msg)
                        }
                    }
                }
            }).colspan(2).left().padBottom(6f).row()
        }

                // Local Neural TTS Status & Test (when LocalChatterbox selected)
        if (currentBackend == TtsBackendType.LocalChatterbox) {
            val neuralBackend = com.unciv.logic.commitments.tts.ChatterboxTurboTtsBackend(ttsModelManager)
            val engineReady = neuralBackend.findLlamaTtsBinary() != null ||
                com.unciv.logic.commitments.tts.JniTtsBridge.isNativeLibraryAvailable
            val localNotice = if (engineReady) {
                "On-device neural TTS engine (llama-tts) is bundled and ready. Download Kokoro 82M (lightweight, 28 built-in leader voices) or Chatterbox/Qwen3-TTS (heavyweight) below, then tap Test Local Voice."
            } else {
                "On-device llama-tts binary not found yet (Android: install the GitHub-built APK; Desktop: tap Test Local Voice or download a voice pack below to auto-fetch llama-tts)."
            }
            card.add(localNotice.toLabel(if (engineReady) Color.LIME else Color.GOLD, 12).apply { wrap = true })
                .colspan(2).width(CARD_WIDTH - 24f).left().padBottom(4f).row()
            val localBtnRow = Table().apply { defaults().padRight(6f) }
            localBtnRow.add("Test Local Voice".toTextButton().apply {
                onClick {
                    disable()
                    setText("Synthesising...")
                    ttsStatusLabel.color = Color.CYAN
                    ttsStatusLabel.setText("Checking llama-tts engine & synthesising test line (first run may download engine + take 5-15s)...")
                    Concurrency.run("Test Local TTS") {
                        val msg = com.unciv.logic.commitments.tts.ChatterboxTurboTtsBackend(ttsModelManager)
                            .testLocalNeuralVoice()
                        launchOnGLThread {
                            ttsStatusLabel.color = if (msg.contains("OK")) Color.LIME else Color.SALMON
                            ttsStatusLabel.setText(msg)
                            rebuildContent()
                        }
                    }
                }
            })
            if (!engineReady && !AndroidSystemTtsBackend.isAndroidRuntime()) {
                localBtnRow.add("Download llama-tts Engine".toTextButton().apply {
                    onClick {
                        disable()
                        setText("Downloading...")
                        ttsStatusLabel.color = Color.CYAN
                        ttsStatusLabel.setText("Downloading official llama.cpp desktop binaries (includes llama-tts)...")
                        Concurrency.run("Download llama-tts") {
                            val bin = LlmSettings.modelManager.ensureStandaloneLlamaServerIfDesktop(requireTts = true)
                            val err = LlmSettings.modelManager.lastBinaryDownloadError
                            launchOnGLThread {
                                if (bin != null) {
                                    ttsStatusLabel.color = Color.LIME
                                    ttsStatusLabel.setText("Downloaded llama-tts engine to ${bin.parentFile?.absolutePath ?: "llm-models/bin"}.")
                                } else {
                                    ttsStatusLabel.color = Color.SALMON
                                    ttsStatusLabel.setText("Engine download failed: ${err ?: "unknown error"}")
                                }
                                rebuildContent()
                            }
                        }
                    }
                })
            }
            card.add(localBtnRow).colspan(2).left().padBottom(6f).row()
        }

                // HTTP / LAN Server Config (when HttpServer selected)
        if (currentBackend == TtsBackendType.HttpServer) {
            card.add("LAN / Local TTS Server URL (Orpheus / Chatterbox / OpenAI /v1/audio/speech):".toLabel(Color.SKY, 13)).colspan(2).left().row()
            ttsServerUrlField.text = TtsSettings.serverUrl()
            card.add(ttsServerUrlField).colspan(2).width(CARD_WIDTH - 24f).padBottom(4f).row()
            card.add("Default Voice Name (e.g. tara, leo, dan, zac):".toLabel(Color.SKY, 13)).colspan(2).left().row()
            ttsVoiceNameField.text = TtsSettings.httpVoiceName()
            card.add(ttsVoiceNameField).colspan(2).width(CARD_WIDTH - 24f).padBottom(4f).row()

            val httpBtnRow = Table().apply { defaults().padRight(8f) }
            httpBtnRow.add("Save Server Settings".toTextButton().apply {
                onClick {
                    TtsSettings.setServerUrl(ttsServerUrlField.text)
                    TtsSettings.setHttpVoiceName(ttsVoiceNameField.text)
                    ttsStatusLabel.setText("Saved TTS server: ${TtsSettings.serverUrl()} (voice: ${TtsSettings.httpVoiceName()})")
                    rebuildContent()
                }
            })
            httpBtnRow.add("Test Connection & Voice".toTextButton().apply {
                onClick {
                    TtsSettings.setServerUrl(ttsServerUrlField.text)
                    TtsSettings.setHttpVoiceName(ttsVoiceNameField.text)
                    disable()
                    setText("Testing...")
                    Concurrency.run("Test HTTP TTS") {
                        val result = try {
                            HttpTtsBackend().testConnection(TtsSettings.serverUrl(), TtsSettings.httpVoiceName())
                        } catch (e: Throwable) {
                            "Connection failed: ${e.message ?: e.javaClass.simpleName}"
                        }
                        launchOnGLThread {
                            enable()
                            setText("Test Connection & Voice")
                            ttsStatusLabel.setText(result)
                            rebuildContent()
                        }
                    }
                }
            })
            card.add(httpBtnRow).colspan(2).left().padBottom(6f).row()
        }

        // Local TTS Model Pack Catalogue (Chatterbox Turbo Q8/BF16, PocketTTS Optional Mobile, Custom TTS)
        card.add("Local Voice Model Packs (On-Demand Download):".toLabel(Color.GOLD, 14)).colspan(2).left().padTop(4f).row()
        ttsStatusLabel.wrap = true
        ttsStatusLabel.color = Color.YELLOW
        card.add(ttsStatusLabel).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(4f).row()
        val selectedTtsId = TtsSettings.selectedModelId()
        for (spec in ttsModelManager.allModels()) {
            val isSel = spec.id.equals(selectedTtsId, ignoreCase = true)
            val isDl = ttsModelManager.isDownloaded(spec)
            val sizeStr = if (spec.approxSizeMb >= 1000) {
                String.format(Locale.ROOT, "%.2f GB", spec.approxSizeMb / 1000f)
            } else {
                "${spec.approxSizeMb} MB"
            }
            val titleColor = when {
                isSel -> Color.GOLD
                spec.isLightweightMobile -> Color.CYAN
                else -> Color.WHITE
            }
            val badge = buildString {
                if (isSel) append("[ACTIVE] ")
                if (spec.id == TtsModelSpec.KOKORO_MODEL_ID) append("[LIGHTWEIGHT] ")
                if (spec.id == TtsModelSpec.DEFAULT_MODEL_ID) append("[MID-WEIGHT] ")
                if (spec.recommendedRamGb >= 12) append("[HEAVYWEIGHT] ")
            }
            card.add("$badge${spec.displayName}  (~$sizeStr | ${spec.recommendedRamGb} GB+ RAM)".toLabel(titleColor, 13).apply { wrap = true })
                .colspan(2).width(CARD_WIDTH - 24f).left().row()
            if (spec.bestFor.isNotBlank()) {
                card.add("Best for: ${spec.bestFor}".toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true })
                    .colspan(2).width(CARD_WIDTH - 24f).left().row()
            }
            if (spec.caveat.isNotBlank()) {
                card.add("Note: ${spec.caveat}".toLabel(Color.SALMON, 11).apply { wrap = true })
                    .colspan(2).width(CARD_WIDTH - 24f).left().padBottom(2f).row()
            }

            val packBtns = Table().apply { defaults().padRight(6f) }
            packBtns.add((if (isSel) "Selected" else "Select").toTextButton().apply {
                if (isSel) disable()
                onClick {
                    TtsSettings.setSelectedModelId(spec.id)
                    rebuildContent()
                }
            })
            if (!spec.isCustom) {
                packBtns.add((if (isDl) "Downloaded ($sizeStr)" else "Download ($sizeStr)").toTextButton().apply {
                    if (isDl) disable()
                    onClick {
                        disable()
                        setText("Downloading 0 / ${spec.approxSizeMb} MB")
                        ttsStatusLabel.color = Color.CYAN
                        ttsStatusLabel.setText("Downloading ${spec.displayName}: 0 / ${spec.approxSizeMb} MB...")
                        Concurrency.run("Download TTS Pack") {
                            try {
                                ttsModelManager.download(spec) { doneMb, totalMb ->
                                    launchOnGLThread {
                                        setText("$doneMb / $totalMb MB")
                                        ttsStatusLabel.setText("Downloading ${spec.displayName}: $doneMb / $totalMb MB")
                                    }
                                }
                                launchOnGLThread {
                                    ttsStatusLabel.color = Color.LIME
                                    ttsStatusLabel.setText("Downloaded & verified: ${spec.displayName}")
                                    rebuildContent()
                                }
                            } catch (e: Throwable) {
                                launchOnGLThread {
                                    enable()
                                    setText("Retry ($sizeStr)")
                                    ttsStatusLabel.color = Color.SALMON
                                    ttsStatusLabel.setText("TTS download failed (${spec.displayName}): ${e.message ?: e.javaClass.simpleName}")
                                }
                            }
                        }
                    }
                })
            }
            if (isDl) {
                packBtns.add("Verify".toTextButton().apply {
                    onClick {
                        disable()
                        setText("Verifying...")
                        ttsStatusLabel.color = Color.CYAN
                        ttsStatusLabel.setText("Verifying ${spec.fileName}...")
                        Concurrency.run("Verify TTS Pack") {
                            val mainFile = ttsModelManager.modelFile(spec)
                            val compFile = ttsModelManager.companionFile(spec)
                            val mainOk = ttsModelManager.verifySha256(mainFile, spec.expectedSha256)
                            val compOk = compFile == null || (compFile.isFile && compFile.length() > 1024L * 1024L)
                            val ok = mainOk && compOk
                            val totalBytes = mainFile.length() + (compFile?.takeIf { it.isFile }?.length() ?: 0L)
                            val sizeMb = (totalBytes / (1024L * 1024L)).coerceAtLeast(1L)
                            launchOnGLThread {
                                enable()
                                setText(if (ok) "Verified OK" else "Verify Failed")
                                ttsStatusLabel.color = if (ok) Color.LIME else Color.SALMON
                                ttsStatusLabel.setText(
                                    if (ok) "Verified OK: ${spec.displayName} ($sizeMb MB on disk)"
                                    else "Verification failed for ${spec.fileName} (missing or corrupted)"
                                )
                            }
                        }
                    }
                })
                packBtns.add("Delete".toTextButton().apply {
                    onClick {
                        ttsModelManager.deleteModel(spec)
                        ttsStatusLabel.color = Color.YELLOW
                        ttsStatusLabel.setText("Deleted ${spec.fileName}")
                        rebuildContent()
                    }
                })
            }
            card.add(packBtns).colspan(2).left().padBottom(6f).row()
        }

        // Custom TTS Model URL / Drop Helper
        card.add("Add Custom TTS Model (e.g. PocketTTS or custom GGUF/ONNX URL):".toLabel(Color.SKY, 13)).colspan(2).left().row()
        card.add(ttsCustomUrlField).colspan(2).width(CARD_WIDTH - 24f).padBottom(4f).row()
        card.add("Download Custom TTS".toTextButton().apply {
            onClick {
                val url = ttsCustomUrlField.text.trim()
                if (url.isEmpty()) {
                    ttsStatusLabel.setText("Paste a direct https://...gguf or .onnx TTS URL first.")
                    rebuildContent()
                    return@onClick
                }
                disable()
                setText("Downloading custom TTS...")
                Concurrency.run("Download Custom TTS") {
                    try {
                        val added = ttsModelManager.downloadCustomUrl(url) { doneMb, totalMb ->
                            launchOnGLThread { setText("Downloading $doneMb / $totalMb MB") }
                        }
                        TtsSettings.setSelectedModelId(added.id)
                        launchOnGLThread {
                            ttsCustomUrlField.text = ""
                            ttsStatusLabel.setText("Added & selected custom TTS: ${added.fileName}")
                            rebuildContent()
                        }
                    } catch (e: Throwable) {
                        launchOnGLThread {
                            enable()
                            setText("Download Custom TTS")
                            ttsStatusLabel.setText("Custom TTS download failed: ${e.message}")
                            rebuildContent()
                        }
                    }
                }
            }
        }).colspan(2).left().padBottom(6f).row()

        // Custom Reference Clip Folder Helper
        card.add(
            "Voice Cloning Clips Folder (5-30s .wav/.mp3): ${LeaderVoiceDirector.voicesDirectory().absolutePath}"
                .toLabel(Color.GRAY, 12).apply { wrap = true }
        ).colspan(2).width(CARD_WIDTH - 24f).left().padBottom(4f).row()



        add(card).colspan(2).width(CARD_WIDTH).left().padBottom(4f).row()
        addSeparator()
    }

    companion object {
        private const val CARD_WIDTH = 560f
    }
}
