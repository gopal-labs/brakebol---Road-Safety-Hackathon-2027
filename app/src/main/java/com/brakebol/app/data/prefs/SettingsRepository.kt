package com.brakebol.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.brakebol.app.domain.SyncStatus
import com.brakebol.app.domain.WeatherMode
import com.brakebol.engine.EngineConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "brakebol_settings")

/** Hour ranges [start, end) for crossings' stronger warnings. */
data class HourRange(val start: Int, val end: Int) {
    val text get() = "%02d:00–%02d:00".format(start, end)
    fun toMinutes() = start * 60 until end * 60
}

data class AppSettings(
    val onboardingDone: Boolean = false,
    /** Empty = no server: everything stays on this phone. */
    val backendUrl: String = "",
    val weatherMode: WeatherMode = WeatherMode.AUTO,
    val alertDistanceMultiplier: Double = 1.0,
    val schoolMorning: HourRange = HourRange(7, 9),
    val schoolAfternoon: HourRange = HourRange(13, 15),
    val market: HourRange = HourRange(17, 21),
    val joltSensing: Boolean = true,
    /** Shows the SIMULATED demo ride on the Ride tab. */
    val demoMode: Boolean = true,
    /** Text-to-speech rate (1.0 = normal). */
    val speechRate: Float = 0.95f,
    // ---- voice assistant (2.1) ----
    /** Master switch for speech. Off = beep + on-screen text only. */
    val voiceEnabled: Boolean = true,
    /** "शाबाश, गति सही है" when the rider reaches the safe speed at an alerted spot. */
    val voiceConfirmations: Boolean = true,
    /** "200 मीटर बाद, …" before the spec warning sentence. */
    val voiceDistancePrefix: Boolean = false,
    /** Spoken end-of-ride summary. */
    val voiceSummary: Boolean = true,
    /** Hands-free after-ride questions answered by voice (needs microphone permission; asked only when stationary). */
    val voiceAnswers: Boolean = false,
    // ---- simulation (2.1) ----
    /** Demo ride speed: 1, 3 or 5 simulated seconds per real second. */
    val simSpeed: Int = 1,
    val simRiders: Int = 6,
    val simPassesPerRider: Int = 4,
) {
    /** Engine config with the rider's settings applied on top of the spec defaults. */
    fun engineConfig(): EngineConfig = EngineConfig(
        alertDistanceMultiplier = alertDistanceMultiplier.coerceIn(1.0, 2.0),
        schoolHours = listOf(schoolMorning.toMinutes(), schoolAfternoon.toMinutes()),
        marketHours = listOf(market.toMinutes()),
    )
}

/** Preferences (Jetpack DataStore). The device ID is a random UUID – no name, phone number or account. */
@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val ctx: Context) {
    private object K {
        val onboarding = booleanPreferencesKey("onboarding_done")
        val backend = stringPreferencesKey("backend_url")
        val weather = stringPreferencesKey("weather_mode")
        val multiplier = doublePreferencesKey("alert_distance_multiplier")
        val schoolAm = stringPreferencesKey("school_am")
        val schoolPm = stringPreferencesKey("school_pm")
        val market = stringPreferencesKey("market")
        val jolts = booleanPreferencesKey("jolt_sensing")
        val demo = booleanPreferencesKey("demo_mode")
        val speech = floatPreferencesKey("speech_rate")
        val voiceOn = booleanPreferencesKey("voice_enabled")
        val voiceConfirm = booleanPreferencesKey("voice_confirmations")
        val voicePrefix = booleanPreferencesKey("voice_distance_prefix")
        val voiceSummary = booleanPreferencesKey("voice_summary")
        val voiceAnswers = booleanPreferencesKey("voice_answers")
        val simSpeed = intPreferencesKey("sim_speed")
        val simRiders = intPreferencesKey("sim_riders")
        val simPasses = intPreferencesKey("sim_passes")
        val simRuns = intPreferencesKey("sim_runs")
        val deviceId = stringPreferencesKey("device_id")
        val demoRuns = intPreferencesKey("demo_runs")
        val syncMs = longPreferencesKey("sync_ms")
        val syncOk = booleanPreferencesKey("sync_ok")
        val syncMsg = stringPreferencesKey("sync_msg")
        val weatherJson = stringPreferencesKey("weather_json")
        val pointsJson = stringPreferencesKey("points_json")
        val lastLat = doublePreferencesKey("last_lat")
        val lastLon = doublePreferencesKey("last_lon")
    }

    private fun range(s: String?, d: HourRange) =
        s?.split('-')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 && it[0] < it[1] }?.let { HourRange(it[0], it[1]) } ?: d

    val settings: Flow<AppSettings> = ctx.dataStore.data.map { p ->
        val d = AppSettings()
        AppSettings(
            onboardingDone = p[K.onboarding] ?: false,
            backendUrl = p[K.backend] ?: "",
            weatherMode = runCatching { WeatherMode.valueOf(p[K.weather] ?: "AUTO") }.getOrDefault(WeatherMode.AUTO),
            alertDistanceMultiplier = p[K.multiplier] ?: 1.0,
            schoolMorning = range(p[K.schoolAm], d.schoolMorning),
            schoolAfternoon = range(p[K.schoolPm], d.schoolAfternoon),
            market = range(p[K.market], d.market),
            joltSensing = p[K.jolts] ?: true,
            demoMode = p[K.demo] ?: true,
            speechRate = p[K.speech] ?: 0.95f,
            voiceEnabled = p[K.voiceOn] ?: true,
            voiceConfirmations = p[K.voiceConfirm] ?: true,
            voiceDistancePrefix = p[K.voicePrefix] ?: false,
            voiceSummary = p[K.voiceSummary] ?: true,
            voiceAnswers = p[K.voiceAnswers] ?: false,
            simSpeed = (p[K.simSpeed] ?: 1).let { if (it in setOf(1, 3, 5)) it else 1 },
            simRiders = (p[K.simRiders] ?: 6).coerceIn(3, 12),
            simPassesPerRider = (p[K.simPasses] ?: 4).coerceIn(1, 10),
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun deviceId(): String {
        ctx.dataStore.data.first()[K.deviceId]?.let { return it }
        val id = UUID.randomUUID().toString()
        ctx.dataStore.edit { if (it[K.deviceId] == null) it[K.deviceId] = id }
        return ctx.dataStore.data.first()[K.deviceId]!!
    }

    suspend fun setOnboardingDone() = ctx.dataStore.edit { it[K.onboarding] = true }
    suspend fun setBackendUrl(v: String) = ctx.dataStore.edit { it[K.backend] = v.trim().trimEnd('/') }
    suspend fun setWeatherMode(m: WeatherMode) = ctx.dataStore.edit { it[K.weather] = m.name }
    suspend fun setMultiplier(v: Double) = ctx.dataStore.edit { it[K.multiplier] = v.coerceIn(1.0, 2.0) }
    suspend fun setJoltSensing(v: Boolean) = ctx.dataStore.edit { it[K.jolts] = v }
    suspend fun setDemoMode(v: Boolean) = ctx.dataStore.edit { it[K.demo] = v }
    suspend fun setSpeechRate(v: Float) = ctx.dataStore.edit { it[K.speech] = v.coerceIn(0.6f, 1.4f) }
    suspend fun setVoice(enabled: Boolean? = null, confirmations: Boolean? = null, distancePrefix: Boolean? = null,
                         summary: Boolean? = null, answers: Boolean? = null) = ctx.dataStore.edit {
        enabled?.let { v -> it[K.voiceOn] = v }; confirmations?.let { v -> it[K.voiceConfirm] = v }
        distancePrefix?.let { v -> it[K.voicePrefix] = v }; summary?.let { v -> it[K.voiceSummary] = v }
        answers?.let { v -> it[K.voiceAnswers] = v }
    }
    suspend fun setSim(speed: Int? = null, riders: Int? = null, passes: Int? = null) = ctx.dataStore.edit {
        speed?.let { v -> it[K.simSpeed] = v }; riders?.let { v -> it[K.simRiders] = v.coerceIn(3, 12) }
        passes?.let { v -> it[K.simPasses] = v.coerceIn(1, 10) }
    }
    suspend fun nextSimRun(): Int {
        var n = 0
        ctx.dataStore.edit { n = (it[K.simRuns] ?: 0) + 1; it[K.simRuns] = n }
        return n
    }
    suspend fun setHours(which: String, r: HourRange) = ctx.dataStore.edit {
        val key = when (which) { "school_am" -> K.schoolAm; "school_pm" -> K.schoolPm; else -> K.market }
        it[key] = "${r.start}-${r.end}"
    }

    suspend fun nextDemoRun(): Int {
        var n = 0
        ctx.dataStore.edit { n = (it[K.demoRuns] ?: 0) + 1; it[K.demoRuns] = n }
        return n
    }

    val syncStatus: Flow<SyncStatus?> = ctx.dataStore.data.map { p ->
        p[K.syncMs]?.let { SyncStatus(it, p[K.syncOk] ?: false, p[K.syncMsg] ?: "") }
    }
    suspend fun setSyncStatus(s: SyncStatus) = ctx.dataStore.edit {
        it[K.syncMs] = s.lastMs; it[K.syncOk] = s.ok; it[K.syncMsg] = s.message
    }

    val weatherJson: Flow<String?> = ctx.dataStore.data.map { it[K.weatherJson] }
    suspend fun setWeatherJson(v: String) = ctx.dataStore.edit { it[K.weatherJson] = v }

    val pointsJson: Flow<String?> = ctx.dataStore.data.map { it[K.pointsJson] }
    suspend fun setPointsJson(v: String) = ctx.dataStore.edit { it[K.pointsJson] = v }

    /** Last known position (rounded to ~100 m), used only to pick the area for weather and hazard downloads. */
    val lastArea: Flow<Pair<Double, Double>?> = ctx.dataStore.data.map { p ->
        val la = p[K.lastLat]; val lo = p[K.lastLon]
        if (la != null && lo != null) la to lo else null
    }
    suspend fun setLastArea(lat: Double, lon: Double) = ctx.dataStore.edit {
        it[K.lastLat] = Math.round(lat * 1000) / 1000.0; it[K.lastLon] = Math.round(lon * 1000) / 1000.0
    }
}
