package com.brakebol.app.data.repository

import com.brakebol.app.data.prefs.SettingsRepository
import com.brakebol.app.data.remote.OpenMeteoApi
import com.brakebol.app.domain.EffectiveWeather
import com.brakebol.app.domain.WeatherMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/** Cached Open-Meteo reading (what the auto mode uses). */
@Serializable
data class WeatherReading(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val rain: Boolean,
    val fog: Boolean,
    val isDay: Boolean?,
    val weatherCode: Int,
    val precipitationMm: Double,
    val visibilityM: Double?,
    val temperatureC: Double?,
)

/**
 * Rain / fog / darkness from Open-Meteo (free, no key; data CC BY 4.0 – credited in the app and README).
 * The rider's manual choice (Clear / Rain / Fog) always overrides the automatic reading.
 */
@Singleton
class WeatherRepository @Inject constructor(
    private val api: OpenMeteoApi,
    private val settings: SettingsRepository,
    private val json: Json,
) {
    companion object {
        /** Re-use a reading for this long (ms) and within this distance (deg ≈ 5 km). */
        const val MAX_AGE_MS = 20L * 60 * 1000
        private const val MAX_DEG = 0.05
        private val RAIN_CODES = (51..67).toSet() + (80..82).toSet() + (95..99).toSet()
        private val FOG_CODES = setOf(45, 48)

        fun fallbackDark(nowMs: Long = System.currentTimeMillis()): Boolean {
            val h = Calendar.getInstance().apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY)
            return h >= 19 || h < 6
        }
    }

    val cached: Flow<WeatherReading?> = settings.weatherJson.combine(settings.settings) { j, _ ->
        j?.let { runCatching { json.decodeFromString<WeatherReading>(it) }.getOrNull() }
    }

    /** Effective conditions = manual override, else the cached Open-Meteo reading (if fresh enough), else clear. */
    val effective: Flow<EffectiveWeather> = combine(settings.settings, cached) { s, r -> resolve(s.weatherMode, r) }

    fun resolve(mode: WeatherMode, r: WeatherReading?, nowMs: Long = System.currentTimeMillis()): EffectiveWeather {
        val fresh = r != null && nowMs - r.timeMs < 3 * MAX_AGE_MS
        val dark = if (fresh && r!!.isDay != null) !r.isDay!! else fallbackDark(nowMs)
        return when (mode) {
            WeatherMode.CLEAR -> EffectiveWeather(false, false, dark, "Clear (set by you)", auto = false)
            WeatherMode.RAIN -> EffectiveWeather(true, false, dark, "Rain (set by you)", auto = false)
            WeatherMode.FOG -> EffectiveWeather(false, true, dark, "Fog (set by you)", auto = false)
            WeatherMode.AUTO -> if (!fresh) EffectiveWeather(false, false, dark, "No weather data · treated as clear", auto = true)
            else {
                val what = when { r!!.rain && r.fog -> "Rain + fog"; r.rain -> "Rain"; r.fog -> "Fog"; else -> "Clear" }
                EffectiveWeather(r.rain, r.fog, dark, "$what · Open-Meteo", auto = true)
            }
        }
    }

    /** Fetches a new reading unless a recent one for this area is cached. Returns null when offline. */
    suspend fun refresh(lat: Double, lon: Double, force: Boolean = false): WeatherReading? {
        val old = cached.first()
        val now = System.currentTimeMillis()
        if (!force && old != null && now - old.timeMs < MAX_AGE_MS &&
            kotlin.math.abs(old.lat - lat) < MAX_DEG && kotlin.math.abs(old.lon - lon) < MAX_DEG) return old
        return try {
            val c = api.current(lat, lon).current
            val rainMm = maxOf(c.precipitation, c.rain, c.showers)
            val reading = WeatherReading(
                timeMs = now, lat = lat, lon = lon,
                rain = rainMm >= 0.1 || c.weatherCode in RAIN_CODES,
                fog = c.weatherCode in FOG_CODES || (c.visibility != null && c.visibility < 1000.0),
                isDay = c.isDay?.let { it == 1 }, weatherCode = c.weatherCode, precipitationMm = rainMm,
                visibilityM = c.visibility, temperatureC = c.temperature,
            )
            settings.setWeatherJson(json.encodeToString(reading))
            reading
        } catch (e: Exception) {
            Timber.w(e, "Open-Meteo failed"); null
        }
    }
}
