package com.unciv.ui.popups.options

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.scenes.scene2d.ui.Table
import com.unciv.logic.commitments.llm.MobileModelSpec
import com.unciv.logic.negotiation.LlmSettings
import com.unciv.logic.negotiation.ReplyLengthPreset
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
            "- ★ Default starts on LiquidAI LFM2.5 1.2B (~730 MB) for instant ~1s replies and minimal storage.\n" +
            "- ⚡ Fastest Fallback (LFM2.5 1.2B) is only auto-downloaded when zero models exist on disk, so upgrading never adds unwanted storage.\n" +
            "- Every primary model below completes all core negotiation features. Optional larger models (Llama 3.2 3B, Qwen 3.5 2B, Gemma 3 4B) offer richer prose if you wish to download them."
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

        addTuningSection()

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
            "Shows a lightweight 60 FPS speech-reactive leader portrait in Diplomacy chat. Disable on very old devices if desired."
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

    companion object {
        private const val CARD_WIDTH = 560f
    }
}
