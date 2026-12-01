package com.unciv.logic.commitments.llm

/**
 * Outcome of evaluating whether the player's latest diplomatic argument carries genuine, verifiable weight
 * with this AI leader.
 */
data class PersuasionResult(
    val bonus: Float,
    val reason: String,
    val backfired: Boolean = false,
    val opinionDelta: Float = 0f,
    val uiNotice: String,
    val promptNote: String
)

data class PersuasionContext(
    val leaderName: String,
    val relationship: String,
    val atWar: Boolean,
    val humanForce: Float,
    val aiForce: Float,
    val sharedEnemies: List<String>,
    val conqueredCivNames: List<String>,
    val diplomacyTrait: Float,
    val commerceTrait: Float,
    val declareWarTrait: Float,
    val loyalTrait: Float,
    val hasBindingOffer: Boolean = false
)

object PersuasionEngine {
    const val MAX_AUDIENCE_BONUS = 0.25f

    private val militaryAppeal = Regex(
        """\b(?:stronger|conquered|destroyed|defeated|crush|wipe\s+out|march\s+on|lands\s+i\s+have\s+already\s+conquered|my\s+(?:army|armies|forces|military)\s+(?:will|can|could|is\s+stronger))\b""",
        RegexOption.IGNORE_CASE
    )
    private val militaryCoercion = Regex(
        """\b(?:destroy|crush|wipe|conquer|invade|march\s+on|or\s+else|tribute|yield|surrender|submit|fear\s+my|demand)\b""",
        RegexOption.IGNORE_CASE
    )
    private val benignArmyRemark = Regex(
        """\b(?:build(?:ing)?\s+up\s+my\s+army|train(?:ing)?\s+(?:more\s+)?(?:troops|units)|apprehensive\s+due\s+to\s+the\s+power)\b""",
        RegexOption.IGNORE_CASE
    )
    private val sharedEnemyAppeal = Regex(
        """\b(?:common\s+enemy|shared\s+enemy|together\s+against|ally\s+against|mutual\s+foe|stop|fight|stand\s+against)\b""",
        RegexOption.IGNORE_CASE
    )
    private val mutualBenefitAppeal = Regex(
        """\b(?:mutual|prosper|wealth|trade\s+route|both\s+of\s+us|benefit|peaceful|reconsider|think\s+about\s+it|fair\s+terms|good\s+faith|worth\s+your\s+while)\b""",
        RegexOption.IGNORE_CASE
    )

    fun evaluate(playerText: String, ctx: PersuasionContext): PersuasionResult? {
        val text = playerText.trim()
        if (text.length < 10) return null
        val lower = text.lowercase()

        val isUnforgivable = ctx.relationship == "Unforgivable"
        val isHostile = ctx.atWar || ctx.relationship == "Enemy" || isUnforgivable

        // 1. Shared enemy appeal (verifiable: both nations actually oppose the named rival)
        val matchedSharedEnemy = ctx.sharedEnemies.firstOrNull { enemy ->
            enemy.length >= 3 && lower.contains(enemy.lowercase())
        }
        if (matchedSharedEnemy != null && (sharedEnemyAppeal.containsMatchIn(text) || lower.contains("war") || lower.contains("threat"))) {
            val weight = if (ctx.diplomacyTrait >= 6f || ctx.loyalTrait >= 6f) 0.18f else 0.14f
            val pct = (weight * 100).toInt()
            return PersuasionResult(
                bonus = weight,
                reason = "shared enemy ($matchedSharedEnemy)",
                uiNotice = "[Persuasion (+$pct%): ${ctx.leaderName} is reconsidering - you share a common foe in $matchedSharedEnemy]",
                promptNote = "Their argument about your shared enemy $matchedSharedEnemy carries real weight and makes you reconsider."
            )
        }

        // 2. Verifiable military leverage / conquests (ignore benign remarks like "I will build up my army")
        val mentionsConquered = ctx.conqueredCivNames.any { it.length >= 3 && lower.contains(it.lowercase()) }
        val isBenignArmyTalk = benignArmyRemark.containsMatchIn(text) && !militaryCoercion.containsMatchIn(text)
        if (!isBenignArmyTalk && (militaryAppeal.containsMatchIn(text) || mentionsConquered || militaryCoercion.containsMatchIn(text))) {
            val ratio = if (ctx.aiForce <= 1f) {
                if (ctx.humanForce > 1f) 2.5f else 1f
            } else {
                ctx.humanForce / ctx.aiForce
            }
            val hasRealSuperiority = ratio >= 1.35f || (ctx.conqueredCivNames.isNotEmpty() && ratio >= 1.1f)
            val isBluffingWeak = ratio < 0.85f && ctx.conqueredCivNames.isEmpty() && militaryCoercion.containsMatchIn(text)

            if (hasRealSuperiority) {
                val resistsIntimidation = ctx.declareWarTrait >= 8f && ctx.relationship != "Afraid" && ratio < 2.2f
                if (!resistsIntimidation) {
                    val weight = when {
                        ctx.relationship == "Afraid" || ratio >= 2.0f -> 0.20f
                        else -> 0.12f
                    }
                    val pct = (weight * 100).toInt()
                    return PersuasionResult(
                        bonus = weight,
                        reason = "verified military strength",
                        uiNotice = "[Persuasion (+$pct%): ${ctx.leaderName} takes your military strength seriously and is reconsidering]",
                        promptNote = "Their military strength is genuinely superior to yours, which gives their warning real weight."
                    )
                }
            } else if (isBluffingWeak) {
                return PersuasionResult(
                    bonus = 0f,
                    reason = "empty military threat",
                    backfired = true,
                    opinionDelta = -3f,
                    uiNotice = "[Persuasion Failed (-3 opinion): ${ctx.leaderName} sees through your empty threat - their military is stronger]",
                    promptNote = "They tried to intimidate you, but their army is weaker than yours; dismiss their empty boast in character."
                )
            }
        }

        // 3. Binding offer backing + pragmatic / diplomatic / commercial persuasion
        if (!isHostile && (mutualBenefitAppeal.containsMatchIn(text) || ctx.hasBindingOffer)) {
            val receptive = ctx.diplomacyTrait >= 6f || ctx.commerceTrait >= 6f || ctx.declareWarTrait <= 4f || ctx.hasBindingOffer
            if (receptive) {
                val weight = if (ctx.hasBindingOffer) 0.15f else 0.10f
                val pct = (weight * 100).toInt()
                val label = if (ctx.hasBindingOffer) "verifiable terms offered" else "appealed to mutual interest"
                return PersuasionResult(
                    bonus = weight,
                    reason = label,
                    uiNotice = "[Persuasion (+$pct%): ${ctx.leaderName} is more open to your terms ($label)]",
                    promptNote = "Their reasonable appeal to mutual interest makes you slightly more open to weighing their terms."
                )
            }
        }

        return null
    }
}
