package com.brakebol.engine.osm

import com.brakebol.engine.EngineConfig
import com.brakebol.engine.Geo
import com.brakebol.engine.Hazard
import com.brakebol.engine.HazardSource
import com.brakebol.engine.HazardType
import com.brakebol.engine.Zone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/** One sharp curve found in a way's geometry. Bearings are for travel in the way's drawing direction. */
data class Curve(
    val wayId: Long,
    val nodeId: Long?,
    val vertexIndex: Int,
    val lat: Double,
    val lon: Double,
    /** Absolute bearing change over 2 × arm (deg). */
    val turnDeg: Double,
    /** +1 right-hand bend, −1 left-hand bend (for forward travel). */
    val side: Int,
    val radiusM: Double,
    val safeKmh: Double,
    val bearingInDeg: Double,
    val bearingOutDeg: Double,
)

/**
 * Sharp-curve detection from OSM road geometry: at each vertex, compare the travel bearing over the last
 * [EngineConfig.curveArmM] metres with the bearing over the next [EngineConfig.curveArmM] metres. A change of
 * at least [EngineConfig.curveMinTurnDeg] is a curve; neighbouring vertices of the same bend are merged and
 * the sharpest one is kept. Radius = circle through (point one arm back, vertex, point one arm ahead);
 * safe speed = sqrt(a·R), clamped to [curveMinSafeKmh, curveMaxSafeKmh].
 */
object CurveDetector {
    fun detect(way: OsmWay, cfg: EngineConfig = EngineConfig.DEFAULT): List<Curve> {
        val pts = way.geometry
        if (pts.size < 3) return emptyList()
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + Geo.distanceM(pts[i - 1].lat, pts[i - 1].lon, pts[i].lat, pts[i].lon)
        val total = cum.last()
        val candidates = ArrayList<Curve>()
        for (i in 1 until pts.size - 1) {
            val back = minOf(cfg.curveArmM, cum[i])
            val fwd = minOf(cfg.curveArmM, total - cum[i])
            if (back < cfg.curveMinArmM || fwd < cfg.curveMinArmM) continue
            val a = pointAt(pts, cum, cum[i] - back)
            val b = pointAt(pts, cum, cum[i] + fwd)
            val p = pts[i]
            if (Geo.distanceM(a.lat, a.lon, p.lat, p.lon) < 1 || Geo.distanceM(p.lat, p.lon, b.lat, b.lon) < 1) continue
            val bin = Geo.bearingDeg(a.lat, a.lon, p.lat, p.lon)
            val bout = Geo.bearingDeg(p.lat, p.lon, b.lat, b.lon)
            val signed = ((bout - bin) % 360 + 540) % 360 - 180
            val turn = abs(signed)
            if (turn < cfg.curveMinTurnDeg) continue
            val radius = circumradiusM(a, p, b) ?: ((back + fwd) / (turn * PI / 180.0))
            val safe = (sqrt(cfg.curveLateralAccelMps2 * radius) * 3.6).coerceIn(cfg.curveMinSafeKmh, cfg.curveMaxSafeKmh)
            candidates += Curve(way.id, way.nodeIds.getOrNull(i), i, p.lat, p.lon, turn, if (signed > 0) 1 else -1,
                radius, safe, bin, bout)
        }
        // merge vertices of the same bend: keep the sharpest within curveMergeM along the way
        val out = ArrayList<Curve>()
        for (c in candidates) {
            val last = out.lastOrNull()
            if (last != null && cum[c.vertexIndex] - cum[last.vertexIndex] < cfg.curveMergeM) {
                if (c.turnDeg > last.turnDeg) out[out.size - 1] = c
            } else out += c
        }
        return out
    }

    /** Radius of the circle through three points (local flat projection, metres). Null when collinear. */
    fun circumradiusM(a: LatLon, b: LatLon, c: LatLon): Double? {
        val k = 6_371_008.8 * PI / 180.0
        val cosLat = kotlin.math.cos(Math.toRadians(b.lat))
        fun x(p: LatLon) = (p.lon - b.lon) * k * cosLat
        fun y(p: LatLon) = (p.lat - b.lat) * k
        val ab = kotlin.math.hypot(x(a) - x(b), y(a) - y(b))
        val bc = kotlin.math.hypot(x(b) - x(c), y(b) - y(c))
        val ca = kotlin.math.hypot(x(c) - x(a), y(c) - y(a))
        val area2 = abs((x(b) - x(a)) * (y(c) - y(a)) - (x(c) - x(a)) * (y(b) - y(a)))
        if (area2 < 1e-6) return null
        return ab * bc * ca / (2 * area2)
    }

    private fun pointAt(pts: List<LatLon>, cum: DoubleArray, d: Double): LatLon {
        var i = 1
        while (i < pts.size - 1 && cum[i] < d) i++
        val seg = cum[i] - cum[i - 1]
        val f = if (seg <= 0) 0.0 else ((d - cum[i - 1]) / seg).coerceIn(0.0, 1.0)
        return LatLon(pts[i - 1].lat + (pts[i].lat - pts[i - 1].lat) * f, pts[i - 1].lon + (pts[i].lon - pts[i - 1].lon) * f)
    }
}

/**
 * Turns an Overpass result into engine [Hazard]s with source [HazardSource.OSM]. IDs are deterministic
 * (OSM node / way IDs), so every phone derives the same ID for the same spot and the server can merge
 * passes and votes from many riders.
 *
 * - traffic_calming=bump/hump/table/cushion/yes/rumble_strip → speed breaker
 * - highway=crossing, crossing=* (not "no") → pedestrian crossing, with school / market zone
 * - hazard=* → curve / crossing / bad road / speed breaker where the value says so (others are skipped)
 * - sharp curves computed from highway geometry, one hazard per direction of travel (one-ways: one)
 */
object OsmHazardBuilder {
    private val BREAKERS = setOf("bump", "hump", "table", "cushion", "yes", "rumble_strip", "speed_bump", "speed_hump")
    private val HAZARD_CURVE = setOf("curve", "curves", "dangerous_curve", "dangerous_curves", "sharp_curve", "turn", "turns", "bend")
    private val HAZARD_CROSSING = setOf("pedestrians", "children", "school_zone", "school", "pedestrian_crossing", "cyclists")
    private val HAZARD_BAD_ROAD = setOf("damaged_road", "pothole", "potholes", "bumpy_road", "slippery", "road_works",
        "loose_gravel", "uneven_road", "unpaved")
    private val HAZARD_BREAKER = setOf("bump", "speed_bump", "hump")
    private val DANGEROUS = setOf("dangerous_junction", "accident_area", "accident_blackspot", "blackspot",
        "dangerous_curve", "dangerous_curves", "falling_rocks", "landslide")

    data class Stats(val speedBreakers: Int, val crossings: Int, val schoolZoneCrossings: Int, val marketZoneCrossings: Int,
                     val tagHazards: Int, val curves: Int, val curveHazards: Int, val roadWays: Int, val skippedTags: Int) {
        val total get() = speedBreakers + crossings + tagHazards + curveHazards
    }

    data class Output(val hazards: List<Hazard>, val stats: Stats)

    fun build(r: OverpassResult, cfg: EngineConfig = EngineConfig.DEFAULT): Output {
        val roadName = HashMap<Long, String>()
        for (w in r.ways) {
            val n = w.tags["name:en"] ?: w.tags["name"] ?: w.tags["ref"] ?: continue
            w.nodeIds.forEach { roadName.putIfAbsent(it, n) }
        }
        val schools = r.places.filter { it.tags["amenity"] in setOf("school", "kindergarten", "college") }
        val markets = r.places.filter { it.tags["amenity"] == "marketplace" }
        val shops = r.places.filter { it.tags.isEmpty() }
        val shopGrid = Grid(shops.map { LatLon(it.lat, it.lon) }, cfg.marketShopRadiusM)

        val out = ArrayList<Hazard>()
        var sb = 0; var cr = 0; var sch = 0; var mkt = 0; var tag = 0; var skipped = 0
        for (n in r.nodes) {
            val t = n.tags
            val on = roadName[n.id]?.let { " · $it" } ?: ""
            val calming = t["traffic_calming"]
            val hz = t["hazard"]
            val isCrossing = (t["highway"] == "crossing" || (t["crossing"] != null && t["crossing"] != "no")) &&
                t["railway"] == null
            when {
                calming != null && calming in BREAKERS -> {
                    val safe = if (calming == "rumble_strip") 25.0 else HazardType.SPEED_BREAKER.defaultSafeKmh
                    out += hazard("osm-n${n.id}", n.lat, n.lon, null, HazardType.SPEED_BREAKER, safe, false,
                        "Speed breaker$on", null); sb++
                }
                isCrossing -> {
                    val zones = HashSet<Zone>()
                    if (schools.any { Geo.distanceM(n.lat, n.lon, it.lat, it.lon) <= cfg.zoneRadiusM }) zones += Zone.SCHOOL
                    if (markets.any { Geo.distanceM(n.lat, n.lon, it.lat, it.lon) <= cfg.zoneRadiusM } ||
                        shopGrid.countWithin(n.lat, n.lon, cfg.marketShopRadiusM) >= cfg.marketMinShops) zones += Zone.MARKET
                    if (hz != null && hz in setOf("children", "school_zone", "school")) zones += Zone.SCHOOL
                    val zoneText = when {
                        Zone.SCHOOL in zones && Zone.MARKET in zones -> " near school & market"
                        Zone.SCHOOL in zones -> " near school"
                        Zone.MARKET in zones -> " in market area"
                        else -> ""
                    }
                    out += hazard("osm-n${n.id}", n.lat, n.lon, null, HazardType.CROSSING, HazardType.CROSSING.defaultSafeKmh,
                        hz != null && hz in DANGEROUS, "Pedestrian crossing$zoneText$on", zones)
                    cr++; if (Zone.SCHOOL in zones) sch++; if (Zone.MARKET in zones) mkt++
                }
                hz != null -> {
                    val h = tagHazard("osm-n${n.id}", n.lat, n.lon, hz, on)
                    if (h != null) { out += h; tag++ } else skipped++
                }
                calming != null -> skipped++ // chicane, island, choker…: not a speed breaker
            }
        }
        // hazard=* drawn as ways: use the middle of the way
        for (w in r.ways) {
            val hz = w.tags["hazard"] ?: continue
            val mid = w.geometry[w.geometry.size / 2]
            val h = tagHazard("osm-w${w.id}", mid.lat, mid.lon, hz, w.tags["name"]?.let { " · $it" } ?: "")
            if (h != null) { out += h; tag++ } else skipped++
        }
        // sharp curves from road geometry
        var curves = 0; var curveHz = 0; var roads = 0
        for (w in r.ways) {
            val hw = w.highway ?: continue
            roads++
            if (hw !in cfg.curveHighwayClasses) continue
            if (w.tags["junction"] in setOf("roundabout", "circular") || w.tags["area"] == "yes") continue
            val oneway = when (w.tags["oneway"]) {
                "yes", "true", "1" -> 1; "-1", "reverse" -> -1
                else -> if (hw == "motorway" || hw == "motorway_link") 1 else 0
            }
            val name = w.tags["name:en"] ?: w.tags["name"] ?: w.tags["ref"]
            for (c in CurveDetector.detect(w, cfg)) {
                curves++
                val base = "osm-c${w.id}-${c.nodeId ?: c.vertexIndex}"
                val label = "Sharp curve (${c.turnDeg.toInt()}°)" + (name?.let { " · $it" } ?: "")
                // forward travel arrives with bearingIn; backward travel arrives with the reverse of bearingOut
                if (oneway >= 0) { out += hazard("$base-f", c.lat, c.lon, c.bearingInDeg, HazardType.SHARP_CURVE, round1(c.safeKmh), false, label, null); curveHz++ }
                if (oneway <= 0) { out += hazard("$base-b", c.lat, c.lon, (c.bearingOutDeg + 180) % 360, HazardType.SHARP_CURVE, round1(c.safeKmh), false, label, null); curveHz++ }
            }
        }
        return Output(out, Stats(sb, cr, sch, mkt, tag, curves, curveHz, roads, skipped))
    }

    private fun tagHazard(id: String, lat: Double, lon: Double, v: String, on: String): Hazard? {
        val danger = v in DANGEROUS
        val type = when (v) {
            in HAZARD_CURVE -> HazardType.SHARP_CURVE
            in HAZARD_CROSSING -> HazardType.CROSSING
            in HAZARD_BAD_ROAD -> HazardType.BROKEN_ROAD
            in HAZARD_BREAKER -> HazardType.SPEED_BREAKER
            else -> return null // no matching Hindi message → skipped rather than mislabelled
        }
        val zones = if (type == HazardType.CROSSING && v in setOf("children", "school_zone", "school")) setOf(Zone.SCHOOL) else null
        return hazard(id, lat, lon, null, type, type.defaultSafeKmh, danger,
            "${type.english} (OSM hazard=$v)$on", zones)
    }

    private fun hazard(id: String, lat: Double, lon: Double, heading: Double?, type: HazardType, safe: Double,
                       known: Boolean, name: String, zones: Set<Zone>?) =
        Hazard(id, lat, lon, heading?.let { round1(it) }, type, safe, HazardSource.OSM, known, name = name.take(150),
            zones = if (type == HazardType.CROSSING) zones ?: emptySet() else null)

    private fun round1(x: Double) = Math.round(x * 10) / 10.0

    /** Tiny spatial hash so counting shops near each crossing stays fast in dense cities. */
    private class Grid(points: List<LatLon>, cellM: Double) {
        private val cellDeg = cellM / 111_320.0
        private val cells = HashMap<Long, MutableList<LatLon>>()
        init { points.forEach { cells.getOrPut(key(it.lat, it.lon)) { ArrayList() } += it } }
        private fun key(lat: Double, lon: Double) =
            (Math.floor(lat / cellDeg).toLong() shl 32) xor (Math.floor(lon / cellDeg).toLong() and 0xffffffffL)
        fun countWithin(lat: Double, lon: Double, r: Double): Int {
            val cy = Math.floor(lat / cellDeg).toLong(); val cx = Math.floor(lon / cellDeg).toLong()
            var n = 0
            for (dy in -2..2) for (dx in -2..2) {
                val k = ((cy + dy) shl 32) xor ((cx + dx) and 0xffffffffL)
                cells[k]?.forEach { if (Geo.distanceM(lat, lon, it.lat, it.lon) <= r) n++ }
            }
            return n
        }
    }
}

/** Merges spots from several sources: same type within [EngineConfig.dedupeRadiusM] → the more trusted source wins. */
object HazardMerge {
    fun dedupe(list: List<Hazard>, cfg: EngineConfig = EngineConfig.DEFAULT): List<Hazard> {
        val sorted = list.sortedWith(compareByDescending<Hazard> { it.source.priority }.thenBy { it.id })
        val kept = ArrayList<Hazard>()
        for (h in sorted) {
            val dup = kept.any { k ->
                k.type == h.type && k.source != h.source &&
                    Geo.distanceM(k.lat, k.lon, h.lat, h.lon) <= cfg.dedupeRadiusM &&
                    (k.headingDeg == null || h.headingDeg == null || Geo.angleDiff(k.headingDeg, h.headingDeg) <= cfg.headingToleranceDeg)
            }
            if (!dup) kept += h
        }
        return kept
    }
}
