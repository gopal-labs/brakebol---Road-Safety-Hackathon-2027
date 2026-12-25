package com.brakebol.engine

import java.util.Locale

enum class Grade(val key: String, val english: String) {
    NOT_ENOUGH_DATA("not_enough_data", "Not enough data"),
    WARNING_WORKS("warning_works", "Warning works"),
    CHANGE_ALERT("change_alert", "Change the alert"),
    FIX_ROAD("fix_road", "Fix the road"),
}

data class SpotInfo(
    val hazardId: String,
    val name: String,
    val type: HazardType,
    val safeSpeedKmh: Double,
    /** When the spot was published (alerts started). Passes before this are the baseline. Null = unknown. */
    val publishedAtMs: Long?,
    /** When the alert was changed (earlier timing / new wording). Null = never changed. */
    val alertChangedAtMs: Long? = null,
    /** What was changed (null = never changed). */
    val changeKind: AlertChangeKind? = null,
)

/** The two ways the report card's *Change the alert* step can change a spot's warning (spec: "earlier timing or new wording"). */
enum class AlertChangeKind(val key: String, val english: String) {
    EARLIER_TIMING("earlier_timing", "Earlier timing"),
    NEW_WORDING("new_wording", "New wording");

    companion object { fun fromKey(k: String?): AlertChangeKind? = entries.firstOrNull { it.key == k } }
}

/** Per-spot alert settings kept by the app (published time, change time, earlier-timing multiplier, wording). */
data class SpotAlertSettings(
    val publishedAtMs: Long? = null,
    val changedAtMs: Long? = null,
    val changeKind: AlertChangeKind? = null,
    val distanceMultiplier: Double = 1.0,
    val wordingVariant: Int = 0,
)

/**
 * The spec's ladder: Not enough data → Warning works / Change the alert → (after ONE change) Warning works / Fix the road.
 * A change is offered only while the grade is *Change the alert*; it is recorded with its time so later passes are
 * evaluated as "after change". Earlier timing multiplies this spot's warning distance by [EARLIER_MULTIPLIER]
 * (only ever earlier); new wording switches to [Messages.forHazard] variant 1 (the spec sentence stays inside it).
 */
object AlertChangePolicy {
    const val EARLIER_MULTIPLIER = 1.5

    fun canChange(r: SpotReport): Boolean = r.grade == Grade.CHANGE_ALERT && r.spot.alertChangedAtMs == null

    fun apply(kind: AlertChangeKind, current: SpotAlertSettings, nowMs: Long): SpotAlertSettings {
        require(current.changedAtMs == null) { "the alert of this spot was already changed" }
        return when (kind) {
            AlertChangeKind.EARLIER_TIMING -> current.copy(changedAtMs = nowMs, changeKind = kind,
                distanceMultiplier = maxOf(1.0, current.distanceMultiplier) * EARLIER_MULTIPLIER)
            AlertChangeKind.NEW_WORDING -> current.copy(changedAtMs = nowMs, changeKind = kind, wordingVariant = 1)
        }
    }
}

data class SpotPass(
    val deviceId: String,
    val timeMs: Long,
    val approachSpeedKmh: Double?,
    val spotSpeedKmh: Double,
    val safeSpeedKmh: Double,
    val alerted: Boolean,
    val simulated: Boolean = false,
) {
    val success: Boolean get() = spotSpeedKmh <= safeSpeedKmh
}

data class SpotReport(
    val spot: SpotInfo,
    val passes: Int,
    val alertedPasses: Int,
    val avgApproachKmh: Double?,
    val avgSpotKmh: Double?,
    /** Share of alerted passes at or below the safe speed. */
    val safeShare: Double?,
    val votes: VoteSummary,
    val grade: Grade,
    val advice: String,
    val baselinePasses: Int,
    val baselineSafeShare: Double?,
    val baselineNote: String,
    val simulatedPasses: Int,
    /** Alerted passes (and share at safe speed) before the alert change – or all, when never changed. */
    val beforeChangeAlerted: Int = alertedPasses,
    val beforeChangeShare: Double? = safeShare,
    /** Alerted passes after the alert change (0 / null when never changed). */
    val afterChangeAlerted: Int = 0,
    val afterChangeShare: Double? = null,
    /** Broken-road rule over this spot's passes (null when not evaluated). */
    val brokenRoad: BrokenRoadDecision? = null,
) {
    val changed: Boolean get() = spot.alertChangedAtMs != null
}

object ReportCard {
    fun grade(
        spot: SpotInfo, passes: List<SpotPass>, votes: VoteSummary, cfg: EngineConfig = EngineConfig.DEFAULT,
        brokenRoad: BrokenRoadDecision? = null,
    ): SpotReport {
        val pub = spot.publishedAtMs
        val baseline = if (pub == null) emptyList() else passes.filter { it.timeMs < pub }
        val live = if (pub == null) passes else passes.filter { it.timeMs >= pub }
        val alerted = live.filter { it.alerted }
        fun share(l: List<SpotPass>) = if (l.isEmpty()) null else l.count { it.success }.toDouble() / l.size

        val changed = spot.alertChangedAtMs
        val beforeChange = if (changed == null) alerted else alerted.filter { it.timeMs < changed }
        val afterChange = if (changed == null) emptyList() else alerted.filter { it.timeMs >= changed }
        val what = spot.changeKind?.english?.lowercase() ?: "change"
        val (grade, advice) = if (changed == null) {
            val s = share(alerted)
            when {
                alerted.size < cfg.minAlertedPasses ->
                    Grade.NOT_ENOUGH_DATA to "Need ${cfg.minAlertedPasses} alerted passes, have ${alerted.size}."
                s!! >= cfg.successShare -> Grade.WARNING_WORKS to "Most riders slow to the safe speed after the alert."
                else -> Grade.CHANGE_ALERT to "Try earlier timing or new wording."
            }
        } else {
            val after = alerted.filter { it.timeMs >= changed }
            val s = share(after)
            when {
                after.size < cfg.minAlertedPasses ->
                    Grade.NOT_ENOUGH_DATA to "Alert changed ($what); need ${cfg.minAlertedPasses} alerted passes after the change, have ${after.size}."
                s!! >= cfg.successShare -> Grade.WARNING_WORKS to "The changed alert ($what) works: ${pct(s)} at safe speed after the change."
                else -> Grade.FIX_ROAD to "Still ${pct(s)} (below ${(cfg.successShare * 100).toInt()}%) after the $what – the road itself needs fixing."
            }
        }
        val bShare = share(baseline)
        val baselineNote = when {
            pub == null -> "No baseline: publish date unknown."
            baseline.isEmpty() -> "No baseline: no passes were recorded before this spot was published."
            else -> "Baseline before publishing: ${pct(bShare)} at safe speed over ${baseline.size} passes."
        }
        return SpotReport(
            spot = spot,
            passes = live.size,
            alertedPasses = alerted.size,
            avgApproachKmh = live.mapNotNull { it.approachSpeedKmh }.takeIf { it.isNotEmpty() }?.average(),
            avgSpotKmh = live.map { it.spotSpeedKmh }.takeIf { it.isNotEmpty() }?.average(),
            safeShare = share(alerted),
            votes = votes,
            grade = grade,
            advice = advice,
            baselinePasses = baseline.size,
            baselineSafeShare = bShare,
            baselineNote = baselineNote,
            simulatedPasses = passes.count { it.simulated },
            beforeChangeAlerted = beforeChange.size,
            beforeChangeShare = share(beforeChange),
            afterChangeAlerted = afterChange.size,
            afterChangeShare = share(afterChange),
            brokenRoad = brokenRoad,
        )
    }

    fun pct(x: Double?): String = if (x == null) "–" else "${Math.round(x * 100)}%"

    private fun num(x: Double?): String = if (x == null) "" else String.format(Locale.US, "%.1f", x)

    private fun csvCell(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    val CSV_HEADER = listOf(
        "hazard_id", "name", "type", "safe_speed_kmh", "passes", "alerted_passes", "avg_approach_kmh",
        "avg_spot_kmh", "share_at_safe_speed", "votes_yes", "votes_no", "vote_label", "grade", "advice",
        "baseline_passes", "baseline_share_at_safe_speed", "baseline_note", "simulated_passes",
        "vote_riders", "alert_changed", "change_kind", "before_change_alerted", "before_change_share_at_safe_speed",
        "after_change_alerted", "after_change_share_at_safe_speed", "broken_road", "broken_road_jolt_riders",
    )

    fun share2(x: Double?): String = x?.let { String.format(Locale.US, "%.2f", it) } ?: ""

    fun toCsv(reports: List<SpotReport>): String {
        val sb = StringBuilder(CSV_HEADER.joinToString(",")).append('\n')
        for (r in reports) {
            val row = listOf(
                r.spot.hazardId, r.spot.name, r.spot.type.key, num(r.spot.safeSpeedKmh), r.passes.toString(),
                r.alertedPasses.toString(), num(r.avgApproachKmh), num(r.avgSpotKmh),
                r.safeShare?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                r.votes.yes.toString(), r.votes.no.toString(), r.votes.label.key, r.grade.english, r.advice,
                r.baselinePasses.toString(), r.baselineSafeShare?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                r.baselineNote, r.simulatedPasses.toString(),
                r.votes.riders.toString(), if (r.changed) "yes" else "no", r.spot.changeKind?.key ?: "",
                r.beforeChangeAlerted.toString(), share2(r.beforeChangeShare),
                if (r.changed) r.afterChangeAlerted.toString() else "", share2(r.afterChangeShare),
                r.brokenRoad?.let { if (it.broken) "yes" else "no" } ?: "", r.brokenRoad?.joltRiders?.toString() ?: "",
            )
            sb.append(row.joinToString(",") { csvCell(it) }).append('\n')
        }
        return sb.toString()
    }
}
