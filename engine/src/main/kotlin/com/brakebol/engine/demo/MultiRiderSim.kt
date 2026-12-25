package com.brakebol.engine.demo

import com.brakebol.engine.Conditions
import com.brakebol.engine.EngineConfig
import com.brakebol.engine.Hazard
import com.brakebol.engine.HazardType
import com.brakebol.engine.PassRecord
import com.brakebol.engine.VoteReason
import com.brakebol.engine.WarningEngine
import kotlin.random.Random

/** One simulated ride session of one simulated rider. */
data class SimSession(val riderIndex: Int, val riderId: String, val startMs: Long)

/** A pass logged in a SIMULATED multi-rider run (always simulated). */
data class SimPass(val riderId: String, val record: PassRecord, val jolted: Boolean)

data class SimVote(val riderId: String, val hazardId: String, val risky: Boolean, val reason: VoteReason?, val timeMs: Long)

data class SimResult(
    val sessions: Int,
    val passes: List<SimPass>,
    val votes: List<SimVote>,
    val alerts: Int,
    val baselinePasses: Int,
)

/**
 * Timeline for SIMULATED multi-rider runs. The first run for a route places history in the past:
 * [baselineDays] days of passes BEFORE the spots were published (no alert existed yet – the baseline), then
 * one pass per rider per day after publishing, ending before "now". Later runs ("simulate more passes", e.g. after
 * an alert change) are placed from [notBeforeMs] on, one simulated minute apart.
 */
object SimTimeline {
    private const val DAY = 86_400_000L
    private const val HOUR = 3_600_000L

    fun riderId(i: Int, salt: Int = 0) = "sim-rider-${salt}-${i + 1}"

    /** Returns (publishMs, baseline sessions, published sessions). */
    fun firstRun(nowMs: Long, riders: Int, passesPerRider: Int, baselinePerRider: Int, salt: Int = 0):
        Triple<Long, List<SimSession>, List<SimSession>> {
        val publish = nowMs - (passesPerRider + 1) * DAY
        val baseline = (0 until riders).flatMap { r ->
            (1..baselinePerRider).map { k -> SimSession(r, riderId(r, salt), publish - k * DAY + (r + 7) * HOUR) }
        }
        val live = (0 until riders).flatMap { r ->
            (0 until passesPerRider).map { k -> SimSession(r, riderId(r, salt), publish + k * DAY + (r + 8) * HOUR) }
        }
        return Triple(publish, baseline, live)
    }

    fun laterRun(notBeforeMs: Long, riders: Int, passesPerRider: Int, salt: Int = 0): List<SimSession> =
        (0 until passesPerRider).flatMap { k -> (0 until riders).map { r ->
            SimSession(r, riderId(r, salt), notBeforeMs + (k * riders + r + 1) * 60_000L)
        } }
}

/**
 * Runs N SIMULATED riders over a route through the real [WarningEngine], so votes, broken-road jolts and report-card
 * grades can reach their real thresholds in a demo. Deterministic for a seed. Everything it returns is simulated.
 * [publishedAtMs] says when each spot was published (null = always published); a session before that time runs
 * the spot as unpublished (tracked for the baseline, no alert). Spot alert settings (earlier timing, wording) come
 * with the hazards.
 */
class MultiRiderSim(
    private val path: List<Pair<Double, Double>>,
    private val hazards: List<Hazard>,
    private val cfg: EngineConfig = EngineConfig.DEFAULT,
) {
    fun run(
        sessions: List<SimSession>,
        seed: Int,
        publishedAtMs: (String) -> Long? = { null },
        conditions: Conditions = Conditions(minuteOfDay = 11 * 60),
        voteAfter: Boolean = true,
        maxStepsPerSession: Int = 4000,
    ): SimResult {
        val profiles = HashMap<String, RiderProfile>()
        val passes = ArrayList<SimPass>()
        val votes = ArrayList<SimVote>()
        var alerts = 0
        var baseline = 0
        for ((n, s) in sessions.withIndex()) {
            val profile = profiles.getOrPut(s.riderId) { RiderProfile.random(Random(seed * 7919 + s.riderId.hashCode())) }
            val hz = hazards.map { h ->
                val pub = publishedAtMs(h.id)
                if (pub != null && s.startMs < pub) h.copy(published = false) else h
            }
            val ride = DemoRide(path, hz, seed * 100_003 + n * 31 + s.riderIndex, profile)
            val engine = WarningEngine(hz, cfg)
            var t = s.startMs
            var steps = 0
            val sessionPasses = ArrayList<PassRecord>()
            val jolts = HashSet<String>()
            val jr = Random(seed * 31 + n)
            while (!ride.finished && steps++ < maxStepsPerSession) {
                val res = engine.process(ride.step(t), conditions)
                ride.onAlerts(res.alerts)
                alerts += res.alerts.size
                sessionPasses += res.passes
                t += 1000
            }
            for (p in sessionPasses) {
                val h = hz.first { it.id == p.hazardId }
                val rough = h.type == HazardType.POTHOLE || h.type == HazardType.BROKEN_ROAD
                // a rough spot jolts most phones; elsewhere a rare false jolt (bad mount, kerb)
                val jolted = p.spotSpeedKmh >= cfg.joltMinSpeedKmh && jr.nextDouble() < if (rough) 0.75 else 0.04
                if (jolted) jolts += p.hazardId
                if (!p.published) baseline++
                passes += SimPass(s.riderId, p, jolted)
            }
            if (voteAfter) {
                val vr = Random(seed * 131 + n)
                for (p in sessionPasses.distinctBy { it.hazardId }) {
                    if (vr.nextDouble() < 0.25) continue // riders skip some questions
                    val h = hz.first { it.id == p.hazardId }
                    val perceived = 0.45 + 0.4 * (1 - RiderModel.spotFactor(h.id)) + (if (h.knownDangerous) 0.2 else 0.0) +
                        (if (p.hazardId in jolts) 0.2 else 0.0)
                    val risky = vr.nextDouble() < perceived.coerceIn(0.05, 0.95)
                    votes += SimVote(s.riderId, h.id, risky, if (risky) VoteReason.fromKey(h.type.key) else null, p.timeMs + 120_000)
                }
            }
        }
        return SimResult(sessions.size, passes, votes, alerts, baseline)
    }
}
