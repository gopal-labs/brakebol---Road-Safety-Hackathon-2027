package com.brakebol.engine.osm

import com.brakebol.engine.Geo
import com.brakebol.engine.Hazard
import kotlin.random.Random

/**
 * Builds a path for the SIMULATED demo ride from real OpenStreetMap roads near the rider: a seeded walk over
 * the road graph that prefers going straight, bigger roads and edges that pass known hazards, never
 * repeats an edge and respects one-way streets. The path is real road geometry; the speeds are simulated.
 */
object DemoRouteBuilder {
    private val CLASS_BONUS = mapOf(
        "trunk" to 0.9, "primary" to 0.9, "secondary" to 0.8, "tertiary" to 0.7, "unclassified" to 0.5,
        "residential" to 0.2, "living_street" to 0.0,
    )

    private data class Edge(val to: Long, val cls: String, val wayId: Long)

    fun build(
        roads: List<OsmWay>,
        hazards: List<Hazard>,
        startLat: Double,
        startLon: Double,
        targetLengthM: Double = 4000.0,
        minLengthM: Double = 1200.0,
        maxStartDistanceM: Double = 600.0,
        seed: Int = 1,
    ): List<LatLon>? {
        val coord = HashMap<Long, LatLon>()
        val adj = HashMap<Long, MutableList<Edge>>()
        for (w in roads) {
            val cls = w.highway ?: continue
            if (w.nodeIds.size != w.geometry.size || w.nodeIds.size < 2) continue
            if (cls == "motorway" || cls == "motorway_link") continue // two-wheelers are not allowed on Indian expressways
            val oneway = when (w.tags["oneway"]) { "yes", "true", "1" -> 1; "-1", "reverse" -> -1; else -> 0 }
            for (i in w.nodeIds.indices) coord[w.nodeIds[i]] = w.geometry[i]
            for (i in 0 until w.nodeIds.size - 1) {
                val a = w.nodeIds[i]; val b = w.nodeIds[i + 1]
                if (oneway >= 0) adj.getOrPut(a) { ArrayList() } += Edge(b, cls, w.id)
                if (oneway <= 0) adj.getOrPut(b) { ArrayList() } += Edge(a, cls, w.id)
            }
        }
        if (adj.isEmpty()) return null
        val starts = adj.keys
            .map { it to coord[it]!!.let { c -> Geo.distanceM(startLat, startLon, c.lat, c.lon) } }
            .filter { it.second <= maxStartDistanceM }
            .sortedBy { it.second }.take(8).map { it.first }
        if (starts.isEmpty()) return null
        val near = hazards.map { LatLon(it.lat, it.lon) }
        // a walk can hit a dead end; try a few nearby start nodes and seeds and keep the longest walk
        var best: Pair<List<LatLon>, Double>? = null
        for ((attempt, start) in (starts + starts).withIndex()) {
            val w = walk(start, coord, adj, near, targetLengthM, Random(seed * 31 + attempt))
            if (best == null || w.second > best.second) best = w
            if (w.second >= targetLengthM) break
        }
        val (path, length) = best!!
        return if (length >= minLengthM) path else null
    }

    private fun walk(start: Long, coord: Map<Long, LatLon>, adj: Map<Long, List<Edge>>, near: List<LatLon>,
                     targetLengthM: Double, rnd: Random): Pair<List<LatLon>, Double> {
        val usedEdges = HashSet<Pair<Long, Long>>()
        val path = arrayListOf(coord[start]!!)
        var cur = start; var prev: Long? = null; var length = 0.0
        var guard = 0
        while (length < targetLengthM && guard++ < 5000) {
            val c = coord[cur]!!
            val inBearing = prev?.let { p -> coord[p]!!.let { Geo.bearingDeg(it.lat, it.lon, c.lat, c.lon) } }
            val options = adj[cur].orEmpty().filter { e ->
                e.to != prev && (cur to e.to) !in usedEdges && (e.to to cur) !in usedEdges
            }
            if (options.isEmpty()) break
            val best = options.maxBy { e ->
                val t = coord[e.to]!!
                val turn = inBearing?.let { Geo.angleDiff(it, Geo.bearingDeg(c.lat, c.lon, t.lat, t.lon)) } ?: 0.0
                val straight = 1.5 * (1 - turn / 180.0)
                val hazardBonus = if (near.any { Geo.distanceM(it.lat, it.lon, t.lat, t.lon) < 60 }) 1.0 else 0.0
                // look ahead a few nodes so the walk does not run into a dead end
                val deadEndPenalty = if (reach(e.to, cur, adj, usedEdges, 6)) 0.0 else 4.0
                straight + (CLASS_BONUS[e.cls.removeSuffix("_link")] ?: 0.3) + hazardBonus + rnd.nextDouble() * 1.2 - deadEndPenalty
            }
            val t = coord[best.to]!!
            length += Geo.distanceM(c.lat, c.lon, t.lat, t.lon)
            usedEdges += cur to best.to
            path += t
            prev = cur; cur = best.to
        }
        return path to length
    }

    /** True if, from [node] (arrived from [from]), the walk can continue at least [depth] more edges. */
    private fun reach(node: Long, from: Long, adj: Map<Long, List<Edge>>, used: Set<Pair<Long, Long>>, depth: Int): Boolean {
        if (depth == 0) return true
        return adj[node].orEmpty().any { e ->
            e.to != from && (node to e.to) !in used && (e.to to node) !in used && reach(e.to, node, adj, used, depth - 1)
        }
    }
}
