package com.brakebol.engine

import com.brakebol.engine.osm.*
import org.junit.Assume
import java.io.File
import kotlin.test.*

/** OpenStreetMap parsing, hazard building, curve detection, tiles, merging and the demo route builder. */
class OsmTest {
    private fun fixture(name: String) = javaClass.getResource("/osm/$name")!!.readText()
    private val synthetic by lazy { OverpassParser.parse(fixture("overpass_synthetic.json")) }
    private val pune by lazy { OverpassParser.parse(fixture("overpass_pune_recorded_2026-12-23.json")) }

    // ------------------------------------------------------------------ parser
    @Test fun parsesSyntheticFixture() {
        assertEquals(10, synthetic.nodes.size, "hazard-tagged nodes")
        assertEquals(6, synthetic.ways.size, "highway ways with geometry")
        assertEquals(13, synthetic.places.size, "10 shops + school node + marketplace + school way centre")
        assertEquals("2026-12-23T00:00:00Z", synthetic.osmBase)
        val w = synthetic.ways.first { it.id == 1001L }
        assertEquals(w.nodeIds.size, w.geometry.size)
        assertEquals("tertiary", w.highway)
    }

    @Test fun parsesRealRecordedOverpassResponse() {
        // counts cross-checked against the raw JSON with an independent Python script
        assertEquals(43, pune.nodes.size)
        assertEquals(209, pune.ways.size)
        assertEquals(59, pune.places.size)
        val out = OsmHazardBuilder.build(pune)
        assertEquals(43, out.stats.crossings)
        assertEquals(0, out.stats.speedBreakers)
        assertTrue(out.hazards.all { it.source == HazardSource.OSM && it.id.startsWith("osm-") })
        assertEquals(out.hazards.size, out.hazards.map { it.id }.toSet().size, "ids are unique")
        println("Pune recorded fixture: ${out.stats}")
    }

    @Test fun badJsonThrowsAndEmptyResultIsFine() {
        assertFails { OverpassParser.parse("<html>504 Gateway Time-out</html>") }
        val empty = OverpassParser.parse("""{"version":0.6,"elements":[]}""")
        assertTrue(empty.nodes.isEmpty() && empty.ways.isEmpty())
        assertEquals(0, OsmHazardBuilder.build(empty).hazards.size)
    }

    // ------------------------------------------------------------------ hazard builder
    @Test fun buildsHazardsWithTypesSourcesAndZones() {
        val out = OsmHazardBuilder.build(synthetic)
        val s = out.stats
        assertEquals(1, s.speedBreakers); assertEquals(5, s.crossings)
        assertEquals(2, s.schoolZoneCrossings); assertEquals(2, s.marketZoneCrossings)
        assertEquals(1, s.tagHazards); assertEquals(2, s.skippedTags, "chicane + animal_crossing skipped")
        assertEquals(2, s.curves); assertEquals(3, s.curveHazards, "two-way bend → 2 directions, one-way bend → 1")
        assertEquals(10, out.hazards.size)
        val byId = out.hazards.associateBy { it.id }
        assertEquals(setOf(Zone.SCHOOL), byId["osm-n5002"]!!.zones)
        assertEquals(setOf(Zone.MARKET), byId["osm-n5003"]!!.zones, "8+ shops within 100 m")
        assertEquals(emptySet(), byId["osm-n5009"]!!.zones)
        assertEquals(setOf(Zone.SCHOOL), byId["osm-n5010"]!!.zones, "school mapped as a way (centre)")
        assertEquals(setOf(Zone.MARKET), byId["osm-n5011"]!!.zones)
        assertNull(byId["osm-n5008"], "railway level crossing is not a pedestrian crossing")
        val hz = byId["osm-n5006"]!!
        assertEquals(HazardType.SHARP_CURVE, hz.type); assertTrue(hz.knownDangerous)
        val bump = out.hazards.single { it.type == HazardType.SPEED_BREAKER }
        assertEquals(15.0, bump.safeSpeedKmh); assertNull(bump.headingDeg)
        assertTrue(bump.name.contains("Straight One-way"), "road name attached: ${bump.name}")
    }

    @Test fun detectsSharpCurveWithPositionRadiusAndDirections() {
        val out = OsmHazardBuilder.build(synthetic)
        val curve = out.hazards.filter { it.id.startsWith("osm-c1001-") }
        assertEquals(2, curve.size)
        val f = curve.single { it.id.endsWith("-f") }; val b = curve.single { it.id.endsWith("-b") }
        // arc midpoint of a 90° right bend, radius 30 m, after 200 m north: (8.8 m E, 221.2 m N) of the start
        val start = synthetic.ways.first { it.id == 1001L }.geometry.first()
        val (mLat, mLon) = Geo.destination(start.lat, start.lon, 0.0, 221.2).let { Geo.destination(it.first, it.second, 90.0, 8.8) }
        assertTrue(Geo.distanceM(f.lat, f.lon, mLat, mLon) < 15, "apex near the arc middle")
        assertTrue(Geo.angleDiff(f.headingDeg!!, 0.0) < 45, "forward travel arrives heading north: ${f.headingDeg}")
        assertTrue(Geo.angleDiff(b.headingDeg!!, 270.0) < 45, "backward travel arrives heading west: ${b.headingDeg}")
        assertTrue(f.safeSpeedKmh in 20.0..35.0, "safe speed from radius: ${f.safeSpeedKmh}")
        // one-way bend: forward only
        assertEquals(listOf("-f"), out.hazards.filter { it.id.startsWith("osm-c1003-") }.map { it.id.takeLast(2) })
        // not curves: straight road, gentle 30° curve, roundabout, residential corner
        assertTrue(out.hazards.none { it.id.startsWith("osm-c1002-") || it.id.startsWith("osm-c1004-") ||
            it.id.startsWith("osm-c1005-") || it.id.startsWith("osm-c1006-") })
    }

    @Test fun curveDetectorThresholdIsConfigurable() {
        val w = synthetic.ways.first { it.id == 1003L }
        assertEquals(1, CurveDetector.detect(w).size)
        assertEquals(0, CurveDetector.detect(w, EngineConfig(curveMinTurnDeg = 60.0)).size)
        val turn = CurveDetector.detect(w).single().turnDeg
        assertTrue(turn in 45.0..80.0, "measured turn $turn")
        assertEquals(-1, CurveDetector.detect(w).single().side, "left-hand bend")
    }

    @Test fun circumradiusOfPointsOnACircle() {
        val c = LatLon(12.97, 77.59)
        fun on(deg: Double) = Geo.destination(c.lat, c.lon, deg, 40.0).let { LatLon(it.first, it.second) }
        assertEquals(40.0, CurveDetector.circumradiusM(on(0.0), on(60.0), on(120.0))!!, 0.5)
        assertNull(CurveDetector.circumradiusM(LatLon(0.0, 0.0), LatLon(0.0, 0.001), LatLon(0.0, 0.002)))
    }

    // ------------------------------------------------------------------ engine on OSM hazards
    @Test fun engineAlertsForCurveOnlyInTravelDirection() {
        val hz = OsmHazardBuilder.build(synthetic).hazards.filter { it.id.startsWith("osm-c1001-") }
        val geom = synthetic.ways.first { it.id == 1001L }.geometry
        fun ride(points: List<LatLon>): List<Alert> {
            val e = WarningEngine(hz); var t = 1_800_000_000_000L; val alerts = ArrayList<Alert>()
            for (i in 1 until points.size) {
                val a = points[i - 1]; val p = points[i]
                alerts += e.process(Fix(p.lat, p.lon, 50.0, Geo.bearingDeg(a.lat, a.lon, p.lat, p.lon), 5.0, t), Conditions()).alerts
                t += 720 // ≈10 m at 50 km/h
            }
            return alerts
        }
        val fwd = ride(geom)
        assertEquals(listOf("-f"), fwd.map { it.hazard.id.takeLast(2) })
        assertEquals(Messages.SHARP_CURVE, fwd.single().message)
        assertEquals(listOf("-b"), ride(geom.reversed()).map { it.hazard.id.takeLast(2) })
    }

    @Test fun zoneAwareCrossingHours() {
        fun crossing(z: Set<Zone>?) = Hazard("c", 0.0, 0.0, null, HazardType.CROSSING, 25.0, HazardSource.OSM, false, zones = z)
        val evening = Conditions(minuteOfDay = 18 * 60)      // market hours
        val morning = Conditions(minuteOfDay = 8 * 60)       // school hours
        val noon = Conditions(minuteOfDay = 12 * 60)
        assertEquals(AlertLevel.STRONG, WarningMath.alertLevel(crossing(null), 40.0, evening), "unknown zones keep the original rule")
        assertEquals(AlertLevel.WARN, WarningMath.alertLevel(crossing(setOf(Zone.SCHOOL)), 40.0, evening))
        assertEquals(AlertLevel.STRONG, WarningMath.alertLevel(crossing(setOf(Zone.SCHOOL)), 40.0, morning))
        assertEquals(AlertLevel.STRONG, WarningMath.alertLevel(crossing(setOf(Zone.MARKET)), 40.0, evening))
        assertEquals(AlertLevel.WARN, WarningMath.alertLevel(crossing(emptySet()), 40.0, morning))
        assertEquals(AlertLevel.STRONG, WarningMath.alertLevel(crossing(emptySet()), 40.0, noon.copy(isDark = true)), "after dark always")
        assertEquals(AlertLevel.STRONG, WarningMath.alertLevel(crossing(emptySet()), 40.0, evening,
            EngineConfig(crossingHoursByZone = false)), "switchable in config")
    }

    @Test fun alertDistanceMultiplierOnlyMakesWarningsEarlier() {
        val base = WarningMath.warningDistanceM(72.0, 25.0, Conditions())
        assertEquals(base * 1.5, WarningMath.warningDistanceM(72.0, 25.0, Conditions(), EngineConfig(alertDistanceMultiplier = 1.5)), 1e-9)
        assertEquals(base, WarningMath.warningDistanceM(72.0, 25.0, Conditions(), EngineConfig(alertDistanceMultiplier = 0.5)), 1e-9)
        val rain = Conditions(rain = true)
        assertEquals(1.5 * WarningMath.warningDistanceM(72.0, 25.0, rain),
            WarningMath.warningDistanceM(72.0, 25.0, rain, EngineConfig(alertDistanceMultiplier = 1.5)), 1e-9)
    }

    // ------------------------------------------------------------------ tiles, merge, demo route
    @Test fun areaTiles() {
        val k = AreaTiles.key(18.5204, 73.8567)
        assertTrue(AreaTiles.bbox(k).contains(18.5204, 73.8567))
        val around = AreaTiles.around(18.5204, 73.8567, 2500.0)
        assertEquals(k, around.first(), "own tile first")
        assertTrue(around.size in 9..16, "${around.size} tiles")
        val u = AreaTiles.union(around)
        assertTrue(u.contains(18.5204 + 0.02, 73.8567) && u.contains(18.5204, 73.8567 - 0.02))
        assertEquals(AreaTiles.key(-33.86, 151.21), AreaTiles.key(-33.86, 151.21), "works south / east too")
        assertTrue(AreaTiles.bbox(AreaTiles.key(-33.86, -70.6)).contains(-33.86, -70.6))
    }

    @Test fun mergePrefersMoreTrustedSourceForSameSpot() {
        val osm = Hazard("osm-n1", 18.52, 73.85, null, HazardType.CROSSING, 25.0, HazardSource.OSM, false)
        val (la, lo) = Geo.destination(18.52, 73.85, 90.0, 10.0)
        val community = Hazard("rr-1", la, lo, null, HazardType.CROSSING, 25.0, HazardSource.RIDER_REPORT, false)
        val otherType = osm.copy(id = "osm-n2", type = HazardType.SPEED_BREAKER)
        val far = osm.copy(id = "osm-n3", lat = 18.53)
        val merged = HazardMerge.dedupe(listOf(osm, community, otherType, far)).map { it.id }.toSet()
        assertEquals(setOf("rr-1", "osm-n2", "osm-n3"), merged)
        // the two directions of one curve are not merged with each other
        val f = osm.copy(id = "osm-c1-2-f", type = HazardType.SHARP_CURVE, headingDeg = 10.0)
        val b = f.copy(id = "osm-c1-2-b", headingDeg = 250.0)
        assertEquals(2, HazardMerge.dedupe(listOf(f, b)).size)
    }

    @Test fun demoRouteFromRealRoadsNearAnyLocation() {
        val hz = OsmHazardBuilder.build(pune).hazards
        val route = DemoRouteBuilder.build(pune.ways, hz, 18.5200, 73.8500, targetLengthM = 3000.0, minLengthM = 800.0, seed = 7)
        assertNotNull(route)
        var len = 0.0
        for (i in 1 until route.size) {
            val d = Geo.distanceM(route[i - 1].lat, route[i - 1].lon, route[i].lat, route[i].lon)
            assertTrue(d < 300, "consecutive points are road vertices"); len += d
        }
        assertTrue(len >= 800, "length $len (the recorded fixture covers only ~1.1 km × 1.1 km)")
        println("demo route on recorded Pune roads: ${route.size} points, ${len.toInt()} m")
        assertEquals(route, DemoRouteBuilder.build(pune.ways, hz, 18.5200, 73.8500, targetLengthM = 3000.0, minLengthM = 800.0, seed = 7), "deterministic per seed")
        // far from any road → null (the app then uses the bundled fallback path)
        assertNull(DemoRouteBuilder.build(pune.ways, hz, 10.0, 10.0))
        // the simulated ride runs on it through the real engine
        val demo = com.brakebol.engine.demo.DemoRide(route.map { it.lat to it.lon }, hz, 1)
        val engine = WarningEngine(hz); var t = 1_800_000_000_000L; var guard = 0
        while (!demo.finished && guard++ < 4000) { engine.process(demo.step(t), Conditions()); t += 1000 }
        assertTrue(demo.finished)
    }

    @Test fun queryContainsBboxAndAllFeatureClasses() {
        val q = OverpassQuery.build(BBox(18.515, 73.845, 18.525, 73.855))
        listOf("[bbox:18.51500,73.84500,18.52500,73.85500]", "traffic_calming", "\"highway\"=\"crossing\"", "hazard",
            "out body geom", "out center tags", "node[\"shop\"]").forEach { assertTrue(it in q, it) }
        File("build").mkdirs()
        File("build/overpass_query_pune.txt").writeText(q) // used by the live check script (same text the app sends)
    }

    /** Opt-in: BRAKEBOL_LIVE_JSON=path1:path2 – parses responses fetched live from Overpass with the app's query. */
    @Test fun liveOverpassResponses() {
        val paths = System.getenv("BRAKEBOL_LIVE_JSON")
        Assume.assumeTrue("set BRAKEBOL_LIVE_JSON to run", !paths.isNullOrBlank())
        for (p in paths!!.split(':')) {
            val r = OverpassParser.parse(File(p).readText())
            val out = OsmHazardBuilder.build(r)
            println("LIVE $p: nodes=${r.nodes.size} ways=${r.ways.size} places=${r.places.size} osmBase=${r.osmBase} -> ${out.stats} total=${out.hazards.size}")
            assertTrue(r.ways.isNotEmpty())
        }
    }
}
