package com.brakebol.engine

import com.brakebol.engine.demo.DemoRide
import java.io.File
import kotlin.test.*

/** Runs the SIMULATED demo ride over the fallback demo hazards through the real engine (no Android). */
class DemoRouteSimulationTest {
    internal fun dataFile(name: String): File =
        listOf(File("../data/$name"), File("data/$name")).first { it.exists() }

    internal fun route(): List<Pair<Double, Double>> {
        val txt = dataFile("demo/fallback_demo_route.json").readText()
        val arr = txt.substringAfter("\"points_lat_lon\"").substringAfter("[")
        return Regex("""\[\s*([-0-9.]+)\s*,\s*([-0-9.]+)\s*]""").findAll(arr).map { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }.toList()
    }

    internal fun hazards(): List<Hazard> {
        val txt = dataFile("demo/fallback_demo_hazards.json").readText()
        return Regex("""\{[^{}]*"id":\s*"([^"]+)"[^{}]*\}""").findAll(txt).map { m ->
            val o = m.value
            fun s(k: String) = Regex(""""$k":\s*"([^"]*)"""").find(o)!!.groupValues[1]
            fun d(k: String) = Regex(""""$k":\s*(null|[-0-9.]+)""").find(o)!!.groupValues[1].let { if (it == "null") null else it.toDouble() }
            Hazard(s("id"), d("lat")!!, d("lon")!!, d("heading_deg"), HazardType.fromKey(s("type")), d("safe_speed_kmh")!!,
                HazardSource.fromKey(s("source")), o.contains("\"known_dangerous\": true"), name = s("name"))
        }.toList()
    }

    @Test fun demoRideTriggersAlertsAndLogsPassesForOnRouteSpots() {
        val hz = hazards()
        assertEquals(12, hz.size)
        val r = route()
        assertTrue(r.size > 100)
        val results = (1..5).map { run ->
            val demo = DemoRide(r, hz, run)
            val engine = WarningEngine(hz)
            var t = 1_800_000_000_000L
            val alerts = ArrayList<Alert>(); val passes = ArrayList<PassRecord>()
            var guard = 0
            while (!demo.finished && guard++ < 5000) {
                val res = engine.process(demo.step(t), Conditions(minuteOfDay = 11 * 60))
                demo.onAlerts(res.alerts) // the simulated rider reacts to the alerts the engine really played
                alerts += res.alerts; passes += res.passes; t += 1000
            }
            println("run $run: ${alerts.size} alerts, ${passes.size} passes: " +
                passes.joinToString { "${it.hazardId}@${"%.0f".format(it.spotSpeedKmh)}${if (it.alerted) "!" else ""}" })
            assertTrue(guard < 5000, "demo did not finish")
            alerts to passes
        }
        // 10 spots are on the route; each run should pass all of them
        results.forEach { (_, p) -> assertEquals(10, p.map { it.hazardId }.toSet().size) }
        // never more than one alert per spot per run
        results.forEach { (a, _) -> assertEquals(a.size, a.map { it.hazard.id }.toSet().size) }
        // across runs both outcomes (slowed / did not) appear
        val all = results.flatMap { it.second }
        assertTrue(all.any { it.success } && all.any { !it.success })
    }
}
