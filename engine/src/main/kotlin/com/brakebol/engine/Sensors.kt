package com.brakebol.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * One motion sample. [verticalAccel] = acceleration along the gravity axis with gravity removed (m/s²);
 * [gyroMagnitude] = |angular velocity| (rad/s); [totalAccel] = raw accelerometer magnitude incl. gravity (m/s²).
 */
data class MotionSample(
    val timeMs: Long,
    val verticalAccel: Double,
    val gyroMagnitude: Double,
    val totalAccel: Double,
    val speedKmh: Double,
)

enum class JoltResult { IGNORED_SLOW, REJECTED_DROP, REJECTED_TILT, WARMING_UP, NONE, JOLT }

/**
 * Vertical jolt detector. Accelerometer finds vertical spikes; gyroscope rejects tilting/handling;
 * free fall rejects drops. Each phone is compared with its OWN baseline (running mean / std-dev),
 * so a stiff bike or a loose mount does not look like a bad road. Below 10 km/h nothing counts.
 */
class JoltDetector(private val cfg: EngineConfig = EngineConfig.DEFAULT) {
    private var mean = 0.0
    private var variance = 0.0
    var samples = 0; private set
    private var lastJolt = Long.MIN_VALUE / 2
    private var dropUntil = Long.MIN_VALUE

    val baselineStd: Double get() = sqrt(variance)

    fun process(s: MotionSample): JoltResult {
        if (s.speedKmh < cfg.joltMinSpeedKmh) return JoltResult.IGNORED_SLOW
        if (s.totalAccel < cfg.freeFallMps2) { dropUntil = s.timeMs + cfg.dropHoldMs; return JoltResult.REJECTED_DROP }
        if (s.timeMs < dropUntil) return JoltResult.REJECTED_DROP
        if (s.gyroMagnitude > cfg.joltMaxGyroRadS) return JoltResult.REJECTED_TILT
        if (samples < cfg.joltWarmupSamples) { learn(s.verticalAccel); return JoltResult.WARMING_UP }
        val dev = abs(s.verticalAccel - mean)
        val threshold = max(cfg.joltSigmaK * baselineStd, cfg.joltMinAbsMps2)
        if (dev > threshold) {
            if (s.timeMs - lastJolt < cfg.joltRefractoryMs) return JoltResult.NONE
            lastJolt = s.timeMs
            return JoltResult.JOLT // spike is NOT learned into the baseline
        }
        learn(s.verticalAccel)
        return JoltResult.NONE
    }

    private fun learn(x: Double) {
        samples++
        if (samples == 1) { mean = x; variance = 0.0; return }
        val a = if (samples < cfg.joltWarmupSamples) 1.0 / samples else cfg.joltBaselineAlpha
        val diff = x - mean
        mean += a * diff
        variance = (1 - a) * (variance + a * diff * diff)
    }
}

/** One sensor pass over a spot: did this rider's phone register a jolt there? */
data class SensorPass(val deviceId: String, val jolted: Boolean, val timeMs: Long)

data class BrokenRoadDecision(
    val broken: Boolean,
    val joltRiders: Int,
    val passes: Int,
    val joltShare: Double,
    val trailingSmoothPasses: Int,
    val trailingSmoothRiders: Int,
)

object BrokenRoadRule {
    /**
     * Mark broken when jolts come from ≥ 3 different riders AND ≥ 50 % of passes jolted.
     * Once marked, remove only after ≥ 10 smooth passes in a row (since the last jolt) from ≥ 3 different riders –
     * never on one rider's data.
     */
    fun evaluate(passes: List<SensorPass>, currentlyBroken: Boolean, cfg: EngineConfig = EngineConfig.DEFAULT): BrokenRoadDecision {
        val sorted = passes.sortedBy { it.timeMs }
        val joltRiders = sorted.filter { it.jolted }.map { it.deviceId }.toSet().size
        val share = if (sorted.isEmpty()) 0.0 else sorted.count { it.jolted }.toDouble() / sorted.size
        val trailing = sorted.takeLastWhile { !it.jolted }
        val trailingRiders = trailing.map { it.deviceId }.toSet().size
        val meetsMark = joltRiders >= cfg.brokenMinRiders && share >= cfg.brokenMinPassShare
        val broken = if (!currentlyBroken) meetsMark else {
            val clearedByOthers = trailing.size >= cfg.brokenRemoveSmoothPasses && trailingRiders >= cfg.brokenRemoveMinRiders
            !clearedByOthers
        }
        return BrokenRoadDecision(broken, joltRiders, sorted.size, share, trailing.size, trailingRiders)
    }
}
