package com.unciv.ui.popups.options

import com.badlogic.gdx.graphics.Color
import com.unciv.logic.commitments.llm.MobileModelSpec
import com.unciv.logic.negotiation.LlmSettings
import com.unciv.ui.components.extensions.addSeparator
import com.unciv.ui.components.extensions.disable
import com.unciv.ui.components.extensions.enable
import com.unciv.ui.components.extensions.toLabel
import com.unciv.ui.components.extensions.toTextButton
import com.unciv.ui.components.input.onClick
import com.unciv.ui.components.widgets.UncivTextField
import com.unciv.utils.Concurrency
import com.unciv.utils.launchOnGLThread

internal class AiModelsTab(
    optionsPopup: OptionsPopup
) : OptionsPopupTab(optionsPopup) {

    private val statusLabel = "Active: ${LlmSettings.statusDescription()}".toLabel(Color.GOLD, 16)
    private val folderLabel = "Storage: ${LlmSettings.modelManager.modelsDir().absolutePath}".toLabel(Color.GRAY, 12)
    private val customUrlField = UncivTextField("https://huggingface.co/.../resolve/main/model.gguf")
    private val customStatusLabel = "".toLabel(Color.LIGHT_GRAY, 13)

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
        add(folderLabel).colspan(2).center().padBottom(4f).row()

        val guideText = "★ Default is your chosen leader voice (saved across restarts). " +
            "⚡ Fastest Fallback (~730 MB) is the ONLY model downloaded automatically to save storage, and runs automatically if your Default is not downloaded or fails. " +
            "Other models are optional: smaller = 1-2s replies, larger = richer voice in 3-4s."
        val guideLabel = guideText.toLabel(Color.LIGHT_GRAY, 13).apply { wrap = true }
        add(guideLabel).colspan(2).width(560f).left().padBottom(8f).row()
        addSeparator()

        for (spec in LlmSettings.modelManager.allModels()) {
            addModelRow(spec)
        }

        addHeader("Add Custom GGUF Model (Bring Your Own)")
        val customNote = "Paste a direct Hugging Face .gguf link (e.g. bartowski, ggml-org, unsloth, LiquidAI) or drop any .gguf into the Storage folder above. Chat templates are auto-detected."
            .toLabel(Color.LIGHT_GRAY, 13).apply { wrap = true }
        add(customNote).colspan(2).width(560f).left().padBottom(6f).row()

        add(customUrlField).colspan(2).width(560f).padBottom(6f).row()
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
            add(customStatusLabel).colspan(2).width(560f).center().padBottom(6f).row()
        }
    }

    private fun addModelRow(spec: MobileModelSpec) {
        val isDownloaded = LlmSettings.modelManager.isDownloaded(spec)
        val isDefault = LlmSettings.isDefaultModel(spec)
        val isFallback = LlmSettings.isFallbackModel(spec)

        val badges = buildString {
            if (isDefault) append("[★ DEFAULT] ")
            if (isFallback) append("[⚡ FASTEST FALLBACK] ")
        }
        val titleColor = when {
            isDefault -> Color.GOLD
            isFallback -> Color.CYAN
            else -> Color.WHITE
        }
        val titleLabel = "$badges${spec.displayName}".toLabel(titleColor, 15).apply { wrap = true }
        add(titleLabel).colspan(2).width(560f).left().padTop(6f).row()

        if (spec.roleHint.isNotBlank()) {
            val hintLabel = spec.roleHint.toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }
            add(hintLabel).colspan(2).width(560f).left().padBottom(4f).row()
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
            "Local Custom File (${spec.approxSizeMb} MB)".toTextButton().apply { disable() }
        } else {
            val dlText = if (isDownloaded) "Downloaded (${spec.approxSizeMb} MB)" else "Download (${spec.approxSizeMb} MB)"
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
                                setText("Retry Download (${spec.approxSizeMb} MB)")
                                statusLabel.setText("Download failed: ${e.message}")
                            }
                        }
                    }
                }
            }
        }

        add(selectBtn).left().pad(4f)
        add(dlBtn).right().pad(4f).row()

        if (isDownloaded) {
            val deleteBtn = "Delete ${spec.fileName}".toTextButton().apply {
                onClick {
                    LlmSettings.onDiplomacyClosed()
                    LlmSettings.modelManager.deleteModel(spec)
                    rebuildContent()
                }
            }
            add(deleteBtn).colspan(2).right().padBottom(4f).row()
        }
        addSeparator()
    }
}
