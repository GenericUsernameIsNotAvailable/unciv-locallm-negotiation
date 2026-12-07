package com.unciv.ui.screens.diplomacyscreen

import com.badlogic.gdx.Input
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.scenes.scene2d.ui.Label
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane
import com.badlogic.gdx.scenes.scene2d.ui.Table
import com.badlogic.gdx.utils.Align
import com.unciv.logic.civilization.Civilization
import com.unciv.logic.negotiation.AllianceBenefitScorer
import com.unciv.logic.negotiation.AllianceCharter
import com.unciv.logic.negotiation.AllianceManager
import com.unciv.logic.negotiation.AllianceMotion
import com.unciv.logic.negotiation.AllianceMotionType
import com.unciv.logic.commitments.llm.ChatSession
import com.unciv.logic.negotiation.DiplomaticAlliance
import com.unciv.ui.components.extensions.toLabel
import com.unciv.ui.components.extensions.toTextButton
import com.unciv.ui.components.input.keyShortcuts
import com.unciv.ui.components.input.onClick
import com.unciv.ui.components.widgets.UncivTextField
import com.unciv.ui.images.ImageGetter
import com.unciv.ui.screens.basescreen.BaseScreen
import com.unciv.utils.Concurrency
import com.unciv.utils.launchOnGLThread
import com.unciv.utils.withGLContext
import java.util.concurrent.atomic.AtomicBoolean

internal class AllianceSummitTable(
    private val diplomacyScreen: DiplomacyScreen,
    initialAllianceId: String? = null
) : Table(BaseScreen.skin) {

    private val humanCiv = diplomacyScreen.viewingCiv
    private val gameInfo = humanCiv.gameInfo
    private val negotiation = gameInfo.negotiation

    private var selectedAllianceId: String? = initialAllianceId
    private var selectedCharter: AllianceCharter = AllianceCharter.GRAND_COALITION
    private var selectedInterval: Int = 15
    private val invitedCivNames = LinkedHashSet<String>()
    private var statusMessage: String = ""

    private var selectedMotionType: AllianceMotionType = AllianceMotionType.MUTUAL_DEFENCE
    private var selectedMotionTarget: String = ""

    private val summitBusy = AtomicBoolean(false)
    private var transcriptTable = Table().apply { defaults().pad(4f).left() }
    private var transcriptScroll: ScrollPane? = null
    private var summitInput: UncivTextField? = null
    private var sendBtn: com.badlogic.gdx.scenes.scene2d.ui.TextButton? = null

    init {
        top().left()
        pad(8f)
        rebuild()
    }

    private fun contentWidth(): Float {
        val w = diplomacyScreen.stage.width
        return if (diplomacyScreen.isPortraitLayout()) {
            (w - 24f).coerceIn(280f, 760f)
        } else {
            (w * 0.72f).coerceIn(480f, 920f)
        }
    }

    private fun currentAlliance(): DiplomaticAlliance? =
        selectedAllianceId?.let { id -> gameInfo.alliances.firstOrNull { it.id == id } }

    private fun rebuild() {
        clearChildren()
        val active = currentAlliance()
        if (active != null) {
            buildSummitView(active)
        } else {
            selectedAllianceId = null
            buildDirectoryView()
        }
        invalidateHierarchy()
    }

    // --------------------------------------------------------------
    // DIRECTORY & ALLIANCE FOUNDING VIEW
    // --------------------------------------------------------------
    private fun buildDirectoryView() {
        val cw = contentWidth()
        val body = Table().apply { top().left(); defaults().pad(5f).left() }

        // Header bar
        val topBar = Table().apply { left() }
        topBar.add("Multi-Nation Alliances & Summits".toLabel(fontColor = Color.GOLD, fontSize = 20, hideIcons = true))
            .left().expandX()
        topBar.add("Back to Nations".toTextButton().apply {
            onClick { diplomacyScreen.showNationsOverview() }
        }).right()
        body.add(topBar).width(cw - 24f).row()

        if (statusMessage.isNotEmpty()) {
            body.add(statusMessage.toLabel(fontColor = Color.SKY, fontSize = 14, hideIcons = true).apply { wrap = true })
                .width(cw - 24f).row()
        }

        // Active Alliances
        body.add("Active Alliances (${gameInfo.alliances.size})".toLabel(fontColor = Color.GOLD, fontSize = 16, hideIcons = true))
            .padTop(6f).row()

        if (gameInfo.alliances.isEmpty()) {
            body.add("No multi-nation alliances have been founded yet. Establish one below."
                .toLabel(fontColor = Color.LIGHT_GRAY, fontSize = 14, hideIcons = true).apply { wrap = true })
                .width(cw - 24f).row()
        } else {
            for (alliance in gameInfo.alliances) {
                val isMember = alliance.isMember(humanCiv.civName)
                val summitDue = alliance.isSummitDue(gameInfo.turns)
                val card = Table().apply {
                    background = DiplomacyBackdropBuilder.dispatchCardBackground(
                        if (summitDue && isMember) Color.GOLD else Color(0.45f, 0.65f, 0.90f, 1f),
                        emphasis = isMember
                    )
                    pad(10f)
                    left()
                    defaults().pad(3f).left()
                }

                val titleLine = "${alliance.name} â€” ${alliance.charter.displayName}" +
                    if (summitDue) " [SUMMIT DUE]" else " (Next summit: Turn ${alliance.nextSummitTurn})"
                card.add(titleLine.toLabel(fontColor = if (summitDue) Color.GOLD else Color.WHITE, fontSize = 16, hideIcons = true).apply { wrap = true })
                    .width(cw - 56f).row()

                val membersRow = Table().apply { left(); defaults().padRight(8f) }
                for (mName in alliance.memberCivs) {
                    val c = gameInfo.civilizations.firstOrNull { it.civName == mName }
                    val tag = Table().apply {
                        if (c != null) add(ImageGetter.getNationPortrait(c.nation, 22f)).size(22f).padRight(4f)
                        add(mName.toLabel(fontColor = Color.LIGHT_GRAY, fontSize = 13, hideIcons = true))
                    }
                    membersRow.add(tag)
                }
                card.add(membersRow).left().row()

                if (alliance.pendingApplicants.isNotEmpty() && isMember) {
                    card.add("Pending join petitions: ${alliance.pendingApplicants.joinToString(", ")}"
                        .toLabel(fontColor = Color.LIME, fontSize = 13, hideIcons = true)).row()
                }

                val btnRow = Table().apply { left(); defaults().padRight(8f) }
                if (isMember) {
                    btnRow.add("Enter Summit Chamber".toTextButton().apply {
                        onClick {
                            selectedAllianceId = alliance.id
                            statusMessage = ""
                            rebuild()
                        }
                    })
                    btnRow.add("Leave Alliance".toTextButton().apply {
                        onClick {
                            alliance.memberCivs.remove(humanCiv.civName)
                            alliance.appendLine(gameInfo.turns, humanCiv.civName, humanCiv.nation.leaderName, "${humanCiv.civName} withdrew from ${alliance.name}.")
                            if (alliance.memberCivs.size < 2) gameInfo.alliances.remove(alliance)
                            statusMessage = "You have left ${alliance.name}."
                            rebuild()
                        }
                    })
                } else {
                    btnRow.add("Request to Join".toTextButton().apply {
                        onClick {
                            val motion = AllianceMotion(
                                id = "join_${gameInfo.turns}_${alliance.activeMotions.size + 1}",
                                type = AllianceMotionType.ADMIT_MEMBER,
                                proposerCiv = humanCiv.civName,
                                targetCiv = humanCiv.civName,
                                description = "Admit ${humanCiv.civName} into ${alliance.name}",
                                createdTurn = gameInfo.turns
                            )
                            val passed = AllianceManager.resolveMotion(alliance, motion, gameInfo)
                            alliance.activeMotions.add(motion)
                            statusMessage = if (passed) {
                                "${alliance.name} voted to admit ${humanCiv.civName}!"
                            } else {
                                "${alliance.name} rejected your membership petition."
                            }
                            if (passed) selectedAllianceId = alliance.id
                            rebuild()
                        }
                    })
                }
                card.add(btnRow).padTop(4f).row()
                body.add(card).width(cw - 24f).row()
            }
        }

        // Founding Builder Card
        val foundCard = Table().apply {
            background = DiplomacyBackdropBuilder.dispatchCardBackground(Color(0.35f, 0.55f, 0.78f, 1f))
            pad(10f)
            left()
            defaults().pad(4f).left()
        }
        foundCard.add("Found a New Multi-Nation Alliance".toLabel(fontColor = Color.GOLD, fontSize = 16, hideIcons = true)).row()

        val nameField = UncivTextField("Alliance Name (e.g. Northern Concord)")
        foundCard.add(nameField).width((cw - 60f).coerceAtLeast(220f)).row()

        // Charter selection
        foundCard.add("Charter: ${selectedCharter.displayName} â€” ${selectedCharter.summary}"
            .toLabel(fontColor = Color.LIGHT_GRAY, fontSize = 13, hideIcons = true).apply { wrap = true })
            .width(cw - 60f).row()
        val charterRow = Table().apply { left(); defaults().pad(2f, 4f, 2f, 4f) }
        for (ch in AllianceCharter.values()) {
            val lbl = if (ch == selectedCharter) "* ${ch.displayName}" else ch.displayName
            charterRow.add(lbl.toTextButton().apply {
                onClick {
                    selectedCharter = ch
                    rebuild()
                }
            })
        }
        val charterScroll = ScrollPane(charterRow, BaseScreen.skin).apply { setScrollingDisabled(false, true) }
        foundCard.add(charterScroll).width(cw - 60f).height(46f).row()

        // Summit interval selection
        val intervalRow = Table().apply { left(); defaults().padRight(6f) }
        intervalRow.add("Summit Interval:".toLabel(fontSize = 14, hideIcons = true))
        for (iv in listOf(10, 15, 20, 25)) {
            val txt = if (iv == selectedInterval) "* Every $iv turns" else "$iv turns"
            intervalRow.add(txt.toTextButton().apply {
                onClick {
                    selectedInterval = iv
                    rebuild()
                }
            })
        }
        foundCard.add(intervalRow).row()

        // Invite known major civs (with live strategic outlook preview)
        val knownMajors = humanCiv.diplomacyFunctions.getKnownCivsSorted()
            .filter { it.isMajorCiv && it.isAlive() && it != humanCiv }.toList()

        foundCard.add("Invite Founding Members (leaders weigh strategic benefit):".toLabel(fontSize = 14, hideIcons = true)).row()
        if (knownMajors.isEmpty()) {
            foundCard.add("Meet at least one other major civilisation first."
                .toLabel(fontColor = Color.SALMON, fontSize = 13, hideIcons = true)).row()
        } else {
            val previewAlliance = DiplomaticAlliance().apply {
                charter = selectedCharter
                memberCivs.add(humanCiv.civName)
                memberCivs.addAll(invitedCivNames)
            }
            for (civ in knownMajors) {
                val selected = invitedCivNames.contains(civ.civName)
                val eval = AllianceBenefitScorer.evaluateMembership(civ, previewAlliance, gameInfo)
                val outlook = when {
                    civ.isAtWarWith(humanCiv) -> "At War (Refuses)"
                    eval.score >= 15 -> "Favourable (+${eval.score})"
                    eval.score >= 0 -> "Cautious (${eval.score})"
                    else -> "Reluctant (${eval.score})"
                }
                val outlookCol = when {
                    civ.isAtWarWith(humanCiv) -> Color.SALMON
                    eval.score >= 15 -> Color.LIME
                    eval.score >= 0 -> Color.GOLD
                    else -> Color.ORANGE
                }
                val rowT = Table().apply { left(); defaults().padRight(8f) }
                rowT.add(ImageGetter.getNationPortrait(civ.nation, 24f)).size(24f)
                val toggleText = if (selected) "[Invited] ${civ.civName}" else "Invite ${civ.civName}"
                rowT.add(toggleText.toTextButton().apply {
                    onClick {
                        if (selected) invitedCivNames.remove(civ.civName) else invitedCivNames.add(civ.civName)
                        rebuild()
                    }
                })
                rowT.add(outlook.toLabel(fontColor = outlookCol, fontSize = 13, hideIcons = true))
                foundCard.add(rowT).left().row()
            }
        }

        foundCard.add("Found Alliance & Send Invitations".toTextButton().apply {
            onClick {
                val invitees = knownMajors.filter { invitedCivNames.contains(it.civName) }
                if (invitees.isEmpty()) {
                    statusMessage = "Select at least one civilisation to invite."
                    rebuild()
                    return@onClick
                }
                val draft = DiplomaticAlliance().apply {
                    charter = selectedCharter
                    memberCivs.add(humanCiv.civName)
                    invitees.forEach { memberCivs.add(it.civName) }
                }
                val accepted = mutableListOf<Civilization>()
                val declined = mutableListOf<String>()
                for (cand in invitees) {
                    val eval = AllianceBenefitScorer.evaluateMembership(cand, draft, gameInfo)
                    val opinion = cand.getDiplomacyManager(humanCiv)?.opinionOfOtherCiv() ?: 0f
                    if (!cand.isAtWarWith(humanCiv) && (eval.favoursMembership || opinion >= 15f)) {
                        accepted.add(cand)
                    } else {
                        declined.add("${cand.civName} (${eval.reasons.firstOrNull() ?: "Unconvinced"})")
                    }
                }
                if (accepted.isEmpty()) {
                    statusMessage = "No invited leader agreed to join: ${declined.joinToString("; ")}"
                    rebuild()
                } else {
                    val created = AllianceManager.createAlliance(
                        alliances = gameInfo.alliances,
                        name = nameField.text,
                        charter = selectedCharter,
                        founder = humanCiv,
                        initialMembers = accepted,
                        currentTurn = gameInfo.turns,
                        summitIntervalTurns = selectedInterval
                    )
                    invitedCivNames.clear()
                    val declNote = if (declined.isNotEmpty()) " Declined: ${declined.joinToString(", ")}." else ""
                    statusMessage = "Founded ${created.name} with ${accepted.joinToString(", ") { it.civName }}.$declNote"
                    selectedAllianceId = created.id
                    rebuild()
                }
            }
        }).padTop(6f).row()

        body.add(foundCard).width(cw - 24f).padTop(6f).row()

        val dirScroll = ScrollPane(body, BaseScreen.skin).apply {
            setScrollingDisabled(true, false)
            setFadeScrollBars(false)
        }
        val availH = (diplomacyScreen.stage.height - diplomacyScreen.portraitTopBarHeight() - 24f).coerceAtLeast(240f)
        add(dirScroll).width(cw).height(availH).grow()
    }

    // --------------------------------------------------------------
    // ACTIVE SUMMIT CHAMBER (GROUP CHAT + MOTIONS & VOTING)
    // --------------------------------------------------------------
    private fun buildSummitView(alliance: DiplomaticAlliance) {
        val cw = contentWidth()
        val summitDue = alliance.isSummitDue(gameInfo.turns)
        val canEmergency = alliance.canRequestEmergencySummit(gameInfo.turns)

        // Header
        val header = Table().apply {
            background = DiplomacyBackdropBuilder.dispatchCardBackground(
                if (summitDue) Color.GOLD else Color(0.42f, 0.64f, 0.90f, 1f),
                emphasis = true
            )
            pad(8f)
            left()
            defaults().pad(2f).left()
        }
        val topLine = Table().apply { left() }
        topLine.add("${alliance.name} (${alliance.charter.displayName})"
            .toLabel(fontColor = Color.GOLD, fontSize = 18, hideIcons = true)).left().expandX()
        topLine.add("All Alliances".toTextButton().apply {
            onClick {
                selectedAllianceId = null
                rebuild()
            }
        }).right()
        header.add(topLine).width(cw - 24f).row()

        val membersLine = Table().apply { left(); defaults().padRight(8f) }
        for (mName in alliance.memberCivs) {
            val c = gameInfo.civilizations.firstOrNull { it.civName == mName }
            val badge = Table().apply {
                if (c != null) add(ImageGetter.getNationPortrait(c.nation, 22f)).size(22f).padRight(4f)
                add(mName.toLabel(fontColor = Color.WHITE, fontSize = 13, hideIcons = true))
            }
            membersLine.add(badge)
        }
        header.add(membersLine).left().row()

        val sessionRow = Table().apply { left(); defaults().padRight(6f) }
        val scheduleText = if (summitDue) "Scheduled Summit IN SESSION" else "Next Scheduled Summit: Turn ${alliance.nextSummitTurn}"
        sessionRow.add(scheduleText.toLabel(fontColor = if (summitDue) Color.LIME else Color.LIGHT_GRAY, fontSize = 13, hideIcons = true))
        if (summitDue) {
            sessionRow.add("Conclude Summit".toTextButton().apply {
                onClick {
                    alliance.nextSummitTurn = gameInfo.turns + alliance.summitIntervalTurns
                    alliance.appendLine(gameInfo.turns, "Summit", "Council", "Summit concluded. Next scheduled session: Turn ${alliance.nextSummitTurn}.")
                    rebuild()
                }
            })
        } else {
            val emBtn = (if (canEmergency) "Call Emergency Summit" else "Emergency Cooldown").toTextButton().apply {
                isDisabled = !canEmergency
                onClick {
                    if (alliance.canRequestEmergencySummit(gameInfo.turns)) {
                        alliance.lastEmergencySummitTurn = gameInfo.turns
                        alliance.nextSummitTurn = gameInfo.turns
                        alliance.appendLine(gameInfo.turns, humanCiv.civName, humanCiv.nation.leaderName, "Convened an Emergency Summit of ${alliance.name}.")
                        rebuild()
                    }
                }
            }
            sessionRow.add(emBtn)
        }
        header.add(sessionRow).row()
        add(header).width(cw).padBottom(6f).row()

        // Pending Join Petitions Banner (if any)
        if (alliance.pendingApplicants.isNotEmpty()) {
            val petRow = Table().apply {
                background = DiplomacyBackdropBuilder.dispatchCardBackground(Color.LIME)
                pad(6f)
                left()
                defaults().padRight(6f)
            }
            val applicant = alliance.pendingApplicants.first()
            petRow.add("Join Petition: $applicant requests entry".toLabel(fontColor = Color.LIME, fontSize = 13, hideIcons = true))
            petRow.add("Vote to Admit".toTextButton().apply {
                onClick {
                    tableAndVoteMotion(alliance, AllianceMotionType.ADMIT_MEMBER, applicant, playerVoteYes = true)
                }
            })
            petRow.add("Vote Against".toTextButton().apply {
                onClick {
                    tableAndVoteMotion(alliance, AllianceMotionType.ADMIT_MEMBER, applicant, playerVoteYes = false)
                }
            })
            add(petRow).width(cw).padBottom(6f).row()
        }

        // Motions & Voting Strip
        val motionBar = Table().apply {
            background = DiplomacyBackdropBuilder.dispatchCardBackground(Color(0.55f, 0.48f, 0.78f, 1f))
            pad(6f)
            left()
            defaults().pad(3f).left()
        }
        val mTop = Table().apply { left(); defaults().padRight(6f) }
        mTop.add("Table Motion:".toLabel(fontColor = Color.GOLD, fontSize = 13, hideIcons = true))
        for (mt in AllianceMotionType.values()) {
            val lbl = if (mt == selectedMotionType) "* ${mt.displayName}" else mt.displayName
            mTop.add(lbl.toTextButton().apply {
                onClick {
                    selectedMotionType = mt
                    selectedMotionTarget = ""
                    rebuild()
                }
            })
        }
        val mScroll = ScrollPane(mTop, BaseScreen.skin).apply { setScrollingDisabled(false, true) }
        motionBar.add(mScroll).width(cw - 16f).height(42f).row()

        val candidateTargets = when (selectedMotionType) {
            AllianceMotionType.ADMIT_MEMBER -> gameInfo.civilizations.filter { it.isMajorCiv && it.isAlive() && !alliance.isMember(it.civName) }
            AllianceMotionType.EXPEL_MEMBER -> gameInfo.civilizations.filter { it.isAlive() && alliance.isMember(it.civName) && it != humanCiv }
            AllianceMotionType.JOINT_WAR, AllianceMotionType.TRADE_EMBARGO -> gameInfo.civilizations.filter { it.isMajorCiv && it.isAlive() && !alliance.isMember(it.civName) }
            AllianceMotionType.MUTUAL_DEFENCE -> emptyList()
        }
        if (selectedMotionTarget.isEmpty() && candidateTargets.isNotEmpty()) {
            selectedMotionTarget = candidateTargets.first().civName
        }

        val mAct = Table().apply { left(); defaults().padRight(6f) }
        if (candidateTargets.isNotEmpty()) {
            val targetBtn = "Target: $selectedMotionTarget (Tap to Cycle)".toTextButton().apply {
                onClick {
                    val idx = candidateTargets.indexOfFirst { it.civName == selectedMotionTarget }
                    selectedMotionTarget = candidateTargets[(idx + 1) % candidateTargets.size].civName
                    rebuild()
                }
            }
            mAct.add(targetBtn)
        }
        mAct.add("Hold Vote (Yes)".toTextButton().apply {
            onClick {
                if (candidateTargets.isEmpty() || selectedMotionTarget.isNotEmpty()) {
                    tableAndVoteMotion(alliance, selectedMotionType, selectedMotionTarget, playerVoteYes = true)
                }
            }
        })
        motionBar.add(mAct).row()
        add(motionBar).width(cw).padBottom(6f).row()

        // Group Chat Transcript
        transcriptTable = Table().apply { top().left(); defaults().pad(4f).left() }
        if (alliance.transcript.isEmpty()) {
            appendTranscriptRow("Council", "The summit chamber is open. Address the member leaders below.", Color.LIGHT_GRAY, cw - 28f)
        } else {
            for (line in alliance.transcript) {
                val col = when {
                    line.speakerCiv == humanCiv.civName -> Color.SKY
                    line.speakerCiv == "Council" || line.speakerCiv == "Summit" -> Color.GOLD
                    else -> Color.WHITE
                }
                val who = if (line.speakerLeader.isNotEmpty() && line.speakerLeader != line.speakerCiv) {
                    "${line.speakerLeader} (${line.speakerCiv})"
                } else line.speakerCiv
                appendTranscriptRow("[T${line.turn}] $who", line.text, col, cw - 28f)
            }
        }
        val scroll = ScrollPane(transcriptTable, BaseScreen.skin).apply {
            setScrollingDisabled(true, false)
            setFadeScrollBars(false)
        }
        transcriptScroll = scroll

        val availH = (diplomacyScreen.stage.height - diplomacyScreen.portraitTopBarHeight() - 320f).coerceIn(130f, 360f)
        add(scroll).width(cw).height(availH).expandY().fillY().padBottom(6f).row()

        // Chat Input Row
        val inputRow = Table().apply { left() }
        val inputField = UncivTextField("Address the ${alliance.name} summit...")
        val sendButton = "Address".toTextButton()
        summitInput = inputField
        sendBtn = sendButton

        val doSend = {
            val msg = inputField.text.trim()
            if (msg.isNotEmpty() && !summitBusy.get()) {
                inputField.text = ""
                sendSummitMessage(alliance, msg)
            }
        }
        sendButton.onClick { doSend() }
        inputField.keyShortcuts.add(Input.Keys.ENTER) { doSend() }

        inputRow.add(inputField).width((cw - 115f).coerceAtLeast(160f)).padRight(8f)
        inputRow.add(sendButton).width(105f)
        add(inputRow).width(cw).row()

        scrollToTranscriptEnd()
    }

    private fun appendTranscriptRow(speaker: String, text: String, color: Color, width: Float): Label {
        val lbl = "$speaker: $text".toLabel(fontColor = color, fontSize = 14, hideIcons = true).apply {
            wrap = true
            setAlignment(Align.left)
        }
        transcriptTable.add(lbl).width(width).left().row()
        return lbl
    }

    private fun scrollToTranscriptEnd() {
        transcriptTable.invalidateHierarchy()
        transcriptScroll?.let {
            it.layout()
            it.scrollPercentY = 1f
            it.updateVisualScroll()
        }
    }

    private fun tableAndVoteMotion(
        alliance: DiplomaticAlliance,
        type: AllianceMotionType,
        targetCiv: String,
        playerVoteYes: Boolean
    ) {
        val desc = if (targetCiv.isNotEmpty()) "${type.displayName}: $targetCiv" else type.displayName
        val motion = AllianceMotion(
            id = "motion_${gameInfo.turns}_${alliance.activeMotions.size + 1}",
            type = type,
            proposerCiv = humanCiv.civName,
            targetCiv = targetCiv,
            description = desc,
            createdTurn = gameInfo.turns
        )
        motion.votes[humanCiv.civName] = playerVoteYes
        val passed = AllianceManager.resolveMotion(alliance, motion, gameInfo)
        alliance.activeMotions.add(motion)

        val tally = motion.votes.entries.joinToString(", ") { (k, v) -> "$k=${if (v) "YES" else "NO"}" }
        val outcome = if (passed) "PASSED" else "FAILED"
        alliance.appendLine(gameInfo.turns, "Council", "Vote", "Motion [$desc] $outcome ($tally).")
        rebuild()
    }

    private fun sendSummitMessage(alliance: DiplomaticAlliance, playerMessage: String) {
        if (!summitBusy.compareAndSet(false, true)) return
        val turn = gameInfo.turns
        val cw = contentWidth() - 28f

        alliance.appendLine(turn, humanCiv.civName, humanCiv.nation.leaderName, playerMessage)
        appendTranscriptRow("[T$turn] ${humanCiv.civName}", playerMessage, Color.SKY, cw)
        scrollToTranscriptEnd()

        summitInput?.isDisabled = true
        sendBtn?.isDisabled = true

        val aiMembers = alliance.memberCivs
            .filter { it != humanCiv.civName }
            .mapNotNull { name -> gameInfo.civilizations.firstOrNull { it.civName == name && it.isAlive() && it.isAI() } }

        Concurrency.run("Alliance summit round-robin") {
            val roundReplies = mutableListOf<String>()
            try {
                for (memberCiv in aiMembers) {
                    val leader = memberCiv.nation.leaderName.ifEmpty { memberCiv.civName }
                    val eval = AllianceBenefitScorer.evaluateMembership(memberCiv, alliance, gameInfo)
                    val recent = (alliance.transcript.takeLast(4).map { "${it.speakerCiv}: ${it.text}" } + roundReplies)
                        .takeLast(4).joinToString(" | ")

                    val summitPrompt = "[Summit of ${alliance.name} (${alliance.charter.displayName}) | Strategic benefit: ${eval.score} (${eval.reasons.firstOrNull() ?: "Neutral"})] " +
                        "Recent council remarks: $recent. ${humanCiv.civName} says: \"$playerMessage\". " +
                        "Reply briefly in character (1-2 sentences) to the alliance summit."

                    var liveLabel: Label? = null
                    launchOnGLThread {
                        liveLabel = appendTranscriptRow("[T$turn] $leader (${memberCiv.civName})", "deliberating...", Color.LIGHT_GRAY, cw)
                        scrollToTranscriptEnd()
                    }

                    val spokenText = try {
                        val session = negotiation.chatWith(memberCiv, humanCiv)
                        session.say(summitPrompt)
                        val prepared = withGLContext {
                            negotiation.prepareChatTurn(memberCiv, humanCiv, summitPrompt, null)
                        }
                        val reply = session.reply(
                            profile = prepared.profile,
                            facts = prepared.facts,
                            toneNote = prepared.effectiveToneNote,
                            proposalDirective = prepared.directive,
                            proposalAccepted = prepared.allowsAgreement,
                            onStreamText = { partial ->
                                launchOnGLThread {
                                    liveLabel?.setText("[T$turn] $leader (${memberCiv.civName}): $partial")
                                    scrollToTranscriptEnd()
                                }
                            }
                        )
                        when (reply) {
                            is ChatSession.Reply.Said -> reply.text
                            is ChatSession.Reply.Failed -> fallbackSummitReply(memberCiv, alliance, eval.score, eval.reasons.firstOrNull())
                            else -> fallbackSummitReply(memberCiv, alliance, eval.score, eval.reasons.firstOrNull())
                        }
                    } catch (_: Throwable) {
                        fallbackSummitReply(memberCiv, alliance, eval.score, eval.reasons.firstOrNull())
                    }

                    val cleaned = spokenText.trim().ifEmpty { fallbackSummitReply(memberCiv, alliance, eval.score, eval.reasons.firstOrNull()) }
                    roundReplies.add("${memberCiv.civName}: $cleaned")
                    launchOnGLThread {
                        alliance.appendLine(turn, memberCiv.civName, leader, cleaned)
                        liveLabel?.color = Color.WHITE
                        liveLabel?.setText("[T$turn] $leader (${memberCiv.civName}): $cleaned")
                        scrollToTranscriptEnd()
                    }
                }
            } finally {
                summitBusy.set(false)
                launchOnGLThread {
                    summitInput?.isDisabled = false
                    sendBtn?.isDisabled = false
                }
            }
        }
    }

    private fun fallbackSummitReply(
        civ: Civilization,
        alliance: DiplomaticAlliance,
        score: Int,
        topReason: String?
    ): String = when {
        score >= 15 -> "We stand firmly behind ${alliance.name}. ${topReason ?: "Our interests align."}"
        score >= 0 -> "${civ.civName} hears your proposal and will weigh it carefully alongside the council."
        else -> "${civ.civName} has serious reservations about our current direction in ${alliance.name}."
    }
}
