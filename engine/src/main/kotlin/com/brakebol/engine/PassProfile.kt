package com.brakebol.engine

import java.util.Locale
import kotlin.math.abs

/** Compact text form of a pass's approach profile ("metres:km/h;…") for storage, plus helpers for the chart. */
object PassProfile {
    fun encode(points: List<ProfilePoint>): String =
        points.joinToString(";") { String.format(Locale.US, "%.0f:%.1f", it.distanceM, it.speedKmh) }

    fun decode(text: String?): List<ProfilePoint> = text.orEmpty().split(';').mapNotNull { p ->
        val f = p.split(':')
        if (f.size != 2) null else {
            val d = f[0].toDoubleOrNull(); val v = f[1].toDoubleOrNull()
            if (d == null || v == null) null else ProfilePoint(d, v)
        }
    }

    /** Speed at the profile point closest to [distanceM] before the spot (e.g. 200 m), or null. */
    fun speedAt(points: List<ProfilePoint>, distanceM: Double, toleranceM: Double = 40.0): Double? =
        points.filter { it.distanceM >= 0 }.minByOrNull { abs(it.distanceM - distanceM) }
            ?.takeIf { abs(it.distanceM - distanceM) <= toleranceM }?.speedKmh
}
