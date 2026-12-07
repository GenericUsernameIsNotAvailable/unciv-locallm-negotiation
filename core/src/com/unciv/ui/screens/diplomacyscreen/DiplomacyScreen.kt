package com.unciv.ui.screens.diplomacyscreen

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.scenes.scene2d.ui.SplitPane
import com.badlogic.gdx.scenes.scene2d.ui.Table
import com.badlogic.gdx.scenes.scene2d.ui.TextButton
import com.badlogic.gdx.utils.Align
import com.unciv.Constants
import com.unciv.GUI
import com.unciv.UncivGame
import com.unciv.logic.civilization.Civilization
import com.unciv.logic.civilization.NotificationIcon
import com.unciv.logic.civilization.diplomacy.DiplomacyFlags
import com.unciv.logic.civilization.diplomacy.DiplomacyManager
import com.unciv.logic.civilization.diplomacy.DiplomaticStatus
import com.unciv.logic.civilization.diplomacy.RelationshipLevel
import com.unciv.logic.negotiation.ChatStore
import com.unciv.logic.negotiation.LlmSettings
import com.unciv.logic.trade.Trade
import com.unciv.models.translations.tr
import com.unciv.ui.audio.MusicMood
import com.unciv.ui.audio.MusicTrackChooserFlags
import com.unciv.ui.components.extensions.addSeparator
import com.unciv.ui.components.extensions.disable
import com.unciv.ui.components.extensions.getCloseButton
import com.unciv.ui.components.extensions.surroundWithCircle
import com.unciv.ui.components.extensions.toLabel
import com.unciv.ui.components.extensions.toTextButton
import com.unciv.ui.components.fonts.Fonts
import com.unciv.ui.components.input.KeyCharAndCode
import com.unciv.ui.components.input.KeyboardBinding
import com.unciv.ui.components.input.keyShortcuts
import com.unciv.ui.components.input.onActivation
import com.unciv.ui.components.input.onClick
import com.unciv.ui.components.tilegroups.citybutton.InfluenceTable
import com.unciv.ui.images.ImageGetter
import com.unciv.ui.popups.ConfirmPopup
import com.unciv.ui.screens.basescreen.BaseScreen
import com.unciv.ui.screens.basescreen.RecreateOnResize
import com.unciv.view.CivView
import com.unciv.view.ForeignCivView
import kotlin.math.floor
import com.unciv.ui.components.widgets.AutoScrollPane as ScrollPane

/**
 * Creates the diplomacy screen for [viewingCivView].
 *
 * When [selectCivView] is given and [selectTrade] is not, that Civilization is selected as if clicked on the left side.
 * When [selectCivView] is given and [selectTrade] is not but [showTrade] is set, the [TradeTable] for that Civilization is shown.
 * When [selectCivView] and [selectTrade] are supplied, that Trade for that Civilization is selected, used for the counter-offer option from `TradePopup`.
 * Note calling this with [selectCivView] a City State and [selectTrade] supplied is **not allowed**.
 */
class DiplomacyScreen(
    internal val viewingCivView: CivView,
    private val selectCivView: ForeignCivView? = null,
    private val selectTrade: Trade? = null,
    private val showTrade: Boolean = selectTrade != null,
    private val showChat: Boolean = false
): BaseScreen(), RecreateOnResize {
    companion object {
        private const val nationIconSize = 100f
        private const val nationIconPad = 10f
        private const val closeButtonSize = 50f
        /** distance of the floating close button from the top and right */
        private const val closeButtonPad = 10f
    }

    internal val viewingCiv: Civilization = viewingCivView.getCiv()
    private val selectCiv: Civilization? = selectCivView?.getCiv()

    private val highlightColor: Color = clearColor.cpy().lerp(skin.getColor("color"), 0.333f)

    private val leftSideTable = Table().apply {
        background = skinStrings.getUiBackground("DiplomacyScreen/LeftSide", tintColor = clearColor)
    }
    private val leftSideScroll = ScrollPaneWithMinSize()

    private var highlightedCivButton: Table? = null
    private val highlightBackground = skinStrings.getUiBackground("DiplomacyScreen/SelectedCiv", tintColor = highlightColor)

    internal val rightSideTable = Table().apply {
        background = skinStrings.getUiBackground("DiplomacyScreen/RightSide", tintColor = highlightColor)
    }

    private val splitPane = SplitPaneCenteringLeftSide()

    private var activeChatCiv: Civilization? = null
    private var currentSelectedCiv: Civilization? = selectCiv
    private var isRecreating: Boolean = false
    private var ownedBackdropTexture: com.badlogic.gdx.graphics.Texture? = null

    private val portraitNavContainer = Table().apply { top().left() }
    private val portraitNavBar = Table().apply {
        left()
        defaults().pad(4f)
    }
    private val portraitLeadersBtn = "Leaders >".toTextButton()
    private val portraitCurrentCivLabel = "".toLabel(Color.GOLD, 16)
    private val portraitDrawerList = Table().apply { top().left().defaults().pad(4f).fillX() }
    private val portraitDrawerScroll = ScrollPane(portraitDrawerList).apply {
        setFadeScrollBars(false)
        setScrollingDisabled(true, false)
    }
    private var portraitDrawerOpen: Boolean = false
    private var showingAlliances: Boolean = false

    internal fun isPortraitLayout(): Boolean = stage.height > stage.width

    internal fun portraitTopBarHeight(): Float =
        if (isPortraitLayout()) 58f else 0f

    private fun isShowingOverview(): Boolean =
        currentSelectedCiv == null && activeChatCiv == null && !showingAlliances

    private fun isPortraitChat(): Boolean =
        isPortraitLayout() || isShowingOverview()

    private fun applyPortraitSplitState() {
        when {
            isPortraitLayout() -> {
                leftSideScroll.isVisible = false
                splitPane.splitAmount = 0f
                portraitNavContainer.isVisible = true
                refreshPortraitNavBar()
            }
            isShowingOverview() -> {
                leftSideScroll.isVisible = false
                splitPane.splitAmount = 0f
                portraitDrawerOpen = false
                portraitNavContainer.isVisible = false
            }
            else -> {
                leftSideScroll.isVisible = true
                splitPane.splitAmount = 0.2f.coerceAtLeast(leftSideScroll.prefWidth / stage.width)
                portraitDrawerOpen = false
                portraitNavContainer.isVisible = false
            }
        }
    }

    private fun exitChatModeIfActive() {
        if (activeChatCiv != null) {
            activeChatCiv = null
            com.unciv.logic.negotiation.PlatformLlm.applyChatOrientation(inChat = false)
        }
        applyPortraitSplitState()
    }

    internal fun applyLoreBackdrop(otherCiv: Civilization?) {
        val prevTex = ownedBackdropTexture
        ownedBackdropTexture = null
        if (!LlmSettings.loreDiplomacyUiEnabled() || otherCiv == null) {
            rightSideTable.background = skinStrings.getUiBackground("DiplomacyScreen/RightSide", tintColor = highlightColor)
            prevTex?.dispose()
            return
        }
        val diplomacyManager = viewingCiv.getDiplomacyManager(otherCiv)
        val mood = if (diplomacyManager != null) {
            DiplomacyLoreWriter.resolveMood(otherCiv, viewingCiv, diplomacyManager)
        } else {
            DiplomacySceneMood.NEUTRAL
        }
        val result = DiplomacyBackdropBuilder.createForCiv(otherCiv, mood)
        ownedBackdropTexture = result.ownedTexture
        rightSideTable.background = result.drawable
        prevTex?.dispose()
    }

    private fun refreshPortraitNavBar() {
        if (!isPortraitLayout()) return
        val curCiv = currentSelectedCiv ?: activeChatCiv
        val leaderText = curCiv?.let {
            val l = it.nation.leaderName.ifEmpty { it.civName }
            "$l (${it.civName})"
        } ?: "Select a Nation"
        portraitCurrentCivLabel.setText(leaderText)
        portraitLeadersBtn.setText(if (portraitDrawerOpen) "Leaders v" else "Leaders >")

        portraitNavContainer.clearChildren()
        val barBg = skinStrings.getUiBackground("General/Border", tintColor = Color(0.07f, 0.09f, 0.15f, 0.96f))
        portraitNavBar.background = barBg
        portraitNavBar.clearChildren()
        val navWidth = stage.width.coerceAtLeast(300f)
        val selectedId = (activeChatCiv ?: currentSelectedCiv)?.civID
        val currentTurn = viewingCiv.gameInfo.turns

        // Horizontally scrollable leader strip so players can switch leaders while the keyboard is open
        val portraitLeaderStrip = Table().apply { left(); defaults().padRight(4f) }
        if (viewingCiv.gameInfo.gameParameters.multiNationAlliances) {
            val due = viewingCiv.gameInfo.alliances.any { it.isMember(viewingCiv.civName) && it.isSummitDue(viewingCiv.gameInfo.turns) }
            val aTint = if (showingAlliances || due) Color(0.28f, 0.24f, 0.10f, 0.98f) else Color(0.14f, 0.20f, 0.34f, 0.95f)
            val aChip = Table().apply {
                background = skinStrings.getUiBackground("General/Border", tintColor = aTint)
                pad(3f, 8f, 3f, 8f)
                add((if (due) "Summit!" else "Alliances").toLabel(fontColor = Color.GOLD, fontSize = 13, hideIcons = true))
                onClick {
                    portraitDrawerOpen = false
                    showAlliances()
                }
            }
            portraitLeaderStrip.add(aChip).height(40f)
        }
        for (civ in viewingCiv.diplomacyFunctions.getKnownCivsSorted()) {
            val isCurrent = civ.civID == selectedId
            val isWar = civ.isAtWarWith(viewingCiv)
            val hasDeal = ChatStore.hasAnyPendingDealFor("${civ.civID}>${viewingCiv.civID}", currentTurn)
            val chipTint = when {
                isCurrent -> Color(0.22f, 0.34f, 0.54f, 0.98f)
                isWar -> Color(0.32f, 0.12f, 0.12f, 0.95f)
                hasDeal -> Color(0.26f, 0.22f, 0.10f, 0.95f)
                else -> Color(0.11f, 0.14f, 0.22f, 0.92f)
            }
            val chip = Table().apply {
                background = skinStrings.getUiBackground("General/Border", tintColor = chipTint)
                pad(3f, 6f, 3f, 6f)
                add(ImageGetter.getNationPortrait(civ.nation, 28f)).size(28f).padRight(4f)
                add(civ.civName.take(9).toLabel(fontColor = if (isCurrent) Color.GOLD else Color.WHITE, fontSize = 13, hideIcons = true))
                onClick {
                    portraitDrawerOpen = false
                    val stayInChat = activeChatCiv != null && civ.isMajorCiv && civ.isAI()
                    updateLeftSideTable(civ)
                    if (stayInChat) setChat(civ) else updateRightSide(civ)
                    refreshPortraitNavBar()
                }
            }
            portraitLeaderStrip.add(chip).height(40f)
        }
        val stripScroll = com.badlogic.gdx.scenes.scene2d.ui.ScrollPane(portraitLeaderStrip, skin).apply {
            setScrollingDisabled(false, true)
            setFadeScrollBars(true)
        }
        val stripWidth = (navWidth - 110f - (closeButtonSize + closeButtonPad * 2f)).coerceAtLeast(120f)

        portraitNavBar.add(portraitLeadersBtn).padLeft(4f).padRight(6f)
        portraitNavBar.add(stripScroll).width(stripWidth).height(44f).left().expandX()
        // Reserve space on the right for the floating close button (X)
        portraitNavBar.add().width(closeButtonSize + closeButtonPad * 2f)

        portraitNavContainer.add(portraitNavBar).width(navWidth).height(54f).left().row()

        if (portraitDrawerOpen) {
            rebuildPortraitDrawerList(navWidth)
            val drawerBg = skinStrings.getUiBackground("General/Border", tintColor = Color(0.06f, 0.08f, 0.14f, 0.97f))
            val drawerHeight = (this@DiplomacyScreen.stage.height * 0.42f).coerceIn(180f, 380f)
            val drawerWrapper = Table().apply {
                background = drawerBg
                pad(6f)
                add(portraitDrawerScroll).width((navWidth - 16f).coerceAtLeast(240f))
                    .height(drawerHeight)
            }
            portraitNavContainer.add(drawerWrapper).width(navWidth).left().row()
        }
        portraitNavContainer.pack()
        portraitNavContainer.setPosition(0f, stage.height, Align.topLeft)
        portraitNavContainer.toFront()
        closeButton.toFront()
    }

    private fun rebuildPortraitDrawerList(navWidth: Float) {
        portraitDrawerList.clearChildren()
        val currentTurn = viewingCiv.gameInfo.turns
        val selectedId = (activeChatCiv ?: currentSelectedCiv)?.civID
        val rowWidth = (navWidth - 36f).coerceAtLeast(220f)
        val allNationsBtn = "All Nations Overview".toTextButton().apply {
            onClick {
                portraitDrawerOpen = false
                showNationsOverview()
            }
        }
        portraitDrawerList.add(allNationsBtn).width(rowWidth).left().padBottom(6f).row()
        if (viewingCiv.gameInfo.gameParameters.multiNationAlliances) {
            val alliancesDrawerBtn = "Multi-Nation Alliances & Summits".toTextButton().apply {
                onClick {
                    portraitDrawerOpen = false
                    showAlliances()
                }
            }
            portraitDrawerList.add(alliancesDrawerBtn).width(rowWidth).left().padBottom(6f).row()
        }
        for (civ in viewingCiv.diplomacyFunctions.getKnownCivsSorted()) {
            val leader = civ.nation.leaderName.ifEmpty { civ.civName }
            val pairKey = "${civ.civID}>${viewingCiv.civID}"
            val hasDeal = ChatStore.hasAnyPendingDealFor(pairKey, currentTurn)
            val isWar = civ.isAtWarWith(viewingCiv)
            val isCurrent = civ.civID == selectedId
            val tags = buildString {
                if (isWar) append(" [War]")
                if (hasDeal) append(" [Deal]")
                if (civ.isCityState) append(" [City-State]")
            }
            val labelText = if (isCurrent) "* $leader (${civ.civName})$tags" else "$leader (${civ.civName})$tags"

            val rowTable = Table().apply {
                val tint = when {
                    isCurrent -> Color(0.18f, 0.24f, 0.36f, 0.95f)
                    isWar -> Color(0.24f, 0.10f, 0.10f, 0.92f)
                    hasDeal -> Color(0.20f, 0.18f, 0.09f, 0.94f)
                    else -> Color(0.10f, 0.13f, 0.20f, 0.90f)
                }
                background = skinStrings.getUiBackground("General/Border", tintColor = tint)
                pad(6f)
                left()
                add(ImageGetter.getNationPortrait(civ.nation, 34f)).size(34f).padRight(10f)
                val lbl = labelText.toLabel(
                    fontColor = when {
                        hasDeal -> Color.GOLD
                        isWar -> Color.SALMON
                        else -> Color.WHITE
                    },
                    fontSize = 16,
                    hideIcons = true
                ).apply { wrap = true }
                add(lbl).width((rowWidth - 60f).coerceAtLeast(150f)).left()
                onClick {
                    portraitDrawerOpen = false
                    val stayInChat = activeChatCiv != null && civ.isMajorCiv && civ.isAI()
                    updateLeftSideTable(civ)
                    if (stayInChat) {
                        setChat(civ)
                    } else {
                        updateRightSide(civ)
                    }
                    refreshPortraitNavBar()
                }
            }
            portraitDrawerList.add(rowTable).width(rowWidth).left().row()
        }
    }

    private val closeButton = getCloseButton(closeButtonSize) {
        com.unciv.logic.negotiation.PlatformLlm.applyChatOrientation(inChat = false)
        LlmSettings.onDiplomacyClosed()
        game.popScreen()
    }

    internal fun isNotPlayersTurn() = !GUI.isAllowedChangeState()

    init {
        // In cramped conditions, start the left side with enough width for nation icon and padding, but allow it to get squeezed until just the icon fits.
        // (and SplitPane will squeeze even beyond the minWidth our left side supplies - when the right side has a conflicting minWidth, then both get squeezed).
        splitPane.splitAmount = 0.2f.coerceAtLeast(leftSideScroll.prefWidth / stage.width)

        updateLeftSideTable(selectCiv)

        splitPane.setFillParent(true)
        stage.addActor(splitPane)

        portraitLeadersBtn.onClick {
            portraitDrawerOpen = !portraitDrawerOpen
            refreshPortraitNavBar()
        }
        stage.addActor(portraitNavContainer)

        positionCloseButton()
        stage.addActor(closeButton) // This must come after the split pane so it will be above, that the button will be clickable
        applyPortraitSplitState()

        if (selectCiv != null) {
            if (showTrade) {
                val tradeTable = setTrade(selectCiv)
                if (selectTrade != null)
                    tradeTable.tradeView.setStagedTrade(selectTrade)
                tradeTable.offerColumnsTable.update()
            } else {
                updateRightSide(selectCiv)
            }
        } else {
            showNationsOverview()
        }

        globalShortcuts.add(KeyboardBinding.Civilopedia) { openCivilopedia() }
        if (showChat && selectCiv != null) setChat(selectCiv)
    }

    override fun getCivilopediaRuleset() = viewingCivView.ruleset

    private inner class ScrollPaneWithMinSize : ScrollPane(leftSideTable) {
        // On cramped screens 20% default splitAmount can make the left side smaller than a nation icon.
        // Also, content changes of the right side may claim too much space, pushing the split further to the left.
        // This reduces some ugliness - but remember Portrait lies, its size parameter means the *inner* circle.
        override fun getMinWidth() = if (isPortraitChat()) 0f else nationIconSize * 1.1f
        override fun getPrefWidth() = if (isPortraitChat()) 0f else minWidth + 2 * nationIconPad
    }

    private inner class SplitPaneCenteringLeftSide : SplitPane(leftSideScroll, rightSideTable, false, skin) {
        // A lot of effort for little effect, but noticeable on really cramped width.
        // SplitPane supports no events at all, but this centers the nation icons whenever splitAmount changes,
        // whether from touchDragged or clampSplitAmount (yes both actual methods in SplitPane).
        var lastSplitAmount = splitAmount
        override fun validate() {
            super.validate()
            if (splitAmount == lastSplitAmount) return
            lastSplitAmount = splitAmount
            leftSideScroll.scrollPercentX = 0.5f
        }
    }

    private fun positionCloseButton() {
        closeButton.setPosition(stage.width - closeButtonPad, stage.height - closeButtonPad, Align.topRight)
    }

    internal fun updateLeftSideTable(selectCiv: Civilization?) {
        leftSideTable.clear()
        if (viewingCiv.gameInfo.gameParameters.multiNationAlliances) {
            val sideAlliancesBtn = "Alliances".toTextButton().apply {
                onClick { showAlliances() }
            }
            leftSideTable.add(sideAlliancesBtn).padBottom(10f).growX().row()
        }
        leftSideTable.add().padBottom(closeButtonPad).row()  // no default pad, and make distance of first civ to top same as for the close button
        val overviewBtn = "All Nations".toTextButton().apply {
            onClick { showNationsOverview() }
        }
        leftSideTable.add(overviewBtn).pad(4f, 8f, 12f, 8f).row()

        var selectCivY = 0f

        for (civ in viewingCiv.diplomacyFunctions.getKnownCivsSorted()) {
            if (civ == selectCiv) {
                selectCivY = leftSideTable.prefHeight
            }

            val civIndicator = ImageGetter.getNationPortrait(civ.nation, nationIconSize)

            val diplomacy = civ.getDiplomacyManager(viewingCiv)!!
            val relationLevel = diplomacy.relationshipLevel()
            val relationshipIcon = if (civ.isCityState && relationLevel == RelationshipLevel.Ally)
                ImageGetter.getImage("OtherIcons/Star")
                    .surroundWithCircle(size = 30f, color = relationLevel.color).apply {
                        actor.color = Color.GOLD
                    }
            else
                ImageGetter.getCircle(
                    color = if (civ.isHuman() && viewingCiv.isHuman()) getHumanRelationshipColor(diplomacy)
                    else if (diplomacy.diplomaticStatus == DiplomaticStatus.DefensivePact) Color.PURPLE
                    else if (civ.isAtWarWith(viewingCiv)) Color.RED
                    else relationLevel.color,
                    size = 30f
                )
            civIndicator.addActor(relationshipIcon)

            if (civ.isCityState) {
                val innerColor = civ.gameInfo.ruleset.nations[civ.civName]!!.getInnerColor()
                val typeIcon = ImageGetter.getImage("CityStateIcons/"+civ.cityStateType.name)
                    .surroundWithCircle(size = 35f, color = innerColor).apply {
                        actor.color = ImageGetter.CHARCOAL
                    }
                civIndicator.addActor(typeIcon)
                typeIcon.y = floor(civIndicator.height - typeIcon.height)
                typeIcon.x = floor(civIndicator.width - typeIcon.width)
            }

            if (civ.isCityState && civ.questManager.haveQuestsFor(viewingCiv)) {
                val questIcon = ImageGetter.getImage(NotificationIcon.Quest)
                    .surroundWithCircle(size = 30f, color = Color.GOLDENROD)
                civIndicator.addActor(questIcon)
                questIcon.x = floor(civIndicator.width - questIcon.width)
            }

            val civNameLabel = civ.civName.toLabel(hideIcons = true)

            // The wrapper serves only to highlight the selected civ better
            val civButton = Table().apply {
                defaults().pad(nationIconPad)
                add(civIndicator).row()
                add(civNameLabel).row()
                onClick {
                    updateRightSide(civ)
                    highlightCiv(this)
                }
                if (civ == selectCiv) highlightCiv(this)
            }

            leftSideTable.add(civButton).padBottom(20f - nationIconPad).growX().row()
        }

        if (selectCivY != 0f) {
            leftSideScroll.layout()
            leftSideScroll.scrollY = selectCivY + (nationIconSize + 2 * nationIconPad - stage.height) / 2
            leftSideScroll.updateVisualScroll()
        }
    }

    private fun highlightCiv(civButton: Table) {
        highlightedCivButton?.background = null
        civButton.background = highlightBackground
        highlightedCivButton = civButton
    }

    /**
     * Responsive Hall of Nations gallery shown when DiplomacyScreen opens with no civ pre-selected.
     * Uses the full screen cleanly on Desktop, Mobile landscape, and Mobile portrait.
     */
    internal fun showAlliances(selectedAllianceId: String? = null) {
        if (!viewingCiv.gameInfo.gameParameters.multiNationAlliances) return
        showingAlliances = true
        currentSelectedCiv = null
        activeChatCiv = null
        com.unciv.logic.negotiation.PlatformLlm.applyChatOrientation(inChat = false)
        applyPortraitSplitState()
        applyLoreBackdrop(null)
        rightSideTable.clear()
        rightSideTable.top()
        val summitTable = AllianceSummitTable(this, selectedAllianceId)
        rightSideTable.add(summitTable).padTop(portraitTopBarHeight()).grow()
        refreshPortraitNavBar()
    }

    internal fun showNationsOverview() {
        showingAlliances = false
        currentSelectedCiv = null
        activeChatCiv = null
        com.unciv.logic.negotiation.PlatformLlm.applyChatOrientation(inChat = false)
        applyPortraitSplitState()
        applyLoreBackdrop(null)
        rightSideTable.clear()
        rightSideTable.top()

        val knownCivs = viewingCiv.diplomacyFunctions.getKnownCivsSorted().toList()
        val topPad = portraitTopBarHeight()
        val availWidth = (stage.width - 40f).coerceAtLeast(280f)
        val loreOn = LlmSettings.loreDiplomacyUiEnabled()
        val customArtOn = LlmSettings.customLeaderArtworkEnabled()

        val root = Table().apply {
            top()
            pad(16f, 20f, 24f, 20f)
            defaults().padBottom(12f).center()
        }

        val titleText = if (loreOn) "Hall of Nations" else "Diplomacy"
        val subtitleText = if (knownCivs.isEmpty()) {
            "No foreign emissaries have yet reached your borders. Explore the world to establish diplomatic contact."
        } else if (loreOn) {
            "Select a sovereign or city-state to grant an audience, negotiate treaties, or review standing."
        } else {
            "Select a civilization to open diplomacy."
        }
        root.add(titleText.toLabel(fontColor = Color.GOLD, fontSize = 26)).padTop(6f).row()
        root.add(subtitleText.toLabel(fontColor = Color.LIGHT_GRAY, fontSize = 15).apply {
            wrap = true
            setAlignment(Align.center)
        }).width((availWidth - 40f).coerceIn(240f, 760f)).padBottom(8f).row()

        if (knownCivs.isNotEmpty()) {
            val majorCivs = knownCivs.filter { it.isMajorCiv }
            val cityStates = knownCivs.filter { it.isCityState }

            val cols = when {
                isPortraitLayout() -> if (availWidth >= 520f) 2 else 1
                availWidth >= 1060f -> 3
                availWidth >= 660f -> 2
                else -> 1
            }

            if (majorCivs.isNotEmpty()) {
                val actualCols = cols.coerceAtMost(majorCivs.size).coerceAtLeast(1)
                val cardWidth = ((availWidth - (actualCols + 1) * 14f) / actualCols).coerceIn(240f, 360f)
                if (viewingCiv.gameInfo.gameParameters.multiNationAlliances) {
                val activeCount = viewingCiv.gameInfo.alliances.size
                val due = viewingCiv.gameInfo.alliances.any { it.isMember(viewingCiv.civName) && it.isSummitDue(viewingCiv.gameInfo.turns) }
                val btnText = if (due) "Multi-Nation Alliances â€” SUMMIT DUE! ($activeCount)" else "Multi-Nation Alliances & Summits ($activeCount)"
                val allianceOverviewBtn = btnText.toTextButton().apply {
                    onClick { showAlliances() }
                }
                root.add(allianceOverviewBtn).padTop(8f).padBottom(10f).center().row()
            }
            if (cityStates.isNotEmpty()) {
                    root.add("Major Civilizations".toLabel(fontColor = Color.GOLD, fontSize = 18))
                        .left().padTop(4f).row()
                }
                val majorGrid = Table().apply { defaults().pad(7f).top() }
                majorCivs.forEachIndexed { idx, civ ->
                    majorGrid.add(buildNationOverviewCard(civ, cardWidth, loreOn, customArtOn)).width(cardWidth)
                    if ((idx + 1) % actualCols == 0) majorGrid.row()
                }
                root.add(majorGrid).center().row()
            }

            if (viewingCiv.gameInfo.gameParameters.multiNationAlliances) {
                val activeCount = viewingCiv.gameInfo.alliances.size
                val due = viewingCiv.gameInfo.alliances.any { it.isMember(viewingCiv.civName) && it.isSummitDue(viewingCiv.gameInfo.turns) }
                val btnText = if (due) "Multi-Nation Alliances â€” SUMMIT DUE! ($activeCount)" else "Multi-Nation Alliances & Summits ($activeCount)"
                val allianceOverviewBtn = btnText.toTextButton().apply {
                    onClick { showAlliances() }
                }
                root.add(allianceOverviewBtn).padTop(8f).padBottom(10f).center().row()
            }
            if (cityStates.isNotEmpty()) {
                val csCols = (cols + if (!isPortraitLayout() && availWidth >= 1060f) 1 else 0)
                    .coerceAtMost(cityStates.size)
                    .coerceAtLeast(1)
                val csCardWidth = ((availWidth - (csCols + 1) * 12f) / csCols).coerceIn(210f, 290f)
                root.add("City-States".toLabel(fontColor = Color.GOLD, fontSize = 18))
                    .left().padTop(8f).row()
                val csGrid = Table().apply { defaults().pad(6f).top() }
                cityStates.forEachIndexed { idx, civ ->
                    csGrid.add(buildNationOverviewCard(civ, csCardWidth, loreOn, customArtOn)).width(csCardWidth)
                    if ((idx + 1) % csCols == 0) csGrid.row()
                }
                root.add(csGrid).center().row()
            }
        }

        val scroll = ScrollPane(root).apply {
            setFadeScrollBars(false)
            setScrollingDisabled(true, false)
        }
        rightSideTable.add(scroll).padTop(topPad).height((stage.height - topPad).coerceAtLeast(200f)).growX()
        refreshPortraitNavBar()
    }

    private fun buildNationOverviewCard(
        civ: Civilization,
        cardWidth: Float,
        loreOn: Boolean,
        customArtOn: Boolean
    ): Table {
        val diplomacy = civ.getDiplomacyManager(viewingCiv)!!
        val relationLevel = diplomacy.relationshipLevel()
        val isAtWar = civ.isAtWarWith(viewingCiv)
        val pairKey = "${civ.civID}>${viewingCiv.civID}"
        val hasDeal = ChatStore.hasAnyPendingDealFor(pairKey, viewingCiv.gameInfo.turns)
        val mood = DiplomacyLoreWriter.resolveMood(civ, viewingCiv, diplomacy)

        val statusText: String
        val statusColor: Color
        when {
            isAtWar -> {
                statusText = "At War"
                statusColor = Color.SALMON
            }
            civ.isHuman() && viewingCiv.isHuman() -> {
                statusText = getHumanRelationshipText(diplomacy)
                statusColor = getHumanRelationshipColor(diplomacy)
            }
            diplomacy.diplomaticStatus == DiplomaticStatus.DefensivePact -> {
                statusText = "Defensive Pact"
                statusColor = Color(0.75f, 0.55f, 1f, 1f)
            }
            else -> {
                val score = if (civ.isCityState) diplomacy.getInfluence().toInt() else diplomacy.opinionOfOtherCiv().toInt()
                statusText = "${relationLevel.name.tr()} ($score)"
                statusColor = when (relationLevel) {
                    RelationshipLevel.Neutral -> Color.WHITE
                    RelationshipLevel.Favorable, RelationshipLevel.Friend, RelationshipLevel.Ally -> Color.LIME
                    RelationshipLevel.Afraid -> Color.YELLOW
                    else -> Color.SALMON
                }
            }
        }

        val cardBg = if (loreOn) {
            DiplomacyBackdropBuilder.dispatchCardBackground(mood.accentColor, emphasis = hasDeal || isAtWar)
        } else {
            skinStrings.getUiBackground("General/Border", tintColor = highlightColor)
        }

        val card = Table().apply {
            background = cardBg
            pad(12f)
            left()
        }

        val emblemSize = if (civ.isMajorCiv && customArtOn) 30f else 68f
        val emblem = ImageGetter.getNationPortrait(civ.nation, emblemSize)
        val dotSize = if (emblemSize > 40f) 22f else 12f
        val dotColor = when {
            civ.isHuman() && viewingCiv.isHuman() -> getHumanRelationshipColor(diplomacy)
            diplomacy.diplomaticStatus == DiplomaticStatus.DefensivePact -> Color.PURPLE
            isAtWar -> Color.RED
            else -> relationLevel.color
        }
        emblem.addActor(ImageGetter.getCircle(color = dotColor, size = dotSize))

        if (civ.isCityState) {
            val innerColor = civ.gameInfo.ruleset.nations[civ.civName]!!.getInnerColor()
            val typeIcon = ImageGetter.getImage("CityStateIcons/" + civ.cityStateType.name)
                .surroundWithCircle(size = 24f, color = innerColor).apply {
                    actor.color = ImageGetter.CHARCOAL
                }
            emblem.addActor(typeIcon)
            typeIcon.y = floor(emblem.height - typeIcon.height)
            typeIcon.x = floor(emblem.width - typeIcon.width)
            if (civ.questManager.haveQuestsFor(viewingCiv)) {
                val questIcon = ImageGetter.getImage(NotificationIcon.Quest)
                    .surroundWithCircle(size = 22f, color = Color.GOLDENROD)
                emblem.addActor(questIcon)
                questIcon.x = floor(emblem.width - questIcon.width)
            }
        }

        val visualWidth: Float
        if (civ.isMajorCiv && customArtOn) {
            val portrait = LeaderPortraitActor(
                civ = civ,
                portraitSize = 68f,
                animationsEnabled = { false }
            ).apply {
                setMood(
                    when (mood) {
                        DiplomacySceneMood.WAR -> LeaderMoodState.FURIOUS
                        DiplomacySceneMood.HOSTILE -> LeaderMoodState.STERN
                        DiplomacySceneMood.FRIENDLY, DiplomacySceneMood.ALLIED -> LeaderMoodState.PLEASED
                        DiplomacySceneMood.NEUTRAL -> LeaderMoodState.NEUTRAL
                    }
                )
            }
            card.add(portrait).padRight(10f).top()
            visualWidth = portrait.prefWidth + 14f
        } else {
            card.add(emblem).size(emblemSize).padRight(12f).center()
            visualWidth = emblemSize + 16f
        }

        val infoWidth = (cardWidth - visualWidth - 26f).coerceAtLeast(120f)
        val infoCol = Table().apply { defaults().left() }

        val leaderName = civ.nation.leaderName.ifEmpty { civ.civName }
        val titleRow = Table().apply { defaults().left() }
        titleRow.add(leaderName.toLabel(fontColor = Color.WHITE, fontSize = 18, hideIcons = true).apply { wrap = true })
            .width((infoWidth - (if (civ.isMajorCiv && customArtOn) 36f else 0f)).coerceAtLeast(90f)).left()
        if (civ.isMajorCiv && customArtOn) {
            titleRow.add(emblem).size(emblemSize).padLeft(6f).top()
        }
        infoCol.add(titleRow).left().padBottom(2f).row()

        if (civ.isMajorCiv) {
            val eraSuffix = if (loreOn) "  |  ${DiplomacyLoreWriter.eraDescriptor(civ)}" else ""
            infoCol.add("${civ.civName}$eraSuffix".toLabel(fontColor = Color.LIGHT_GRAY, fontSize = 13, hideIcons = true).apply { wrap = true })
                .width(infoWidth).left().padBottom(3f).row()
        } else {
            infoCol.add(civ.cityStateType.name.tr().toLabel(fontColor = Color.LIGHT_GRAY, fontSize = 13))
                .left().padBottom(3f).row()
        }

        infoCol.add(statusText.toLabel(fontColor = statusColor, fontSize = 14)).left().padBottom(2f).row()

        if (hasDeal) {
            infoCol.add("[Pending Deal Waiting]".toLabel(fontColor = Color.GOLD, fontSize = 13)).left().row()
        }

        card.add(infoCol).top().left().expandX().fillX()
        card.onClick {
            updateLeftSideTable(civ)
            updateRightSide(civ)
        }
        return card
    }

    internal fun updateRightSide(otherCiv: Civilization) {
        showingAlliances = false
        currentSelectedCiv = otherCiv
        exitChatModeIfActive()
        applyLoreBackdrop(otherCiv)
        rightSideTable.clear()
        rightSideTable.top()
        UncivGame.Current.musicController.chooseTrack(otherCiv.civName,
            MusicMood.peaceOrWar(viewingCiv.isAtWarWith(otherCiv)), MusicTrackChooserFlags.setSelectNation)
        val topPad = portraitTopBarHeight()
        val contentScroll = ScrollPane(
            if (otherCiv.isCityState) CityStateDiplomacyTable(this).getCityStateDiplomacyTable(otherCiv)
            else MajorCivDiplomacyTable(this).getMajorCivDiplomacyTable(otherCiv)
        )
        rightSideTable.add(contentScroll).padTop(topPad).height((stage.height - topPad).coerceAtLeast(200f)).growX()
        refreshPortraitNavBar()
    }

    //region Major Civ Diplomacy

    /** Opens a text conversation with an AI leader, see [ChatTable]. */
    internal fun setChat(otherCiv: Civilization): ChatTable {
        currentSelectedCiv = otherCiv
        showingAlliances = false
        activeChatCiv = otherCiv
        applyPortraitSplitState()
        applyLoreBackdrop(otherCiv)
        rightSideTable.clear()
        rightSideTable.top()
        val chatTable = ChatTable(this, otherCiv)
        rightSideTable.add(chatTable).padTop(portraitTopBarHeight()).grow()
        refreshPortraitNavBar()
        return chatTable
    }

    internal fun setTrade(otherCiv: Civilization): TradeTable {
        showingAlliances = false
        currentSelectedCiv = otherCiv
        exitChatModeIfActive()
        applyLoreBackdrop(otherCiv)
        rightSideTable.clear()
        rightSideTable.top()
        val tradeTable = TradeTable(viewingCivView, viewingCivView.gameView.getForeignCivView(otherCiv), this)
        rightSideTable.add(tradeTable).padTop(portraitTopBarHeight()).grow()
        refreshPortraitNavBar()
        return tradeTable
    }

    /**
     * Helper function for updateLeftSideTable() and getHumanRelationshipTable() (human-human relationships only)
     * @param otherCivDiplomacyManager Other human player [DiplomacyManager]
     * @return Relationship color between two human players
     */
    private fun getHumanRelationshipColor(otherCivDiplomacyManager: DiplomacyManager): Color {
        // should ensure colors align with equivalent human-AI relationship colors (RelationshipLevel ?)
        // as of writing, RelationshipLevel colors are not appropriate IMO, so using hardcoded values for now
        return if (otherCivDiplomacyManager.diplomaticStatus == DiplomaticStatus.DefensivePact)
            Color.CYAN
        else if (otherCivDiplomacyManager.hasFlag(DiplomacyFlags.DeclarationOfFriendship))
            Color.GREEN
        else if (otherCivDiplomacyManager.diplomaticStatus == DiplomaticStatus.War)
            Color.RED
        else
            RelationshipLevel.Neutral.color
    }

    /**
     * Human-human relationships only. See also: getHumanRelationshipColor()
     * @param otherCivDiplomacyManager Other human player [DiplomacyManager]
     * @return Relationship text (e.g. "Friend")
     */
    private fun getHumanRelationshipText(otherCivDiplomacyManager: DiplomacyManager): String {
        return if (otherCivDiplomacyManager.diplomaticStatus == DiplomaticStatus.DefensivePact)
            Constants.defensivePact
        else if (otherCivDiplomacyManager.hasFlag(DiplomacyFlags.DeclarationOfFriendship))
            RelationshipLevel.Friend.name
        else if (otherCivDiplomacyManager.diplomaticStatus == DiplomaticStatus.War)
            RelationshipLevel.Enemy.name
        else
            RelationshipLevel.Neutral.name
    }

    /**
     * @param otherCivDiplomacyManager Other human player [DiplomacyManager]
     * @return Relationship [Table] for human vs human player only
     */
    internal fun getHumanRelationshipTable(otherCivDiplomacyManager: DiplomacyManager): Table {
        val relationshipTable = Table()
        val relationshipColor: Color = getHumanRelationshipColor(otherCivDiplomacyManager)
        val relationshipText: String = getHumanRelationshipText(otherCivDiplomacyManager)

        relationshipTable.add("{Our relationship}: ".toLabel())
        relationshipTable.add(relationshipText.toLabel(relationshipColor)).row()
        return relationshipTable
    }

    internal fun getRelationshipTable(otherCivDiplomacyManager: DiplomacyManager): Table {
        val relationshipTable = Table()

        val opinionOfUs =
            if (otherCivDiplomacyManager.civInfo.isCityState) otherCivDiplomacyManager.getInfluence().toInt()
            else otherCivDiplomacyManager.opinionOfOtherCiv().toInt()

        relationshipTable.add("{Our relationship}: ".toLabel())
        val relationshipLevel = otherCivDiplomacyManager.relationshipLevel()
        val relationshipText = relationshipLevel.name.tr() + " ($opinionOfUs)"
        val relationshipColor = when (relationshipLevel) {
            RelationshipLevel.Neutral -> Color.WHITE
            RelationshipLevel.Favorable, RelationshipLevel.Friend,
            RelationshipLevel.Ally -> Color.GREEN
            RelationshipLevel.Afraid -> Color.YELLOW
            else -> Color.RED
        }

        relationshipTable.add(relationshipText.toLabel(relationshipColor)).row()
        if (otherCivDiplomacyManager.civInfo.isCityState)
            relationshipTable.add(
                InfluenceTable(
                    otherCivDiplomacyManager.getInfluence(),
                    relationshipLevel,
                    200f, 10f
                )
            ).colspan(2).pad(5f)
        return relationshipTable
    }

    internal fun getDeclareWarButton(
        diplomacyManager: DiplomacyManager,
        otherCiv: Civilization
    ): TextButton {
        val declareWarButton = "Declare war".toTextButton(skin.get("negative", TextButton.TextButtonStyle::class.java))
        val turnsToPeaceTreaty = diplomacyManager.turnsToPeaceTreaty()
        if (turnsToPeaceTreaty > 0) {
            declareWarButton.disable()
            declareWarButton.setText(declareWarButton.text.toString() + " (${turnsToPeaceTreaty.tr()}${Fonts.turn})")
        }
        declareWarButton.onClick {
            ConfirmPopup(this, getDeclareWarButtonText(otherCiv), "Declare war") {
                diplomacyManager.declareWar()
                setRightSideFlavorText(otherCiv, otherCiv.nation.attacked, "Very well.")
                updateLeftSideTable(otherCiv)
                val music = UncivGame.Current.musicController
                music.chooseTrack(otherCiv.civName, MusicMood.War, MusicTrackChooserFlags.setSpecific)
                music.playVoice("${otherCiv.civName}.attacked")
            }.open()
        }
        if (isNotPlayersTurn()) declareWarButton.disable()
        return declareWarButton
    }

    private fun getDeclareWarButtonText(otherCiv: Civilization): String {
        val messageLines = arrayListOf<String>()
        messageLines += "Declare war on [${otherCiv.civName}]?"
        
        if (otherCiv.getDiplomacyManager(viewingCiv)!!.hasFlag(DiplomacyFlags.AgreedToNotAttackUs))
            messageLines += "This will break your promise to not attack them. Other leaders will view this unfavorably."
        
        // Tell the player who all will join the other side from defensive pacts
        val otherCivDefensivePactList = otherCiv.diplomacy.values.filter {
            otherCivDiploManager -> otherCivDiploManager.otherCiv != viewingCiv
            && otherCivDiploManager.diplomaticStatus == DiplomaticStatus.DefensivePact
            && !otherCivDiploManager.otherCiv.isAtWarWith(viewingCiv) }
            .map { it.otherCiv }

        // Defensive pact chains are not allowed now
        for (civ in otherCivDefensivePactList) {
            messageLines += if (viewingCiv.knows(civ)) {
                "[${civ.civName}] will also join them in the war"
            } else {
                "[An unknown civilization] will also join them in the war"
            }
        }

        // Tell the player that their defensive pacts will be canceled.
        for (civDiploManager in viewingCiv.diplomacy.values) {
            if (civDiploManager.otherCiv != otherCiv
                && civDiploManager.diplomaticStatus == DiplomaticStatus.DefensivePact
                && !otherCivDefensivePactList.contains(civDiploManager.otherCiv)) {
                messageLines += "This will cancel your defensive pact with [${civDiploManager.otherCiv.civName}]"
            }
        }
        return messageLines.joinToString("\n") { "{$it}" }
    }

    //endregion

    // response currently always gets "Very Well.", but that may expand in the future.
    @Suppress("SameParameterValue")
    internal fun setRightSideFlavorText(
        otherCiv: Civilization,
        flavorText: String,
        response: String
    ) {
        val diplomacyTable = Table()
        diplomacyTable.defaults().pad(10f)
        diplomacyTable.add(LeaderIntroTable(otherCiv))
        diplomacyTable.addSeparator()
        diplomacyTable.add(flavorText.toLabel()).row()

        val responseButton = response.toTextButton()
        responseButton.onActivation { updateRightSide(otherCiv) }
        responseButton.keyShortcuts.add(KeyCharAndCode.SPACE)
        diplomacyTable.add(responseButton)

        rightSideTable.clear()
        rightSideTable.add(diplomacyTable)
    }

    internal fun getGoToOnMapButton(civilization: Civilization): TextButton {
        val goToOnMapButton = "Go to on map".toTextButton()
        goToOnMapButton.onClick {
            val worldScreen = UncivGame.Current.resetToWorldScreen()
            worldScreen.mapHolder.setCenterPosition(civilization.getCapital()!!.location.toHexCoord(), selectUnit = false)
        }
        return goToOnMapButton
    }

    /** Calculate a width for [TradeTable] two-column layout, called from [OfferColumnsTable]
     *
     *  _Caller is responsible to not exceed this **including its own padding**_
     */
    // Note breaking the rule above will squeeze the leftSideScroll to the left - cumulatively.
    internal fun getTradeColumnsWidth() = rightSideWidth() / 2

    /** Recommended Cell width for wrappable Labels spanning the right side, e.g. city-state protectors */
    internal fun rightSideLabelWidth() = rightSideWidth() - 40f

    private fun rightSideWidth(): Float {
        splitPane.validate() // Ensure rightSideTable is sized
        return rightSideTable.width
    }

    override fun resize(width: Int, height: Int) {
        super.resize(width, height)
        positionCloseButton()
        applyPortraitSplitState()
        if (isShowingOverview()) {
            showNationsOverview()
        }
    }

    override fun dispose() {
        ownedBackdropTexture?.dispose()
        ownedBackdropTexture = null
        if (!isRecreating) {
            com.unciv.logic.negotiation.PlatformLlm.applyChatOrientation(inChat = false)
        }
        super.dispose()
    }

    override fun recreate(): BaseScreen {
        isRecreating = true
        val targetCiv = activeChatCiv ?: currentSelectedCiv
        val targetView = if (targetCiv != null) viewingCivView.gameView.getForeignCivView(targetCiv) else selectCivView
        return DiplomacyScreen(viewingCivView, targetView, selectTrade, showTrade, showChat = activeChatCiv != null)
    }
}
