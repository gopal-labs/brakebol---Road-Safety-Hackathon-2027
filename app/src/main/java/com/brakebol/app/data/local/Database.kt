package com.brakebol.app.data.local

import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * A hazard from any source: OpenStreetMap (cached per area tile), the BrakeBol server (community / sensor /
 * official), this phone's own reports, or the fallback demo set (simulated rides only).
 */
@Entity(tableName = "hazards", indices = [Index("tileKey"), Index("lat", "lon"), Index("source")])
data class HazardEntity(
    @PrimaryKey val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val headingDeg: Double?,
    val type: String,
    val safeSpeedKmh: Double,
    val source: String,
    val knownDangerous: Boolean,
    /** CSV of zones ("school,market"); null = unknown. */
    val zones: String? = null,
    /** OSM area tile this hazard was cached with (null for non-OSM hazards). */
    val tileKey: String? = null,
    val publishedMs: Long? = null,
    val alertChangedMs: Long? = null,
    val localOnly: Boolean = false,
    val updatedMs: Long = System.currentTimeMillis(),
)

/** Server-side status of a spot (votes, label, broken flag). Kept apart so OSM refreshes never wipe it. */
@Entity(tableName = "hazard_status")
data class HazardStatusEntity(
    @PrimaryKey val hazardId: String,
    val label: String = "unverified",
    val votesYes: Int = 0,
    val votesNo: Int = 0,
    val riders: Int = 0,
    val broken: Boolean = false,
    val updatedMs: Long = System.currentTimeMillis(),
)

data class HazardWithStatus(
    val id: String, val name: String, val lat: Double, val lon: Double, val headingDeg: Double?, val type: String,
    val safeSpeedKmh: Double, val source: String, val knownDangerous: Boolean, val zones: String?, val tileKey: String?,
    val publishedMs: Long?, val alertChangedMs: Long?, val localOnly: Boolean,
    val label: String?, val votesYes: Int?, val votesNo: Int?, val riders: Int?, val broken: Boolean?,
)

/** One cached OpenStreetMap area tile. [roads] = compact road geometry used to build demo routes offline. */
@Entity(tableName = "osm_tiles")
data class OsmTileEntity(
    @PrimaryKey val key: String,
    val fetchedMs: Long,
    val hazardCount: Int,
    val roads: String,
    val osmBase: String?,
)

@Entity(tableName = "rides")
data class RideEntity(
    @PrimaryKey val id: String,
    val startMs: Long,
    val endMs: Long? = null,
    val simulated: Boolean,
    val distanceM: Double = 0.0,
    val alerts: Int = 0,
    val maxSpeedKmh: Double = 0.0,
    val votingDone: Boolean = false,
)

@Entity(tableName = "passes", indices = [Index("hazardId"), Index("rideId")])
data class PassEntity(
    @PrimaryKey val clientId: String,
    val rideId: String,
    val hazardId: String,
    val timeMs: Long,
    val approachKmh: Double?,
    val spotKmh: Double,
    val safeKmh: Double,
    val alerted: Boolean,
    val alertLevel: String?,
    val rain: Boolean,
    val fog: Boolean,
    val jolted: Boolean,
    val simulated: Boolean,
    val synced: Boolean = false,
    /** SIMULATED multi-rider runs: the simulated rider ("sim-rider-…"); null = this phone's rider. Never uploaded. */
    val riderId: String? = null,
    /** Approach profile "metres:km/h;…" (positive before the spot, negative after). */
    val profile: String? = null,
    /** Distance to the spot when the alert played. */
    val alertAtM: Double? = null,
    @ColumnInfo(defaultValue = "0") val wordingVariant: Int = 0,
    @ColumnInfo(defaultValue = "1.0") val spotMultiplier: Double = 1.0,
    /** False only for SIMULATED baseline passes over a not-yet-published spot. */
    @ColumnInfo(defaultValue = "1") val published: Boolean = true,
)

@Entity(tableName = "votes", indices = [Index("hazardId")])
data class VoteEntity(
    @PrimaryKey val clientId: String,
    val rideId: String?,
    val hazardId: String,
    val risky: Boolean,
    val reason: String?,
    val timeMs: Long,
    val simulated: Boolean,
    val synced: Boolean = false,
    val riderId: String? = null,
)

@Entity(tableName = "jolts")
data class JoltEntity(
    @PrimaryKey val clientId: String,
    val lat: Double,
    val lon: Double,
    val timeMs: Long,
    val speedKmh: Double,
    val magnitude: Double,
    val hazardId: String?,
    val simulated: Boolean,
    val synced: Boolean = false,
    val riderId: String? = null,
)

/**
 * Per-spot alert settings for the Warning Report Card ladder, kept apart from [HazardEntity] so OSM refreshes never
 * wipe them. One row for real rides (simulated = false) and one for SIMULATED runs (simulated = true), so a
 * simulated experiment never changes the alerts of real rides.
 */
@Entity(tableName = "spot_alerts", primaryKeys = ["hazardId", "simulated"])
data class SpotAlertEntity(
    val hazardId: String,
    val simulated: Boolean,
    /** When the spot started being alerted (published). Passes before this are the baseline. */
    val publishedMs: Long?,
    val changedMs: Long? = null,
    /** earlier_timing / new_wording */
    val changeKind: String? = null,
    val distanceMultiplier: Double = 1.0,
    val wordingVariant: Int = 0,
)

@Entity(tableName = "reports")
data class ReportEntity(
    @PrimaryKey val clientId: String,
    val hazardId: String,
    val lat: Double,
    val lon: Double,
    val type: String,
    val timeMs: Long,
    val simulated: Boolean,
    val synced: Boolean = false,
    /** pending / confirmed / wrong – updated from the server. */
    val status: String = "pending",
)

private const val HAZARD_JOIN = """
    SELECT h.id, h.name, h.lat, h.lon, h.headingDeg, h.type, h.safeSpeedKmh, h.source, h.knownDangerous, h.zones,
           h.tileKey, h.publishedMs, h.alertChangedMs, h.localOnly,
           s.label AS label, s.votesYes AS votesYes, s.votesNo AS votesNo, s.riders AS riders, s.broken AS broken
    FROM hazards h LEFT JOIN hazard_status s ON s.hazardId = h.id"""

@Dao
interface HazardDao {
    @Query("$HAZARD_JOIN WHERE h.lat BETWEEN :s AND :n AND h.lon BETWEEN :w AND :e AND h.source != 'sample_demo'")
    fun observeIn(s: Double, w: Double, n: Double, e: Double): Flow<List<HazardWithStatus>>

    @Query("$HAZARD_JOIN WHERE h.lat BETWEEN :s AND :n AND h.lon BETWEEN :w AND :e AND (:includeDemo OR h.source != 'sample_demo')")
    suspend fun inBox(s: Double, w: Double, n: Double, e: Double, includeDemo: Boolean): List<HazardWithStatus>

    @Query("$HAZARD_JOIN WHERE h.id IN (:ids)")
    suspend fun byIds(ids: List<String>): List<HazardWithStatus>

    @Query("$HAZARD_JOIN WHERE h.source = 'sample_demo'")
    suspend fun demoHazards(): List<HazardWithStatus>

    @Query("SELECT * FROM hazards WHERE id = :id") suspend fun hazard(id: String): HazardEntity?
    @Query("SELECT COUNT(*) FROM hazards WHERE source = 'openstreetmap'") fun osmCount(): Flow<Int>
    @Upsert suspend fun upsert(list: List<HazardEntity>)
    @Upsert suspend fun upsertStatus(list: List<HazardStatusEntity>)
    @Query("DELETE FROM hazards WHERE source = 'openstreetmap' AND tileKey IN (:tiles)") suspend fun deleteOsmInTiles(tiles: List<String>)
    @Query("DELETE FROM hazards WHERE source = 'openstreetmap'") suspend fun deleteAllOsm()

    @Transaction
    suspend fun replaceOsmTiles(tiles: List<String>, hazards: List<HazardEntity>) {
        deleteOsmInTiles(tiles); upsert(hazards)
    }
}

@Dao
interface OsmTileDao {
    @Query("SELECT * FROM osm_tiles WHERE `key` IN (:keys)") suspend fun tiles(keys: List<String>): List<OsmTileEntity>
    @Upsert suspend fun upsert(list: List<OsmTileEntity>)
    @Query("SELECT COUNT(*) FROM osm_tiles") fun count(): Flow<Int>
    @Query("SELECT MAX(fetchedMs) FROM osm_tiles") fun lastFetch(): Flow<Long?>
    @Query("DELETE FROM osm_tiles") suspend fun clear()
}

@Dao
interface RideDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(r: RideEntity)
    @Query("SELECT * FROM rides WHERE id = :id") suspend fun ride(id: String): RideEntity?
    @Query("SELECT * FROM rides WHERE endMs IS NOT NULL AND id NOT LIKE 'simbatch-%' ORDER BY startMs DESC LIMIT 1") fun lastRide(): Flow<RideEntity?>
    @Query("SELECT * FROM rides WHERE endMs IS NOT NULL AND votingDone = 0 AND id NOT LIKE 'simbatch-%' ORDER BY startMs DESC LIMIT 1") fun pendingVoteRide(): Flow<RideEntity?>
    @Query("DELETE FROM rides WHERE id LIKE 'simbatch-%'") suspend fun deleteSimBatches()
    @Query("UPDATE rides SET votingDone = 1 WHERE id = :id") suspend fun markVoted(id: String)
    @Query("SELECT COUNT(*) FROM rides WHERE endMs IS NOT NULL AND simulated = 0") fun realRideCount(): Flow<Int>
    @Query("SELECT COALESCE(SUM(distanceM), 0) FROM rides WHERE endMs IS NOT NULL AND simulated = 0") fun realDistance(): Flow<Double>
}

@Dao
interface ContributionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertPass(p: PassEntity)
    @Query("SELECT * FROM passes WHERE rideId = :rideId ORDER BY timeMs") suspend fun passesForRide(rideId: String): List<PassEntity>
    @Query("SELECT COUNT(DISTINCT hazardId) FROM passes WHERE rideId = :rideId") fun spotsInRide(rideId: String): Flow<Int>
    @Query("SELECT * FROM passes") fun passesFlow(): Flow<List<PassEntity>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertPasses(p: List<PassEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertVotes(v: List<VoteEntity>)
    @Query("SELECT * FROM passes WHERE riderId IS NOT NULL ORDER BY timeMs") suspend fun simRiderPasses(): List<PassEntity>
    @Query("DELETE FROM passes WHERE riderId IS NOT NULL") suspend fun deleteSimRiderPasses()
    @Query("DELETE FROM votes WHERE riderId IS NOT NULL") suspend fun deleteSimRiderVotes()
    @Query("SELECT * FROM passes WHERE synced = 0 AND riderId IS NULL LIMIT 300") suspend fun unsyncedPasses(): List<PassEntity>
    @Query("UPDATE passes SET synced = 1 WHERE clientId IN (:ids)") suspend fun markPassesSynced(ids: List<String>)

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertVote(v: VoteEntity)
    @Query("SELECT * FROM votes") fun votesFlow(): Flow<List<VoteEntity>>
    @Query("SELECT * FROM votes WHERE synced = 0 AND riderId IS NULL LIMIT 300") suspend fun unsyncedVotes(): List<VoteEntity>
    @Query("UPDATE votes SET synced = 1 WHERE clientId IN (:ids)") suspend fun markVotesSynced(ids: List<String>)

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertJolt(j: JoltEntity)
    @Query("SELECT * FROM jolts WHERE synced = 0 AND riderId IS NULL LIMIT 300") suspend fun unsyncedJolts(): List<JoltEntity>
    @Query("UPDATE jolts SET synced = 1 WHERE clientId IN (:ids)") suspend fun markJoltsSynced(ids: List<String>)

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertReport(r: ReportEntity)
    @Query("SELECT * FROM reports ORDER BY timeMs DESC") fun reportsFlow(): Flow<List<ReportEntity>>
    @Query("SELECT * FROM reports WHERE synced = 0 LIMIT 300") suspend fun unsyncedReports(): List<ReportEntity>
    @Query("UPDATE reports SET synced = 1 WHERE clientId IN (:ids)") suspend fun markReportsSynced(ids: List<String>)
    @Query("UPDATE reports SET status = :status WHERE hazardId = :hazardId") suspend fun setReportStatus(hazardId: String, status: String)

    @Query("""SELECT (SELECT COUNT(*) FROM passes WHERE synced=0 AND riderId IS NULL) + (SELECT COUNT(*) FROM votes WHERE synced=0 AND riderId IS NULL)
            + (SELECT COUNT(*) FROM jolts WHERE synced=0 AND riderId IS NULL) + (SELECT COUNT(*) FROM reports WHERE synced=0)""")
    fun pendingUploads(): Flow<Int>
}

@Dao
interface SpotAlertDao {
    @Query("SELECT * FROM spot_alerts WHERE simulated = :simulated") suspend fun all(simulated: Boolean): List<SpotAlertEntity>
    @Query("SELECT * FROM spot_alerts") fun observeAll(): Flow<List<SpotAlertEntity>>
    @Query("SELECT * FROM spot_alerts WHERE hazardId = :id AND simulated = :simulated") suspend fun get(id: String, simulated: Boolean): SpotAlertEntity?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertIfAbsent(list: List<SpotAlertEntity>)
    @Upsert suspend fun upsert(e: SpotAlertEntity)
    @Query("DELETE FROM spot_alerts WHERE simulated = 1") suspend fun deleteSimulated()
}

/** v2 (app 2.1.0): spot_alerts table; pass profile / rider / alert-setting columns; simulated rider ids. */
@Database(
    entities = [HazardEntity::class, HazardStatusEntity::class, OsmTileEntity::class, RideEntity::class, PassEntity::class,
        VoteEntity::class, JoltEntity::class, ReportEntity::class, SpotAlertEntity::class],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class BrakeBolDatabase : RoomDatabase() {
    abstract fun hazards(): HazardDao
    abstract fun tiles(): OsmTileDao
    abstract fun rides(): RideDao
    abstract fun contributions(): ContributionDao
    abstract fun spotAlerts(): SpotAlertDao
}
