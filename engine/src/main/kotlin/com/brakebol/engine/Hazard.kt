package com.brakebol.engine

import kotlin.math.*

enum class HazardType(val key: String, val english: String, val hindi: String, val defaultSafeKmh: Double) {
    SHARP_CURVE("sharp_curve", "Sharp curve", "तीखा मोड़", 25.0),
    SPEED_BREAKER("speed_breaker", "Speed breaker", "स्पीड ब्रेकर", 15.0),
    POTHOLE("pothole", "Pothole", "गड्ढा", 20.0),
    BROKEN_ROAD("broken_road", "Broken road", "खराब सड़क", 25.0),
    POOR_LIGHTING("poor_lighting", "Poor lighting", "कम रोशनी", 30.0),
    CROSSING("crossing", "Crossing", "लोग सड़क पार करते हैं", 25.0);

    companion object {
        fun fromKey(k: String): HazardType = entries.firstOrNull { it.key == k } ?: BROKEN_ROAD
    }
}

/** Where a spot came from. The [english] label is shown on every hazard in the app. */
enum class HazardSource(val key: String, val english: String, val priority: Int) {
    OSM("openstreetmap", "OpenStreetMap", 2),
    RIDER_REPORT("rider_report", "Community report", 4),
    SENSOR_JOLTS("sensor_jolts", "Sensor", 3),
    OFFICIAL("official", "Official record", 5),
    /** Fallback demo spots – only ever used in SIMULATED rides. */
    SAMPLE_DEMO("sample_demo", "Demo (simulated)", 1);

    companion object {
        fun fromKey(k: String): HazardSource = entries.firstOrNull { it.key == k } ?: RIDER_REPORT
    }
}

enum class VoteLabel(val key: String, val english: String) {
    UNVERIFIED("unverified", "Unverified"),
    RISKY("risky", "Risky"),
    LOW_RISK("low_risk", "Low risk");

    companion object {
        fun fromKey(k: String): VoteLabel = entries.firstOrNull { it.key == k } ?: UNVERIFIED
    }
}

/** Zones that change when a crossing deserves a stronger warning (from OpenStreetMap amenities/shops). */
enum class Zone(val key: String, val english: String) {
    SCHOOL("school", "School zone"),
    MARKET("market", "Market zone");

    companion object {
        fun parse(csv: String?): Set<Zone>? =
            csv?.split(',')?.mapNotNull { k -> entries.firstOrNull { it.key == k.trim() } }?.toSet()

        fun toCsv(z: Set<Zone>?): String? = z?.joinToString(",") { it.key }
    }
}

/**
 * A risky spot. [headingDeg] = direction of travel the hazard applies to (0 = north, clockwise);
 * null means it applies in both/all directions.
 * [zones]: null = unknown (community reports, demo spots) → crossings use every school AND market hour range;
 * a set (possibly empty) = known from OpenStreetMap → crossings get the stronger warning only in the hours of
 * the zones they are in (plus after dark, always).
 */
data class Hazard(
    val id: String,
    val lat: Double,
    val lon: Double,
    val headingDeg: Double?,
    val type: HazardType,
    val safeSpeedKmh: Double,
    val source: HazardSource,
    val knownDangerous: Boolean,
    val label: VoteLabel = VoteLabel.UNVERIFIED,
    val name: String = "",
    val zones: Set<Zone>? = null,
    /**
     * Per-spot "earlier timing" from the Warning Report Card's *Change the alert* step (≥ 1.0; values below are
     * ignored, so a change can only make this spot's warning earlier).
     */
    val alertDistanceMultiplier: Double = 1.0,
    /** Per-spot wording: 0 = the spec sentence, 1 = the report card's alternate wording (spec sentence kept intact). */
    val wordingVariant: Int = 0,
    /**
     * False only for SIMULATED "before publishing" baseline passes: the spot is tracked so the pass is logged, but it
     * is not yet known to riders, so no alert exists for it. Every real spot the app knows is published – BrakeBol
     * never withholds a warning to create a comparison.
     */
    val published: Boolean = true,
)

object Geo {
    private const val R = 6_371_008.8

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val h = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * R * asin(min(1.0, sqrt(h)))
    }

    /** Initial bearing from point 1 to point 2, degrees in [0, 360). */
    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Smallest absolute difference between two bearings, in [0, 180]. */
    fun angleDiff(a: Double, b: Double): Double {
        val d = abs(((a - b) % 360 + 540) % 360 - 180)
        return d
    }

    /** Point at distance/bearing from a start point (used by the demo simulator and tests). */
    fun destination(lat: Double, lon: Double, bearingDeg: Double, distanceM: Double): Pair<Double, Double> {
        val d = distanceM / R; val b = Math.toRadians(bearingDeg)
        val p1 = Math.toRadians(lat); val l1 = Math.toRadians(lon)
        val p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(b))
        val l2 = l1 + atan2(sin(b) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return Math.toDegrees(p2) to Math.toDegrees(l2)
    }
}
