package com.unciv.logic.negotiation

import com.unciv.logic.GameInfo
import com.unciv.logic.IsPartOfGameInfoSerialization
import com.unciv.logic.civilization.Civilization

enum class AllianceCharter(val displayName: String, val summary: String) {
    DEFENCE_LEAGUE("Defence League", "Mutual military deterrence and joint war coordination."),
    TRADE_UNION("Trade Union", "Preferential commerce, open borders, and shared embargoes."),
    RESEARCH_COUNCIL("Research Council", "Scientific cooperation and technological parity."),
    GRAND_COALITION("Grand Coalition", "Full geopolitical bloc covering defence, trade, and policy.")
}

enum class AllianceMotionType(val displayName: String) {
    ADMIT_MEMBER("Admit Member"),
    EXPEL_MEMBER("Expel Member"),
    JOINT_WAR("Joint War Declaration"),
    TRADE_EMBARGO("Trade Embargo"),
    MUTUAL_DEFENCE("Mutual Defence Mobilisation")
}

class AllianceTranscriptLine() : IsPartOfGameInfoSerialization {
    var turn: Int = 0
    var speakerCiv: String = ""
    var speakerLeader: String = ""
    var text: String = ""

    constructor(turn: Int, speakerCiv: String, speakerLeader: String, text: String) : this() {
        this.turn = turn
        this.speakerCiv = speakerCiv
        this.speakerLeader = speakerLeader
        this.text = text
    }
}

class AllianceMotion() : IsPartOfGameInfoSerialization {
    var id: String = ""
    var type: AllianceMotionType = AllianceMotionType.MUTUAL_DEFENCE
    var proposerCiv: String = ""
    var targetCiv: String = ""
    var description: String = ""
    var createdTurn: Int = 0
    var resolved: Boolean = false
    var passed: Boolean = false
    var votes: HashMap<String, Boolean> = HashMap()

    constructor(
        id: String,
        type: AllianceMotionType,
        proposerCiv: String,
        targetCiv: String,
        description: String,
        createdTurn: Int
    ) : this() {
        this.id = id
        this.type = type
        this.proposerCiv = proposerCiv
        this.targetCiv = targetCiv
        this.description = description
        this.createdTurn = createdTurn
    }
}

class DiplomaticAlliance() : IsPartOfGameInfoSerialization {
    var id: String = ""
    var name: String = ""
    var charter: AllianceCharter = AllianceCharter.GRAND_COALITION
    var founderCiv: String = ""
    var foundedTurn: Int = 0
    var memberCivs: ArrayList<String> = ArrayList()
    var pendingApplicants: ArrayList<String> = ArrayList()
    var summitIntervalTurns: Int = 15
    var nextSummitTurn: Int = 15
    var lastEmergencySummitTurn: Int = -99
    var activeMotions: ArrayList<AllianceMotion> = ArrayList()
    var transcript: ArrayList<AllianceTranscriptLine> = ArrayList()
    var negativeBenefitStreak: HashMap<String, Int> = HashMap()

    fun isMember(civName: String): Boolean = memberCivs.contains(civName)

    fun appendLine(turn: Int, speakerCiv: String, speakerLeader: String, text: String) {
        transcript.add(AllianceTranscriptLine(turn, speakerCiv, speakerLeader, text))
        while (transcript.size > 60) transcript.removeAt(0)
    }

    fun isSummitDue(currentTurn: Int): Boolean = currentTurn >= nextSummitTurn

    fun canRequestEmergencySummit(currentTurn: Int): Boolean =
        (currentTurn - lastEmergencySummitTurn) >= 5
}

data class AllianceBenefitEvaluation(
    val score: Int,
    val reasons: List<String>
) {
    val favoursMembership: Boolean get() = score >= 15
    val stronglyOpposes: Boolean get() = score <= -25
}

/**
 * Deterministic strategic evaluator so AI leaders weigh real game state
 * before joining, leaving, or voting in a multi-nation alliance.
 */
object AllianceBenefitScorer {
    fun evaluateMembership(
        civ: Civilization,
        alliance: DiplomaticAlliance,
        gameInfo: GameInfo
    ): AllianceBenefitEvaluation {
        var score = 0
        val reasons = mutableListOf<String>()

        val members = alliance.memberCivs
            .filter { it != civ.civName }
            .mapNotNull { name -> gameInfo.civilizations.firstOrNull { it.civName == name && it.isAlive() } }

        if (members.isEmpty()) return AllianceBenefitEvaluation(0, listOf("No other active members."))

        var totalOpinion = 0f
        var sharedEnemies = 0
        var warWithMember = false

        for (member in members) {
            if (civ.isAtWarWith(member)) {
                warWithMember = true
                score -= 80
                reasons.add("Currently at war with alliance member ${member.civName}.")
                continue
            }
            val dip = civ.getDiplomacyManager(member)
            if (dip != null) {
                totalOpinion += dip.opinionOfOtherCiv()
            }
            for (other in gameInfo.civilizations) {
                if (other.isMajorCiv && other.isAlive() && other != civ && other != member) {
                    if (civ.isAtWarWith(other) && member.isAtWarWith(other)) {
                        sharedEnemies++
                    }
                }
            }
        }

        val avgOpinion = totalOpinion / members.size
        when {
            avgOpinion >= 40f -> { score += 28; reasons.add("Strong diplomatic trust with alliance members.") }
            avgOpinion >= 10f -> { score += 12; reasons.add("Cordial relations with alliance members.") }
            avgOpinion <= -30f -> { score -= 30; reasons.add("Deep distrust toward alliance members.") }
            avgOpinion < 0f -> { score -= 12; reasons.add("Cool relations with alliance members.") }
        }

        if (sharedEnemies > 0) {
            val bonus = (sharedEnemies * 18).coerceAtMost(36)
            score += bonus
            reasons.add("Shared enemies create mutual security value.")
        }

        val avgMemberCities = members.map { it.cities.size }.average()
        if (alliance.charter == AllianceCharter.DEFENCE_LEAGUE || alliance.charter == AllianceCharter.GRAND_COALITION) {
            if (avgMemberCities >= civ.cities.size) {
                score += 12
                reasons.add("Alliance provides meaningful military deterrence.")
            }
        }

        val avgMemberTechs = members.map { it.tech.techsResearched.size }.average()
        if (alliance.charter == AllianceCharter.RESEARCH_COUNCIL && avgMemberTechs >= civ.tech.techsResearched.size - 2) {
            score += 14
            reasons.add("Strong scientific upside from council peers.")
        }

        if (alliance.charter == AllianceCharter.TRADE_UNION && !warWithMember) {
            score += 10
            reasons.add("Commercial benefits from a unified trade bloc.")
        }

        return AllianceBenefitEvaluation(score, reasons.ifEmpty { listOf("Neutral strategic outlook.") })
    }

    fun evaluateMotionVote(
        voter: Civilization,
        alliance: DiplomaticAlliance,
        motion: AllianceMotion,
        gameInfo: GameInfo
    ): Boolean {
        val target = gameInfo.civilizations.firstOrNull { it.civName == motion.targetCiv }
        val opinion = if (target != null && target != voter) {
            voter.getDiplomacyManager(target)?.opinionOfOtherCiv() ?: 0f
        } else 0f

        return when (motion.type) {
            AllianceMotionType.ADMIT_MEMBER -> opinion >= 5f
            AllianceMotionType.EXPEL_MEMBER -> opinion <= -15f || (target != null && voter.isAtWarWith(target))
            AllianceMotionType.JOINT_WAR -> target != null && (voter.isAtWarWith(target) || opinion <= -25f)
            AllianceMotionType.TRADE_EMBARGO -> opinion <= -10f
            AllianceMotionType.MUTUAL_DEFENCE -> evaluateMembership(voter, alliance, gameInfo).score >= 0
        }
    }
}

object AllianceManager {
    fun createAlliance(
        alliances: MutableList<DiplomaticAlliance>,
        name: String,
        charter: AllianceCharter,
        founder: Civilization,
        initialMembers: List<Civilization>,
        currentTurn: Int,
        summitIntervalTurns: Int = 15
    ): DiplomaticAlliance {
        val alliance = DiplomaticAlliance().apply {
            id = "alliance_${currentTurn}_${alliances.size + 1}"
            this.name = name.trim().ifEmpty { "${founder.civName} ${charter.displayName}" }
            this.charter = charter
            founderCiv = founder.civName
            foundedTurn = currentTurn
            this.summitIntervalTurns = summitIntervalTurns.coerceIn(5, 40)
            nextSummitTurn = currentTurn + this.summitIntervalTurns
            memberCivs.add(founder.civName)
            for (m in initialMembers) {
                if (m.civName != founder.civName && !memberCivs.contains(m.civName)) {
                    memberCivs.add(m.civName)
                }
            }
            appendLine(
                currentTurn,
                founder.civName,
                founder.nation.leaderName.ifEmpty { founder.civName },
                "Founded ${this.name} (${charter.displayName})."
            )
        }
        alliances.add(alliance)
        return alliance
    }

    fun processTurn(alliances: MutableList<DiplomaticAlliance>, gameInfo: GameInfo): List<String> {
        val notices = mutableListOf<String>()
        val turn = gameInfo.turns

        for (alliance in alliances) {
            // Remove defeated civs
            alliance.memberCivs.removeAll { name ->
                val c = gameInfo.civilizations.firstOrNull { it.civName == name }
                c == null || !c.isAlive()
            }

            // Evaluate existing AI members for potential walkouts
            val toRemove = mutableListOf<String>()
            for (memberName in alliance.memberCivs) {
                val civ = gameInfo.civilizations.firstOrNull { it.civName == memberName } ?: continue
                if (civ.isHuman()) continue
                val eval = AllianceBenefitScorer.evaluateMembership(civ, alliance, gameInfo)
                if (eval.stronglyOpposes) {
                    val streak = (alliance.negativeBenefitStreak[memberName] ?: 0) + 1
                    alliance.negativeBenefitStreak[memberName] = streak
                    if (streak >= 3) {
                        toRemove.add(memberName)
                        notices.add("${civ.civName} has withdrawn from ${alliance.name}.")
                        alliance.appendLine(turn, civ.civName, civ.nation.leaderName, "We are withdrawing from ${alliance.name}.")
                    }
                } else {
                    alliance.negativeBenefitStreak.remove(memberName)
                }
            }
            alliance.memberCivs.removeAll(toRemove.toSet())

            // Periodic AI join petitions (every 5 turns)
            if (turn > 0 && turn % 5 == 0) {
                for (civ in gameInfo.civilizations) {
                    if (!civ.isMajorCiv || !civ.isAlive() || civ.isHuman()) continue
                    if (alliance.isMember(civ.civName) || alliance.pendingApplicants.contains(civ.civName)) continue
                    val eval = AllianceBenefitScorer.evaluateMembership(civ, alliance, gameInfo)
                    if (eval.score >= 30) {
                        alliance.pendingApplicants.add(civ.civName)
                        notices.add("${civ.civName} has petitioned to join ${alliance.name}.")
                    }
                }
            }

            // Scheduled summit check
            if (alliance.isSummitDue(turn) && alliance.memberCivs.size >= 2) {
                notices.add("Scheduled Summit due for ${alliance.name}!")
            }
        }

        alliances.removeAll { it.memberCivs.size < 2 }
        return notices
    }

    fun resolveMotion(
        alliance: DiplomaticAlliance,
        motion: AllianceMotion,
        gameInfo: GameInfo
    ): Boolean {
        var yesVotes = 0
        var noVotes = 0
        for (memberName in alliance.memberCivs) {
            val civ = gameInfo.civilizations.firstOrNull { it.civName == memberName } ?: continue
            val vote = motion.votes[memberName] ?: run {
                val aiVote = AllianceBenefitScorer.evaluateMotionVote(civ, alliance, motion, gameInfo)
                motion.votes[memberName] = aiVote
                aiVote
            }
            if (vote) yesVotes++ else noVotes++
        }
        motion.resolved = true
        motion.passed = yesVotes > noVotes

        if (motion.passed) {
            when (motion.type) {
                AllianceMotionType.ADMIT_MEMBER -> {
                    if (motion.targetCiv.isNotEmpty() && !alliance.memberCivs.contains(motion.targetCiv)) {
                        alliance.memberCivs.add(motion.targetCiv)
                        alliance.pendingApplicants.remove(motion.targetCiv)
                    }
                }
                AllianceMotionType.EXPEL_MEMBER -> {
                    alliance.memberCivs.remove(motion.targetCiv)
                }
                AllianceMotionType.JOINT_WAR -> {
                    val target = gameInfo.civilizations.firstOrNull { it.civName == motion.targetCiv }
                    if (target != null && target.isAlive()) {
                        for (memberName in alliance.memberCivs) {
                            val m = gameInfo.civilizations.firstOrNull { it.civName == memberName } ?: continue
                            if (m != target && !m.isAtWarWith(target)) {
                                m.getDiplomacyManager(target)?.declareWar()
                            }
                        }
                    }
                }
                else -> {}
            }
        }
        return motion.passed
    }
}
