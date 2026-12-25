package com.brakebol.engine

/**
 * The ONE place where every tunable number of the BrakeBol engine lives.
 * These are starting values from the project spec, not field-calibrated values.
 * Change them here (or pass a modified copy) – nothing else in the engine hard-codes thresholds.
 */
data class EngineConfig(
    // ---------- Warning trigger ----------
    /** Warn when speed > safe speed + this margin (km/h). */
    val warnMarginKmh: Double = 5.0,
    /** Warning distance never goes below this (metres). */
    val minWarnDistanceM: Double = 100.0,
    /** Reaction time used in the distance formula (seconds). */
    val reactionTimeS: Double = 2.5,
    /** Comfortable deceleration used in the distance formula (m/s²). */
    val decelMps2: Double = 2.0,
    /**
     * Rider setting: warn earlier by multiplying the warning distance (1.0 = spec formula). Values below 1.0
     * are ignored, so the setting can only make warnings earlier, never later.
     */
    val alertDistanceMultiplier: Double = 1.0,
    /** Gentle cautions (crossings, known dangerous, unverified) only above this speed (km/h). */
    val cautionMinSpeedKmh: Double = 10.0,

    // ---------- Rain / fog ----------
    val weatherDistanceFactor: Double = 1.4,
    /** Safe speed is multiplied by this in rain or fog (20 % lower). */
    val weatherSafeSpeedFactor: Double = 0.8,

    // ---------- Direction ----------
    /** A hazard counts as "ahead" if the bearing to it is within ± this of the travel bearing (deg). */
    val aheadToleranceDeg: Double = 50.0,
    /** For one-way hazards: travel bearing must be within ± this of the hazard heading (deg). */
    val headingToleranceDeg: Double = 60.0,
    /** Below this speed the GPS bearing is unreliable; we derive it from successive fixes (km/h). */
    val minSpeedForGpsBearingKmh: Double = 5.0,
    /** Minimum movement before a derived bearing is trusted (m). */
    val minMoveForBearingM: Double = 5.0,

    // ---------- GPS quality ----------
    /** Fixes with reported accuracy worse than this are ignored (m). */
    val maxGpsAccuracyM: Double = 25.0,
    /** Fixes implying a jump faster than this from the previous fix are ignored (km/h). */
    val maxPlausibleSpeedKmh: Double = 160.0,

    // ---------- Pass tracking / logging ----------
    /** Start tracking a hazard pass when it is ahead and within this distance (m). */
    val trackStartM: Double = 450.0,
    /** Log the approach speed at about this distance before the spot (m). */
    val approachLogM: Double = 200.0,
    /** Counts as "at the spot" inside this radius (m). */
    val atSpotRadiusM: Double = 30.0,
    /** A pass whose closest point is farther than this is treated as "did not pass" (m). */
    val maxPassMissM: Double = 50.0,
    /** A pass is closed once the rider is this much farther than the closest point (m). */
    val passExitExtraM: Double = 20.0,
    /** A new pass of the same spot is possible only after moving this far away (m). */
    val passResetM: Double = 300.0,
    /** Next-hazard display looks this far ahead (m). */
    val nextHazardLookaheadM: Double = 1500.0,

    // ---------- Crossings ----------
    /** School hours as minute-of-day ranges [start, end). */
    val schoolHours: List<IntRange> = listOf(7 * 60 until 9 * 60, 13 * 60 until 15 * 60),
    /** Market hours as minute-of-day ranges [start, end). */
    val marketHours: List<IntRange> = listOf(17 * 60 until 21 * 60),

    /**
     * When a crossing's zones are known from OpenStreetMap, use only those zones' hours (school zone → school
     * hours, market zone → market hours, neither → after dark only). Crossings with unknown zones keep the
     * original rule: stronger in every school and market hour range.
     */
    val crossingHoursByZone: Boolean = true,

    // ---------- Break reminder (NOT sleep detection) ----------
    val breakAfterMs: Long = 2L * 60 * 60 * 1000,
    /** A stop at least this long resets the riding clock. */
    val restResetMs: Long = 15L * 60 * 1000,
    /** Speed above which time counts as riding (km/h). */
    val ridingSpeedKmh: Double = 5.0,

    // ---------- Votes ----------
    val minVoteRiders: Int = 5,
    val riskyShare: Double = 0.6,
    /** Vote weight halves every this many days (recent votes count more). */
    val voteHalfLifeDays: Double = 30.0,

    // ---------- Jolts ----------
    val joltMinSpeedKmh: Double = 10.0,
    /** Jolt if vertical deviation > max(k × own std-dev, absolute floor). */
    val joltSigmaK: Double = 4.0,
    val joltMinAbsMps2: Double = 3.0,
    /** Gyro magnitude above this = tilting / handling, not a road jolt (rad/s). */
    val joltMaxGyroRadS: Double = 2.0,
    /** Total acceleration below this = free fall (phone dropped) (m/s²). */
    val freeFallMps2: Double = 3.0,
    /** Ignore everything for this long after a drop (ms). */
    val dropHoldMs: Long = 1500,
    /** Samples needed to learn the phone's own baseline. */
    val joltWarmupSamples: Int = 100,
    /** Baseline smoothing factor (EWMA). */
    val joltBaselineAlpha: Double = 0.02,
    /** Minimum time between two jolts (ms). */
    val joltRefractoryMs: Long = 1000,
    /** A jolt within this distance of a hazard is attached to that hazard's pass (m). */
    val joltAttachRadiusM: Double = 40.0,

    // ---------- Broken road ----------
    val brokenMinRiders: Int = 3,
    val brokenMinPassShare: Double = 0.5,
    /** Consecutive smooth passes (after the last jolt) needed to remove a broken-road mark… */
    val brokenRemoveSmoothPasses: Int = 10,
    /** …from at least this many different riders (never on one rider's data). */
    val brokenRemoveMinRiders: Int = 3,

    // ---------- Report card ----------
    val minAlertedPasses: Int = 5,
    val successShare: Double = 0.6,

    // ---------- Points ----------
    val pointsPerConfirmedReport: Int = 10,
    val dailyPointsCap: Int = 30,
    /** Wrong reports forgiven before trust starts dropping. */
    val freeWrongReports: Int = 1,
    val trustPenaltyPerWrong: Double = 0.15,
    val minTrust: Double = 0.2,
    val verifiedMinConfirmed: Int = 5,
    val verifiedMinTrust: Double = 0.8,

    // ---------- OpenStreetMap hazards (Overpass API) ----------
    /** Hazards are fetched and cached in square area tiles of this size (degrees, ≈2.2 km). */
    val osmTileDeg: Double = 0.02,
    /** On ride start / Map tab, make sure every tile within this distance of the rider is cached (m). */
    val osmPrefetchRadiusM: Double = 2500.0,
    /** While riding, refresh when a tile within this distance is missing (rider left the cached area) (m). */
    val osmRefreshRadiusM: Double = 1200.0,
    /** Cached tiles older than this are refetched when online (ms). */
    val osmTileMaxAgeMs: Long = 14L * 24 * 60 * 60 * 1000,
    /** Overpass usage policy: never send two requests closer together than this (ms). */
    val osmMinRequestGapMs: Long = 30_000,
    /** Road classes used for sharp-curve detection (OSM highway=*). */
    val curveHighwayClasses: Set<String> = setOf(
        "motorway", "trunk", "primary", "secondary", "tertiary", "unclassified",
        "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link",
    ),
    /** Bearing is measured over this distance before and after each road vertex (m). */
    val curveArmM: Double = 35.0,
    /** Minimum arm length near the ends of a way (m). */
    val curveMinArmM: Double = 20.0,
    /** A vertex is a sharp curve when the bearing changes by at least this much over 2 × arm (deg). */
    val curveMinTurnDeg: Double = 45.0,
    /** Lateral acceleration used to turn a curve radius into a safe speed, v = sqrt(a·R) (m/s²). */
    val curveLateralAccelMps2: Double = 2.0,
    val curveMinSafeKmh: Double = 15.0,
    val curveMaxSafeKmh: Double = 35.0,
    /** Curves on the same way closer than this are one curve (the sharpest vertex wins) (m). */
    val curveMergeM: Double = 60.0,
    /** A crossing within this distance of a school / marketplace is in that zone (m). */
    val zoneRadiusM: Double = 150.0,
    /** A crossing with at least this many shops within [marketShopRadiusM] is in a market zone. */
    val marketMinShops: Int = 8,
    val marketShopRadiusM: Double = 100.0,
    /** Same-type spots closer than this are merged; the more trusted source wins (m). */
    val dedupeRadiusM: Double = 25.0,
) {
    fun inCrossingHours(minuteOfDay: Int): Boolean =
        schoolHours.any { minuteOfDay in it } || marketHours.any { minuteOfDay in it }

    /** Crossing hours for a hazard with [zones] (null = unknown → every school and market range). */
    fun inCrossingHours(minuteOfDay: Int, zones: Set<Zone>?): Boolean {
        if (zones == null || !crossingHoursByZone) return inCrossingHours(minuteOfDay)
        return (Zone.SCHOOL in zones && schoolHours.any { minuteOfDay in it }) ||
            (Zone.MARKET in zones && marketHours.any { minuteOfDay in it })
    }

    companion object {
        val DEFAULT = EngineConfig()
    }
}
