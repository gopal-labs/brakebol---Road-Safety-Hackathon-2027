package com.brakebol.engine

import kotlin.test.*

private const val DAY = 86_400_000L

class VoteLabelerTest {
    private val now = 100 * DAY

    @Test fun underFiveRidersIsUnverified() {
        val votes = (1..4).map { Vote("r$it", true, now) }
        assertEquals(VoteLabel.UNVERIFIED, VoteLabeler.summarize(votes, now).label)
        // many votes from the same rider still count once
        val spam = (1..20).map { Vote("same", true, now - it) }
        val s = VoteLabeler.summarize(spam, now)
        assertEquals(1, s.riders); assertEquals(VoteLabel.UNVERIFIED, s.label)
    }

    @Test fun sixtyPercentYesIsRisky() {
        val votes = (1..3).map { Vote("y$it", true, now) } + (1..2).map { Vote("n$it", false, now) }
        val s = VoteLabeler.summarize(votes, now)
        assertEquals(VoteLabel.RISKY, s.label); assertEquals(0.6, s.weightedYesShare!!, 1e-9)
    }

    @Test fun belowSixtyIsLowRisk() {
        val votes = (1..2).map { Vote("y$it", true, now) } + (1..3).map { Vote("n$it", false, now) }
        assertEquals(VoteLabel.LOW_RISK, VoteLabeler.summarize(votes, now).label)
    }

    @Test fun recentVotesCountMore() {
        // 3 old "yes" (90 days ago) vs 2 fresh "no": unweighted 60 % yes, weighted well below
        val votes = (1..3).map { Vote("y$it", true, now - 90 * DAY) } + (1..2).map { Vote("n$it", false, now) }
        val s = VoteLabeler.summarize(votes, now)
        assertEquals(VoteLabel.LOW_RISK, s.label)
        assertTrue(s.weightedYesShare!! < 0.3)
    }

    @Test fun latestVotePerRiderWins() {
        val votes = (1..5).map { Vote("r$it", false, now - DAY) } + (1..5).map { Vote("r$it", true, now) }
        assertEquals(VoteLabel.RISKY, VoteLabeler.summarize(votes, now).label)
    }

    @Test fun lowTrustRidersCountLess() {
        val votes = (1..3).map { Vote("bad$it", true, now) } + (1..2).map { Vote("good$it", false, now) }
        val s = VoteLabeler.summarize(votes, now, trust = { if (it.startsWith("bad")) 0.2 else 1.0 })
        assertEquals(VoteLabel.LOW_RISK, s.label)
    }
}

class JoltDetectorTest {
    private fun sample(t: Long, v: Double, gyro: Double = 0.1, total: Double = 9.8, speed: Double = 30.0) =
        MotionSample(t, v, gyro, total, speed)

    private fun warmed(): Pair<JoltDetector, Long> {
        val d = JoltDetector()
        var t = 0L
        repeat(200) { i -> d.process(sample(t, if (i % 2 == 0) 0.5 else -0.5)); t += 20 }
        return d to t
    }

    @Test fun detectsVerticalSpikeAfterBaseline() {
        val (d, t) = warmed()
        assertEquals(JoltResult.JOLT, d.process(sample(t, 6.0)))
    }

    @Test fun ignoresBelowTenKmh() {
        val (d, t) = warmed()
        assertEquals(JoltResult.IGNORED_SLOW, d.process(sample(t, 8.0, speed = 9.0)))
    }

    @Test fun gyroRejectsTilting() {
        val (d, t) = warmed()
        assertEquals(JoltResult.REJECTED_TILT, d.process(sample(t, 8.0, gyro = 3.0)))
    }

    @Test fun freeFallRejectsDropAndHolds() {
        val (d, t) = warmed()
        assertEquals(JoltResult.REJECTED_DROP, d.process(sample(t, -9.0, total = 1.0)))
        assertEquals(JoltResult.REJECTED_DROP, d.process(sample(t + 500, 12.0))) // the impact after the drop
        assertEquals(JoltResult.JOLT, d.process(sample(t + 2000, 6.0)))
    }

    @Test fun comparesWithOwnBaseline() {
        // a rough-riding phone (std ≈ 2) does not flag a 6 m/s² bump that a smooth phone would
        val rough = JoltDetector(); var t = 0L
        repeat(300) { i -> rough.process(sample(t, if (i % 2 == 0) 2.0 else -2.0)); t += 20 }
        assertEquals(JoltResult.NONE, rough.process(sample(t, 6.0)))
        val (smooth, t2) = warmed()
        assertEquals(JoltResult.JOLT, smooth.process(sample(t2, 6.0)))
    }

    @Test fun warmupNeverFlags() {
        val d = JoltDetector()
        assertEquals(JoltResult.WARMING_UP, d.process(sample(0, 20.0)))
    }

    @Test fun refractoryOneJoltPerSecond() {
        val (d, t) = warmed()
        assertEquals(JoltResult.JOLT, d.process(sample(t, 6.0)))
        assertEquals(JoltResult.NONE, d.process(sample(t + 200, 6.0)))
        assertEquals(JoltResult.JOLT, d.process(sample(t + 1200, 6.0)))
    }
}

class BrokenRoadRuleTest {
    @Test fun needsThreeRidersAndHalfThePasses() {
        val two = listOf(SensorPass("a", true, 1), SensorPass("b", true, 2), SensorPass("a", true, 3))
        assertFalse(BrokenRoadRule.evaluate(two, false).broken) // only 2 riders
        val three = two + SensorPass("c", true, 4) + SensorPass("d", false, 5)
        assertTrue(BrokenRoadRule.evaluate(three, false).broken) // 3 riders, 80 %
        val diluted = three + (6L..12L).map { SensorPass("x$it", false, it) }
        assertFalse(BrokenRoadRule.evaluate(diluted, false).broken) // 4/12 < 50 %
    }

    @Test fun removedOnlyAfterSmoothPassesFromSeveralRiders() {
        val base = listOf(SensorPass("a", true, 1), SensorPass("b", true, 2), SensorPass("c", true, 3))
        // 12 smooth passes, all by ONE rider: stays broken
        val oneRider = base + (10L..21L).map { SensorPass("solo", false, it) }
        assertTrue(BrokenRoadRule.evaluate(oneRider, true).broken)
        // 10 smooth passes from 3 riders: removed
        val many = base + (10L..19L).map { SensorPass("r${it % 3}", false, it) }
        assertFalse(BrokenRoadRule.evaluate(many, true).broken)
        // 9 smooth passes: not yet
        val nine = base + (10L..18L).map { SensorPass("r${it % 3}", false, it) }
        assertTrue(BrokenRoadRule.evaluate(nine, true).broken)
    }
}

class ReportCardTest {
    private val spot = SpotInfo("s1", "Test curve", HazardType.SHARP_CURVE, 25.0, publishedAtMs = 1000)
    private val votes = VoteSummary(VoteLabel.UNVERIFIED, 0, 0, 0, null)
    private fun p(t: Long, spotSpeed: Double, alerted: Boolean = true, approach: Double? = 45.0) =
        SpotPass("d", t, approach, spotSpeed, 25.0, alerted)

    @Test fun underFiveAlertedPassesIsNotEnoughData() {
        val r = ReportCard.grade(spot, (1..4).map { p(2000L + it, 20.0) } + p(2100, 20.0, alerted = false), votes)
        assertEquals(Grade.NOT_ENOUGH_DATA, r.grade); assertEquals(5, r.passes); assertEquals(4, r.alertedPasses)
    }

    @Test fun sixtyPercentSuccessIsWarningWorks() {
        val passes = (1..3).map { p(2000L + it, 25.0) } + (1..2).map { p(3000L + it, 30.0) }
        val r = ReportCard.grade(spot, passes, votes)
        assertEquals(Grade.WARNING_WORKS, r.grade); assertEquals(0.6, r.safeShare!!, 1e-9)
        assertEquals(45.0, r.avgApproachKmh!!, 1e-9)
    }

    @Test fun belowSixtyIsChangeAlertThenFixRoad() {
        val passes = (1..2).map { p(2000L + it, 20.0) } + (1..3).map { p(3000L + it, 35.0) }
        assertEquals(Grade.CHANGE_ALERT, ReportCard.grade(spot, passes, votes).grade)
        val changed = spot.copy(alertChangedAtMs = 5000)
        val after = passes + (1..2).map { p(6000L + it, 20.0) } + (1..3).map { p(7000L + it, 40.0) }
        assertEquals(Grade.FIX_ROAD, ReportCard.grade(changed, after, votes).grade)
        val afterGood = passes + (1..4).map { p(6000L + it, 20.0) } + p(7000, 40.0)
        assertEquals(Grade.WARNING_WORKS, ReportCard.grade(changed, afterGood, votes).grade)
        val afterFew = passes + p(6000, 20.0)
        assertEquals(Grade.NOT_ENOUGH_DATA, ReportCard.grade(changed, afterFew, votes).grade)
    }

    @Test fun baselineFromPassesBeforePublishing() {
        val none = ReportCard.grade(spot, listOf(p(2000, 20.0)), votes)
        assertEquals(0, none.baselinePasses)
        assertTrue(none.baselineNote.startsWith("No baseline"))
        val withBase = ReportCard.grade(spot, listOf(p(10, 40.0, false), p(20, 20.0, false), p(2000, 20.0)), votes)
        assertEquals(2, withBase.baselinePasses)
        assertEquals(0.5, withBase.baselineSafeShare!!, 1e-9)
        assertEquals(1, withBase.passes) // baseline passes are not mixed into the live numbers
    }

    @Test fun csvExportEscapes() {
        val r = ReportCard.grade(spot.copy(name = "Curve, \"ghati\""), listOf(p(2000, 20.0)), votes)
        val csv = ReportCard.toCsv(listOf(r))
        val lines = csv.trim().lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("hazard_id,name,type"))
        assertTrue(lines[1].contains("\"Curve, \"\"ghati\"\"\""))
        assertTrue(lines[1].contains("Not enough data"))
    }
}

class PointsTest {
    private fun c(h: String, day: Long, s: ContributionStatus, t: Long = day * DAY) = Contribution(h, day, s, t)

    @Test fun onlyConfirmedReportsEarnPoints() {
        val s = Points.summarize(listOf(c("a", 1, ContributionStatus.CONFIRMED), c("b", 1, ContributionStatus.PENDING)))
        assertEquals(10, s.points); assertEquals(1, s.pending)
    }

    @Test fun oncePerSpotPerRider() {
        val s = Points.summarize(listOf(c("a", 1, ContributionStatus.CONFIRMED, 1), c("a", 2, ContributionStatus.CONFIRMED, 2)))
        assertEquals(10, s.points); assertEquals(1, s.confirmed)
    }

    @Test fun dailyCap() {
        val s = Points.summarize((1..5).map { c("h$it", 7, ContributionStatus.CONFIRMED) })
        assertEquals(30, s.points)
        val twoDays = Points.summarize((1..5).map { c("h$it", 7, ContributionStatus.CONFIRMED) } + c("z", 8, ContributionStatus.CONFIRMED))
        assertEquals(40, twoDays.points)
    }

    @Test fun repeatedlyWrongReportsLowerTrust() {
        assertEquals(1.0, Points.trust(1), 1e-9)       // first mistake forgiven
        assertEquals(0.85, Points.trust(2), 1e-9)
        assertEquals(0.2, Points.trust(50), 1e-9)      // floor
        val s = Points.summarize(listOf(c("a", 1, ContributionStatus.CONFIRMED)) +
            (1..3).map { c("w$it", 1, ContributionStatus.WRONG) })
        assertEquals(7, s.points) // 10 × 0.7
    }

    @Test fun verifiedContributorBadge() {
        val five = (1..5).map { c("h$it", it.toLong(), ContributionStatus.CONFIRMED) }
        assertTrue(Points.summarize(five).verified)
        assertFalse(Points.summarize(five.take(4)).verified)
        val wrongs = five + (1..4).map { c("w$it", 1, ContributionStatus.WRONG) }
        assertFalse(Points.summarize(wrongs).verified) // trust 0.55 < 0.8
    }

    @Test fun reportStatusFromOthersVotesAndSensors() {
        val risky = VoteSummary(VoteLabel.RISKY, 5, 5, 0, 1.0)
        val low = VoteSummary(VoteLabel.LOW_RISK, 5, 0, 5, 0.0)
        val unv = VoteSummary(VoteLabel.UNVERIFIED, 1, 1, 0, 1.0)
        val broken = BrokenRoadDecision(true, 3, 4, 0.75, 0, 0)
        assertEquals(ContributionStatus.CONFIRMED, Points.reportStatus(HazardType.SHARP_CURVE, risky, null))
        assertEquals(ContributionStatus.CONFIRMED, Points.reportStatus(HazardType.POTHOLE, unv, broken))
        assertEquals(ContributionStatus.PENDING, Points.reportStatus(HazardType.SHARP_CURVE, unv, broken))
        assertEquals(ContributionStatus.WRONG, Points.reportStatus(HazardType.SHARP_CURVE, low, null))
    }
}
