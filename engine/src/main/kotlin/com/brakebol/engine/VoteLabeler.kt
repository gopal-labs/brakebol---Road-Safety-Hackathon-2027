package com.brakebol.engine

import kotlin.math.pow

enum class VoteReason(val key: String, val english: String, val hindi: String) {
    SHARP_CURVE("sharp_curve", "Sharp curve", "तीखा मोड़"),
    SPEED_BREAKER("speed_breaker", "Speed breaker", "स्पीड ब्रेकर"),
    POTHOLE("pothole", "Pothole", "गड्ढा"),
    BROKEN_ROAD("broken_road", "Broken road", "खराब सड़क"),
    POOR_LIGHTING("poor_lighting", "Poor lighting", "कम रोशनी"),
    CROSSING("crossing", "Crossing", "लोग सड़क पार करते हैं");

    companion object {
        fun fromKey(k: String?): VoteReason? = entries.firstOrNull { it.key == k }
    }
}

data class Vote(val deviceId: String, val risky: Boolean, val timeMs: Long, val reason: VoteReason? = null)

data class VoteSummary(
    val label: VoteLabel,
    val riders: Int,
    val yes: Int,
    val no: Int,
    /** Recency- and trust-weighted share of "yes" (null when there are no votes). */
    val weightedYesShare: Double?,
)

object VoteLabeler {
    private const val DAY_MS = 86_400_000.0

    /**
     * Under 5 different riders → Unverified. Otherwise a recency-weighted "yes" share ≥ 60 % → Risky, else Low risk.
     * Only each rider's latest vote counts. [trust] (0..1) lets repeatedly wrong reporters count less.
     * Note: labels never silence a known dangerous spot – that is enforced in [WarningMath.alertLevel].
     */
    fun summarize(
        votes: List<Vote>,
        nowMs: Long,
        cfg: EngineConfig = EngineConfig.DEFAULT,
        trust: (String) -> Double = { 1.0 },
    ): VoteSummary {
        val latest = votes.groupBy { it.deviceId }.mapValues { (_, v) -> v.maxBy { it.timeMs } }.values
        val yes = latest.count { it.risky }
        val no = latest.size - yes
        if (latest.isEmpty()) return VoteSummary(VoteLabel.UNVERIFIED, 0, 0, 0, null)
        var wYes = 0.0; var wAll = 0.0
        for (v in latest) {
            val ageDays = ((nowMs - v.timeMs).coerceAtLeast(0)) / DAY_MS
            val w = 0.5.pow(ageDays / cfg.voteHalfLifeDays) * trust(v.deviceId).coerceIn(0.0, 1.0)
            wAll += w
            if (v.risky) wYes += w
        }
        val share = if (wAll > 0) wYes / wAll else 0.0
        val label = when {
            latest.size < cfg.minVoteRiders -> VoteLabel.UNVERIFIED
            share >= cfg.riskyShare - 1e-6 -> VoteLabel.RISKY // tolerance for ms-level recency differences
            else -> VoteLabel.LOW_RISK
        }
        return VoteSummary(label, latest.size, yes, no, share)
    }
}
