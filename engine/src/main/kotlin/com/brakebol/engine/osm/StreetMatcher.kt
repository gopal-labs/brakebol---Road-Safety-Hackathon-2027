package com.brakebol.engine.osm

import com.brakebol.engine.Geo
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** What the riding screen shows as the current road. */
data class StreetName(
    /** OSM `name`, else `name:hi`, else `ref`, else "Unnamed road". */
    val primary: String,
    /** `name:hi` when it differs from [primary] (shown under it). */
    val hindi: String?,
    /** Road number (`ref`, e.g. "NH 48") when not already the primary text. */
    val ref: String?,
    /** OSM highway class, e.g. "residential". */
    val highway: String?,
    val named: Boolean,
) {
    /** One-line text: "Pushkar Road · NH 58" or "Unnamed road · residential". */
    val line: String get() = listOfNotNull(primary, ref, if (!named) highwayLabel(highway) else null).joinToString(" · ")

    companion object {
        fun of(tags: Map<String, String>): StreetName {
            val name = tags["name"]?.trim()?.takeIf { it.isNotEmpty() }
            val hi = tags["name:hi"]?.trim()?.takeIf { it.isNotEmpty() }
            val ref = tags["ref"]?.trim()?.takeIf { it.isNotEmpty() }
            val primary = name ?: hi ?: ref ?: "Unnamed road"
            return StreetName(primary, hi?.takeIf { it != primary }, ref?.takeIf { it != primary }, tags["highway"],
                named = name != null || hi != null || ref != null)
        }

        fun highwayLabel(h: String?): String = when (h?.removeSuffix("_link")) {
            null -> "road"
            "motorway" -> "expressway"
            "trunk" -> "highway"
            "primary" -> "main road"
            "secondary" -> "secondary road"
            "tertiary" -> "local road"
            "residential" -> "residential street"
            "living_street" -> "lane"
            "unclassified" -> "minor road"
            "service" -> "service road"
            else -> h.replace('_', ' ')
        }
    }
}

data class RoadMatch(val wayId: Long, val street: StreetName, val distanceM: Double, val segmentBearingDeg: Double)

/**
 * Map-matches a position to the nearest cached OpenStreetMap road way (the same Overpass road data the app already
 * downloads per tile) to name the street the rider is on. Uses a grid index of road segments, prefers segments
 * aligned with the travel bearing (either direction), and keeps the previous road unless another one is clearly
 * closer (hysteresis), so the name does not flicker at junctions. Pure Kotlin – unit tested.
 */
class StreetMatcher(
    ways: List<OsmWay>,
    private val maxDistanceM: Double = 35.0,
    /** Metres of distance a road's misalignment with the travel bearing costs at 90°. */
    private val headingPenaltyM: Double = 18.0,
    /** A new road must beat the current one by this many metres (score) to take over. */
    private val hysteresisM: Double = 6.0,
) {
    private class Seg(val way: OsmWay, val aLat: Double, val aLon: Double, val bLat: Double, val bLon: Double)

    private val cellDeg = 0.002
    private val grid = HashMap<Long, MutableList<Seg>>()
    private val names = HashMap<Long, StreetName>()
    private var lastWayId: Long? = null

    val wayCount: Int
    init {
        var n = 0
        for (w in ways) {
            if (w.highway == null || w.geometry.size < 2) continue
            n++
            names[w.id] = StreetName.of(w.tags)
            for (i in 0 until w.geometry.size - 1) {
                val a = w.geometry[i]; val b = w.geometry[i + 1]
                val s = Seg(w, a.lat, a.lon, b.lat, b.lon)
                val y0 = cell(min(a.lat, b.lat)); val y1 = cell(max(a.lat, b.lat))
                val x0 = cell(min(a.lon, b.lon)); val x1 = cell(max(a.lon, b.lon))
                for (y in y0..y1) for (x in x0..x1) grid.getOrPut(key(y, x)) { ArrayList() } += s
            }
        }
        wayCount = n
    }

    private fun cell(v: Double) = floor(v / cellDeg).toLong()
    private fun key(y: Long, x: Long) = y * 10_000_000L + x

    /** Distance (m) from a point to a segment and the segment bearing, on a local flat projection. */
    private fun project(lat: Double, lon: Double, s: Seg): Pair<Double, Double> {
        val kx = 111_320.0 * cos(Math.toRadians(lat)); val ky = 110_540.0
        val ax = (s.aLon - lon) * kx; val ay = (s.aLat - lat) * ky
        val bx = (s.bLon - lon) * kx; val by = (s.bLat - lat) * ky
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        val px = ax + t * dx; val py = ay + t * dy
        return hypot(px, py) to Geo.bearingDeg(s.aLat, s.aLon, s.bLat, s.bLon)
    }

    /** Best road for a fix, or null when no road is within [maxDistanceM]. [bearingDeg] may be null (standing still). */
    fun match(lat: Double, lon: Double, bearingDeg: Double?): RoadMatch? {
        val cy = cell(lat); val cx = cell(lon)
        var best: RoadMatch? = null; var bestScore = Double.MAX_VALUE
        var prev: RoadMatch? = null; var prevScore = Double.MAX_VALUE
        for (y in cy - 1..cy + 1) for (x in cx - 1..cx + 1) {
            for (s in grid[key(y, x)].orEmpty()) {
                val (d, brg) = project(lat, lon, s)
                if (d > maxDistanceM) continue
                val misalign = if (bearingDeg == null) 0.0 else {
                    val diff = Geo.angleDiff(bearingDeg, brg)
                    min(diff, 180 - diff) / 90.0 // two-way: 0 aligned … 1 perpendicular
                }
                val score = d + misalign * headingPenaltyM
                val m = RoadMatch(s.way.id, names[s.way.id]!!, d, brg)
                if (score < bestScore) { bestScore = score; best = m }
                if (s.way.id == lastWayId && score < prevScore) { prevScore = score; prev = m }
            }
        }
        val chosen = if (prev != null && prevScore <= bestScore + hysteresisM) prev else best
        lastWayId = chosen?.wayId
        return chosen
    }

    fun reset() { lastWayId = null }
}
