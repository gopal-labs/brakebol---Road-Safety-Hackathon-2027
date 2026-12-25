package com.brakebol.app.data.repository

import com.brakebol.app.data.local.ContributionDao
import com.brakebol.app.data.local.HazardDao
import com.brakebol.app.data.local.HazardEntity
import com.brakebol.app.data.local.HazardStatusEntity
import com.brakebol.app.data.prefs.SettingsRepository
import com.brakebol.app.data.remote.BrakeBolApi
import com.brakebol.app.data.remote.dto.HealthDto
import com.brakebol.app.data.remote.dto.JoltDto
import com.brakebol.app.data.remote.dto.OsmHazardDto
import com.brakebol.app.data.remote.dto.PassDto
import com.brakebol.app.data.remote.dto.PointsDto
import com.brakebol.app.data.remote.dto.ReportCardDto
import com.brakebol.app.data.remote.dto.ReportDto
import com.brakebol.app.data.remote.dto.UploadDto
import com.brakebol.app.data.remote.dto.VoteDto
import com.brakebol.app.domain.SyncStatus
import com.brakebol.engine.HazardSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline-first sync with the rider's own BrakeBol server: batched, idempotent uploads (a batch ID + a client ID
 * per item, so a retry never double counts), then a download of community / sensor hazards, vote labels and points.
 * Uploads only data near hazards (passes, votes, jolts, reports) – never full routes. No server set = no network use.
 */
@Singleton
class SyncRepository @Inject constructor(
    private val api: BrakeBolApi,
    private val settings: SettingsRepository,
    private val contributions: ContributionDao,
    private val hazards: HazardDao,
    private val json: Json,
) {
    private val mutex = Mutex()

    val status: Flow<SyncStatus?> = settings.syncStatus
    val pendingUploads: Flow<Int> = contributions.pendingUploads()
    val points: Flow<PointsDto?> = settings.pointsJson.map { j ->
        j?.let { runCatching { json.decodeFromString(PointsDto.serializer(), it) }.getOrNull() }
    }

    private fun url(base: String, path: String) = base.trimEnd('/') + path

    suspend fun test(base: String): Result<HealthDto> = runCatching {
        require(base.startsWith("http://") || base.startsWith("https://")) { "URL must start with http:// or https://" }
        api.health(url(base, "/health")).also { require(it.ok) { "Server answered but is not healthy" } }
    }

    sealed interface Outcome {
        data object NoServer : Outcome
        data class Done(val uploaded: Int, val hazards: Int) : Outcome
        data class Failed(val message: String, val retryable: Boolean) : Outcome
    }

    suspend fun syncNow(): Outcome = mutex.withLock {
        val base = settings.current().backendUrl
        if (base.isBlank()) return@withLock Outcome.NoServer
        val device = settings.deviceId()
        try {
            var uploaded = 0
            repeat(10) { // up to 10 batches of ≤300 items per kind
                val passes = contributions.unsyncedPasses()
                val votes = contributions.unsyncedVotes()
                val jolts = contributions.unsyncedJolts()
                val reports = contributions.unsyncedReports()
                if (passes.isEmpty() && votes.isEmpty() && jolts.isEmpty() && reports.isEmpty()) return@repeat
                // OSM hazards are registered on the server the first time a rider passes/votes on them.
                val ids = (passes.map { it.hazardId } + votes.map { it.hazardId } + jolts.mapNotNull { it.hazardId }).distinct()
                val osm = if (ids.isEmpty()) emptyList() else hazards.byIds(ids).filter { it.source == HazardSource.OSM.key }.map {
                    OsmHazardDto(it.id, it.name, it.lat, it.lon, it.headingDeg, it.type, it.safeSpeedKmh, it.knownDangerous)
                }
                val body = UploadDto(
                    deviceId = device, batchId = UUID.randomUUID().toString(), hazards = osm,
                    passes = passes.map { PassDto(it.clientId, it.hazardId, it.timeMs, it.approachKmh, it.spotKmh, it.safeKmh,
                        it.alerted, it.alertLevel, it.rain, it.fog, it.jolted, it.simulated) },
                    votes = votes.map { VoteDto(it.clientId, it.hazardId, it.risky, it.reason, it.timeMs, it.simulated) },
                    jolts = jolts.map { JoltDto(it.clientId, it.lat, it.lon, it.timeMs, it.speedKmh, it.magnitude, it.hazardId, it.simulated) },
                    reports = reports.map { ReportDto(it.clientId, it.hazardId, it.lat, it.lon, it.type, it.timeMs, it.simulated) },
                )
                api.upload(url(base, "/v1/upload"), body)
                contributions.markPassesSynced(passes.map { it.clientId })
                contributions.markVotesSynced(votes.map { it.clientId })
                contributions.markJoltsSynced(jolts.map { it.clientId })
                contributions.markReportsSynced(reports.map { it.clientId })
                uploaded += passes.size + votes.size + jolts.size + reports.size
            }
            val got = downloadHazards(base)
            val pts = api.points(url(base, "/v1/points/$device"))
            settings.setPointsJson(json.encodeToString(pts))
            pts.contributions.forEach { contributions.setReportStatus(it.hazardId, it.status) }
            settings.setSyncStatus(SyncStatus(System.currentTimeMillis(), true, "Uploaded $uploaded · $got server spots"))
            Outcome.Done(uploaded, got)
        } catch (e: Exception) {
            val msg = when (e) {
                is HttpException -> "Server error ${e.code()}"
                else -> e.message ?: e.javaClass.simpleName
            }
            Timber.w(e, "sync failed")
            settings.setSyncStatus(SyncStatus(System.currentTimeMillis(), false, msg))
            Outcome.Failed(msg, retryable = !(e is HttpException && e.code() in 400..499 && e.code() != 429))
        }
    }

    /** Community / sensor / official spots and vote labels around the rider's last area (~10 km). */
    private suspend fun downloadHazards(base: String): Int {
        val (lat, lon) = settings.lastArea.first() ?: return 0
        val b = boxAround(lat, lon, 10_000.0)
        val res = api.hazards(url(base, "/v1/hazards"), b[0], b[1], b[2], b[3])
        val now = System.currentTimeMillis()
        val nonOsm = res.hazards.filter { it.source != HazardSource.OSM.key }.map {
            HazardEntity(it.id, it.name, it.lat, it.lon, it.headingDeg, it.type, it.safeSpeedKmh, it.source, it.knownDangerous,
                publishedMs = it.publishedMs, updatedMs = now)
        }
        hazards.upsert(nonOsm)
        hazards.upsertStatus(res.hazards.map { HazardStatusEntity(it.id, it.label, it.votesYes, it.votesNo, it.riders, it.broken, now) })
        return res.hazards.size
    }

    suspend fun serverReportCard(includeSimulated: Boolean): Result<ReportCardDto> = runCatching {
        val base = settings.current().backendUrl
        require(base.isNotBlank()) { "No server set" }
        api.reportCard(url(base, "/v1/report-card"), includeSimulated)
    }
}
