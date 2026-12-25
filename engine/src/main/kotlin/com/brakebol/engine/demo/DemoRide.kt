package com.brakebol.engine.demo

import com.brakebol.engine.Alert
import com.brakebol.engine.Fix
import com.brakebol.engine.Geo
import com.brakebol.engine.Hazard
import com.brakebol.engine.HazardType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** How a SIMULATED rider responds at one spot. */
enum class Reaction { COMPLY, PARTIAL, IGNORE }

/**
 * A simulated rider's habits (all SIMULATED – a behaviour model, not measured data). Seeded so a run is repeatable.
 * [compliance] = how likely this rider is to follow a warning; [cruiseKmh] = preferred speed on open road.
 */
data class RiderProfile(
    val compliance: Double,
    val cruiseKmh: Double,
    /** Typical braking deceleration, m/s² (≈1.5 gentle … 3.5 hard). */
    val brakeMps2: Double,
    /** Typical reaction time after a warning, s. */
    val reactionS: Double,
    val accelMps2: Double,
) {
    companion object {
        fun random(rnd: Random) = RiderProfile(
            compliance = 0.55 + rnd.nextDouble() * 0.4,
            cruiseKmh = 36.0 + rnd.nextDouble() * 18.0,
            brakeMps2 = 1.6 + rnd.nextDouble() * 1.6,
            reactionS = 0.7 + rnd.nextDouble() * 1.0,
            accelMps2 = 1.0 + rnd.nextDouble() * 0.8,
        )
    }
}

/**
 * The behaviour model behind SIMULATED rides. Pure and deterministic for a given [Random].
 * - After an alert the rider COMPLIES (brakes after a reaction time to a few km/h under the safe speed),
 *   brakes PARTIALLY (ends a few km/h above it), or IGNORES it (eases off a little).
 *   P(comply) = rider compliance × spot factor, + 0.15 for the alternate wording and + 0.10 for earlier timing
 *   (assumptions of the model: more attention / more time to react).
 * - Without an alert (baseline passes before a spot is published) a rider who knows the spot sometimes slows
 *   by sight at ~60 m with harder braking – usually too late to reach the safe speed.
 */
object RiderModel {
    /** Stable per-spot factor 0.35…1.0 (some spots are simply harder to slow down for). */
    fun spotFactor(hazardId: String): Double {
        val h = (hazardId.hashCode().toLong() and 0xffff) / 65535.0
        return 0.35 + 0.65 * h
    }

    fun complyProbability(rider: RiderProfile, hazard: Hazard): Double {
        var p = rider.compliance * spotFactor(hazard.id)
        if (hazard.wordingVariant == 1) p += 0.15
        if (hazard.alertDistanceMultiplier >= 1.3) p += 0.10
        return p.coerceIn(0.02, 0.97)
    }

    fun reactToAlert(rider: RiderProfile, hazard: Hazard, rnd: Random): Reaction {
        val p = complyProbability(rider, hazard)
        val x = rnd.nextDouble()
        return when {
            x < p -> Reaction.COMPLY
            x < p + (1 - p) * 0.5 -> Reaction.PARTIAL
            else -> Reaction.IGNORE
        }
    }

    /** Baseline (no alert): does the rider slow by sight? */
    fun slowsBySight(rider: RiderProfile, hazard: Hazard, rnd: Random): Boolean =
        rnd.nextDouble() < 0.35 * rider.compliance * spotFactor(hazard.id) + if (hazard.type == HazardType.SPEED_BREAKER) 0.35 else 0.0

    /** Target speed at the spot for a reaction. */
    fun targetKmh(r: Reaction, safeKmh: Double, cruiseKmh: Double, rnd: Random): Double = when (r) {
        Reaction.COMPLY -> max(8.0, safeKmh - 2 - rnd.nextDouble() * 5)
        Reaction.PARTIAL -> safeKmh + 4 + rnd.nextDouble() * 8
        Reaction.IGNORE -> max(safeKmh + 8, cruiseKmh - 4 - rnd.nextDouble() * 4)
    }
}

/**
 * SIMULATED ride along a path of real OpenStreetMap road geometry – built near the rider's location by
 * [com.brakebol.engine.osm.DemoRouteBuilder], or the bundled fallback path when there is no GPS fix. Speeds are invented
 * by [RiderModel]: the simulated rider reacts to the alerts the real engine actually plays ([onAlerts]) with a
 * realistic reaction time and deceleration, so some passes slow down to the safe speed and some do not.
 * Each [step] is one simulated second. Nothing here is recorded data.
 */
class DemoRide(
    path: List<Pair<Double, Double>>,
    hazards: List<Hazard>,
    run: Int,
    val rider: RiderProfile? = null,
) {
    private val pts = path
    private val cum = DoubleArray(pts.size)
    val lengthM: Double
    private val rnd = Random(java.util.Random(run * 1_000_003L + 77).nextLong()) // decorrelate nearby seeds
    private val me: RiderProfile = rider ?: RiderProfile.random(rnd)

    private class Spot(val hazard: Hazard, val atM: Double, val rough: Boolean) {
        var reaction: Reaction? = null
        var targetKmh = 0.0
        var brakeFromS = 0.0
        var decel = 2.0
        var sightChecked = false
    }
    private val spots: List<Spot>

    init {
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + Geo.distanceM(pts[i - 1].first, pts[i - 1].second, pts[i].first, pts[i].second)
        lengthM = cum.last()
        spots = hazards.mapNotNull { h ->
            val (d, at) = nearestOnPath(h.lat, h.lon)
            if (d > 50) null else Spot(h, at, h.type == HazardType.POTHOLE || h.type == HazardType.BROKEN_ROAD)
        }.sortedBy { it.atM }
    }

    private var posM = 0.0
    private var speedKmh = 0.0
    private var clockS = 0.0
    private var cruiseNow = me.cruiseKmh
    var stopping = false
    val finished: Boolean get() = posM >= lengthM - 1 || (stopping && speedKmh <= 0.1)
    val positionM: Double get() = posM
    val path: List<Pair<Double, Double>> get() = pts

    /** Closest point of the path to a spot (projected onto segments): (distance m, position along the path m). */
    private fun nearestOnPath(lat: Double, lon: Double): Pair<Double, Double> {
        var best = Double.MAX_VALUE; var at = 0.0
        val kx = 111_320.0 * kotlin.math.cos(Math.toRadians(lat)); val ky = 110_540.0
        for (i in 1 until pts.size) {
            val ax = (pts[i - 1].second - lon) * kx; val ay = (pts[i - 1].first - lat) * ky
            val bx = (pts[i].second - lon) * kx; val by = (pts[i].first - lat) * ky
            val dx = bx - ax; val dy = by - ay; val len2 = dx * dx + dy * dy
            val t = if (len2 <= 0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val d = kotlin.math.hypot(ax + t * dx, ay + t * dy)
            if (d < best) { best = d; at = cum[i - 1] + t * (cum[i] - cum[i - 1]) }
        }
        return best to at
    }

    /** Tell the simulated rider which alerts the engine just played; it decides how to react to each. */
    fun onAlerts(alerts: List<Alert>) {
        for (a in alerts) {
            val s = spots.firstOrNull { it.hazard.id == a.hazard.id && it.reaction == null } ?: continue
            if (s.atM - posM < -10) continue
            val r = RiderModel.reactToAlert(me, a.hazard, rnd)
            s.reaction = r
            s.targetKmh = RiderModel.targetKmh(r, a.effectiveSafeKmh, cruiseNow, rnd)
            s.brakeFromS = clockS + me.reactionS * (0.8 + rnd.nextDouble() * 0.4)
            s.decel = when (r) {
                Reaction.COMPLY -> me.brakeMps2 * (0.85 + rnd.nextDouble() * 0.3)
                Reaction.PARTIAL -> me.brakeMps2 * 0.7
                Reaction.IGNORE -> 1.0
            }
        }
    }

    /** Reactions decided so far, by hazard id (for tests and the simulation log). */
    fun reactions(): Map<String, Reaction?> = spots.associate { it.hazard.id to it.reaction }

    private fun targetAndDecel(): Pair<Double, Double> {
        if (stopping) return 0.0 to 2.5
        var target = cruiseNow
        var decel = 2.0
        if (lengthM - posM < 120) target = min(target, (lengthM - posM) / 4)
        for (s in spots) {
            val toSpot = s.atM - posM
            if (toSpot < -15 || toSpot > 450) continue
            if (s.reaction != null) {
                if (clockS >= s.brakeFromS && toSpot > -15 && s.targetKmh < target) { target = s.targetKmh; decel = s.decel }
            } else if (toSpot in -15.0..60.0) {
                // no alert (baseline pass, or a spot below the trigger speed): some riders slow by sight, late and hard
                if (!s.sightChecked) {
                    s.sightChecked = true
                    if (RiderModel.slowsBySight(me, s.hazard, rnd)) {
                        s.reaction = Reaction.PARTIAL
                        s.targetKmh = s.hazard.safeSpeedKmh - 6 + rnd.nextDouble() * 12
                        s.brakeFromS = clockS + 0.4
                        s.decel = me.brakeMps2 + 0.8
                    }
                }
            }
        }
        return max(0.0, target) to decel
    }

    /** True when the simulated phone would feel a jolt now (rough spots only, labelled simulated). */
    fun simulatedJoltHere(): Boolean = spots.any { it.rough && abs(it.atM - posM) < 6 && speedKmh >= 10 }

    /** Advance one simulated second and return the fix. */
    fun step(timeMs: Long): Fix {
        if (rnd.nextDouble() < 0.05) cruiseNow = (me.cruiseKmh + (rnd.nextDouble() - 0.5) * 8).coerceAtLeast(20.0)
        val (target, decel) = targetAndDecel()
        speedKmh = if (target > speedKmh) min(target, speedKmh + me.accelMps2 * 3.6 + (rnd.nextDouble() - 0.5) * 0.6)
        else max(target, speedKmh - decel * 3.6)
        speedKmh = max(0.0, speedKmh)
        posM = min(lengthM, posM + speedKmh / 3.6)
        clockS += 1.0
        val (lat, lon, brg) = pointAt(posM)
        return Fix(lat, lon, speedKmh, brg, 5.0, timeMs)
    }

    fun pointAt(d: Double): Triple<Double, Double, Double> {
        var i = cum.indexOfFirst { it >= d }.let { if (it <= 0) 1 else it }
        i = min(i, pts.size - 1)
        val a = pts[i - 1]; val b = pts[i]
        val seg = cum[i] - cum[i - 1]
        val f = if (seg <= 0) 0.0 else (d - cum[i - 1]) / seg
        return Triple(a.first + (b.first - a.first) * f, a.second + (b.second - a.second) * f,
            Geo.bearingDeg(a.first, a.second, b.first, b.second))
    }

    val progress: Double get() = posM / lengthM
}
