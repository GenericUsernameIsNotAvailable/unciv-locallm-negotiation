package com.unciv.ui.screens.diplomacyscreen

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.scenes.scene2d.ui.Table
import com.badlogic.gdx.scenes.scene2d.ui.TextButton
import com.unciv.Constants
import com.unciv.UncivGame
import com.unciv.logic.civilization.AlertType
import com.unciv.logic.civilization.Civilization
import com.unciv.logic.civilization.PopupAlert
import com.unciv.logic.civilization.diplomacy.*
import com.unciv.logic.trade.TradeOffer
import com.unciv.logic.trade.TradeOfferType
import com.unciv.models.ruleset.unique.UniqueType
import com.unciv.models.translations.fillPlaceholders
import com.unciv.models.translations.tr
import com.unciv.ui.components.extensions.addSeparator
import com.unciv.ui.components.extensions.disable
import com.unciv.ui.components.extensions.toLabel
import com.unciv.ui.components.extensions.toTextButton
import com.unciv.ui.components.fonts.Fonts
import com.unciv.ui.components.input.onClick
import com.unciv.logic.negotiation.ChatStore
import com.unciv.logic.negotiation.LlmSettings
import com.unciv.ui.images.ImageGetter
import com.unciv.ui.popups.ConfirmPopup
import kotlin.math.abs
import kotlin.math.roundToInt

class MajorCivDiplomacyTable(private val diplomacyScreen: DiplomacyScreen) {
    val viewingCiv = diplomacyScreen.viewingCiv

    private enum class ModifierColor(val color: Color, val upperValueThreshold: Int) {
        VeryNegative(Color(1f, 0.15f, 0.15f, 1f), -26), // red-pink
        Negative(Color(1f, 0.6f, 0f, 1f), -6), // orange-yellow
        Insignificant(Color.LIGHT_GRAY, 5),
        Positive(Color(0f, 0.75f, 0f, 1f), 25), // darker green
        VeryPositive(Color(0.15f, 1f, 0.15f, 1f), Int.MAX_VALUE); // lighter green
        
        companion object {
            fun getColor(modifierValue: Int) = entries
                .first { modifierValue <= it.upperValueThreshold }
                .color
        }
    }
    
    fun getMajorCivDiplomacyTable(otherCiv: Civilization): Table {
        val otherCivDiplomacyManager = otherCiv.getDiplomacyManager(viewingCiv)!!
        val audienceEnded = viewingCiv.gameInfo.negotiation.isAudienceEndedForTurn(otherCiv, viewingCiv)
        val helloText: String
        val helloVoice: String
        if (audienceEnded) {
            helloText = "We have nothing further to say to you today."
            helloVoice = "${otherCiv.civName}.hateHello"
        } else if (otherCivDiplomacyManager.isRelationshipLevelLE(RelationshipLevel.Enemy)) {
            helloText = otherCiv.nation.hateHello
            helloVoice = "${otherCiv.civName}.hateHello"
        } else {
            helloText = otherCiv.nation.neutralHello
            helloVoice = "${otherCiv.civName}.neutralHello"
        }

        if (!LlmSettings.loreDiplomacyUiEnabled()) {
            return buildClassicMajorCivTable(otherCiv, otherCivDiplomacyManager, helloText, helloVoice)
        }
        return buildLoreMajorCivTable(otherCiv, otherCivDiplomacyManager, audienceEnded, helloText, helloVoice)
    }

    private fun buildClassicMajorCivTable(
        otherCiv: Civilization,
        otherCivDiplomacyManager: DiplomacyManager,
        helloText: String,
        helloVoice: String
    ): Table {
        val diplomacyTable = Table()
        diplomacyTable.defaults().pad(10f)

        val leaderIntroTable = LeaderIntroTable(otherCiv, helloText)
        diplomacyTable.add(leaderIntroTable).row()
        diplomacyTable.addSeparator()

        val diplomaticRelationshipsCanChange =
            !viewingCiv.gameInfo.ruleset.modOptions.hasUnique(UniqueType.DiplomaticRelationshipsCannotChange)

        val diplomacyManager = viewingCiv.getDiplomacyManager(otherCiv)!!

        if (otherCiv.isAI()) diplomacyTable.add(getTalkButton(otherCiv)).row()

        if (!viewingCiv.isAtWarWith(otherCiv)) {
            diplomacyTable.add(getTradeButton(otherCiv)).row()

            if (!diplomacyManager.hasFlag(DiplomacyFlags.DeclarationOfFriendship))
                diplomacyTable.add(getDeclareFriendshipButton(otherCiv)).row()

            if (!diplomacyManager.hasFlag(DiplomacyFlags.Denunciation)
                && !diplomacyManager.hasFlag(DiplomacyFlags.DeclarationOfFriendship)
            ) diplomacyTable.add(getDenounceButton(otherCiv, diplomacyManager)).row()

            if (diplomaticRelationshipsCanChange)
                diplomacyTable.add(diplomacyScreen.getDeclareWarButton(diplomacyManager, otherCiv)).row()
        } else if (diplomaticRelationshipsCanChange) {
            diplomacyTable.add(getNegotiatePeaceMajorCivButton(otherCiv, otherCivDiplomacyManager)).row()
        }

        val demandsButton = "Demands".toTextButton()
        demandsButton.onClick {
            diplomacyScreen.rightSideTable.clear()
            diplomacyScreen.rightSideTable.add(getDemandsTable(viewingCiv, otherCiv)).padTop(diplomacyScreen.portraitTopBarHeight())
        }
        diplomacyTable.add(demandsButton).row()
        if (diplomacyScreen.isNotPlayersTurn()) demandsButton.disable()

        if (otherCiv.getCapital() != null && viewingCiv.hasExplored(otherCiv.getCapital()!!.getCenterTile()))
            diplomacyTable.add(diplomacyScreen.getGoToOnMapButton(otherCiv)).row()

        if (otherCiv.isHuman())
            diplomacyTable.add(diplomacyScreen.getHumanRelationshipTable(otherCivDiplomacyManager)).row()
        else {
            diplomacyTable.add(diplomacyScreen.getRelationshipTable(otherCivDiplomacyManager)).row()
            diplomacyTable.add(getDiplomacyModifiersTable(otherCivDiplomacyManager)).row()
        }
        val promisesTable = getPromisesTable(diplomacyManager, otherCivDiplomacyManager)
        if (promisesTable != null) diplomacyTable.add(promisesTable).row()

        UncivGame.Current.musicController.playVoice(helloVoice)
        return diplomacyTable
    }

    private fun buildLoreMajorCivTable(
        otherCiv: Civilization,
        otherCivDiplomacyManager: DiplomacyManager,
        audienceEnded: Boolean,
        helloText: String,
        helloVoice: String
    ): Table {
        val diplomacyManager = viewingCiv.getDiplomacyManager(otherCiv)!!
        val mood = DiplomacyLoreWriter.resolveMood(otherCiv, viewingCiv, diplomacyManager)
        val eraLabel = DiplomacyLoreWriter.eraDescriptor(otherCiv)
        val sceneText = DiplomacyLoreWriter.describeScene(otherCiv, viewingCiv, diplomacyManager, audienceEnded)
        val cardWidth = (diplomacyScreen.rightSideLabelWidth() - 16f).coerceIn(280f, 700f)

        val root = Table().apply {
            top()
            pad(12f)
            defaults().padBottom(10f).center()
        }

        // 1. Story Audience Header Card
        val audienceCard = Table().apply {
            background = DiplomacyBackdropBuilder.dispatchCardBackground(mood.accentColor, emphasis = true)
            pad(14f)
            defaults().left().pad(4f)
        }
        val headerTop = Table().apply { defaults().left() }
        val portraitWidget = LeaderPortraitActor(
            civ = otherCiv,
            portraitSize = 86f,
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
        headerTop.add(portraitWidget).padRight(14f).top()

        val titleCol = Table().apply { defaults().left() }
        val nameRow = Table().apply { defaults().left() }
        nameRow.add(otherCiv.getLeaderDisplayName().toLabel(fontSize = Constants.headingFontSize, hideIcons = true)).padRight(8f)
        nameRow.add(ImageGetter.getNationPortrait(otherCiv.nation, 24f)).size(24f)
        titleCol.add(nameRow).left().padBottom(3f).row()

        val subtitle = "$eraLabel  |  ${mood.label}"
        titleCol.add(subtitle.toLabel(fontColor = mood.accentColor, fontSize = 14)).left().padBottom(6f).row()

        val textColWidth = (cardWidth - portraitWidget.prefWidth - 48f).coerceAtLeast(160f)
        val sceneLabel = sceneText.toLabel(fontColor = Color.LIGHT_GRAY, fontSize = 14).apply { wrap = true }
        titleCol.add(sceneLabel).width(textColWidth).left().row()
        headerTop.add(titleCol).top().left().expandX().fillX()
        audienceCard.add(headerTop).width(cardWidth - 28f).left().row()

        if (helloText.isNotBlank()) {
            audienceCard.addSeparator(mood.accentColor.cpy().apply { a = 0.45f })
            val quoteLabel = "\"${helloText.tr()}\"".toLabel(fontColor = Color(0.98f, 0.91f, 0.72f, 1f), fontSize = 16).apply {
                wrap = true
            }
            audienceCard.add(quoteLabel).width(cardWidth - 32f).left().padTop(4f).row()
        }
        root.add(audienceCard).width(cardWidth).row()

        val diplomaticRelationshipsCanChange =
            !viewingCiv.gameInfo.ruleset.modOptions.hasUnique(UniqueType.DiplomaticRelationshipsCannotChange)
        val pairKey = "${otherCiv.civID}>${viewingCiv.civID}"
        val hasPendingDeal = ChatStore.hasAnyPendingDealFor(pairKey, viewingCiv.gameInfo.turns)

        // 2. Audience & Envoys Card
        val counselCard = Table().apply {
            background = DiplomacyBackdropBuilder.dispatchCardBackground(mood.accentColor)
            pad(12f)
            defaults().pad(5f).center()
        }
        counselCard.add("Audience & Envoys".toLabel(fontColor = Color.GOLD, fontSize = 16)).left().expandX().row()
        val counselRow = Table().apply { defaults().pad(5f) }
        if (otherCiv.isAI()) {
            val talkBtn = getTalkButton(otherCiv).apply {
                setText(if (hasPendingDeal) "Resume Audience (Pending Deal)" else "Hold Audience (Talk)")
            }
            counselRow.add(talkBtn)
            if (diplomacyScreen.isPortraitLayout()) counselRow.row()
        }
        if (!viewingCiv.isAtWarWith(otherCiv)) {
            counselRow.add(getTradeButton(otherCiv).apply { setText("Negotiate Trade") })
            if (diplomacyScreen.isPortraitLayout()) counselRow.row()
        }
        if (otherCiv.getCapital() != null && viewingCiv.hasExplored(otherCiv.getCapital()!!.getCenterTile())) {
            counselRow.add(diplomacyScreen.getGoToOnMapButton(otherCiv).apply { setText("View Capital") })
        }
        counselCard.add(counselRow).center().row()
        root.add(counselCard).width(cardWidth).row()

        // 3. Statecraft & Treaties Card
        val statecraftCard = Table().apply {
            background = DiplomacyBackdropBuilder.dispatchCardBackground(Color(0.50f, 0.75f, 0.90f, 1f))
            pad(12f)
            defaults().pad(5f).center()
        }
        statecraftCard.add("Statecraft & Treaties".toLabel(fontColor = Color.GOLD, fontSize = 16)).left().expandX().row()
        val statecraftRow = Table().apply { defaults().pad(5f) }
        if (!viewingCiv.isAtWarWith(otherCiv) && !diplomacyManager.hasFlag(DiplomacyFlags.DeclarationOfFriendship)) {
            statecraftRow.add(getDeclareFriendshipButton(otherCiv))
            if (diplomacyScreen.isPortraitLayout()) statecraftRow.row()
        }
        val demandsButton = "Issue Demands".toTextButton().apply {
            onClick {
                diplomacyScreen.rightSideTable.clear()
                diplomacyScreen.rightSideTable.top()
                diplomacyScreen.rightSideTable.add(getDemandsTable(viewingCiv, otherCiv))
                    .padTop(diplomacyScreen.portraitTopBarHeight())
            }
            if (diplomacyScreen.isNotPlayersTurn()) disable()
        }
        statecraftRow.add(demandsButton)
        statecraftCard.add(statecraftRow).center().row()

        val promisesTable = getPromisesTable(diplomacyManager, otherCivDiplomacyManager)
        if (promisesTable != null) {
            statecraftCard.addSeparator()
            statecraftCard.add(promisesTable).center().row()
        }
        root.add(statecraftCard).width(cardWidth).row()

        // 4. Hostilities & Ultimatums Card
        val canDenounce = !viewingCiv.isAtWarWith(otherCiv) &&
            !diplomacyManager.hasFlag(DiplomacyFlags.Denunciation) &&
            !diplomacyManager.hasFlag(DiplomacyFlags.DeclarationOfFriendship)
        if (canDenounce || diplomaticRelationshipsCanChange) {
            val warCard = Table().apply {
                background = DiplomacyBackdropBuilder.dispatchCardBackground(DiplomacySceneMood.WAR.accentColor)
                pad(12f)
                defaults().pad(5f).center()
            }
            val warHeader = if (viewingCiv.isAtWarWith(otherCiv)) "War & Peace Terms" else "Ultimatums & Hostilities"
            warCard.add(warHeader.toLabel(fontColor = Color.SALMON, fontSize = 16)).left().expandX().row()
            val warRow = Table().apply { defaults().pad(5f) }
            if (!viewingCiv.isAtWarWith(otherCiv)) {
                if (canDenounce) {
                    warRow.add(getDenounceButton(otherCiv, diplomacyManager))
                    if (diplomacyScreen.isPortraitLayout()) warRow.row()
                }
                if (diplomaticRelationshipsCanChange) {
                    warRow.add(diplomacyScreen.getDeclareWarButton(diplomacyManager, otherCiv))
                }
            } else if (diplomaticRelationshipsCanChange) {
                warRow.add(getNegotiatePeaceMajorCivButton(otherCiv, otherCivDiplomacyManager))
            }
            warCard.add(warRow).center().row()
            root.add(warCard).width(cardWidth).row()
        }

        // 5. Diplomatic Standing Ledger Card
        val standingCard = Table().apply {
            background = DiplomacyBackdropBuilder.dispatchCardBackground(mood.accentColor)
            pad(12f)
            defaults().pad(4f).center()
        }
        standingCard.add("Diplomatic Standing".toLabel(fontColor = Color.GOLD, fontSize = 16)).left().expandX().row()
        if (otherCiv.isHuman()) {
            standingCard.add(diplomacyScreen.getHumanRelationshipTable(otherCivDiplomacyManager)).row()
        } else {
            standingCard.add(diplomacyScreen.getRelationshipTable(otherCivDiplomacyManager)).row()
            standingCard.add(getDiplomacyModifiersTable(otherCivDiplomacyManager)).row()
        }
        root.add(standingCard).width(cardWidth).row()

        UncivGame.Current.musicController.playVoice(helloVoice)
        return root
    }


    private fun getNegotiatePeaceMajorCivButton(
        otherCiv: Civilization,
        otherCivDiplomacyManager: DiplomacyManager
    ): TextButton {
        val negotiatePeaceButton = "Negotiate Peace".toTextButton()
        negotiatePeaceButton.onClick {
            val tradeTable = diplomacyScreen.setTrade(otherCiv)
            val peaceTreaty = TradeOffer(Constants.peaceTreaty, TradeOfferType.Treaty, speed = viewingCiv.gameInfo.speed)
            tradeTable.tradeView.theirStagedOffers().add(peaceTreaty)
            tradeTable.tradeView.ourStagedOffers().add(peaceTreaty)
            tradeTable.offerColumnsTable.update()
            tradeTable.enableOfferButton(true)
        }

        if (diplomacyScreen.isNotPlayersTurn()) negotiatePeaceButton.disable()

        if (otherCivDiplomacyManager.hasFlag(DiplomacyFlags.DeclaredWar)) {
            negotiatePeaceButton.disable() // Can't trade for 10 turns after war was declared
            val turnsLeft = otherCivDiplomacyManager.getFlag(DiplomacyFlags.DeclaredWar)
            negotiatePeaceButton.setText(negotiatePeaceButton.text.toString() + "\n${turnsLeft.tr()}" + Fonts.turn)
        }
        return negotiatePeaceButton
    }

    private fun getDenounceButton(
        otherCiv: Civilization,
        diplomacyManager: DiplomacyManager
    ): TextButton {
        val denounceButton = "Denounce ([30] turns)".toTextButton()
        denounceButton.onClick {
            ConfirmPopup(diplomacyScreen, "Denounce [${otherCiv.civName}]?", "Denounce ([30] turns)") {
                diplomacyManager.denounce()
                diplomacyScreen.updateLeftSideTable(otherCiv)
                diplomacyScreen.setRightSideFlavorText(
                    otherCiv,
                    if (otherCiv.nation.denounced.isNotEmpty()) otherCiv.nation.denounced else "We will remember this.",
                    "Very well."
                )

                val music = UncivGame.Current.musicController
                music.playVoice("${otherCiv.nation.name}.denounced")
            }.open()
        }
        if (diplomacyScreen.isNotPlayersTurn()) denounceButton.disable()
        return denounceButton
    }

    private fun getDeclareFriendshipButton(otherCiv: Civilization): TextButton {
        val declareFriendshipButton =
            "Offer Declaration of Friendship ([${viewingCiv.gameInfo.speed.dealDuration}] turns)".toTextButton()
        declareFriendshipButton.onClick {
            otherCiv.popupAlerts.add(
                PopupAlert(
                    AlertType.DeclarationOfFriendship,
                    viewingCiv.civID
                )
            )
            declareFriendshipButton.disable()
        }
        if (diplomacyScreen.isNotPlayersTurn() || otherCiv.popupAlerts
                .any { it.type == AlertType.DeclarationOfFriendship && it.value == viewingCiv.civID }
        )
            declareFriendshipButton.disable()
        return declareFriendshipButton
    }

    private fun getTalkButton(otherCiv: Civilization): TextButton {
        val talkButton = "Talk".toTextButton()
        talkButton.onClick { diplomacyScreen.setChat(otherCiv) }
        if (diplomacyScreen.isNotPlayersTurn()) talkButton.disable()
        return talkButton
    }

    private fun getTradeButton(otherCiv: Civilization): TextButton {
        val tradeButton = "Trade".toTextButton()
        tradeButton.onClick {
            diplomacyScreen.setTrade(otherCiv).apply {
                offerColumnsTable.update()
            }
        }
        if (diplomacyScreen.isNotPlayersTurn() || viewingCiv.gameInfo.negotiation.isAudienceEndedForTurn(otherCiv, viewingCiv)) tradeButton.disable()
        return tradeButton
    }

    private fun getPromisesTable(
        diplomacyManager: DiplomacyManager,
        otherCivDiplomacyManager: DiplomacyManager
    ): Table? {
        val promisesTable = Table()

        for (demand in Demand.entries){
            if (otherCivDiplomacyManager.hasFlag(demand.agreedToDemand)) {
                val turnsLeft = otherCivDiplomacyManager.getFlag(demand.agreedToDemand)
                val text = demand.wePromisedText.fillPlaceholders(turnsLeft.toString())
                promisesTable.add(text.toLabel(Color.LIGHT_GRAY)).row()
            }
            if (diplomacyManager.hasFlag(demand.agreedToDemand)) {
                val turnsLeft = diplomacyManager.getFlag(demand.agreedToDemand)
                val text = demand.theyPromisedText.fillPlaceholders(turnsLeft.toString())
                promisesTable.add(text.toLabel(Color.LIGHT_GRAY)).row()
            }
        }

        val activeCommitments = viewingCiv.gameInfo.negotiation.manager.openCommitmentsOf(viewingCiv.civID)
            .filter { it.committer == otherCivDiplomacyManager.civInfo.civID || it.beneficiary == otherCivDiplomacyManager.civInfo.civID }
        for (commitment in activeCommitments) {
            promisesTable.add(commitment.describe().toLabel(Color.LIGHT_GRAY)).row()
        }

        return if (promisesTable.cells.isEmpty) null else promisesTable
    }

    private fun getDiplomacyModifiersTable(otherCivDiplomacyManager: DiplomacyManager): Table {
        val diplomacyModifiersTable = Table()
        diplomacyModifiersTable.defaults().spaceBottom(4f)
        for (modifier in otherCivDiplomacyManager.diplomaticModifiers.entries.sortedByDescending { abs(it.value) }) {
            // Angry about attacked CS and destroyed CS do not stack
            if (modifier.key == DiplomaticModifiers.AttackedProtectedMinor.name
                && otherCivDiplomacyManager.hasModifier(DiplomaticModifiers.DestroyedProtectedMinor))
                continue

            val diplomaticModifier = DiplomaticModifiers.safeValueOf(modifier.key)
                ?: continue // This modifier is from the future, you cannot understand it yet
            var text = diplomaticModifier.text.tr() + " "
            if (modifier.value > 0) text += "+"
            val roundedValue = modifier.value.roundToInt()
            text += roundedValue
            val color = ModifierColor.getColor(roundedValue)
            diplomacyModifiersTable.add(text.toLabel(color)).row()
        }
        return diplomacyModifiersTable
    }

    private fun getDemandsTable(viewingCiv: Civilization, otherCiv: Civilization): Table {
        val demandsTable = Table()
        demandsTable.defaults().pad(10f)

        val diplomacyManager = viewingCiv.getDiplomacyManager(otherCiv)!!

        for (demand in Demand.entries) {
            if (!demand.show(viewingCiv))
                continue

            val button = demand.demandText.toTextButton()

            if (otherCiv.popupAlerts.any { it.type == demand.demandAlert && it.value == viewingCiv.civID } // Already demanded
                || diplomacyManager.hasFlag(demand.agreedToDemand)) { // already agreed
                button.disable()
            } else {
                button.onClick {
                    otherCiv.popupAlerts.add(PopupAlert(demand.demandAlert, viewingCiv.civID))
                    button.disable()
                }
            }
            demandsTable.add(button).row()
        }

        demandsTable.add(Constants.close.toTextButton().onClick { diplomacyScreen.updateRightSide(otherCiv) })
        return demandsTable
    }
}
