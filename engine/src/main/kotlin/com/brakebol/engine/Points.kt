package com.brakebol.engine

import kotlin.math.max
import kotlin.math.roundToInt

enum class ContributionStatus(val key: String) {
    PENDING("pending"), CONFIRMED("confirmed"), WRONG("wrong");

    companion object {
        fun fromKey(k: String): ContributionStatus = entries.firstOrNull { it.key == k } ?: PENDING
    }
}

/** One manual report by this rider. [epochDay] = day the report was confirmed (for the daily cap). */
data class Contribution(val hazardId: String, val epochDay: Long, val status: ContributionStatus, val timeMs: Long)

data class PointsSummary(
    val points: Int,
    val confirmed: Int,
    val wrong: Int,
    val pending: Int,
    val trust: Double,
    val verified: Boolean,
)

/**
 * Rewards: points ONLY for reports confirmed by other riders or sensors; once per spot per rider;
 * a daily cap; lower trust (and so fewer points, lower vote weight) for repeatedly wrong reports.
 * No points for speed or distance. No real redemption in this version.
 */
object Points {
    fun trust(wrong: Int, cfg: EngineConfig = EngineConfig.DEFAULT): Double =
        max(cfg.minTrust, 1.0 - cfg.trustPenaltyPerWrong * max(0, wrong - cfg.freeWrongReports))

    fun summarize(contribs: List<Contribution>, cfg: EngineConfig = EngineConfig.DEFAULT): PointsSummary {
        // once per spot per rider: keep the earliest report per hazard
        val perSpot = contribs.groupBy { it.hazardId }.values.map { l -> l.minBy { it.timeMs } }
        val confirmed = perSpot.filter { it.status == ContributionStatus.CONFIRMED }
        val wrong = perSpot.count { it.status == ContributionStatus.WRONG }
        val pending = perSpot.count { it.status == ContributionStatus.PENDING }
        val t = trust(wrong, cfg)
        val each = (cfg.pointsPerConfirmedReport * t).roundToInt()
        val points = confirmed.groupBy { it.epochDay }.values.sumOf { day -> minOf(day.size * each, cfg.dailyPointsCap) }
        val verified = confirmed.size >= cfg.verifiedMinConfirmed && t >= cfg.verifiedMinTrust
        return PointsSummary(points, confirmed.size, wrong, pending, t, verified)
    }

    /**
     * Status of a manual report: confirmed when OTHER riders' votes make the spot Risky, or (for potholes /
     * broken road) when the jolt rule marks it broken; wrong when other riders' votes make it Low risk.
     */
    fun reportStatus(type: HazardType, othersVotes: VoteSummary, broken: BrokenRoadDecision?): ContributionStatus = when {
        othersVotes.label == VoteLabel.RISKY -> ContributionStatus.CONFIRMED
        (type == HazardType.POTHOLE || type == HazardType.BROKEN_ROAD) && broken?.broken == true -> ContributionStatus.CONFIRMED
        othersVotes.label == VoteLabel.LOW_RISK -> ContributionStatus.WRONG
        else -> ContributionStatus.PENDING
    }
}
