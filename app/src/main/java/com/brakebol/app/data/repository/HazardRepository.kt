package com.brakebol.app.data.repository

import android.content.Context
import com.brakebol.app.data.local.ContributionDao
import com.brakebol.app.data.local.HazardDao
import com.brakebol.app.data.local.HazardEntity
import com.brakebol.app.data.local.ReportEntity
import com.brakebol.app.data.local.SpotAlertDao
import com.brakebol.app.data.local.SpotAlertEntity
import com.brakebol.app.domain.HazardItem
import com.brakebol.app.domain.toItem
import com.brakebol.engine.EngineConfig
import com.brakebol.engine.Hazard
import com.brakebol.engine.HazardSource
import com.brakebol.engine.HazardType
import com.brakebol.engine.osm.HazardMerge
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.cos

fun boxAround(lat: Double, lon: Double, radiusM: Double): DoubleArray {
    val dLat = radiusM / 111_320.0
    val dLon = radiusM / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01))
    return doubleArrayOf(lat - dLat, lon - dLon, lat + dLat, lon + dLon)
}

/** All hazards the app knows – OSM cache, server (community / sensor / official), own reports – merged. */
@Singleton
class HazardRepository @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val dao: HazardDao,
    private val contributions: ContributionDao,
    private val spotAlerts: SpotAlertDao,
    private val json: Json,
) {
    fun observeNear(lat: Double, lon: Double, radiusM: Double): Flow<List<HazardItem>> {
        val b = boxAround(lat, lon, radiusM)
        return dao.observeIn(b[0], b[1], b[2], b[3]).map { list -> list.map { it.toItem() } }
    }

    /** Hazards for the warning engine around a point, de-duplicated across sources (more trusted wins). */
    suspend fun engineHazardsNear(
        lat: Double, lon: Double, radiusM: Double, cfg: EngineConfig, includeDemo: Boolean = false, simulated: Boolean = false,
    ): List<Hazard> = withContext(Dispatchers.Default) {
        val b = boxAround(lat, lon, radiusM)
        withAlertSettings(HazardMerge.dedupe(dao.inBox(b[0], b[1], b[2], b[3], includeDemo).map { it.toItem().hazard }, cfg), simulated)
    }

    /**
     * Applies each spot's report-card alert settings (earlier timing multiplier, wording variant) for real rides or for
     * SIMULATED runs – the two never share settings.
     */
    suspend fun withAlertSettings(list: List<Hazard>, simulated: Boolean): List<Hazard> {
        val rows = spotAlerts.all(simulated).associateBy { it.hazardId }
        return list.map { h ->
            val r = rows[h.id] ?: return@map h
            h.copy(alertDistanceMultiplier = r.distanceMultiplier.coerceAtLeast(1.0), wordingVariant = r.wordingVariant)
        }
    }

    /**
     * Real rides: the first time a spot is loaded for alerting on this phone counts as its publish time here (passes
     * before it would be the baseline; on one phone there usually are none, and the report card says so).
     */
    suspend fun markPublished(ids: Collection<String>, simulated: Boolean, atMs: Long = System.currentTimeMillis()) {
        if (ids.isNotEmpty()) spotAlerts.insertIfAbsent(ids.map { SpotAlertEntity(it, simulated, atMs) })
    }

    suspend fun byIds(ids: List<String>): List<HazardItem> = if (ids.isEmpty()) emptyList() else dao.byIds(ids).map { it.toItem() }

    suspend fun addManualReport(lat: Double, lon: Double, type: HazardType, headingDeg: Double?, simulated: Boolean): String {
        val now = System.currentTimeMillis()
        val hid = "rr-" + UUID.randomUUID().toString().substring(0, 13)
        dao.upsert(listOf(HazardEntity(hid, "My report: ${type.english}", lat, lon, headingDeg, type.key, type.defaultSafeKmh,
            HazardSource.RIDER_REPORT.key, false, publishedMs = now, localOnly = true)))
        contributions.insertReport(ReportEntity(UUID.randomUUID().toString(), hid, lat, lon, type.key, now, simulated))
        return hid
    }

    // ------------------------------------------------------------------ fallback demo (no GPS fix)
    /** Loads the bundled fallback demo spots (source sample_demo – used only by SIMULATED rides). */
    suspend fun fallbackDemoHazards(): List<Hazard> = withContext(Dispatchers.IO) {
        val existing = dao.demoHazards()
        if (existing.isNotEmpty()) return@withContext existing.map { it.toItem().hazard }
        val text = ctx.assets.open("demo/fallback_demo_hazards.json").bufferedReader().use { it.readText() }
        val arr = json.parseToJsonElement(text).jsonObject["hazards"]!!.jsonArray
        val list = arr.map { el ->
            val h = el.jsonObject
            HazardEntity(
                id = h["id"]!!.jsonPrimitive.content, name = h["name"]?.jsonPrimitive?.content ?: "",
                lat = h["lat"]!!.jsonPrimitive.double, lon = h["lon"]!!.jsonPrimitive.double,
                headingDeg = h["heading_deg"]?.jsonPrimitive?.doubleOrNull, type = h["type"]!!.jsonPrimitive.content,
                safeSpeedKmh = h["safe_speed_kmh"]!!.jsonPrimitive.double, source = HazardSource.SAMPLE_DEMO.key,
                knownDangerous = h["known_dangerous"]?.jsonPrimitive?.boolean ?: false,
            )
        }
        dao.upsert(list)
        dao.demoHazards().map { it.toItem().hazard }
    }

    /** OSM road geometry + names along the bundled fallback route (street names in fallback SIMULATED rides). */
    suspend fun fallbackDemoRoads(): List<com.brakebol.engine.osm.OsmWay> = withContext(Dispatchers.IO) {
        runCatching {
            val text = ctx.assets.open("demo/fallback_demo_roads.json").bufferedReader().use { it.readText() }
            json.parseToJsonElement(text).jsonObject["ways"]!!.jsonArray.map { el ->
                val o = el.jsonObject
                val tags = buildMap {
                    for (k in listOf("highway", "name", "name_hi", "ref", "oneway")) {
                        val v = o[k]?.jsonPrimitive?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content
                        if (!v.isNullOrBlank()) put(if (k == "name_hi") "name:hi" else k, v)
                    }
                }
                com.brakebol.engine.osm.OsmWay(o["id"]!!.jsonPrimitive.content.toLong(),
                    o["nodes"]!!.jsonArray.map { it.jsonPrimitive.content.toLong() },
                    o["geometry"]!!.jsonArray.map { p -> p.jsonArray.let { com.brakebol.engine.osm.LatLon(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) } },
                    tags)
            }
        }.getOrDefault(emptyList())
    }

    fun fallbackDemoRoute(): List<Pair<Double, Double>> {
        val text = ctx.assets.open("demo/fallback_demo_route.json").bufferedReader().use { it.readText() }
        return json.parseToJsonElement(text).jsonObject["points_lat_lon"]!!.jsonArray.map {
            val p = it.jsonArray; p[0].jsonPrimitive.double to p[1].jsonPrimitive.double
        }
    }
}
