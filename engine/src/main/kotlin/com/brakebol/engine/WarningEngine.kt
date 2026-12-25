package com.brakebol.engine

import kotlin.math.max

/** One GPS fix. [bearingDeg] may be null (no GPS bearing). */
data class Fix(
    val lat: Double,
    val lon: Double,
    val speedKmh: Double,
    val bearingDeg: Double?,
    val accuracyM: Double,
    val timeMs: Long,
)

/** Riding conditions. [minuteOfDay] is local time; [isDark] true after sunset / before sunrise. */
data class Conditions(
    val rain: Boolean = false,
    val fog: Boolean = false,
    val minuteOfDay: Int = 12 * 60,
    val isDark: Boolean = false,
) {
    val badWeather: Boolean get() = rain || fog
}

enum class AlertLevel { GENTLE, WARN, STRONG }

data class Alert(
    val hazard: Hazard,
    val level: AlertLevel,
    val message: String,
    val distanceM: Double,
    val effectiveSafeKmh: Double,
    val speedKmh: Double,
    val timeMs: Long,
)

/** One completed pass of a spot – the raw material of the Warning Report Card. */
data class PassRecord(
    val hazardId: String,
    val timeMs: Long,
    /** Speed logged ~200 m before the spot (null if tracking started closer than that). */
    val approachSpeedKmh: Double?,
    /** Speed at the closest point to the spot. */
    val spotSpeedKmh: Double,
    val alerted: Boolean,
    val alertLevel: AlertLevel?,
    /** Safe speed in force during this pass (already reduced for rain/fog). */
    val safeSpeedKmh: Double,
    val rain: Boolean,
    val fog: Boolean,
    val closestM: Double,
    /** Approach profile: (metres to the spot – positive before it, negative after – , speed km/h), one per fix. */
    val profile: List<ProfilePoint> = emptyList(),
    /** Distance to the spot when the alert played (null = no alert). */
    val alertAtM: Double? = null,
    /** Alert settings in force for this pass (report card "after change" evaluation). */
    val wordingVariant: Int = 0,
    val spotMultiplier: Double = 1.0,
    /** False for SIMULATED baseline passes over a not-yet-published spot. */
    val published: Boolean = true,
) {
    val success: Boolean get() = spotSpeedKmh <= safeSpeedKmh
}

data class ProfilePoint(val distanceM: Double, val speedKmh: Double)

data class NextHazard(val hazard: Hazard, val distanceM: Double, val effectiveSafeKmh: Double)

data class StepResult(
    val accepted: Boolean,
    val rejectReason: String? = null,
    val alerts: List<Alert> = emptyList(),
    val passes: List<PassRecord> = emptyList(),
    val next: NextHazard? = null,
    val bearingDeg: Double? = null,
)

/** Pure formulas, exposed for tests and the UI. */
object WarningMath {
    /** d = max(100, v·2.5 + max(0, v² − vs²) / (2·2.0)), speeds in m/s. */
    fun baseDistanceM(speedKmh: Double, safeKmh: Double, cfg: EngineConfig = EngineConfig.DEFAULT): Double {
        val v = speedKmh / 3.6
        val vs = safeKmh / 3.6
        return max(cfg.minWarnDistanceM, v * cfg.reactionTimeS + max(0.0, v * v - vs * vs) / (2 * cfg.decelMps2))
    }

    fun effectiveSafeKmh(safeKmh: Double, c: Conditions, cfg: EngineConfig = EngineConfig.DEFAULT): Double =
        if (c.badWeather) safeKmh * cfg.weatherSafeSpeedFactor else safeKmh

    /** Distance with the rain/fog adjustments applied (lower safe speed, ×1.4 distance). */
    fun warningDistanceM(
        speedKmh: Double, safeKmh: Double, c: Conditions, cfg: EngineConfig = EngineConfig.DEFAULT, spotMultiplier: Double = 1.0,
    ): Double {
        val vs = effectiveSafeKmh(safeKmh, c, cfg)
        val d = baseDistanceM(speedKmh, vs, cfg) * cfg.alertDistanceMultiplier.coerceAtLeast(1.0) * spotMultiplier.coerceAtLeast(1.0)
        return if (c.badWeather) d * cfg.weatherDistanceFactor else d
    }

    fun isAhead(fromLat: Double, fromLon: Double, travelBearing: Double, h: Hazard, cfg: EngineConfig = EngineConfig.DEFAULT): Boolean {
        val toHazard = Geo.bearingDeg(fromLat, fromLon, h.lat, h.lon)
        if (Geo.angleDiff(travelBearing, toHazard) > cfg.aheadToleranceDeg) return false
        val hd = h.headingDeg ?: return true
        return Geo.angleDiff(travelBearing, hd) <= cfg.headingToleranceDeg
    }

    /**
     * Which alert (if any) this hazard deserves at this speed. Distance is checked by the caller.
     * - Speeding (> safe + 5): WARN; STRONG for crossings in school/market hours or after dark;
     *   GENTLE for unverified spots that are neither crossings nor known dangerous.
     * - Not speeding: crossings and known dangerous spots get a gentle caution
     *   (crossings in school/market hours or after dark get a WARN). Votes never silence a known dangerous spot.
     */
    fun alertLevel(h: Hazard, speedKmh: Double, c: Conditions, cfg: EngineConfig = EngineConfig.DEFAULT): AlertLevel? {
        val safe = effectiveSafeKmh(h.safeSpeedKmh, c, cfg)
        val speeding = speedKmh > safe + cfg.warnMarginKmh
        val crossingStrong = h.type == HazardType.CROSSING && (c.isDark || cfg.inCrossingHours(c.minuteOfDay, h.zones))
        return when {
            speeding && crossingStrong -> AlertLevel.STRONG
            speeding && h.label == VoteLabel.UNVERIFIED && !h.knownDangerous && h.type != HazardType.CROSSING -> AlertLevel.GENTLE
            speeding -> AlertLevel.WARN
            speedKmh < cfg.cautionMinSpeedKmh -> null
            crossingStrong -> AlertLevel.WARN
            h.type == HazardType.CROSSING || h.knownDangerous -> AlertLevel.GENTLE
            else -> null
        }
    }
}

/**
 * Stateful engine for one ride. Feed it fixes in time order with [process]; it returns alerts to speak,
 * completed passes to log and the next hazard to show. One alert per spot per pass. Poor fixes are ignored.
 */
class WarningEngine(
    hazards: List<Hazard>,
    private val cfg: EngineConfig = EngineConfig.DEFAULT,
) {
    private var hazards: List<Hazard> = hazards
    private var lastFix: Fix? = null
    private var lastBearing: Double? = null

    private class Track(val hazardId: String) {
        var approachSpeed: Double? = null
        var minDist = Double.MAX_VALUE
        var spotSpeed = 0.0
        var spotTime = 0L
        var alerted = false
        var level: AlertLevel? = null
        var safe = 0.0
        var rain = false
        var fog = false
        var done = false
        var alertAt: Double? = null
        var pastClosest = false
        val profile = ArrayList<ProfilePoint>()
    }

    private val tracks = HashMap<String, Track>()

    fun updateHazards(list: List<Hazard>) { hazards = list }

    fun process(fix: Fix, c: Conditions): StepResult {
        if (fix.accuracyM > cfg.maxGpsAccuracyM) return StepResult(false, "poor accuracy ${fix.accuracyM} m")
        val prev = lastFix
        if (prev != null) {
            val dt = (fix.timeMs - prev.timeMs) / 1000.0
            if (dt <= 0) return StepResult(false, "out of order")
            val moved = Geo.distanceM(prev.lat, prev.lon, fix.lat, fix.lon)
            if (moved / dt * 3.6 > cfg.maxPlausibleSpeedKmh) return StepResult(false, "implausible jump")
        }
        val bearing = resolveBearing(fix, prev)
        lastFix = fix

        val alerts = ArrayList<Alert>()
        val passes = ArrayList<PassRecord>()
        var next: NextHazard? = null

        for (h in hazards) {
            val d = Geo.distanceM(fix.lat, fix.lon, h.lat, h.lon)
            if (d > cfg.nextHazardLookaheadM && tracks[h.id] == null) continue
            val ahead = bearing != null && WarningMath.isAhead(fix.lat, fix.lon, bearing, h, cfg)
            val effSafe = WarningMath.effectiveSafeKmh(h.safeSpeedKmh, c, cfg)
            if (ahead && d <= cfg.nextHazardLookaheadM && (next == null || d < next.distanceM)) {
                val t = tracks[h.id]
                if (t == null || !t.done) next = NextHazard(h, d, effSafe)
            }

            var t = tracks[h.id]
            if (t != null && t.done) {
                if (d > cfg.passResetM) tracks.remove(h.id)
                continue
            }
            if (t == null) {
                if (!ahead || d > cfg.trackStartM) continue
                t = Track(h.id).also { tracks[h.id] = it }
            }
            t.safe = effSafe; t.rain = c.rain; t.fog = c.fog

            if (t.approachSpeed == null && d <= cfg.approachLogM) t.approachSpeed = fix.speedKmh

            if (h.published && !t.alerted && ahead && t.minDist > cfg.atSpotRadiusM) {
                val level = WarningMath.alertLevel(h, fix.speedKmh, c, cfg)
                if (level != null && d <= WarningMath.warningDistanceM(fix.speedKmh, h.safeSpeedKmh, c, cfg, h.alertDistanceMultiplier)) {
                    t.alerted = true; t.level = level; t.alertAt = d
                    alerts += Alert(h, level, Messages.forHazard(h.type, c.rain, c.fog, h.wordingVariant, effSafe), d, effSafe,
                        fix.speedKmh, fix.timeMs)
                }
            }

            if (d < t.minDist) { t.minDist = d; t.spotSpeed = fix.speedKmh; t.spotTime = fix.timeMs }
            if (!t.pastClosest && d > t.minDist + 3) t.pastClosest = true
            if (t.profile.size < 600) t.profile += ProfilePoint(if (t.pastClosest) -d else d, fix.speedKmh)

            val leaving = d > t.minDist + cfg.passExitExtraM
            if (leaving) {
                if (t.minDist <= cfg.maxPassMissM) {
                    passes += PassRecord(h.id, t.spotTime, t.approachSpeed, t.spotSpeed, t.alerted, t.level,
                        t.safe, t.rain, t.fog, t.minDist, t.profile.toList(), t.alertAt, h.wordingVariant,
                        h.alertDistanceMultiplier.coerceAtLeast(1.0), h.published)
                    t.done = true
                } else if (d > cfg.trackStartM + 100) {
                    tracks.remove(h.id) // turned away without passing the spot
                }
            }
        }
        alerts.sortBy { it.distanceM }
        return StepResult(true, null, alerts, passes, next, bearing)
    }

    private fun resolveBearing(fix: Fix, prev: Fix?): Double? {
        if (fix.bearingDeg != null && fix.speedKmh >= cfg.minSpeedForGpsBearingKmh) {
            lastBearing = fix.bearingDeg; return lastBearing
        }
        if (prev != null && Geo.distanceM(prev.lat, prev.lon, fix.lat, fix.lon) >= cfg.minMoveForBearingM) {
            lastBearing = Geo.bearingDeg(prev.lat, prev.lon, fix.lat, fix.lon)
        }
        return lastBearing
    }
}

/** Break reminder after 2 h of riding ("थोड़ा आराम कर लें"). This is a timer, NOT sleep detection. */
class BreakReminder(private val cfg: EngineConfig = EngineConfig.DEFAULT) {
    var ridingMs = 0L; private set
    private var lastTime: Long? = null
    private var stoppedSince: Long? = null
    private var nextAt = cfg.breakAfterMs

    /** Returns the Hindi reminder once each time another 2 h of riding has accumulated. */
    fun update(timeMs: Long, speedKmh: Double): String? {
        val lt = lastTime
        lastTime = timeMs
        if (lt == null) return null
        val dt = (timeMs - lt).coerceIn(0, 10_000)
        if (speedKmh >= cfg.ridingSpeedKmh) {
            ridingMs += dt; stoppedSince = null
        } else {
            val s = stoppedSince ?: timeMs.also { stoppedSince = it }
            if (timeMs - s >= cfg.restResetMs) { ridingMs = 0; nextAt = cfg.breakAfterMs }
        }
        if (ridingMs >= nextAt) { nextAt += cfg.breakAfterMs; return Messages.BREAK }
        return null
    }
}
