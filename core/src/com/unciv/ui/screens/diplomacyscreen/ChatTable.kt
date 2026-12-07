package com.unciv.ui.screens.diplomacyscreen

import com.badlogic.gdx.Input
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.math.Rectangle
import com.badlogic.gdx.scenes.scene2d.Stage
import com.badlogic.gdx.scenes.scene2d.ui.Cell
import com.badlogic.gdx.scenes.scene2d.ui.Label
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane
import com.badlogic.gdx.scenes.scene2d.ui.Table
import com.badlogic.gdx.scenes.scene2d.ui.Value
import com.badlogic.gdx.utils.Align
import com.unciv.logic.civilization.Civilization
import com.unciv.logic.commitments.DealDraft
import com.unciv.logic.commitments.llm.ChatPromptBuilder
import com.unciv.logic.commitments.llm.ChatSession
import com.unciv.logic.commitments.llm.ClassicTradeAssessment
import com.unciv.logic.commitments.llm.ManipulationSignal
import com.unciv.logic.commitments.llm.MessageToneAnalysis
import com.unciv.logic.commitments.llm.MobileModelSpec
import com.unciv.logic.event.EventBus
import com.unciv.logic.negotiation.ChatStore
import com.unciv.logic.negotiation.LlmSettings
import com.unciv.logic.negotiation.PlatformLlm
import com.unciv.logic.negotiation.PreparedChatTurn
import com.unciv.logic.commitments.tts.DiplomacyVoiceEvent
import com.unciv.logic.commitments.tts.LeaderVoiceDirector
import com.unciv.logic.commitments.tts.TtsAudioPlayer
import com.unciv.logic.commitments.tts.TtsSettings
import com.unciv.models.ruleset.nation.PersonalityValue
import com.unciv.logic.trade.Trade
import com.unciv.ui.components.extensions.addSeparator
import com.unciv.ui.components.extensions.disable
import com.unciv.ui.components.extensions.enable
import com.unciv.ui.components.extensions.toLabel
import com.unciv.ui.components.extensions.toTextButton
import com.unciv.ui.components.input.keyShortcuts
import com.unciv.ui.components.input.onClick
import com.unciv.ui.components.widgets.UncivTextField
import com.unciv.ui.popups.Popup
import com.unciv.ui.screens.basescreen.BaseScreen
import com.unciv.ui.screens.basescreen.UncivStage
import com.unciv.utils.Concurrency
import com.unciv.utils.launchOnGLThread
import com.unciv.utils.withGLContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class ChatTable(
    private val diplomacyScreen: DiplomacyScreen,
    private val aiCiv: Civilization
) : Table(BaseScreen.skin) {

    private data class QuickPromptSpec(
        val id: String,
        val label: String,
        val template: String,
        val targetCivName: String? = null
    )

    private val humanCiv = diplomacyScreen.viewingCiv
    private val negotiation = humanCiv.gameInfo.negotiation
    private val session: ChatSession = negotiation.chatWith(aiCiv, humanCiv)
    private val leaderName = aiCiv.nation.leaderName.ifEmpty { aiCiv.civName }
    private var chatWidth: Float = computeChatWidth()

    private val transcriptTable = Table().apply { defaults().pad(4f).left() }
    private val scrollPane = ScrollPane(transcriptTable, BaseScreen.skin).apply {
        setFadeScrollBars(false)
        setScrollingDisabled(true, false)
    }
    private val portraitActor = LeaderPortraitActor(
        civ = aiCiv,
        portraitSize = LeaderPortraitActor.DEFAULT_PORTRAIT_SIZE,
        animationsEnabled = { LlmSettings.animatedPortraitsEnabled() }
    )
    private val headerRow = Table()
    private val headerTextCol = Table().apply { defaults().left() }
    private val modelLabel = "AI: ${LlmSettings.statusDescription()}".toLabel(fontColor = Color.GRAY, fontSize = 14).apply { wrap = true }
    private val treatyStatusLabel = "".toLabel(fontColor = Color.GOLD, fontSize = 13).apply { wrap = true }
    private val voiceStatusLabel = "".toLabel(fontColor = Color.CYAN, fontSize = 12)
    private val muteVoiceButton = "Mute".toTextButton()
    private val skipVoiceButton = "Skip".toTextButton()
    private val voiceControlsRow = Table().apply { defaults().padRight(4f) }
    private val titleLabel: Label = "Talking with [$leaderName]".toLabel(fontSize = 22)
    private val voiceProfile = LeaderVoiceDirector.resolveProfile(
        civName = aiCiv.civName,
        leaderName = leaderName,
        declareWarTrait = aiCiv.getPersonality()[PersonalityValue.DeclareWar],
        diplomacyTrait = aiCiv.getPersonality()[PersonalityValue.Diplomacy]
    )
    private var currentMood: LeaderMoodState = LeaderMoodState.NEUTRAL
    private val ttsPlayer = TtsAudioPlayer(
        onAmplitude = { rms ->
            com.badlogic.gdx.Gdx.app?.postRunnable {
                portraitActor.onAudioAmplitude(rms)
            }
        },
        onStatusChanged = { status ->
            com.badlogic.gdx.Gdx.app?.postRunnable {
                voiceStatusLabel.setText(status.orEmpty())
            }
        }
    )
    private val dealCardWrapper = Table()
    private val quickPromptsTable = Table().apply { defaults().pad(2f, 3f, 2f, 3f) }
    private val quickPromptsScroll = ScrollPane(quickPromptsTable, BaseScreen.skin).apply {
        setFadeScrollBars(true)
        setScrollingDisabled(false, true)
    }
    private val input = UncivTextField("Tap a chip for instant reply, edit it, or type freely")
    private val sendButton = "Send".toTextButton()
    private val bottomRow = Table().apply { defaults().pad(5f) }
    private val pairKey: String = "${aiCiv.civID}>${humanCiv.civID}"

    private val portraitCell: Cell<LeaderPortraitActor>
    private val scrollPaneCell: Cell<ScrollPane>
    private val dealCardCell: Cell<Table>
    private val quickPromptsCell: Cell<ScrollPane>
    private val inputCell: Cell<UncivTextField>
    private val bottomRowCell: Cell<Table>

    private val events = EventBus.EventReceiver()
    private var lastVisibleArea: Rectangle =
        (diplomacyScreen.stage as? UncivStage)?.lastKnownVisibleArea?.let { Rectangle(it) }
            ?: Rectangle(0f, 0f, diplomacyScreen.stage.width.takeIf { it > 0f } ?: 800f, diplomacyScreen.stage.height.takeIf { it > 0f } ?: 600f)

    private var waitingForReply = false
    private val activeTurnSeq = AtomicInteger(0)
    private var streamingLineLabel: Label? = null
    /** UI-only pondering beat shown when reply takes >1.5s; NEVER stored in ChatSession or sent to the LLM. */
    private var activePonderingPrefix: String? = null
    private var lastSelectedChip: QuickPromptSpec? = null
    private var pendingDeal: DealDraft? = null
    private var pendingClassicTrade: Trade? = null
    private var pendingClassicAccepted: Boolean = false
    private val latestTurnNotices = ArrayList<Pair<String, Color>>()

    init {
        top()
        pad(DEFAULT_PAD)
        treatyStatusLabel.setText(negotiation.activeTreatySummary(aiCiv, humanCiv))

        muteVoiceButton.onClick {
            val nowMuted = ttsPlayer.toggleMute()
            muteVoiceButton.setText(if (nowMuted) "Unmute" else "Mute")
            portraitActor.setTtsAudioPriority(TtsSettings.isEnabled() && !nowMuted)
        }
        skipVoiceButton.onClick {
            ttsPlayer.stopAndFlush()
        }
        voiceControlsRow.add(muteVoiceButton)
        voiceControlsRow.add(skipVoiceButton)
        voiceControlsRow.add(voiceStatusLabel).padLeft(4f)

        portraitCell = headerRow.add(portraitActor).top().padRight(10f)
        headerRow.add(headerTextCol).top().left().expandX().fillX()
        rebuildHeaderTextCol(keyboardOpen = false)
        add(headerRow).colspan(2).width(chatWidth).left().padBottom(4f).row()
        addSeparator()
        scrollPaneCell = add(scrollPane).colspan(2).width(chatWidth).minHeight(MIN_SCROLL_HEIGHT).expandY().fillY().padTop(5f)
        row()
        dealCardCell = add(dealCardWrapper).colspan(2).width(chatWidth).padTop(4f)
        row()
        rebuildQuickPrompts()
        quickPromptsCell = add(quickPromptsScroll).colspan(2).width(chatWidth).height(QUICK_PROMPTS_HEIGHT).padTop(4f)
        row()
        inputCell = add(input).width(chatWidth - SEND_BUTTON_WIDTH - 10f).padTop(4f)
        add(sendButton).width(SEND_BUTTON_WIDTH).padLeft(10f).padTop(4f).row()

        bottomRow.add("Back".toTextButton().apply {
            onClick {
                ttsPlayer.onDiplomacyClosed()
                PlatformLlm.applyChatOrientation(inChat = false)
                diplomacyScreen.updateRightSide(aiCiv)
            }
        })
        bottomRow.add("AI Model Setup".toTextButton().apply {
            onClick { openModelSetupPopup() }
        })
        bottomRowCell = add(bottomRow).colspan(2).padTop(6f)
        row()

        for (outboxLine in negotiation.drainOutboxLinesFor(aiCiv, humanCiv)) {
            session.addLeaderInitiative(outboxLine)
        }
        val currentTurn = humanCiv.gameInfo.turns
        ChatStore.pendingProactiveDealFor(pairKey, currentTurn)?.let { proactive ->
            setPendingDealState(proactive)
            ChatStore.setPendingProactiveDeal(pairKey, null)
        }
        if (pendingDeal == null) {
            ChatStore.activePendingDealFor(pairKey, currentTurn)?.let { restored ->
                pendingDeal = restored
            }
        }
        if (pendingDeal == null && pendingClassicTrade == null) {
            ChatStore.activePendingClassicTradeFor(pairKey, currentTurn)?.let { (trade, accepted) ->
                pendingClassicTrade = trade
                pendingClassicAccepted = accepted
            }
        }
        if (negotiation.isAudienceEndedForTurn(aiCiv, humanCiv)) {
            lockAudienceForTurn()
        }
        sendButton.onClick { send() }
        input.keyShortcuts.add(Input.Keys.ENTER) { send() }

        events.receive(UncivStage.VisibleAreaChanged::class) {
            applyVisibleArea(it.visibleArea)
        }

        PlatformLlm.applyChatOrientation(inChat = true)
        refresh()
        applyVisibleArea(lastVisibleArea)

        val (initialProfile, initialFacts) = negotiation.chatContext(aiCiv, humanCiv)
        currentMood = LeaderMoodResolver.resolve(initialProfile.relationship, initialProfile.atWar)
        portraitActor.setMood(currentMood)
        portraitActor.setTtsAudioPriority(TtsSettings.isEnabled() && !ttsPlayer.isMuted)
        val staticSystemPrompt = ChatPromptBuilder.systemPrompt(
            initialProfile, initialFacts,
            maxReplyTokens = LlmSettings.replyLengthPreset().chatTokens
        )

        Concurrency.run("Warmup local LLM") {
            if (!LlmSettings.isUsingOnDevice() || LlmSettings.modelManager.downloadedModels().isNotEmpty()) {
                LlmSettings.warmUpBackgroundModel()
                LlmSettings.prePrefillSystemPrompt(staticSystemPrompt)
            }
            launchOnGLThread {
                modelLabel.setText("AI: ${LlmSettings.statusDescription()}")
            }
        }
    }

    private fun computeChatWidth(): Float {
        val stageW = diplomacyScreen.stage.width
        val stageH = diplomacyScreen.stage.height
        if (stageH > stageW && stageW >= 280f) {
            return (stageW - 24f).coerceIn(300f, MAX_CHAT_WIDTH)
        }
        return diplomacyScreen.rightSideLabelWidth()
            .takeIf { it >= 280f }
            ?.coerceIn(300f, MAX_CHAT_WIDTH)
            ?: DEFAULT_CHAT_WIDTH
    }

    private var lastDisposedStageNull = false
    private var inSetStage = false

    override fun setStage(newStage: Stage?) {
        if (inSetStage || stage === newStage) return
        inSetStage = true
        try {
            super.setStage(newStage)
            if (newStage == null) {
                if (!lastDisposedStageNull) {
                    lastDisposedStageNull = true
                    events.stopReceiving()
                    ttsPlayer.stopAndFlush()
                    portraitActor.dispose()
                }
            } else {
                lastDisposedStageNull = false
            }
        } finally {
            inSetStage = false
        }
    }

    private fun rebuildQuickPrompts() {
        quickPromptsTable.clear()
        val atWar = humanCiv.isAtWarWith(aiCiv)
        val firstRival = humanCiv.getKnownCivs()
            .firstOrNull { it.isMajorCiv && !it.isDefeated() && it != aiCiv && it != humanCiv }
            ?.civName

        val prompts = buildList {
            if (atWar) {
                add(QuickPromptSpec("make_peace", "Make Peace", "Let us make peace."))
                add(QuickPromptSpec("peace_gold", "Peace + Gold", "Give me 100 gold for peace."))
                add(QuickPromptSpec("demand_surrender", "Demand Surrender", "Your forces are beaten. Will you agree to peace?"))
            } else {
                add(QuickPromptSpec("non_aggression", "Non-Aggression", "Let us sign a Non-Aggression Pact for 20 turns."))
                add(QuickPromptSpec("offer_trade", "Offer Trade", "I offer 100 gold for one of your luxury resources."))
                add(QuickPromptSpec("open_borders", "Open Borders", "I offer Open Borders for your Open Borders."))
                add(QuickPromptSpec("border_warning", "Border Warning", "Stop settling cities near my borders."))
                if (firstRival != null) {
                    add(QuickPromptSpec("ask_rival", "Ask: $firstRival", "What do you think of $firstRival?", firstRival))
                    add(QuickPromptSpec("joint_war", "Joint War", "Will you join me in war against $firstRival?", firstRival))
                }
            }
        }

        for (spec in prompts) {
            val chip = "⚡ ${spec.label}".toTextButton().apply {
                pad(4f, 8f, 4f, 8f)
                if (waitingForReply || input.isDisabled) disable()
                onClick {
                    if (!waitingForReply && !input.isDisabled) {
                        lastSelectedChip = spec
                        input.text = spec.template
                        input.cursorPosition = spec.template.length
                        diplomacyScreen.stage.keyboardFocus = input
                    }
                }
            }
            quickPromptsTable.add(chip)
        }
    }

    private fun setPendingDealState(draft: DealDraft?) {
        pendingDeal = draft
        ChatStore.setActivePendingDeal(pairKey, draft, humanCiv.gameInfo.turns)
        if (draft != null) {
            pendingClassicTrade = null
            ChatStore.setActivePendingClassicTrade(pairKey, null, false, humanCiv.gameInfo.turns)
        }
    }

    private fun setPendingClassicTradeState(trade: Trade?, accepted: Boolean = false) {
        pendingClassicTrade = trade
        pendingClassicAccepted = accepted
        ChatStore.setActivePendingClassicTrade(pairKey, trade, accepted, humanCiv.gameInfo.turns)
        if (trade != null) {
            pendingDeal = null
            ChatStore.setActivePendingDeal(pairKey, null, humanCiv.gameInfo.turns)
        }
    }

    private fun rebuildHeaderTextCol(keyboardOpen: Boolean) {
        val portraitAllowance = if (keyboardOpen) 0f else (portraitActor.prefWidth + 14f)
        val textColWidth = (chatWidth - portraitAllowance).coerceAtLeast(180f)
        headerTextCol.clearChildren()
        headerTextCol.add(titleLabel).left().row()
        if (!keyboardOpen) {
            headerTextCol.add(modelLabel).width(textColWidth).left().padBottom(2f).row()
            headerTextCol.add(treatyStatusLabel).width(textColWidth).left().padBottom(4f).row()
            if (TtsSettings.isEnabled()) {
                voiceControlsRow.isVisible = true
                voiceControlsRow.invalidate()
                headerTextCol.add(voiceControlsRow).left().padTop(2f).row()
            } else {
                voiceControlsRow.isVisible = false
            }
        } else {
            voiceControlsRow.isVisible = false
        }
        headerTextCol.invalidate()
        headerTextCol.pack()
    }

    private fun applyVisibleArea(visibleArea: Rectangle) {
        lastVisibleArea = Rectangle(visibleArea)
        val newWidth = computeChatWidth()
        if (kotlin.math.abs(newWidth - chatWidth) > 8f) {
            chatWidth = newWidth
            getCell(headerRow)?.width(chatWidth)
            scrollPaneCell.width(chatWidth)
            dealCardCell.width(chatWidth)
            quickPromptsCell.width(chatWidth)
            inputCell.width(chatWidth - SEND_BUTTON_WIDTH - 10f)
        }

        val stageHeight = diplomacyScreen.stage.height.takeIf { it > 0f } ?: 600f
        val keyboardInset = visibleArea.y.coerceAtLeast(0f)
        val topInset = (stageHeight - (visibleArea.y + visibleArea.height)).coerceAtLeast(0f)
        val keyboardOpen = keyboardInset > KEYBOARD_OPEN_THRESHOLD
        val portraitBarAllowance = diplomacyScreen.portraitTopBarHeight()

        // Pin ChatTable to top of rightSideTable so the soft keyboard never covers the input row in portrait mode
        top()
        diplomacyScreen.rightSideTable.top()
        padTop(topInset + if (keyboardOpen) 4f else DEFAULT_PAD)
        padBottom(keyboardInset + if (keyboardOpen) 16f else DEFAULT_PAD)

        portraitActor.isVisible = !keyboardOpen
        if (keyboardOpen) {
            portraitCell.size(0f).padRight(0f)
        } else {
            portraitCell.size(portraitActor.prefWidth, portraitActor.prefHeight).padRight(10f)
        }
        rebuildHeaderTextCol(keyboardOpen)

        quickPromptsScroll.isVisible = !keyboardOpen
        if (keyboardOpen) {
            quickPromptsCell.height(0f).padTop(0f)
        } else {
            quickPromptsCell.height(QUICK_PROMPTS_HEIGHT).padTop(4f)
        }

        bottomRow.isVisible = !keyboardOpen
        if (keyboardOpen) {
            bottomRowCell.height(0f).padTop(0f)
        } else {
            bottomRowCell.height(Value.prefHeight).padTop(6f)
        }

        val hasCard = pendingDeal != null || pendingClassicTrade != null
        // visibleHeight already excludes topInset and keyboardInset; do not subtract them a second time
        val visibleHeight = visibleArea.height.takeIf { it > 0f } ?: (stageHeight - topInset - keyboardInset)
        headerRow.invalidateHierarchy()
        headerRow.pack()
        bottomRow.invalidateHierarchy()
        bottomRow.pack()
        val measuredHeader = headerRow.prefHeight.coerceAtLeast(if (keyboardOpen) 34f else 110f)
        val measuredInput = input.prefHeight.coerceAtLeast(38f)
        val measuredBottom = if (keyboardOpen) 0f else bottomRow.prefHeight.coerceAtLeast(42f)
        val measuredQuick = if (keyboardOpen) 0f else QUICK_PROMPTS_HEIGHT
        val innerPad = if (keyboardOpen) 26f else 44f
        val chromeHeight = measuredHeader + measuredInput + measuredBottom + measuredQuick + portraitBarAllowance + innerPad
        val cardHeight = if (hasCard) DEAL_CARD_ESTIMATED_HEIGHT else 0f
        val availableForScroll = (visibleHeight - chromeHeight - cardHeight)
            .coerceAtLeast(MIN_SCROLL_HEIGHT)
        scrollPaneCell.height(availableForScroll).maxHeight(availableForScroll)

        invalidateHierarchy()
        diplomacyScreen.rightSideTable.invalidateHierarchy()
        layout()
        scrollToEnd()
    }

    private fun lockAudienceForTurn() {
        input.isDisabled = true
        input.messageText = "Audience ended by $leaderName until next turn."
        sendButton.disable()
        setPendingDealState(null)
        setPendingClassicTradeState(null)
    }

    private fun send() {
        val text = input.text.trim()
        if (text.isEmpty() || waitingForReply || negotiation.isAudienceEndedForTurn(aiCiv, humanCiv)) return
        val matchedChip = lastSelectedChip?.takeIf { it.template.equals(text, ignoreCase = true) }
        lastSelectedChip = null
        input.text = ""
        setPendingDealState(null)
        setPendingClassicTradeState(null)
        activePonderingPrefix = null
        latestTurnNotices.clear()
        ttsPlayer.beginNewTurn()
        portraitActor.setTtsAudioPriority(TtsSettings.isEnabled() && !ttsPlayer.isMuted)
        session.say(text)
        negotiation.saveChatData()

        // True Hybrid Fast-Path: unedited quick-prompt chip bypasses LLM (<50 ms Civ 5/6 speed)
        if (matchedChip != null) {
            val prepared = negotiation.prepareChatTurn(aiCiv, humanCiv, text, semanticHint = null)
            val instantText = negotiation.buildInstantHybridReply(aiCiv, prepared, matchedChip.id, matchedChip.targetCivName)
            session.addLeaderInitiative(instantText)
            portraitActor.onFullUtterance(instantText)
            ttsPlayer.onFinalReplyText(instantText, voiceProfile, currentMood, DiplomacyVoiceEvent.None)
            applyTurnPostState(prepared, reply = ChatSession.Reply.Said(instantText))
            return
        }

        waitingForReply = true
        val turnSeq = activeTurnSeq.incrementAndGet()
        val firstTokenArrived = AtomicBoolean(false)
        sendButton.disable()
        rebuildQuickPrompts()
        refresh()

        val semCtx = negotiation.captureSemanticContext(aiCiv, humanCiv, text)
        val previewProfile = negotiation.chatContext(aiCiv, humanCiv).first
        val ponderingChoices = previewProfile.ponderingLines
        val ponderingLine = if (ponderingChoices.isNotEmpty()) {
            ponderingChoices[turnSeq % ponderingChoices.size]
        } else {
            "Hmm... give me a moment to weigh your words."
        }
        var lastStreamUiUpdateMs = 0L

        Concurrency.run("Leader pondering timer") {
            try {
                Thread.sleep(PONDERING_DELAY_MS)
            } catch (_: InterruptedException) {
                return@run
            }
            if (activeTurnSeq.get() == turnSeq && !firstTokenArrived.get()) {
                launchOnGLThread {
                    if (waitingForReply && activeTurnSeq.get() == turnSeq && !firstTokenArrived.get()) {
                        activePonderingPrefix = ponderingLine
                        streamingLineLabel?.setText("$leaderName: $ponderingLine")
                        scrollToEnd()
                    }
                }
            }
        }

        Concurrency.run("Leader chat") {
            var prepared: PreparedChatTurn? = null
            var reply: ChatSession.Reply? = null
            try {
                val semanticHint = negotiation.runSemanticParserIfNeeded(semCtx)
                prepared = withGLContext {
                    negotiation.prepareChatTurn(aiCiv, humanCiv, text, semanticHint)
                }
                val p = prepared
                reply = session.reply(
                    profile = p.profile,
                    facts = p.facts,
                    toneNote = p.effectiveToneNote,
                    proposalDirective = p.directive,
                    proposalAccepted = p.allowsAgreement,
                    onStreamText = { partial ->
                        firstTokenArrived.set(true)
                        val now = System.currentTimeMillis()
                        if (now - lastStreamUiUpdateMs >= STREAM_UI_THROTTLE_MS) {
                            lastStreamUiUpdateMs = now
                            launchOnGLThread {
                                if (waitingForReply && activeTurnSeq.get() == turnSeq) {
                                    if (partial == "…") {
                                        portraitActor.stopSpeaking()
                                        ttsPlayer.stopAndFlush()
                                    } else {
                                        portraitActor.onTokenChunk(partial.takeLast(14))
                                        ttsPlayer.onStreamedPartialText(partial, voiceProfile, currentMood)
                                    }
                                    val prefix = activePonderingPrefix
                                    val combined = if (prefix != null) "$leaderName: $prefix\n$partial" else "$leaderName: $partial"
                                    streamingLineLabel?.setText(combined)
                                    scrollToEnd()
                                }
                            }
                        }
                    }
                )
            } catch (e: Throwable) {
                reply = ChatSession.Reply.Failed("Chat error: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                launchOnGLThread {
                    waitingForReply = false
                    streamingLineLabel = null
                    applyTurnPostState(prepared, reply)
                }
            }
        }
    }

    private fun applyTurnPostState(prepared: PreparedChatTurn?, reply: ChatSession.Reply?) {
        val pairKey = "${aiCiv.civID}>${humanCiv.civID}"
        if (prepared != null) {
            describeToneConsequence(prepared.tone, prepared.denouncedNow)?.let { latestTurnNotices += it to Color.GOLD }
            prepared.persuasion?.let { pRes ->
                val color = if (pRes.backfired) Color.SALMON else Color.CYAN
                latestTurnNotices += pRes.uiNotice to color
            }
            prepared.bluffConfrontedNotice?.let { latestTurnNotices += it to Color.LIME }
            prepared.intelReport?.uiNotice?.let { latestTurnNotices += it to Color.GOLD }
        }
        val saidReply = reply as? ChatSession.Reply.Said
        var voiceEvent = DiplomacyVoiceEvent.None
        if (prepared != null) {
            currentMood = LeaderMoodResolver.resolve(
                relationship = prepared.profile.relationship,
                atWar = prepared.profile.atWar,
                recentPersuasionBackfired = prepared.persuasion?.backfired == true,
                recentTrackedBluff = saidReply?.trackedVerbalBluff == true,
                recentBetrayalOrWalkout = prepared.tone.walkedOut || prepared.denouncedNow
            )
            portraitActor.setMood(currentMood)
            voiceEvent = when {
                prepared.tone.walkedOut || prepared.denouncedNow -> DiplomacyVoiceEvent.BetrayedOrWar
                prepared.persuasion?.backfired == true -> DiplomacyVoiceEvent.PersuasionFailed
                prepared.allowsAgreement -> DiplomacyVoiceEvent.DealAccepted
                else -> DiplomacyVoiceEvent.None
            }
        }
        if (saidReply != null) {
            ttsPlayer.onFinalReplyText(saidReply.text, voiceProfile, currentMood, voiceEvent)
        }
        if (saidReply?.trackedVerbalBluff == true) {
            ChatStore.recordVerbalBluff(pairKey, saidReply.text.take(120))
            latestTurnNotices += "[Unbound Verbal Promise Tracked: $leaderName agreed verbally without signing a formal treaty - they may be bluffing! Ask for a formal deal or call out their deceit later.]" to Color.ORANGE
        }

        diplomacyScreen.updateLeftSideTable(aiCiv)
        negotiation.saveChatData()
        rebuildQuickPrompts()
        modelLabel.setText("AI: ${LlmSettings.statusDescription()}")

        if (prepared?.tone?.walkedOut == true || negotiation.isAudienceEndedForTurn(aiCiv, humanCiv)) {
            lockAudienceForTurn()
        } else {
            sendButton.enable()
            val acceptedDraft = prepared?.confirmableCommitmentDraft
            val classicTrade = prepared?.executableTrade
            val classicCanConfirm = prepared?.classicTrade is ClassicTradeAssessment.Accepted ||
                prepared?.classicTrade is ClassicTradeAssessment.Counteroffered
            if (acceptedDraft != null) {
                setPendingDealState(acceptedDraft)
            } else if (classicTrade != null) {
                setPendingClassicTradeState(classicTrade, classicCanConfirm)
            }
        }

        val failureReason = (reply as? ChatSession.Reply.Failed)?.reason
        if (failureReason != null && failureReason.contains("nothing usable", ignoreCase = true)) {
            activePonderingPrefix = null
            session.addLeaderInitiative("State your business plainly, and ${aiCiv.civName} shall answer.")
            negotiation.saveChatData()
            refresh(failure = null)
        } else {
            refresh(failure = failureReason)
        }
    }

    private fun refresh(failure: String? = null) {
        treatyStatusLabel.setText(negotiation.activeTreatySummary(aiCiv, humanCiv))
        transcriptTable.clear()
        streamingLineLabel = null
        val allMsgs = session.messages
        val lastLeaderIndex = allMsgs.indexOfLast { !it.fromPlayer }
        allMsgs.forEachIndexed { idx, message ->
            if (!waitingForReply && idx == lastLeaderIndex && activePonderingPrefix != null) {
                addLine(leaderName, activePonderingPrefix!!, fromPlayer = false, color = Color.LIGHT_GRAY)
            }
            addLine(if (message.fromPlayer) "You" else leaderName, message.text, message.fromPlayer)
        }
        for ((notice, color) in latestTurnNotices) {
            addLine("", notice, fromPlayer = false, color = color)
        }
        if (waitingForReply) {
            val initialText = activePonderingPrefix ?: "…"
            streamingLineLabel = addLine(leaderName, initialText, false)
        }
        if (failure != null) addLine("", "($failure)", false, Color.GRAY)
        rebuildDealCard()
        applyVisibleArea(lastVisibleArea)
        Concurrency.run("Scroll chat") { launchOnGLThread { scrollToEnd() } }
    }

    private fun rebuildDealCard() {
        dealCardWrapper.clear()
        val draft = pendingDeal
        val trade = pendingClassicTrade
        if (draft != null) {
            buildCommitmentCard(draft)
        } else if (trade != null) {
            buildClassicTradeCard(trade, pendingClassicAccepted)
        }
    }

    private fun buildCommitmentCard(draft: DealDraft) {
        val card = Table(BaseScreen.skin).apply { defaults().pad(4f).left() }
        card.add("Proposed Commitment Deal (ready to confirm):".toLabel(fontColor = Color.GOLD, fontSize = 16)).colspan(3).row()
        for (item in draft.items) {
            val bullet = "- ${item.describe()}".toLabel(fontColor = Color.LIGHT_GRAY, fontSize = 14)
            bullet.wrap = true
            card.add(bullet).width(chatWidth - 40f).colspan(3).row()
        }
        val confirmBtn = "Confirm Deal".toTextButton().apply {
            onClick {
                val ok = negotiation.confirmChatDeal(draft)
                setPendingDealState(null)
                latestTurnNotices.clear()
                latestTurnNotices += (if (ok) "Deal confirmed and now active." else "The deal has expired or could not be activated.") to Color.GOLD
                refresh()
            }
        }
        val refuseBtn = "Refuse".toTextButton().apply {
            onClick {
                setPendingDealState(null)
                negotiation.refuseChatDeal(aiCiv, humanCiv)
                latestTurnNotices.clear()
                latestTurnNotices += "Proposal refused." to Color.GOLD
                refresh()
            }
        }
        val cancelBtn = "Dismiss".toTextButton().apply {
            onClick {
                setPendingDealState(null)
                refresh()
            }
        }
        card.add(confirmBtn).padRight(8f)
        card.add(refuseBtn).padRight(8f)
        card.add(cancelBtn).row()
        dealCardWrapper.add(card).width(chatWidth)
    }

    private fun buildClassicTradeCard(trade: Trade, canConfirmImmediately: Boolean) {
        val card = Table(BaseScreen.skin).apply { defaults().pad(4f).left() }
        val title = if (canConfirmImmediately) "Agreed Trade Terms:" else "Staged Trade Terms (not yet acceptable):"
        card.add(title.toLabel(fontColor = Color.GOLD, fontSize = 16)).colspan(3).row()
        val summary = negotiation.describeHumanSideTrade(trade, humanCiv.civName, aiCiv.civName)
            .toLabel(fontColor = Color.LIGHT_GRAY, fontSize = 14)
        summary.wrap = true
        card.add(summary).width(chatWidth - 40f).colspan(3).row()

        if (canConfirmImmediately) {
            val confirmBtn = "Confirm Trade".toTextButton().apply {
                onClick {
                    val ok = negotiation.executeAcceptedTrade(aiCiv, humanCiv, trade)
                    setPendingClassicTradeState(null)
                    latestTurnNotices.clear()
                    latestTurnNotices += (if (ok) "Trade completed." else "The trade is no longer valid.") to Color.GOLD
                    diplomacyScreen.updateLeftSideTable(aiCiv)
                    refresh()
                }
            }
            card.add(confirmBtn).padRight(8f)
        }
        val openTableBtn = "Open in Trade Table".toTextButton().apply {
            onClick {
                val table = diplomacyScreen.setTrade(aiCiv)
                table.tradeView.setStagedTrade(trade)
                table.offerColumnsTable.update()
                table.enableOfferButton(true)
            }
        }
        val cancelBtn = "Cancel".toTextButton().apply {
            onClick {
                setPendingClassicTradeState(null)
                refresh()
            }
        }
        card.add(openTableBtn).padRight(8f)
        card.add(cancelBtn).row()
        dealCardWrapper.add(card).width(chatWidth)
    }

    private fun describeToneConsequence(tone: MessageToneAnalysis, denouncedNow: Boolean = false): String? {
        if (tone.opinionDelta == 0f && !tone.walkedOut && !denouncedNow) return null
        val deltaInt = tone.opinionDelta.toInt()
        val signed = if (deltaInt >= 0) "+$deltaInt" else "$deltaInt"
        if (tone.walkedOut) {
            val denounceText = if (denouncedNow) " $leaderName has publicly DENOUNCED your civilization!" else ""
            return "[AUDIENCE TERMINATED ($signed opinion): $leaderName stormed out over your repeated insults!$denounceText]"
        }
        return when (tone.manipulation) {
            ManipulationSignal.FalseOffer ->
                "[Diplomatic penalty ($signed opinion): Caught offering wealth or resources you do not possess — ${tone.falseOfferReasons.joinToString("; ")}]"
            ManipulationSignal.BrownNosing ->
                "[Diplomatic penalty ($signed opinion): Leader detected manipulative flattery / brown-nosing]"
            ManipulationSignal.Hypocrisy ->
                "[Diplomatic penalty ($signed opinion): Praise contradicted your hostile diplomatic record]"
            ManipulationSignal.FabricatedClaim ->
                "[Diplomatic penalty ($signed opinion): Claimed a past offer or promise that never happened]"
            ManipulationSignal.None ->
                if (tone.opinionDelta < 0f) {
                    val warning = if (tone.hostileStrikes == 2) " — one more insult will terminate this audience!" else ""
                    "[Diplomatic penalty ($signed opinion): Insulting or threatening language (strike ${tone.hostileStrikes}/3)$warning]"
                } else "[Diplomatic bonus ($signed opinion): Respectful demeanour]"
        }
    }

    private fun openModelSetupPopup() {
        val popup = Popup(diplomacyScreen)
        popup.addGoodSizedLabel("On-Device AI Model Setup (100% Local)", size = 20).colspan(2).row()
        popup.addGoodSizedLabel("Active: ${LlmSettings.statusDescription()}", size = 14).colspan(2).padBottom(4f).row()
        popup.addGoodSizedLabel(
            "Download any model below on demand, then press 'Set as ★ Default' to use it in diplomacy chat.",
            size = 12
        ).colspan(2).padBottom(8f).row()

        val listTable = Table().apply { defaults().pad(4f).left() }
        val modelsToShow = MobileModelSpec.primaryCatalog() + LlmSettings.modelManager.customModels()
        for (spec in modelsToShow) {
            val downloaded = LlmSettings.modelManager.isDownloaded(spec)
            val isDefault = LlmSettings.isDefaultModel(spec)
            val isFallback = LlmSettings.isFallbackModel(spec)
            val badge = buildString {
                if (isDefault) append("[★ DEFAULT] ")
                if (isFallback) append("[⚡ FALLBACK] ")
            }
            val titleColor = when {
                isDefault -> Color.GOLD
                isFallback -> Color.CYAN
                else -> Color.WHITE
            }
            val sizeStr = if (spec.approxSizeMb >= 1000) {
                String.format(Locale.ROOT, "%.1f GB", spec.approxSizeMb / 1000f)
            } else {
                "${spec.approxSizeMb} MB"
            }

            val title = "$badge${spec.displayName}  (${spec.speedLabel.ifBlank { "Varies" }} | ~$sizeStr)".toLabel(titleColor, 14).apply { wrap = true }
            listTable.add(title).width(500f).colspan(2).left().row()
            if (spec.bestFor.isNotBlank()) {
                val best = "Best for: ${spec.bestFor}".toLabel(Color.LIGHT_GRAY, 12).apply { wrap = true }
                listTable.add(best).width(500f).colspan(2).left().row()
            }
            if (spec.caveat.isNotBlank()) {
                val caveat = "Note: ${spec.caveat}".toLabel(Color.GRAY, 11).apply { wrap = true }
                listTable.add(caveat).width(500f).colspan(2).left().row()
            }

            val selectLabel = if (isDefault) "★ Current Default" else "Set as ★ Default"
            val selectBtn = selectLabel.toTextButton().apply {
                if (isDefault) disable()
                onClick {
                    LlmSettings.selectModel(spec.ollamaTag)
                    modelLabel.setText("AI: ${LlmSettings.statusDescription()}")
                    if (downloaded) {
                        Concurrency.run("Warmup selected LLM") {
                            LlmSettings.warmUpBackgroundModel()
                            launchOnGLThread {
                                modelLabel.setText("AI: ${LlmSettings.statusDescription()}")
                            }
                        }
                    }
                    popup.close()
                }
            }
            val dlBtn = if (spec.isCustom) {
                "Custom Local ($sizeStr)".toTextButton().apply { disable() }
            } else {
                val dlText = if (downloaded) "Downloaded ($sizeStr)" else "Download ($sizeStr)"
                dlText.toTextButton().apply {
                    if (downloaded) disable()
                    onClick {
                        disable()
                        setText("Downloading...")
                        Concurrency.run("Download LLM") {
                            try {
                                LlmSettings.modelManager.download(spec) { doneMb, totalMb ->
                                    launchOnGLThread { setText("Downloading $doneMb / $totalMb MB") }
                                }
                                launchOnGLThread {
                                    setText("Downloaded ($sizeStr)")
                                    modelLabel.setText("AI: ${LlmSettings.statusDescription()}")
                                }
                            } catch (e: Exception) {
                                launchOnGLThread {
                                    enable()
                                    setText("Failed: retry")
                                    latestTurnNotices += "(Model download failed: ${e.message})" to Color.SALMON
                                    refresh()
                                }
                            }
                        }
                    }
                }
            }
            listTable.add(selectBtn).left().pad(4f)
            listTable.add(dlBtn).right().pad(4f).row()
            listTable.addSeparator()
        }
        val listScroll = ScrollPane(listTable, BaseScreen.skin).apply {
            setFadeScrollBars(false)
            setScrollingDisabled(true, false)
        }
        popup.add(listScroll).width(540f).maxHeight(360f).colspan(2).row()
        popup.addGoodSizedLabel("Tip: Manage Legacy/Custom GGUFs or delete model files in Settings -> AI Models.", size = 12)
            .colspan(2).padTop(4f).row()
        popup.addCloseButton()
        popup.open(force = true)
    }

    private fun scrollToEnd() {
        transcriptTable.invalidateHierarchy()
        scrollPane.layout()
        scrollPane.scrollPercentY = 1f
        scrollPane.updateVisualScroll()
    }

    private fun addLine(speaker: String, text: String, fromPlayer: Boolean, color: Color = if (fromPlayer) Color.SKY else Color.WHITE): Label {
        val line = (if (speaker.isEmpty()) text else "$speaker: $text").toLabel(fontColor = color)
        line.wrap = true
        line.setAlignment(Align.left)
        transcriptTable.add(line).width(chatWidth - 30f).row()
        return line
    }

    companion object {
        private const val DEFAULT_CHAT_WIDTH = 520f
        private const val MAX_CHAT_WIDTH = 640f
        private const val SEND_BUTTON_WIDTH = 100f
        private const val DEFAULT_PAD = 10f
        private const val MIN_SCROLL_HEIGHT = 60f
        private const val QUICK_PROMPTS_HEIGHT = 44f
        private const val STREAM_UI_THROTTLE_MS = 60L
        private const val PONDERING_DELAY_MS = 1500L
        private const val KEYBOARD_OPEN_THRESHOLD = 40f
        private const val KEYBOARD_OPEN_CHROME_HEIGHT = 110f
        private const val NORMAL_CHROME_HEIGHT = 260f
        private const val DEAL_CARD_ESTIMATED_HEIGHT = 115f
    }
}
