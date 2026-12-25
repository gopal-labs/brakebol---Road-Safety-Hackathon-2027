package com.brakebol.engine

import kotlin.test.*

class WarningMathTest {
    private val cfg = EngineConfig.DEFAULT

    @Test fun distanceNeverBelow100() {
        assertEquals(100.0, WarningMath.baseDistanceM(20.0, 25.0), 1e-9)
        assertEquals(100.0, WarningMath.baseDistanceM(0.0, 25.0), 1e-9)
    }

    @Test fun distanceFormulaMatchesSpec() {
        // v = 72 km/h = 20 m/s, vs = 25 km/h = 6.944 m/s → 50 + (400 − 48.225)/4 = 137.94 m
        val vs = 25.0 / 3.6
        val expected = 20 * 2.5 + (400 - vs * vs) / 4.0
        assertEquals(expected, WarningMath.baseDistanceM(72.0, 25.0), 1e-6)
        assertEquals(137.94, WarningMath.baseDistanceM(72.0, 25.0), 0.01)
    }

    @Test fun noBrakingTermBelowSafeSpeed() {
        // v below vs → only reaction distance (54 km/h = 15 m/s → 37.5 m → floor 100); 180 km/h shows reaction-only
        val d = WarningMath.baseDistanceM(180.0, 200.0)
        assertEquals(50.0 * 2.5, d, 1e-9)
    }

    @Test fun rainOrFogMultipliesDistanceAndLowersSafeSpeed() {
        val rain = Conditions(rain = true)
        assertEquals(20.0, WarningMath.effectiveSafeKmh(25.0, rain), 1e-9)
        val vsRain = 20.0 / 3.6
        val expected = (20 * 2.5 + (400 - vsRain * vsRain) / 4.0) * 1.4
        assertEquals(expected, WarningMath.warningDistanceM(72.0, 25.0, rain), 1e-6)
        val fog = Conditions(fog = true)
        assertEquals(expected, WarningMath.warningDistanceM(72.0, 25.0, fog), 1e-6)
        assertEquals(140.0, WarningMath.warningDistanceM(10.0, 25.0, fog), 1e-9) // floor 100 × 1.4
        assertEquals(100.0, WarningMath.warningDistanceM(10.0, 25.0, Conditions()), 1e-9)
    }

    @Test fun speedTriggerNeedsMoreThanSafePlus5() {
        val h = hz(type = HazardType.SHARP_CURVE, safe = 25.0, label = VoteLabel.RISKY)
        assertNull(WarningMath.alertLevel(h, 30.0, Conditions()))      // exactly safe + 5: no
        assertEquals(AlertLevel.WARN, WarningMath.alertLevel(h, 30.1, Conditions()))
        // in rain the safe speed is 20 → trigger above 25
        assertEquals(AlertLevel.WARN, WarningMath.alertLevel(h, 26.0, Conditions(rain = true)))
        assertNull(WarningMath.alertLevel(h, 26.0, Conditions()))
    }

    @Test fun crossingsAndKnownDangerousGetGentleCautionBelowTrigger() {
        val crossing = hz(type = HazardType.CROSSING, safe = 25.0)
        assertEquals(AlertLevel.GENTLE, WarningMath.alertLevel(crossing, 20.0, Conditions(minuteOfDay = 11 * 60)))
        val known = hz(type = HazardType.SHARP_CURVE, safe = 25.0, known = true, label = VoteLabel.LOW_RISK)
        assertEquals(AlertLevel.GENTLE, WarningMath.alertLevel(known, 20.0, Conditions()))
        // ordinary curve below trigger: nothing
        assertNull(WarningMath.alertLevel(hz(type = HazardType.SHARP_CURVE, label = VoteLabel.RISKY), 20.0, Conditions()))
        // standing still: no caution
        assertNull(WarningMath.alertLevel(crossing, 5.0, Conditions()))
    }

    @Test fun crossingStrongerInSchoolMarketHoursAndAfterDark() {
        val c = hz(type = HazardType.CROSSING, safe = 25.0)
        val noon = Conditions(minuteOfDay = 11 * 60)
        val school = Conditions(minuteOfDay = 8 * 60)
        val market = Conditions(minuteOfDay = 18 * 60)
        val dark = Conditions(minuteOfDay = 23 * 60, isDark = true)
        assertEquals(AlertLevel.WARN, WarningMath.alertLevel(c, 40.0, noon))
        assertEquals(AlertLevel.STRONG, WarningMath.alertLevel(c, 40.0, school))
        assertEquals(AlertLevel.STRONG, WarningMath.alertLevel(c, 40.0, market))
        assertEquals(AlertLevel.STRONG, WarningMath.alertLevel(c, 40.0, dark))
        assertEquals(AlertLevel.WARN, WarningMath.alertLevel(c, 20.0, school))
        assertEquals(AlertLevel.GENTLE, WarningMath.alertLevel(c, 20.0, noon))
    }

    @Test fun unverifiedSpotsGetGentleLevelVotesNeverSilenceKnownDangerous() {
        assertEquals(AlertLevel.GENTLE, WarningMath.alertLevel(hz(label = VoteLabel.UNVERIFIED), 50.0, Conditions()))
        assertEquals(AlertLevel.WARN, WarningMath.alertLevel(hz(label = VoteLabel.LOW_RISK), 50.0, Conditions()))
        assertNull(WarningMath.alertLevel(hz(label = VoteLabel.LOW_RISK), 25.0, Conditions()))
        assertEquals(AlertLevel.WARN, WarningMath.alertLevel(hz(label = VoteLabel.LOW_RISK, known = true), 50.0, Conditions()))
        assertEquals(AlertLevel.WARN, WarningMath.alertLevel(hz(label = VoteLabel.UNVERIFIED, known = true), 50.0, Conditions()))
    }

    @Test fun directionAheadCheck() {
        val h = hz(lat = 26.4600, lon = 74.6300) // 0 heading = both directions
        val (sLat, sLon) = Geo.destination(26.4600, 74.6300, 180.0, 150.0) // 150 m south of hazard
        assertTrue(WarningMath.isAhead(sLat, sLon, 0.0, h))      // riding north → ahead
        assertTrue(WarningMath.isAhead(sLat, sLon, 40.0, h))     // within ±50°
        assertFalse(WarningMath.isAhead(sLat, sLon, 180.0, h))   // riding away
        assertFalse(WarningMath.isAhead(sLat, sLon, 90.0, h))    // passing sideways
    }

    @Test fun oneWayHazardOnlyForMatchingHeading() {
        val north = hz(lat = 26.46, lon = 74.63, heading = 0.0)
        val (sLat, sLon) = Geo.destination(26.46, 74.63, 180.0, 150.0)
        assertTrue(WarningMath.isAhead(sLat, sLon, 0.0, north))
        val south = north.copy(headingDeg = 180.0)
        assertFalse(WarningMath.isAhead(sLat, sLon, 0.0, south)) // hazard is on the other carriageway
    }

    @Test fun messagesAreVerbatimAndWeatherAppended() {
        assertEquals("आगे तीखा मोड़ है, अभी से धीरे ब्रेक लगाएं", Messages.forHazard(HazardType.SHARP_CURVE, false, false))
        assertEquals("आगे स्पीड ब्रेकर है, गति धीमी करें", Messages.forHazard(HazardType.SPEED_BREAKER, false, false))
        assertEquals("आगे सड़क खराब है, धीरे चलें", Messages.forHazard(HazardType.POTHOLE, false, false))
        assertEquals("आगे लोग सड़क पार करते हैं, धीरे चलें", Messages.forHazard(HazardType.CROSSING, false, false))
        assertTrue(Messages.forHazard(HazardType.SHARP_CURVE, true, false).endsWith("बारिश है, ध्यान से चलें"))
        assertTrue(Messages.forHazard(HazardType.SHARP_CURVE, false, true).endsWith("कोहरा है, ध्यान से चलें"))
        assertEquals("थोड़ा आराम कर लें", Messages.BREAK)
    }

    @Test fun angleDiffWraps() {
        assertEquals(20.0, Geo.angleDiff(350.0, 10.0), 1e-9)
        assertEquals(180.0, Geo.angleDiff(0.0, 180.0), 1e-9)
        assertEquals(0.0, Geo.angleDiff(720.0, 0.0), 1e-9)
    }
}

class WarningEngineTest {
    private val hLat = 26.4600
    private val hLon = 74.6300

    /** Ride straight north through the hazard at constant speed, one fix per second. */
    private fun rideNorth(engine: WarningEngine, speedKmh: Double, fromM: Double = 600.0, toM: Double = 400.0,
                          c: Conditions = Conditions(), accuracy: Double = 5.0, t0: Long = 0): List<StepResult> {
        val out = ArrayList<StepResult>()
        val step = speedKmh / 3.6
        var pos = -fromM; var t = t0
        while (pos <= toM) {
            val (lat, lon) = if (pos < 0) Geo.destination(hLat, hLon, 180.0, -pos) else Geo.destination(hLat, hLon, 0.0, pos)
            out += engine.process(Fix(lat, lon, speedKmh, 0.0, accuracy, t), c)
            pos += step; t += 1000
        }
        return out
    }

    @Test fun warnsOnceWhenSpeedingAhead() {
        val e = WarningEngine(listOf(hz(id = "a", lat = hLat, lon = hLon, label = VoteLabel.RISKY)))
        val res = rideNorth(e, 50.0)
        val alerts = res.flatMap { it.alerts }
        assertEquals(1, alerts.size)
        assertEquals(AlertLevel.WARN, alerts[0].level)
        assertTrue(alerts[0].distanceM <= 100.0 && alerts[0].distanceM > 85.0, "alert at ${alerts[0].distanceM}")
        val passes = res.flatMap { it.passes }
        assertEquals(1, passes.size)
        assertTrue(passes[0].alerted)
        assertEquals(50.0, passes[0].approachSpeedKmh!!, 1e-9)
        assertFalse(passes[0].success)
    }

    @Test fun noAlertAtSafeSpeedButPassStillLogged() {
        val e = WarningEngine(listOf(hz(id = "a", lat = hLat, lon = hLon, label = VoteLabel.RISKY)))
        val res = rideNorth(e, 22.0)
        assertTrue(res.all { it.alerts.isEmpty() })
        val p = res.flatMap { it.passes }.single()
        assertFalse(p.alerted)
        assertTrue(p.success)
    }

    @Test fun noAlertWhenRidingAway() {
        val e = WarningEngine(listOf(hz(id = "a", lat = hLat, lon = hLon, label = VoteLabel.RISKY)))
        // start 50 m north of the hazard and ride north (hazard behind)
        var t = 0L
        var pos = 50.0
        val alerts = ArrayList<Alert>()
        while (pos < 800) {
            val (lat, lon) = Geo.destination(hLat, hLon, 0.0, pos)
            alerts += e.process(Fix(lat, lon, 60.0, 0.0, 5.0, t), Conditions()).alerts
            pos += 60 / 3.6; t += 1000
        }
        assertTrue(alerts.isEmpty())
    }

    @Test fun poorGpsFixesIgnored() {
        val e = WarningEngine(listOf(hz(id = "a", lat = hLat, lon = hLon, label = VoteLabel.RISKY)))
        val res = rideNorth(e, 50.0, accuracy = 40.0)
        assertTrue(res.none { it.accepted })
        assertTrue(res.all { it.alerts.isEmpty() })
        // implausible jump rejected
        val e2 = WarningEngine(emptyList())
        assertTrue(e2.process(Fix(26.46, 74.63, 30.0, 0.0, 5.0, 0), Conditions()).accepted)
        assertFalse(e2.process(Fix(26.50, 74.63, 30.0, 0.0, 5.0, 1000), Conditions()).accepted)
    }

    @Test fun newPassAfterMovingAwayAndBack() {
        val e = WarningEngine(listOf(hz(id = "a", lat = hLat, lon = hLon, label = VoteLabel.RISKY)))
        val first = rideNorth(e, 50.0, toM = 400.0)
        // go back far south (teleport via several plausible steps is unnecessary: a long time gap keeps the jump plausible)
        val second = rideNorth(e, 50.0, t0 = 10_000_000)
        assertEquals(1, first.flatMap { it.alerts }.size)
        assertEquals(1, second.flatMap { it.alerts }.size)
        assertEquals(2, first.flatMap { it.passes }.size + second.flatMap { it.passes }.size)
    }

    @Test fun rainWarnsEarlierAndWithSuffix() {
        val e = WarningEngine(listOf(hz(id = "a", lat = hLat, lon = hLon, label = VoteLabel.RISKY)))
        val a = rideNorth(e, 50.0, c = Conditions(rain = true)).flatMap { it.alerts }.single()
        assertTrue(a.distanceM > 100.0 && a.distanceM <= 140.0, "rain alert at ${a.distanceM}")
        assertTrue(a.message.contains(Messages.RAIN))
        assertEquals(20.0, a.effectiveSafeKmh, 1e-9)
    }

    @Test fun nextHazardIsNearestAhead() {
        val far = hz(id = "far", lat = Geo.destination(hLat, hLon, 0.0, 500.0).first, lon = hLon)
        val near = hz(id = "near", lat = hLat, lon = hLon)
        val e = WarningEngine(listOf(far, near))
        val (lat, lon) = Geo.destination(hLat, hLon, 180.0, 300.0)
        e.process(Fix(lat, lon, 40.0, 0.0, 5.0, 0), Conditions())
        val (lat2, lon2) = Geo.destination(hLat, hLon, 180.0, 290.0)
        val r = e.process(Fix(lat2, lon2, 40.0, 0.0, 5.0, 1000), Conditions())
        assertEquals("near", r.next?.hazard?.id)
        assertEquals(290.0, r.next!!.distanceM, 1.0)
    }

    @Test fun breakReminderAfterTwoHoursOfRiding() {
        val b = BreakReminder()
        var t = 0L
        var said = 0
        repeat(2 * 3600 + 5) { if (b.update(t, 40.0) != null) said++; t += 1000 }
        assertEquals(1, said)
        // a 20-minute stop resets the clock
        repeat(20 * 60) { b.update(t, 0.0); t += 1000 }
        assertEquals(0L, b.ridingMs)
        var again: String? = null
        repeat(3600) { b.update(t, 40.0)?.let { m -> again = m }; t += 1000 }
        assertNull(again)
    }
}

internal fun hz(
    id: String = "h",
    lat: Double = 26.46,
    lon: Double = 74.63,
    heading: Double? = null,
    type: HazardType = HazardType.SHARP_CURVE,
    safe: Double = 25.0,
    known: Boolean = false,
    label: VoteLabel = VoteLabel.UNVERIFIED,
) = Hazard(id, lat, lon, heading, type, safe, HazardSource.SAMPLE_DEMO, known, label)
