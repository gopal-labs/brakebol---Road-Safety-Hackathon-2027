package com.brakebol.app.ride

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.brakebol.engine.EngineConfig
import com.brakebol.engine.JoltDetector
import com.brakebol.engine.JoltResult
import com.brakebol.engine.MotionSample
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.math.sqrt

/**
 * Feeds the engine's [JoltDetector] from the accelerometer (vertical jolts, gravity removed with a low-pass
 * filter) and the gyroscope (tilt / handling rejection). Each phone learns its own baseline. Thresholds are
 * starting values, not field-calibrated.
 */
class JoltSensor @Inject constructor(@ApplicationContext private val ctx: Context) : SensorEventListener {
    private val sm = ctx.getSystemService(SensorManager::class.java)
    private var detector = JoltDetector()
    private val gravity = DoubleArray(3)
    private var gravityInit = false
    private var gyroMag = 0.0
    @Volatile var speedKmh = 0.0
    private var onJolt: ((Double) -> Unit)? = null

    val available: Boolean get() = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null

    fun start(cfg: EngineConfig, onJolt: (magnitude: Double) -> Unit) {
        val s = sm ?: return
        detector = JoltDetector(cfg)
        this.onJolt = onJolt
        s.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { s.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        s.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { s.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() { sm?.unregisterListener(this); onJolt = null; gravityInit = false }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> gyroMag = sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble())
            Sensor.TYPE_ACCELEROMETER -> {
                val x = e.values[0].toDouble(); val y = e.values[1].toDouble(); val z = e.values[2].toDouble()
                if (!gravityInit) { gravity[0] = x; gravity[1] = y; gravity[2] = z; gravityInit = true }
                val a = 0.9
                gravity[0] = a * gravity[0] + (1 - a) * x; gravity[1] = a * gravity[1] + (1 - a) * y; gravity[2] = a * gravity[2] + (1 - a) * z
                val gn = sqrt(gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2]).coerceAtLeast(0.1)
                val lx = x - gravity[0]; val ly = y - gravity[1]; val lz = z - gravity[2]
                val vertical = (lx * gravity[0] + ly * gravity[1] + lz * gravity[2]) / gn
                val total = sqrt(x * x + y * y + z * z)
                val r = detector.process(MotionSample(System.currentTimeMillis(), vertical, gyroMag, total, speedKmh))
                if (r == JoltResult.JOLT) onJolt?.invoke(kotlin.math.abs(vertical))
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
