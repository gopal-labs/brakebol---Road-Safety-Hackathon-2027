package com.brakebol.app.data.repository

import com.brakebol.app.data.local.HazardDao
import com.brakebol.app.data.local.HazardEntity
import com.brakebol.app.data.local.OsmTileDao
import com.brakebol.app.data.local.OsmTileEntity
import com.brakebol.app.data.remote.OverpassApi
import com.brakebol.app.domain.AreaStatus
import com.brakebol.engine.EngineConfig
import com.brakebol.engine.Zone
import com.brakebol.engine.osm.AreaTiles
import com.brakebol.engine.osm.BBox
import com.brakebol.engine.osm.LatLon
import com.brakebol.engine.osm.OsmHazardBuilder
import com.brakebol.engine.osm.OsmWay
import com.brakebol.engine.osm.OverpassParser
import com.brakebol.engine.osm.OverpassQuery
import com.brakebol.engine.osm.OverpassResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import timber.log.Timber
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Compact text form of road geometry stored per tile (demo routes offline, street names while riding).
 * v2 (app 2.1.0) adds name / name:hi / ref after the geometry; tiles saved by 2.0 have no names and no version line,
 * so they are re-downloaded once (see [OsmAreaRepository.ensureArea]).
 */
object RoadCodec {
    const val VERSION_LINE = "#roads-v2"

    private fun clean(s: String?) = s?.replace('|', '/')?.replace('\n', ' ')?.trim() ?: ""

    fun hasNames(text: String) = text.startsWith(VERSION_LINE)

    fun encode(ways: List<OsmWay>, maxChars: Int = 1_500_000): String {
        val sb = StringBuilder(VERSION_LINE)
        for (w in ways) {
            if (w.nodeIds.size != w.geometry.size) continue
            val line = buildString {
                append(w.id).append('|').append(w.highway ?: "road").append('|').append(w.tags["oneway"] ?: "").append('|')
                w.nodeIds.forEachIndexed { i, id ->
                    if (i > 0) append(';')
                    append(id).append(',').append(String.format(Locale.US, "%.6f,%.6f", w.geometry[i].lat, w.geometry[i].lon))
                }
                append('|').append(clean(w.tags["name"])).append('|').append(clean(w.tags["name:hi"])).append('|').append(clean(w.tags["ref"]))
            }
            if (sb.length + line.length + 1 > maxChars) break // CursorWindow safety in very dense areas
            sb.append('\n').append(line)
        }
        return sb.toString()
    }

    fun decode(text: String): List<OsmWay> = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { line ->
        val parts = line.split('|')
        if (parts.size < 4) return@mapNotNull null
        val ids = ArrayList<Long>(); val geom = ArrayList<LatLon>()
        for (p in parts[3].split(';')) {
            val f = p.split(',')
            if (f.size != 3) continue
            ids += f[0].toLongOrNull() ?: continue
            geom += LatLon(f[1].toDouble(), f[2].toDouble())
        }
        val tags = buildMap {
            put("highway", parts[1]); if (parts[2].isNotEmpty()) put("oneway", parts[2])
            parts.getOrNull(4)?.takeIf { it.isNotEmpty() }?.let { put("name", it) }
            parts.getOrNull(5)?.takeIf { it.isNotEmpty() }?.let { put("name:hi", it) }
            parts.getOrNull(6)?.takeIf { it.isNotEmpty() }?.let { put("ref", it) }
        }
        OsmWay(parts[0].toLong(), ids, geom, tags)
    }.toList()
}

/**
 * Real hazards around the rider from OpenStreetMap via the Overpass API, cached in Room per area tile so rides
 * work offline afterwards. Respects the Overpass usage policy: identifying User-Agent, one request at a time,
 * at least [EngineConfig.osmMinRequestGapMs] between requests, back-off after HTTP 429, mirror fallback.
 */
@Singleton
class OsmAreaRepository @Inject constructor(
    private val api: OverpassApi,
    private val tileDao: OsmTileDao,
    private val hazardDao: HazardDao,
) {
    private val cfg = EngineConfig.DEFAULT
    private val mutex = Mutex()
    @Volatile private var lastRequestMs = 0L
    @Volatile private var backoffUntilMs = 0L
    private val _status = MutableStateFlow<AreaStatus>(AreaStatus.Idle)
    val status: StateFlow<AreaStatus> = _status.asStateFlow()

    val endpoints = listOf(
        "https://overpass-api.de/api/interpreter",                 // main public instance
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter", // public mirror
    )

    fun tileCount() = tileDao.count()
    fun lastFetch() = tileDao.lastFetch()

    /** True when every tile within [radiusM] of the point is cached (fresh or stale). */
    suspend fun isCovered(lat: Double, lon: Double, radiusM: Double): Boolean {
        val keys = AreaTiles.around(lat, lon, radiusM, cfg)
        return tileDao.tiles(keys).size == keys.size
    }

    suspend fun ensureArea(lat: Double, lon: Double, radiusM: Double = cfg.osmPrefetchRadiusM, force: Boolean = false): AreaStatus =
        mutex.withLock {
            val keys = AreaTiles.around(lat, lon, radiusM, cfg)
            val cached = tileDao.tiles(keys).associateBy { it.key }
            val now = System.currentTimeMillis()
            // tiles saved by 2.0 carry no street names → refetch them once
            val missing = keys.filter { k -> val t = cached[k]
                t == null || force || now - t.fetchedMs > cfg.osmTileMaxAgeMs || !RoadCodec.hasNames(t.roads) }
            if (missing.isEmpty()) {
                return@withLock AreaStatus.Ready(false, cached.values.sumOf { it.hazardCount }, keys.size).also { _status.value = it }
            }
            val waitMs = maxOf(lastRequestMs + cfg.osmMinRequestGapMs, backoffUntilMs) - now
            if (waitMs > 0) return@withLock AreaStatus.Throttled((waitMs + 999) / 1000).also { _status.value = it }

            _status.value = AreaStatus.Loading
            val box = AreaTiles.union(missing.take(9), cfg)
            val query = OverpassQuery.build(box)
            var lastError = "no answer"
            for (ep in endpoints) {
                lastRequestMs = System.currentTimeMillis()
                try {
                    val text = withContext(Dispatchers.IO) { api.query(ep, query).use { it.string() } }
                    val result = withContext(Dispatchers.Default) { OverpassParser.parse(text) }
                    val n = save(box, result)
                    Timber.i("Overpass %s: %d hazards for %s", ep, n.first, box)
                    return@withLock AreaStatus.Ready(true, n.first, n.second).also { _status.value = it }
                } catch (e: HttpException) {
                    lastError = "Overpass HTTP ${e.code()}"
                    if (e.code() == 429) backoffUntilMs = System.currentTimeMillis() + 120_000
                    Timber.w("Overpass %s failed: %s", ep, lastError)
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                    Timber.w(e, "Overpass %s failed", ep)
                }
            }
            AreaStatus.Failed(lastError, offlineCopy = cached.isNotEmpty()).also { _status.value = it }
        }

    /** Saves hazards + road geometry for every tile inside [box]; returns (hazards, tiles). */
    private suspend fun save(box: BBox, r: OverpassResult): Pair<Int, Int> = withContext(Dispatchers.Default) {
        val tiles = tilesInside(box)
        val built = OsmHazardBuilder.build(r, cfg)
        val now = System.currentTimeMillis()
        val hazards = built.hazards.mapNotNull { h ->
            val key = AreaTiles.key(h.lat, h.lon, cfg)
            if (key !in tiles) null else HazardEntity(
                id = h.id, name = h.name, lat = h.lat, lon = h.lon, headingDeg = h.headingDeg, type = h.type.key,
                safeSpeedKmh = h.safeSpeedKmh, source = h.source.key, knownDangerous = h.knownDangerous,
                zones = Zone.toCsv(h.zones), tileKey = key, publishedMs = null, updatedMs = now,
            )
        }
        val roadsByTile = r.ways.filter { it.highway != null }.groupBy { w ->
            val mid = w.geometry[w.geometry.size / 2]; AreaTiles.key(mid.lat, mid.lon, cfg)
        }
        val perTile = hazards.groupingBy { it.tileKey!! }.eachCount()
        hazardDao.replaceOsmTiles(tiles.toList(), hazards)
        tileDao.upsert(tiles.map { k ->
            OsmTileEntity(k, now, perTile[k] ?: 0, RoadCodec.encode(roadsByTile[k].orEmpty()), r.osmBase)
        })
        hazards.size to tiles.size
    }

    private fun tilesInside(b: BBox): Set<String> {
        val d = cfg.osmTileDeg
        val y0 = floor(b.south / d + 0.5).toLong(); val y1 = (b.north / d).roundToLong()
        val x0 = floor(b.west / d + 0.5).toLong(); val x1 = (b.east / d).roundToLong()
        val out = HashSet<String>()
        for (y in y0 until y1) for (x in x0 until x1) out += "$y:$x"
        return out
    }

    /** Cached road geometry around a point (for the simulated demo route). */
    suspend fun roadsAround(lat: Double, lon: Double, radiusM: Double): List<OsmWay> {
        val keys = AreaTiles.around(lat, lon, radiusM, cfg)
        return tileDao.tiles(keys).flatMap { RoadCodec.decode(it.roads) }.distinctBy { it.id }
    }

    suspend fun clearCache() = mutex.withLock { hazardDao.deleteAllOsm(); tileDao.clear() }
}
