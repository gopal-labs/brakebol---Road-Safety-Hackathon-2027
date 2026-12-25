package com.brakebol.app.data.repository

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.brakebol.app.data.local.ContributionDao
import com.brakebol.app.data.local.HazardDao
import com.brakebol.app.data.local.SpotAlertDao
import com.brakebol.app.data.local.SpotAlertEntity
import com.brakebol.app.data.prefs.SettingsRepository
import com.brakebol.app.data.remote.dto.ServerSpotDto
import com.brakebol.engine.AlertChangeKind
import com.brakebol.engine.AlertChangePolicy
import com.brakebol.engine.BrokenRoadRule
import com.brakebol.engine.Grade
import com.brakebol.engine.HazardSource
import com.brakebol.engine.HazardType
import com.brakebol.engine.ReportCard
import com.brakebol.engine.SensorPass
import com.brakebol.engine.SpotAlertSettings
import com.brakebol.engine.SpotInfo
import com.brakebol.engine.SpotPass
import com.brakebol.engine.SpotReport
import com.brakebol.engine.Vote
import com.brakebol.engine.VoteLabeler
import com.brakebol.engine.VoteReason
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** One row of the Report tab, from this phone's data or from the server (all riders). */
data class SpotRow(
    val hazardId: String,
    val name: String,
    val type: HazardType,
    val sourceLabel: String,
    val safeSpeedKmh: Double,
    val passes: Int,
    val alertedPasses: Int,
    val avgApproachKmh: Double?,
    val safeShare: Double?,
    val votesYes: Int,
    val votesNo: Int,
    val voteLabel: String,
    val grade: Grade,
    val advice: String,
    val baselineNote: String,
    val simulatedPasses: Int,
    // ---- 2.1 ----
    val voteRiders: Int = 0,
    val baselinePasses: Int = 0,
    val baselineShare: Double? = null,
    val changed: Boolean = false,
    val changeKind: AlertChangeKind? = null,
    val changedAtMs: Long? = null,
    val beforeChangeAlerted: Int = alertedPasses,
    val beforeChangeShare: Double? = safeShare,
    val afterChangeAlerted: Int = 0,
    val afterChangeShare: Double? = null,
    val brokenRoad: Boolean? = null,
    val brokenRiders: Int = 0,
    /** True when the row's timeline (publish / change) is the SIMULATED one. */
    val simulatedTimeline: Boolean = false,
    /** The spec ladder allows an alert change now (grade = Change the alert, never changed). Phone scope only. */
    val canChange: Boolean = false,
)

/**
 * Warning Report Card. "This phone" is computed on the device with the engine's own rules from the passes and
 * votes stored in Room (including SIMULATED riders when the toggle is on); "All riders" comes from the server
 * (which applies the same rules to everyone's data).
 */
@Singleton
class ReportCardRepository @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val contributions: ContributionDao,
    private val hazards: HazardDao,
    private val spotAlerts: SpotAlertDao,
    private val settings: SettingsRepository,
    private val sync: SyncRepository,
) {
    /**
     * Real rows use the real per-spot timeline. With simulated data included, a spot that has a SIMULATED timeline
     * (simulated publish / change times) is graded on it, so the simulated baseline and alert change show up.
     */
    fun local(includeSimulated: Boolean): Flow<List<Pair<SpotReport, Boolean>>> =
        combine(contributions.passesFlow(), contributions.votesFlow(), spotAlerts.observeAll()) { passes, votes, alerts ->
            val device = settings.deviceId()
            val ps = if (includeSimulated) passes else passes.filter { !it.simulated }
            val vs = if (includeSimulated) votes else votes.filter { !it.simulated }
            val ids = (ps.map { it.hazardId } + vs.map { it.hazardId }).distinct()
            val info = if (ids.isEmpty()) emptyMap() else ids.chunked(500).flatMap { hazards.byIds(it) }.associateBy { it.id }
            val real = alerts.filter { !it.simulated }.associateBy { it.hazardId }
            val sim = alerts.filter { it.simulated }.associateBy { it.hazardId }
            val now = System.currentTimeMillis()
            ids.mapNotNull { id ->
                val h = info[id] ?: return@mapNotNull null
                val mine = ps.filter { it.hazardId == id }
                val useSim = includeSimulated && sim[id] != null && mine.any { it.simulated }
                val row = if (useSim) sim[id] else real[id]
                val spot = SpotInfo(id, h.name.ifBlank { HazardType.fromKey(h.type).english }, HazardType.fromKey(h.type),
                    h.safeSpeedKmh, row?.publishedMs ?: h.publishedMs, row?.changedMs ?: h.alertChangedMs,
                    AlertChangeKind.fromKey(row?.changeKind))
                val sp = mine.map {
                    SpotPass(it.riderId ?: device, it.timeMs, it.approachKmh, it.spotKmh, it.safeKmh, it.alerted, it.simulated)
                }
                val v = vs.filter { it.hazardId == id }.map { Vote(it.riderId ?: device, it.risky, it.timeMs, VoteReason.fromKey(it.reason)) }
                val broken = BrokenRoadRule.evaluate(mine.map { SensorPass(it.riderId ?: device, it.jolted, it.timeMs) }, false)
                ReportCard.grade(spot, sp, VoteLabeler.summarize(v, now), brokenRoad = broken) to useSim
            }.sortedWith(compareByDescending<Pair<SpotReport, Boolean>> { it.first.passes }.thenBy { it.first.spot.name })
        }.flowOn(Dispatchers.Default)

    suspend fun sourceLabels(ids: List<String>): Map<String, String> =
        if (ids.isEmpty()) emptyMap() else ids.chunked(500).flatMap { hazards.byIds(it) }.associate { it.id to HazardSource.fromKey(it.source).english }

    fun SpotReport.toRow(sourceLabel: String, simulatedTimeline: Boolean) = SpotRow(
        spot.hazardId, spot.name, spot.type, sourceLabel, spot.safeSpeedKmh, passes, alertedPasses, avgApproachKmh, safeShare,
        votes.yes, votes.no, votes.label.english, grade, advice, baselineNote, simulatedPasses,
        voteRiders = votes.riders, baselinePasses = baselinePasses, baselineShare = baselineSafeShare,
        changed = changed, changeKind = spot.changeKind, changedAtMs = spot.alertChangedAtMs,
        beforeChangeAlerted = beforeChangeAlerted, beforeChangeShare = beforeChangeShare,
        afterChangeAlerted = afterChangeAlerted, afterChangeShare = afterChangeShare,
        brokenRoad = brokenRoad?.broken, brokenRiders = brokenRoad?.joltRiders ?: 0,
        simulatedTimeline = simulatedTimeline, canChange = AlertChangePolicy.canChange(this),
    )

    /**
     * Applies the report card's *Change the alert* step to one spot: earlier timing or new wording, recorded with the
     * current time so later passes are graded as "after change". [simulated] picks the SIMULATED timeline (changes
     * the alerts of simulated rides only) or the real one (changes this phone's real alerts for that spot).
     */
    suspend fun applyChange(hazardId: String, kind: AlertChangeKind, simulated: Boolean): Result<SpotAlertEntity> = runCatching {
        val cur = spotAlerts.get(hazardId, simulated) ?: SpotAlertEntity(hazardId, simulated, hazards.hazard(hazardId)?.publishedMs)
        val next = AlertChangePolicy.apply(kind, SpotAlertSettings(cur.publishedMs, cur.changedMs, AlertChangeKind.fromKey(cur.changeKind),
            cur.distanceMultiplier, cur.wordingVariant), System.currentTimeMillis())
        val e = cur.copy(changedMs = next.changedAtMs, changeKind = next.changeKind?.key, distanceMultiplier = next.distanceMultiplier,
            wordingVariant = next.wordingVariant)
        spotAlerts.upsert(e)
        e
    }

    suspend fun server(includeSimulated: Boolean): Result<List<SpotRow>> = sync.serverReportCard(includeSimulated).map { dto ->
        dto.spots.map { it.toRow() }.sortedByDescending { it.passes }
    }

    private fun ServerSpotDto.toRow() = SpotRow(
        hazardId, name.ifBlank { HazardType.fromKey(type).english }, HazardType.fromKey(type), sourceLabel.ifBlank { source },
        safeSpeedKmh, passes, alertedPasses, avgApproachKmh, shareAtSafeSpeed, votesYes, votesNo, label,
        Grade.entries.firstOrNull { it.key == grade } ?: Grade.NOT_ENOUGH_DATA, advice, baselineNote, 0,
    )

    /** Writes the rows as CSV into cache/exports and returns a shareable content:// URI. */
    suspend fun exportCsv(rows: List<SpotRow>, scope: String): Uri = withContext(Dispatchers.IO) {
        fun cell(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
        fun num(x: Double?) = x?.let { String.format(Locale.US, "%.1f", it) } ?: ""
        fun share(x: Double?) = ReportCard.share2(x)
        val sb = StringBuilder()
        sb.append("# BrakeBol Warning Report Card – $scope – exported ")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())).append('\n')
        sb.append("# Rows with simulated_passes > 0 or timeline = simulated contain SIMULATED data (not measurements).\n")
        sb.append(ReportCard.CSV_HEADER.filter { it != "avg_spot_kmh" }.plus(listOf("source", "timeline")).joinToString(",")).append('\n')
        for (r in rows) {
            sb.append(listOf(r.hazardId, r.name, r.type.key, num(r.safeSpeedKmh), r.passes.toString(), r.alertedPasses.toString(),
                num(r.avgApproachKmh), share(r.safeShare), r.votesYes.toString(), r.votesNo.toString(), r.voteLabel,
                r.grade.english, r.advice, r.baselinePasses.toString(), share(r.baselineShare), r.baselineNote,
                r.simulatedPasses.toString(), r.voteRiders.toString(), if (r.changed) "yes" else "no", r.changeKind?.key ?: "",
                r.beforeChangeAlerted.toString(), share(r.beforeChangeShare), if (r.changed) r.afterChangeAlerted.toString() else "",
                share(r.afterChangeShare), r.brokenRoad?.let { if (it) "yes" else "no" } ?: "", if (r.brokenRoad != null) r.brokenRiders.toString() else "",
                r.sourceLabel, if (r.simulatedTimeline) "simulated" else "real",
            ).joinToString(",") { cell(it) }).append('\n')
        }
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val f = File(dir, "brakebol_report_card.csv")
        f.writeText(sb.toString())
        FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    }
}
