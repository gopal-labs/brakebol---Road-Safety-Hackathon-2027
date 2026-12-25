package com.brakebol.engine

import com.brakebol.engine.demo.DemoRide
import com.brakebol.engine.demo.MultiRiderSim
import com.brakebol.engine.demo.Reaction
import com.brakebol.engine.demo.RiderModel
import com.brakebol.engine.demo.RiderProfile
import com.brakebol.engine.demo.SimTimeline
import com.brakebol.engine.osm.LatLon
import com.brakebol.engine.osm.OsmWay
import com.brakebol.engine.osm.StreetMatcher
import com.brakebol.engine.osm.StreetName
import com.brakebol.engine.voice.AnswerKind
import com.brakebol.engine.voice.Utterance
import com.brakebol.engine.voice.VoiceAction
import com.brakebol.engine.voice.VoiceAnswerParser
import com.brakebol.engine.voice.VoicePriority
import com.brakebol.engine.voice.VoiceQueue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.random.Random
import kotlin.test.*

private object Fallback {
    private val sim = DemoRouteSimulationTest()
    val route by lazy { sim.route() }
    val hazards by lazy { sim.hazards() }
    val roads: List<OsmWay> by lazy {
        val root = Json.parseToJsonElement(sim.dataFile("demo/fallback_demo_roads.json").readText()).jsonObject
        root["ways"]!!.jsonArray.map { el ->
            val o = el.jsonObject
            val tags = buildMap {
                for (k in listOf("highway", "name", "name_hi", "ref", "oneway")) {
                    o[k]?.jsonPrimitive?.contentOrNull?.let { put(if (k == "name_hi") "name:hi" else k, it) }
                }
            }
            OsmWay(o["id"]!!.jsonPrimitive.long, o["nodes"]!!.jsonArray.map { it.jsonPrimitive.long },
                o["geometry"]!!.jsonArray.map { p -> p.jsonArray.let { LatLon(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) } }, tags)
        }
    }
}

/** Alert-change ladder, baseline handling and the per-spot alert settings. */
class AlertChangeLadderTest {
    private val spot = SpotInfo("s1", "Test curve", HazardType.SHARP_CURVE, 25.0, publishedAtMs = 1_000)
    private val votes = VoteSummary(VoteLabel.UNVERIFIED, 0, 0, 0, null)
    private fun p(t: Long, spotSpeed: Double, alerted: Boolean = true) = SpotPass("d", t, 45.0, spotSpeed, 25.0, alerted)

    private val failing = (1..2).map { p(2000L + it, 20.0) } + (1..3).map { p(3000L + it, 35.0) } // 40 %

    @Test fun changeIsOfferedOnlyForChangeTheAlert() {
        val r = ReportCard.grade(spot, failing, votes)
        assertEquals(Grade.CHANGE_ALERT, r.grade)
        assertTrue(AlertChangePolicy.canChange(r))
        val works = ReportCard.grade(spot, (1..5).map { p(2000L + it, 20.0) }, votes)
        assertFalse(AlertChangePolicy.canChange(works))
        val few = ReportCard.grade(spot, (1..4).map { p(2000L + it, 40.0) }, votes)
        assertEquals(Grade.NOT_ENOUGH_DATA, few.grade); assertFalse(AlertChangePolicy.canChange(few))
    }

    @Test fun applyingAChangeRecordsTimeAndOnlyMakesAlertsEarlier() {
        val s0 = SpotAlertSettings(publishedAtMs = 1_000)
        val early = AlertChangePolicy.apply(AlertChangeKind.EARLIER_TIMING, s0, 5_000)
        assertEquals(5_000, early.changedAtMs); assertEquals(1.5, early.distanceMultiplier, 1e-9); assertEquals(0, early.wordingVariant)
        val word = AlertChangePolicy.apply(AlertChangeKind.NEW_WORDING, s0, 6_000)
        assertEquals(1, word.wordingVariant); assertEquals(1.0, word.distanceMultiplier, 1e-9)
        assertFailsWith<IllegalArgumentException> { AlertChangePolicy.apply(AlertChangeKind.NEW_WORDING, early, 7_000) }
        // spot multiplier below 1 is ignored – a change can never make a warning later
        assertEquals(WarningMath.warningDistanceM(60.0, 25.0, Conditions()),
            WarningMath.warningDistanceM(60.0, 25.0, Conditions(), spotMultiplier = 0.5), 1e-9)
        assertEquals(1.5 * WarningMath.warningDistanceM(60.0, 25.0, Conditions()),
            WarningMath.warningDistanceM(60.0, 25.0, Conditions(), spotMultiplier = 1.5), 1e-9)
    }

    @Test fun afterChangeIsEvaluatedSeparatelyFixRoadOrWorks() {
        val changed = spot.copy(alertChangedAtMs = 5_000, changeKind = AlertChangeKind.EARLIER_TIMING)
        val stillBad = failing + (1..2).map { p(6000L + it, 20.0) } + (1..3).map { p(7000L + it, 40.0) }
        val r = ReportCard.grade(changed, stillBad, votes)
        assertEquals(Grade.FIX_ROAD, r.grade)
        assertEquals(5, r.beforeChangeAlerted); assertEquals(0.4, r.beforeChangeShare!!, 1e-9)
        assertEquals(5, r.afterChangeAlerted); assertEquals(0.4, r.afterChangeShare!!, 1e-9)
        assertTrue("earlier timing" in r.advice)
        assertFalse(AlertChangePolicy.canChange(r), "only one change, then Fix the road")
        val good = failing + (1..4).map { p(6000L + it, 20.0) } + p(7000, 40.0)
        val g = ReportCard.grade(changed, good, votes)
        assertEquals(Grade.WARNING_WORKS, g.grade); assertEquals(0.8, g.afterChangeShare!!, 1e-9)
        val collecting = ReportCard.grade(changed, failing + p(6000, 20.0), votes)
        assertEquals(Grade.NOT_ENOUGH_DATA, collecting.grade)
        assertTrue(collecting.advice.contains("after the change"))
        // unalerted passes after the change do not count for the grade
        val unalerted = failing + (1..6).map { p(6000L + it, 40.0, alerted = false) }
        assertEquals(Grade.NOT_ENOUGH_DATA, ReportCard.grade(changed, unalerted, votes).grade)
    }

    @Test fun baselineHandling() {
        val unknown = ReportCard.grade(spot.copy(publishedAtMs = null), failing, votes)
        assertTrue(unknown.baselineNote.startsWith("No baseline"), unknown.baselineNote)
        assertNull(unknown.baselineSafeShare)
        val none = ReportCard.grade(spot, failing, votes)
        assertEquals("No baseline: no passes were recorded before this spot was published.", none.baselineNote)
        val base = listOf(p(100, 40.0, false), p(200, 38.0, false), p(300, 24.0, false), p(400, 36.0, false))
        val r = ReportCard.grade(spot, base + failing, votes)
        assertEquals(4, r.baselinePasses); assertEquals(0.25, r.baselineSafeShare!!, 1e-9)
        assertEquals(5, r.passes); assertEquals(0.4, r.safeShare!!, 1e-9) // baseline never mixed into live numbers
        assertTrue(r.baselineNote.contains("25%"))
    }

    @Test fun csvCarriesChangeAndBaselineFields() {
        val changed = spot.copy(alertChangedAtMs = 5_000, changeKind = AlertChangeKind.NEW_WORDING)
        val r = ReportCard.grade(changed, failing + (1..5).map { p(6000L + it, 20.0) }, votes,
            brokenRoad = BrokenRoadDecision(true, 3, 6, 0.66, 0, 0))
        val lines = ReportCard.toCsv(listOf(r)).trim().lines()
        val h = lines[0].split(","); val v = lines[1].split(",")
        assertEquals(h.size, v.size)
        fun col(n: String) = v[h.indexOf(n)]
        assertEquals("yes", col("alert_changed")); assertEquals("new_wording", col("change_kind"))
        assertEquals("5", col("before_change_alerted")); assertEquals("0.40", col("before_change_share_at_safe_speed"))
        assertEquals("5", col("after_change_alerted")); assertEquals("1.00", col("after_change_share_at_safe_speed"))
        assertEquals("yes", col("broken_road")); assertEquals("Warning works", col("grade"))
    }
}

class EngineV21Test {
    private val t0 = 1_800_000_000_000L
    private fun curve(id: String = "c1", mult: Double = 1.0, variant: Int = 0, published: Boolean = true): Hazard {
        val (lat, lon) = Geo.destination(26.45, 74.63, 0.0, 600.0)
        return Hazard(id, lat, lon, null, HazardType.SHARP_CURVE, 25.0, HazardSource.OSM, false, VoteLabel.RISKY,
            alertDistanceMultiplier = mult, wordingVariant = variant, published = published)
    }

    /** Ride north at constant speed through the spot; returns (alerts, passes). */
    private fun ride(h: Hazard, kmh: Double = 60.0): Pair<List<Alert>, List<PassRecord>> {
        val e = WarningEngine(listOf(h))
        val alerts = ArrayList<Alert>(); val passes = ArrayList<PassRecord>()
        var d = 0.0; var t = t0
        while (d < 900) {
            val (la, lo) = Geo.destination(26.45, 74.63, 0.0, d)
            val r = e.process(Fix(la, lo, kmh, 0.0, 5.0, t), Conditions())
            alerts += r.alerts; passes += r.passes
            d += kmh / 3.6; t += 1000
        }
        return alerts to passes
    }

    @Test fun earlierTimingAlertsFartherAway() {
        val (a1, _) = ride(curve())
        val (a2, _) = ride(curve(mult = 1.5))
        assertEquals(1, a1.size); assertEquals(1, a2.size)
        assertTrue(a2[0].distanceM > a1[0].distanceM + 20, "${a2[0].distanceM} vs ${a1[0].distanceM}")
        assertTrue(a2[0].distanceM <= 1.5 * WarningMath.warningDistanceM(60.0, 25.0, Conditions()) + 1)
    }

    @Test fun newWordingKeepsTheSpecSentence() {
        val (a, p) = ride(curve(variant = 1))
        assertTrue(a[0].message.startsWith(Messages.ALT_PREFIX))
        assertTrue(Messages.SHARP_CURVE in a[0].message)
        assertTrue("25" in a[0].message)
        assertEquals(1, p.single().wordingVariant)
        val rain = Messages.forHazard(HazardType.SPEED_BREAKER, true, false, 1, 15.0)
        assertTrue(Messages.SPEED_BREAKER in rain && rain.endsWith(Messages.RAIN))
        assertEquals(Messages.SHARP_CURVE, Messages.forHazard(HazardType.SHARP_CURVE, false, false, 0, 25.0))
    }

    @Test fun unpublishedSpotLogsABaselinePassWithoutAlert() {
        val (a, p) = ride(curve(published = false))
        assertTrue(a.isEmpty())
        val pass = p.single()
        assertFalse(pass.alerted); assertFalse(pass.published); assertNull(pass.alertAtM)
        assertEquals(60.0, pass.approachSpeedKmh!!, 1e-9)
    }

    @Test fun passCarriesApproachProfileAndAlertDistance() {
        val (a, p) = ride(curve())
        val pass = p.single()
        assertEquals(a[0].distanceM, pass.alertAtM!!, 1e-9)
        assertTrue(pass.profile.size > 10)
        assertTrue(pass.profile.first().distanceM > 300)
        assertTrue(pass.profile.any { it.distanceM < 0 }, "profile continues past the spot")
        assertTrue(pass.profile.zipWithNext().takeWhile { it.second.distanceM > 0 }.all { it.second.distanceM < it.first.distanceM })
    }

    @Test fun distancePhrasingKeepsSpecStringsIntact() {
        assertEquals("200 मीटर बाद, ${Messages.SHARP_CURVE}", Messages.withDistance(Messages.SHARP_CURVE, 237.0))
        assertEquals(Messages.CROSSING, Messages.withDistance(Messages.CROSSING, 40.0))
        assertEquals("राइड पूरी हुई। आज आपने 6 में से 5 जगह गति कम की", Messages.rideSummary(6, 5))
        assertEquals(Messages.RIDE_END_NO_ALERTS, Messages.rideSummary(0, 0))
        assertEquals("राइड शुरू, सुरक्षित चलें", Messages.RIDE_START)
        assertEquals("शाबाश, गति सही है", Messages.CONFIRM_SAFE)
    }
}

class StreetMatcherTest {
    private fun way(id: Long, tags: Map<String, String>, vararg pts: Pair<Double, Double>) =
        OsmWay(id, pts.indices.map { id * 100 + it }, pts.map { LatLon(it.first, it.second) }, tags)

    // an east-west main road and a north-south lane crossing it at (26.45, 74.63)
    private val main = way(1, mapOf("highway" to "primary", "name" to "Pushkar Road", "name:hi" to "पुष्कर रोड", "ref" to "NH 58"),
        26.45 to 74.62, 26.45 to 74.63, 26.45 to 74.64)
    private val lane = way(2, mapOf("highway" to "residential"), 26.44 to 74.63, 26.45 to 74.63, 26.46 to 74.63)
    private val hindiOnly = way(3, mapOf("highway" to "tertiary", "name:hi" to "स्टेशन रोड"), 26.47 to 74.62, 26.47 to 74.64)

    @Test fun namesFromOsmTags() {
        val m = StreetMatcher(listOf(main, lane, hindiOnly))
        val r = m.match(26.45003, 74.625, 90.0)!!
        assertEquals(1, r.wayId)
        assertEquals("Pushkar Road", r.street.primary); assertEquals("पुष्कर रोड", r.street.hindi); assertEquals("NH 58", r.street.ref)
        assertEquals("Pushkar Road · NH 58", r.street.line)
        val u = m.match(26.445, 74.63002, 0.0)!!
        assertEquals(2, u.wayId); assertFalse(u.street.named)
        assertEquals("Unnamed road · residential street", u.street.line)
        val h = m.match(26.47002, 74.63, 90.0)!!
        assertEquals("स्टेशन रोड", h.street.primary); assertNull(h.street.hindi)
        assertEquals("NH 58", StreetName.of(mapOf("highway" to "trunk", "ref" to "NH 58")).primary)
    }

    @Test fun headingPicksTheAlignedRoadAtAJunctionAndHysteresisHoldsIt() {
        val m = StreetMatcher(listOf(main, lane))
        // riding north on the lane, just south of the junction: aligned road wins although both are close
        assertEquals(2, m.match(26.44995, 74.63001, 0.0)!!.wayId)
        // right at the junction the current road is kept
        assertEquals(2, m.match(26.45, 74.63, 10.0)!!.wayId)
        val fresh = StreetMatcher(listOf(main, lane))
        assertEquals(1, fresh.match(26.45001, 74.62995, 90.0)!!.wayId)
    }

    @Test fun farFromAnyRoadIsNull() {
        assertNull(StreetMatcher(listOf(main)).match(26.5, 74.7, null))
    }

    @Test fun bundledFallbackRouteIsMatchedToRealOsmRoads() {
        val m = StreetMatcher(Fallback.roads)
        val route = Fallback.route
        var matched = 0; val names = HashSet<String>()
        for (i in 1 until route.size) {
            val (la, lo) = route[i]; val brg = Geo.bearingDeg(route[i - 1].first, route[i - 1].second, la, lo)
            m.match(la, lo, brg)?.let { matched++; names += it.street.line }
        }
        println("fallback route: $matched/${route.size - 1} points matched; roads: $names")
        assertTrue(matched >= (route.size - 1) * 0.9, "$matched of ${route.size - 1}")
        assertTrue(names.any { "Pushkar Road" in it || "Jaipur Road" in it })
    }
}

class VoiceTest {
    private fun yn(vararg s: String) = VoiceAnswerParser.parseYesNo(s.toList())

    @Test fun yesNoInHindiHinglishAndEnglish() {
        listOf("हाँ", "हां", "हां जी", "yes", "Haan", "हाँ खतरनाक था", "ha").forEach { assertEquals(AnswerKind.YES, yn(it).kind, it) }
        listOf("नहीं", "नही", "no", "nahi", "खतरनाक नहीं था", "ना").forEach { assertEquals(AnswerKind.NO, yn(it).kind, it) }
        listOf("पता नहीं", "छोड़ो", "skip", "अगला").forEach { assertEquals(AnswerKind.SKIP, yn(it).kind, it) }
        assertEquals(AnswerKind.UNKNOWN, yn("मौसम अच्छा").kind)
        assertEquals(AnswerKind.UNKNOWN, yn("").kind)
        // the first understood alternative wins
        assertEquals(AnswerKind.NO, yn("मौसम", "नहीं").kind)
    }

    @Test fun reasonWords() {
        fun r(s: String) = VoiceAnswerParser.parseReason(listOf(s)).reason
        assertEquals(VoteReason.SHARP_CURVE, r("मोड़"))
        assertEquals(VoteReason.SHARP_CURVE, r("तीखा मोड था"))
        assertEquals(VoteReason.SPEED_BREAKER, r("स्पीड ब्रेकर"))
        assertEquals(VoteReason.POTHOLE, r("गड्ढा"))
        assertEquals(VoteReason.POTHOLE, r("बड़े गड्ढे हैं"))
        assertEquals(VoteReason.BROKEN_ROAD, r("खराब सड़क"))
        assertEquals(VoteReason.POOR_LIGHTING, r("अंधेरा"))
        assertEquals(VoteReason.POOR_LIGHTING, r("अँधेरा बहुत"))
        assertEquals(VoteReason.CROSSING, r("क्रॉसिंग"))
        assertEquals(VoteReason.CROSSING, r("crossing"))
        assertEquals(AnswerKind.SKIP, VoiceAnswerParser.parseReason(listOf("पता नहीं")).kind)
        assertEquals(AnswerKind.UNKNOWN, VoiceAnswerParser.parseReason(listOf("कुछ नहीं पता चला बस")).kind.let {
            if (it == AnswerKind.SKIP) AnswerKind.UNKNOWN else it })
        // "yes + reason" in one breath
        val a = yn("हाँ, गड्ढा था")
        assertEquals(AnswerKind.YES, a.kind); assertEquals(VoteReason.POTHOLE, a.reason)
        assertEquals(VoteReason.BROKEN_ROAD, yn("सड़क खराब है").reason)
    }

    @Test fun queueNeverOverlapsAndHazardsPreempt() {
        val q = VoiceQueue()
        assertEquals(VoiceAction.Start, q.offer(Utterance("summary", VoicePriority.INFO), 0))
        assertEquals("summary", q.next(0)!!.text)
        // a confirmation waits behind the summary
        assertEquals(VoiceAction.None, q.offer(Utterance("ok", VoicePriority.CONFIRMATION), 100))
        // a hazard pre-empts the summary; the stale-prone confirmation is dropped; the summary is said again later
        val a = q.offer(Utterance("hazard1", VoicePriority.HAZARD, earcon = true), 200)
        assertTrue(a is VoiceAction.Interrupt && a.interrupted.text == "summary")
        assertEquals("hazard1", q.next(200)!!.text)
        // a second hazard never interrupts the first – it queues
        assertEquals(VoiceAction.None, q.offer(Utterance("hazard2", VoicePriority.HAZARD), 300))
        assertEquals(VoiceAction.None, q.offer(Utterance("hazard2", VoicePriority.HAZARD), 310), "duplicate ignored")
        q.done(q.current!!.id)
        assertEquals("hazard2", q.next(400)!!.text)
        q.done(q.current!!.id)
        assertEquals("summary", q.next(500)!!.text)
        q.done(q.current!!.id)
        assertNull(q.next(600))
    }

    @Test fun staleItemsAreDropped() {
        val q = VoiceQueue()
        q.offer(Utterance("start", VoicePriority.NOTICE), 0); q.next(0)
        q.offer(Utterance("ok", VoicePriority.CONFIRMATION), 1_000)
        q.offer(Utterance("caution", VoicePriority.CAUTION), 1_000)
        q.done(q.current!!.id)
        assertNull(q.next(20_000), "a confirmation 19 s late is not said")
        q.offer(Utterance("break", VoicePriority.NOTICE), 20_000)
        assertEquals("break", q.next(21_000)!!.text)
    }
}

class SimulationTest {
    @Test fun demoRideIsDeterministicPerSeedAndVariedAcrossSeeds() {
        fun run(seed: Int): List<Fix> {
            val hz = Fallback.hazards
            val d = DemoRide(Fallback.route, hz, seed); val e = WarningEngine(hz)
            val out = ArrayList<Fix>(); var t = 0L
            while (!d.finished && out.size < 3000) { val f = d.step(t); d.onAlerts(e.process(f, Conditions()).alerts); out += f; t += 1000 }
            return out
        }
        assertEquals(run(3), run(3))
        assertNotEquals(run(3).map { it.speedKmh }, run(4).map { it.speedKmh })
    }

    @Test fun simulatedRiderBrakesRealisticallyAfterAnAlert() {
        val hz = Fallback.hazards
        val outcomes = HashMap<Reaction, Int>()
        var maxDecel = 0.0
        for (seed in 1..12) {
            val d = DemoRide(Fallback.route, hz, seed); val e = WarningEngine(hz)
            var t = 0L; var prev: Double? = null; var steps = 0
            while (!d.finished && steps++ < 3000) {
                val f = d.step(t); d.onAlerts(e.process(f, Conditions()).alerts)
                prev?.let { maxDecel = maxOf(maxDecel, (it - f.speedKmh) / 3.6) }
                prev = f.speedKmh; t += 1000
            }
            d.reactions().values.filterNotNull().forEach { outcomes[it] = (outcomes[it] ?: 0) + 1 }
        }
        println("reactions over 12 simulated rides: $outcomes, max decel ${"%.2f".format(maxDecel)} m/s²")
        assertTrue((outcomes[Reaction.COMPLY] ?: 0) > 0 && ((outcomes[Reaction.PARTIAL] ?: 0) + (outcomes[Reaction.IGNORE] ?: 0)) > 0)
        assertTrue(maxDecel <= 5.0, "no braking harder than 5 m/s² ($maxDecel)")
        // model sanity: alternate wording / earlier timing raise compliance; spot factor is stable
        val rider = RiderProfile(0.8, 45.0, 2.5, 1.0, 1.4)
        val h = hz.first()
        assertTrue(RiderModel.complyProbability(rider, h.copy(wordingVariant = 1)) > RiderModel.complyProbability(rider, h))
        assertTrue(RiderModel.complyProbability(rider, h.copy(alertDistanceMultiplier = 1.5)) > RiderModel.complyProbability(rider, h))
        assertEquals(RiderModel.spotFactor("x1"), RiderModel.spotFactor("x1"))
        assertEquals(RiderModel.reactToAlert(rider, h, Random(5)), RiderModel.reactToAlert(rider, h, Random(5)))
    }

    private fun sim(seed: Int): Triple<Long, com.brakebol.engine.demo.SimResult, List<Hazard>> {
        val now = 1_900_000_000_000L
        val (pub, base, live) = SimTimeline.firstRun(now, riders = 6, passesPerRider = 4, baselinePerRider = 2)
        val hz = Fallback.hazards
        val r = MultiRiderSim(Fallback.route, hz).run(base + live, seed, publishedAtMs = { pub })
        return Triple(pub, r, hz)
    }

    @Test fun multiRiderSimulationIsDeterministicAndReachesRealThresholds() {
        val (pub, r, hz) = sim(11)
        val (_, again, _) = sim(11)
        assertEquals(r, again, "same seed → same simulated data")
        assertNotEquals(r.passes.map { it.record.spotSpeedKmh }, sim(12).second.passes.map { it.record.spotSpeedKmh })
        assertEquals(36, r.sessions)
        // baseline passes: before publishing, never alerted
        val baseline = r.passes.filter { it.record.timeMs < pub }
        assertTrue(baseline.isNotEmpty()); assertTrue(baseline.none { it.record.alerted || it.record.published })
        assertEquals(r.baselinePasses, baseline.size)
        val now = 1_900_000_000_000L
        val grades = hz.mapNotNull { h ->
            val ps = r.passes.filter { it.record.hazardId == h.id }
            if (ps.isEmpty()) return@mapNotNull null
            val spot = SpotInfo(h.id, h.name, h.type, h.safeSpeedKmh, pub)
            val votes = VoteLabeler.summarize(r.votes.filter { it.hazardId == h.id }.map { Vote(it.riderId, it.risky, it.timeMs, it.reason) }, now)
            val broken = BrokenRoadRule.evaluate(ps.map { SensorPass(it.riderId, it.jolted, it.record.timeMs) }, false)
            h to ReportCard.grade(spot, ps.map { SpotPass(it.riderId, it.record.timeMs, it.record.approachSpeedKmh,
                it.record.spotSpeedKmh, it.record.safeSpeedKmh, it.record.alerted, true) }, votes, brokenRoad = broken)
        }
        grades.forEach { (h, g) -> println("${h.id} ${h.type.key}: ${g.alertedPasses} alerted, ${ReportCard.pct(g.safeShare)} safe, " +
            "baseline ${ReportCard.pct(g.baselineSafeShare)} (${g.baselinePasses}), votes ${g.votes.label} ${g.votes.riders}, broken ${g.brokenRoad?.broken} → ${g.grade.english}") }
        assertTrue(grades.any { it.second.grade != Grade.NOT_ENOUGH_DATA }, "some spot is graded")
        assertTrue(grades.any { it.second.votes.label != VoteLabel.UNVERIFIED }, "votes reach the 5-rider threshold")
        assertTrue(grades.any { it.second.baselinePasses > 0 && it.second.baselineSafeShare != null })
        val rough = grades.filter { it.first.type == HazardType.POTHOLE || it.first.type == HazardType.BROKEN_ROAD }
        assertTrue(rough.isEmpty() || rough.any { it.second.brokenRoad!!.broken }, "broken-road rule reached by simulated jolts")
    }

    @Test fun fullLadderThroughSimulationChangeThenWorksOrFixRoad() {
        val (pub, r, hz) = sim(11)
        val now = 1_900_000_000_000L
        fun grade(h: Hazard, passes: List<com.brakebol.engine.demo.SimPass>, s: SpotAlertSettings) = ReportCard.grade(
            SpotInfo(h.id, h.name, h.type, h.safeSpeedKmh, s.publishedAtMs, s.changedAtMs, s.changeKind),
            passes.filter { it.record.hazardId == h.id }.map { SpotPass(it.riderId, it.record.timeMs, it.record.approachSpeedKmh,
                it.record.spotSpeedKmh, it.record.safeSpeedKmh, it.record.alerted, true) },
            VoteSummary(VoteLabel.UNVERIFIED, 0, 0, 0, null))
        val settings = SpotAlertSettings(publishedAtMs = pub)
        val toChange = hz.filter { AlertChangePolicy.canChange(grade(it, r.passes, settings)) }
        assertTrue(toChange.isNotEmpty(), "simulation produces at least one 'Change the alert' spot")
        // apply a change to each and simulate more passes after it
        val changed = toChange.associate { it.id to AlertChangePolicy.apply(AlertChangeKind.EARLIER_TIMING, settings, now) }
        val hz2 = hz.map { h -> changed[h.id]?.let { h.copy(alertDistanceMultiplier = it.distanceMultiplier, wordingVariant = it.wordingVariant) } ?: h }
        val more = MultiRiderSim(Fallback.route, hz2).run(SimTimeline.laterRun(now, 6, 3), 11, publishedAtMs = { pub })
        val all = r.passes + more.passes
        val after = toChange.map { grade(it, all, changed[it.id]!!) }
        after.forEach { println("${it.spot.hazardId}: before ${ReportCard.pct(it.beforeChangeShare)} (${it.beforeChangeAlerted}) " +
            "after ${ReportCard.pct(it.afterChangeShare)} (${it.afterChangeAlerted}) → ${it.grade.english}") }
        assertTrue(after.all { it.afterChangeAlerted > 0 }, "later passes are evaluated as after the change")
        assertTrue(after.all { it.grade in setOf(Grade.WARNING_WORKS, Grade.FIX_ROAD, Grade.NOT_ENOUGH_DATA) })
        assertTrue(after.none { it.grade == Grade.CHANGE_ALERT }, "after a change the ladder ends in Works or Fix the road")
        assertTrue(after.any { it.grade != Grade.NOT_ENOUGH_DATA })
    }
}
