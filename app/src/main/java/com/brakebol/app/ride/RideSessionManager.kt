package com.brakebol.app.ride

import android.content.Context
import android.content.Intent
import android.location.Location
import androidx.core.content.ContextCompat
import com.brakebol.app.data.local.ContributionDao
import com.brakebol.app.data.local.JoltEntity
import com.brakebol.app.data.local.PassEntity
import com.brakebol.app.data.local.RideDao
import com.brakebol.app.data.local.RideEntity
import com.brakebol.app.data.local.SpotAlertDao
import com.brakebol.app.data.local.SpotAlertEntity
import com.brakebol.app.data.local.VoteEntity
import com.brakebol.app.data.location.LocationClient
import com.brakebol.app.data.prefs.AppSettings
import com.brakebol.app.data.prefs.SettingsRepository
import com.brakebol.app.data.repository.HazardRepository
import com.brakebol.app.data.repository.OsmAreaRepository
import com.brakebol.app.data.repository.WeatherRepository
import com.brakebol.app.data.sync.SyncScheduler
import com.brakebol.app.di.ApplicationScope
import com.brakebol.app.domain.AreaStatus
import com.brakebol.app.domain.EffectiveWeather
import com.brakebol.engine.AlertLevel
import com.brakebol.engine.BreakReminder
import com.brakebol.engine.Conditions
import com.brakebol.engine.EngineConfig
import com.brakebol.engine.Fix
import com.brakebol.engine.Geo
import com.brakebol.engine.Hazard
import com.brakebol.engine.HazardType
import com.brakebol.engine.Messages
import com.brakebol.engine.NextHazard
import com.brakebol.engine.PassProfile
import com.brakebol.engine.WarningEngine
import com.brakebol.engine.WarningMath
import com.brakebol.engine.demo.DemoRide
import com.brakebol.engine.demo.MultiRiderSim
import com.brakebol.engine.demo.SimTimeline
import com.brakebol.engine.osm.DemoRouteBuilder
import com.brakebol.engine.osm.OsmWay
import com.brakebol.engine.osm.StreetMatcher
import com.brakebol.engine.osm.StreetName
import com.brakebol.engine.voice.VoicePriority
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.Calendar
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class RidePhase { IDLE, PREPARING, RIDING, FINISHED }

data class SpokenAlert(val text: String, val level: AlertLevel?, val type: HazardType?, val timeMs: Long)

/** A hazard drawn on the riding map. [ahead] = in the travel direction within the look-ahead; [next] = the next one. */
data class MapHazard(val id: String, val lat: Double, val lon: Double, val type: HazardType, val ahead: Boolean, val next: Boolean)

data class RideState(
    val phase: RidePhase = RidePhase.IDLE,
    val rideId: String? = null,
    val simulated: Boolean = false,
    val startMs: Long = 0,
    val preparingText: String = "",
    val speedKmh: Double = 0.0,
    val accuracyM: Double? = null,
    val gpsOk: Boolean = false,
    val lastFixMs: Long = 0,
    val lat: Double? = null,
    val lon: Double? = null,
    val bearingDeg: Double? = null,
    val next: NextHazard? = null,
    val lastAlert: SpokenAlert? = null,
    val distanceM: Double = 0.0,
    val alerts: Int = 0,
    val passes: Int = 0,
    /** Alerted passes in this ride, and how many of them reached the safe speed (spoken summary). */
    val alertedPasses: Int = 0,
    val slowedPasses: Int = 0,
    val hazardsLoaded: Int = 0,
    val areaNote: String = "",
    val weather: EffectiveWeather? = null,
    val demoNote: String = "",
    val demoProgress: Double = 0.0,
    val stopping: Boolean = false,
    val error: String? = null,
    /** Road the rider is on, from the nearest cached OSM way (null = no road data near). */
    val street: StreetName? = null,
    val streetNote: String = "",
    /** Planned path of a SIMULATED ride (drawn as the route line). */
    val route: List<Pair<Double, Double>> = emptyList(),
    /** Recent track of a real ride (breadcrumb line). */
    val trail: List<Pair<Double, Double>> = emptyList(),
    val mapHazards: List<MapHazard> = emptyList(),
    val simSpeed: Int = 1,
) {
    val active get() = phase == RidePhase.PREPARING || phase == RidePhase.RIDING
    /** Stop / manual report are offered only when not moving (or no fix yet). */
    val stationary get() = speedKmh < 3.0
}

/** Progress / result of a SIMULATED multi-rider run. */
data class SimRunState(
    val running: Boolean = false,
    val text: String = "",
    val lastSummary: String? = null,
    val error: String? = null,
)

/**
 * Runs one ride at a time: real GPS (default) or a clearly labelled SIMULATED demo ride. Owns the warning engine,
 * the voice assistant, street matching, jolt sensing, break reminder and pass logging. The [RideService] keeps the
 * process in the foreground while a ride is active and mirrors [state] into its notification.
 * Also runs SIMULATED multi-rider batches ([simulateRiders]) that feed the report card with simulated data.
 */
@Singleton
class RideSessionManager @Inject constructor(
    @ApplicationContext private val ctx: Context,
    @ApplicationScope private val scope: CoroutineScope,
    private val location: LocationClient,
    private val settings: SettingsRepository,
    private val hazards: HazardRepository,
    private val osm: OsmAreaRepository,
    private val weather: WeatherRepository,
    private val rides: RideDao,
    private val contributions: ContributionDao,
    private val spotAlerts: SpotAlertDao,
    private val speaker: HindiSpeaker,
    private val jolts: JoltSensor,
    private val sync: SyncScheduler,
) {
    private val _state = MutableStateFlow(RideState())
    val state: StateFlow<RideState> = _state.asStateFlow()
    private val _sim = MutableStateFlow(SimRunState())
    val sim: StateFlow<SimRunState> = _sim.asStateFlow()

    private var job: Job? = null
    private var demo: DemoRide? = null
    @Volatile private var stopRequested = false
    private var maxSpeed = 0.0
    private val joltAt = HashMap<String, Long>()
    @Volatile private var simSpeed = 1

    // ------------------------------------------------------------------ public API
    fun startReal() = start(simulated = false)
    fun startDemo() = start(simulated = true)

    private fun start(simulated: Boolean) {
        if (_state.value.active) return
        stopRequested = false; maxSpeed = 0.0; joltAt.clear(); demo = null
        _state.value = RideState(phase = RidePhase.PREPARING, simulated = simulated,
            preparingText = if (simulated) "Building a simulated ride…" else "Getting a GPS fix…")
        // Android 14 only allows a location-type foreground service with location permission. Without it (a demo ride
        // with location refused) the simulation runs while the app is open, without the service.
        if (location.hasPermission()) runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, RideService::class.java)) }
            .onFailure { Timber.w(it, "could not start ride service") }
        job = scope.launch {
            try {
                if (simulated) runDemo() else runReal()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "ride failed")
                _state.update { it.copy(error = e.message ?: "Ride stopped because of an error") }
            } finally {
                withContext(NonCancellable) { finish() }
            }
        }
    }

    /** Real ride: ends now (the UI offers Stop only when stationary). Demo: the simulated rider brakes, then it ends. */
    fun stop() {
        stopRequested = true
        val d = demo
        if (d != null) { d.stopping = true; _state.update { it.copy(stopping = true) } }
        else job?.cancel()
    }

    /** Demo speed 1× / 3× / 5× (simulated seconds per real second); can change during a demo ride. */
    fun setSimSpeed(x: Int) {
        simSpeed = if (x in setOf(1, 3, 5)) x else 1
        _state.update { it.copy(simSpeed = simSpeed) }
        scope.launch { settings.setSim(speed = simSpeed) }
    }

    fun acknowledgeFinished() { if (_state.value.phase == RidePhase.FINISHED) _state.value = RideState() }

    fun testVoice() = scope.launch {
        applyVoiceSettings(settings.current())
        speaker.awaitReady()
        speaker.say(Messages.SPEED_BREAKER, VoicePriority.HAZARD, earcon = true, key = "test-" + System.nanoTime())
    }

    private fun applyVoiceSettings(s: AppSettings) {
        speaker.rate = s.speechRate
        speaker.enabled = s.voiceEnabled
        speaker.init()
    }

    // ------------------------------------------------------------------ shared pieces
    private class Ctx(
        val rideId: String,
        val simulated: Boolean,
        val cfg: EngineConfig,
        val engine: WarningEngine,
        val settings: AppSettings,
        val breaks: BreakReminder = BreakReminder(cfg),
        var engineHazards: List<Hazard> = emptyList(),
        var lastFix: Fix? = null,
        var weather: EffectiveWeather? = null,
        var streets: StreetMatcher? = null,
        val trail: ArrayList<Pair<Double, Double>> = ArrayList(),
        val alertedIds: HashSet<String> = HashSet(),
    )

    private suspend fun newRide(simulated: Boolean): String {
        val id = UUID.randomUUID().toString()
        rides.upsert(RideEntity(id = id, startMs = System.currentTimeMillis(), simulated = simulated))
        return id
    }

    private fun conditions(w: EffectiveWeather?): Conditions {
        val cal = Calendar.getInstance()
        val minute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return Conditions(rain = w?.rain ?: false, fog = w?.fog ?: false, minuteOfDay = minute,
            isDark = w?.isDark ?: WeatherRepository.fallbackDark())
    }

    private fun speakAlert(c: Ctx, text: String, level: AlertLevel, distanceM: Double, hazardId: String) {
        when (level) {
            AlertLevel.GENTLE -> speaker.say(text, VoicePriority.CAUTION, key = "a-$hazardId")
            AlertLevel.WARN, AlertLevel.STRONG -> {
                val t = if (c.settings.voiceDistancePrefix) Messages.withDistance(text, distanceM) else text
                speaker.say(t, VoicePriority.HAZARD, earcon = true, strong = level == AlertLevel.STRONG, key = "a-$hazardId")
            }
        }
    }

    private suspend fun handleFix(c: Ctx, fix: Fix) {
        val w = c.weather
        val prev = c.lastFix
        val res = c.engine.process(fix, conditions(w))
        if (!res.accepted) {
            _state.update { it.copy(speedKmh = fix.speedKmh, accuracyM = fix.accuracyM, gpsOk = false, lastFixMs = fix.timeMs) }
            return
        }
        c.lastFix = fix
        jolts.speedKmh = fix.speedKmh
        maxSpeed = maxOf(maxSpeed, fix.speedKmh)
        val moved = if (prev != null) Geo.distanceM(prev.lat, prev.lon, fix.lat, fix.lon) else 0.0
        var spoken: SpokenAlert? = null
        for (a in res.alerts) {
            speakAlert(c, a.message, a.level, a.distanceM, a.hazard.id)
            c.alertedIds += a.hazard.id
            spoken = SpokenAlert(a.message, a.level, a.hazard.type, fix.timeMs)
        }
        demo?.onAlerts(res.alerts) // the simulated rider reacts to what was actually played
        var alerted = 0; var slowed = 0
        for (p in res.passes) {
            val jolted = joltAt[p.hazardId]?.let { kotlin.math.abs(it - p.timeMs) < 30_000 } ?: false
            contributions.insertPass(PassEntity(
                clientId = UUID.randomUUID().toString(), rideId = c.rideId, hazardId = p.hazardId, timeMs = p.timeMs,
                approachKmh = p.approachSpeedKmh, spotKmh = p.spotSpeedKmh, safeKmh = p.safeSpeedKmh, alerted = p.alerted,
                alertLevel = p.alertLevel?.name?.lowercase(), rain = p.rain, fog = p.fog, jolted = jolted, simulated = c.simulated,
                profile = PassProfile.encode(p.profile), alertAtM = p.alertAtM, wordingVariant = p.wordingVariant,
                spotMultiplier = p.spotMultiplier, published = p.published,
            ))
            if (p.alerted) {
                alerted++
                if (p.success) {
                    slowed++
                    if (c.settings.voiceConfirmations) speaker.say(Messages.CONFIRM_SAFE, VoicePriority.CONFIRMATION, key = "ok-${p.hazardId}-${p.timeMs}")
                }
            }
        }
        c.breaks.update(fix.timeMs, fix.speedKmh)?.let { msg ->
            speaker.say(msg, VoicePriority.NOTICE)
            spoken = SpokenAlert(msg, null, null, fix.timeMs)
        }
        // street name from the nearest cached OSM way (map matching), and the riding map's hazards
        val match = c.streets?.match(fix.lat, fix.lon, res.bearingDeg)
        if (!c.simulated) { c.trail += fix.lat to fix.lon; if (c.trail.size > 900) c.trail.subList(0, c.trail.size - 900).clear() }
        val nextId = res.next?.hazard?.id
        val bearing = res.bearingDeg
        val marks = c.engineHazards.mapNotNull { h ->
            val d = Geo.distanceM(fix.lat, fix.lon, h.lat, h.lon)
            if (d > 1_500) null else MapHazard(h.id, h.lat, h.lon, h.type,
                ahead = bearing != null && d <= 800 && WarningMath.isAhead(fix.lat, fix.lon, bearing, h, c.cfg), next = h.id == nextId)
        }
        _state.update { s ->
            s.copy(
                speedKmh = fix.speedKmh, accuracyM = fix.accuracyM, gpsOk = true, lastFixMs = fix.timeMs, next = res.next,
                lat = fix.lat, lon = fix.lon, bearingDeg = res.bearingDeg,
                lastAlert = spoken ?: s.lastAlert, distanceM = s.distanceM + moved, alerts = s.alerts + res.alerts.size,
                passes = s.passes + res.passes.size, alertedPasses = s.alertedPasses + alerted, slowedPasses = s.slowedPasses + slowed,
                weather = w, street = match?.street ?: if (c.streets != null) null else s.street,
                streetNote = when {
                    c.streets == null -> "Street names load with the map data"
                    match == null -> "No mapped road within 35 m"
                    else -> ""
                },
                trail = if (c.simulated) s.trail else c.trail.toList(), mapHazards = marks,
            )
        }
    }

    private suspend fun recordJolt(c: Ctx, magnitude: Double) {
        val f = c.lastFix ?: return
        val near = c.engineHazards.minByOrNull { Geo.distanceM(f.lat, f.lon, it.lat, it.lon) }
            ?.takeIf { Geo.distanceM(f.lat, f.lon, it.lat, it.lon) <= c.cfg.joltAttachRadiusM }
        near?.let { joltAt[it.id] = f.timeMs }
        contributions.insertJolt(JoltEntity(UUID.randomUUID().toString(), f.lat, f.lon, f.timeMs, f.speedKmh, magnitude, near?.id, c.simulated))
    }

    private suspend fun loadHazards(c: Ctx, lat: Double, lon: Double, includeDemo: Boolean = false) {
        c.engineHazards = hazards.engineHazardsNear(lat, lon, 3_500.0, c.cfg, includeDemo, simulated = c.simulated)
        c.engine.updateHazards(c.engineHazards)
        hazards.markPublished(c.engineHazards.map { it.id }, c.simulated)
        _state.update { it.copy(hazardsLoaded = c.engineHazards.size) }
    }

    private suspend fun loadStreets(c: Ctx, lat: Double, lon: Double) {
        val roads = osm.roadsAround(lat, lon, 2_500.0)
        if (roads.isNotEmpty()) c.streets = withContext(Dispatchers.Default) { StreetMatcher(roads) }
    }

    private fun areaText(s: AreaStatus): String = when (s) {
        is AreaStatus.Ready -> if (s.fetchedNew) "OpenStreetMap hazards updated" else "Using saved OpenStreetMap hazards"
        is AreaStatus.Failed -> if (s.offlineCopy) "Offline – using saved hazards" else "Could not load OpenStreetMap hazards (${s.message})"
        is AreaStatus.Throttled -> "Hazard download paused (${s.retryInS}s)"
        AreaStatus.Loading -> "Loading OpenStreetMap hazards…"
        AreaStatus.Idle -> ""
    }

    // ------------------------------------------------------------------ real GPS ride
    private suspend fun runReal() {
        val s = settings.current()
        val cfg = s.engineConfig()
        applyVoiceSettings(s)
        val c = Ctx(newRide(false), false, cfg, WarningEngine(emptyList(), cfg), s)
        _state.update { it.copy(rideId = c.rideId) }
        val first = location.current(6_000)
        if (first != null) {
            settings.setLastArea(first.latitude, first.longitude)
            loadHazards(c, first.latitude, first.longitude)
            loadStreets(c, first.latitude, first.longitude)
            scope.launch {
                weather.refresh(first.latitude, first.longitude)
                val st = osm.ensureArea(first.latitude, first.longitude)
                _state.update { it.copy(areaNote = areaText(st)) }
                loadHazards(c, first.latitude, first.longitude)
                loadStreets(c, first.latitude, first.longitude)
            }
        }
        _state.update { it.copy(phase = RidePhase.RIDING, startMs = System.currentTimeMillis(), preparingText = "") }
        speaker.say(Messages.RIDE_START, VoicePriority.NOTICE)
        if (s.joltSensing) jolts.start(cfg) { m -> scope.launch { recordJolt(c, m) } }
        val weatherJob = scope.launch { weather.effective.collect { c.weather = it; _state.update { st -> st.copy(weather = it) } } }
        var centre: Pair<Double, Double>? = first?.let { it.latitude to it.longitude }
        var lastAreaCheck = 0L
        try {
            location.rideUpdates().collect { loc ->
                val fix = loc.toFix()
                handleFix(c, fix)
                val now = System.currentTimeMillis()
                val cen = centre
                if (cen == null || Geo.distanceM(cen.first, cen.second, fix.lat, fix.lon) > 1_000) {
                    centre = fix.lat to fix.lon
                    loadHazards(c, fix.lat, fix.lon)
                    loadStreets(c, fix.lat, fix.lon)
                    settings.setLastArea(fix.lat, fix.lon)
                }
                if (now - lastAreaCheck > 20_000) {
                    lastAreaCheck = now
                    if (!osm.isCovered(fix.lat, fix.lon, cfg.osmRefreshRadiusM)) scope.launch {
                        // rider left the cached area: fetch the new tiles (throttled per Overpass policy)
                        val st = osm.ensureArea(fix.lat, fix.lon)
                        _state.update { it.copy(areaNote = areaText(st)) }
                        if (st is AreaStatus.Ready) { loadHazards(c, fix.lat, fix.lon); loadStreets(c, fix.lat, fix.lon) }
                    }
                    weather.refresh(fix.lat, fix.lon)
                }
            }
        } finally {
            weatherJob.cancel()
            jolts.stop()
        }
    }

    private fun Location.toFix(): Fix = Fix(
        lat = latitude, lon = longitude,
        speedKmh = if (hasSpeed()) speed * 3.6 else 0.0,
        bearingDeg = if (hasBearing()) bearing.toDouble() else null,
        accuracyM = if (hasAccuracy()) accuracy.toDouble() else 99.0,
        timeMs = time,
    )

    // ------------------------------------------------------------------ SIMULATED route (demo ride and multi-rider runs)
    private class SimRoute(val path: List<Pair<Double, Double>>, val hazards: List<Hazard>, val roads: List<OsmWay>, val note: String)

    private suspend fun buildSimRoute(cfg: EngineConfig, seed: Int, onStatus: (String) -> Unit): SimRoute {
        val here = if (location.hasPermission()) location.current(5_000) else null
        if (here != null) {
            onStatus("Loading real roads and hazards near you…")
            settings.setLastArea(here.latitude, here.longitude)
            val st = withTimeoutOrNull(70_000) { osm.ensureArea(here.latitude, here.longitude) }
            val hz = hazards.engineHazardsNear(here.latitude, here.longitude, 3_500.0, cfg, simulated = true)
            val roads = osm.roadsAround(here.latitude, here.longitude, 2_500.0)
            val path = withContext(Dispatchers.Default) {
                DemoRouteBuilder.build(roads, hz, here.latitude, here.longitude, seed = seed)?.map { it.lat to it.lon }
            }
            if (path != null && path.size >= 2) return SimRoute(path, hz, roads, "Real OpenStreetMap roads near you · speeds are simulated")
            val why = "No road data near you${if (st is AreaStatus.Failed) " (offline)" else ""}"
            return fallbackRoute("$why · using the bundled demo route (Ajmer)")
        }
        return fallbackRoute("No location · using the bundled demo route (Ajmer)")
    }

    private suspend fun fallbackRoute(note: String) = SimRoute(hazards.fallbackDemoRoute(),
        hazards.withAlertSettings(hazards.fallbackDemoHazards(), simulated = true), hazards.fallbackDemoRoads(), note)

    // ------------------------------------------------------------------ SIMULATED demo ride
    private suspend fun runDemo() {
        val s = settings.current()
        val cfg = s.engineConfig()
        applyVoiceSettings(s)
        simSpeed = s.simSpeed
        val run = settings.nextDemoRun()
        val route = buildSimRoute(cfg, run) { t -> _state.update { it.copy(preparingText = t) } }
        val d = DemoRide(route.path, route.hazards, run)
        demo = d
        val c = Ctx(newRide(true), true, cfg, WarningEngine(route.hazards, cfg), s, engineHazards = route.hazards)
        hazards.markPublished(route.hazards.map { it.id }, simulated = true)
        if (route.roads.isNotEmpty()) c.streets = withContext(Dispatchers.Default) { StreetMatcher(route.roads) }
        _state.update {
            it.copy(rideId = c.rideId, phase = RidePhase.RIDING, startMs = System.currentTimeMillis(), preparingText = "",
                demoNote = route.note, hazardsLoaded = route.hazards.size, route = route.path, simSpeed = simSpeed)
        }
        speaker.say(Messages.RIDE_START, VoicePriority.NOTICE)
        val weatherJob = scope.launch { weather.effective.collect { c.weather = it } }
        c.weather = weather.effective.first()
        var lastSimJolt = 0L
        var simClock = System.currentTimeMillis()
        try {
            while (scope.isActive && !d.finished) {
                simClock += 1_000 // one simulated second per step, played back at 1×/3×/5×
                handleFix(c, d.step(simClock))
                if (d.simulatedJoltHere() && simClock - lastSimJolt > 3_000) { lastSimJolt = simClock; recordJolt(c, 6.0) }
                _state.update { it.copy(demoProgress = d.progress) }
                delay(1_000L / simSpeed)
            }
        } finally {
            weatherJob.cancel(); demo = null
        }
    }

    // ------------------------------------------------------------------ end of ride
    private suspend fun finish() {
        val s = _state.value
        val id = s.rideId
        jolts.stop()
        if (id == null) { _state.value = s.copy(phase = RidePhase.FINISHED, error = s.error ?: "Ride could not start"); return }
        rides.ride(id)?.let { r ->
            val hadPasses = contributions.passesForRide(id).isNotEmpty()
            rides.upsert(r.copy(endMs = System.currentTimeMillis(), distanceM = s.distanceM, alerts = s.alerts,
                maxSpeedKmh = maxSpeed, votingDone = !hadPasses))
        }
        if (runCatching { settings.current().voiceSummary }.getOrDefault(true)) {
            speaker.say(Messages.rideSummary(s.alertedPasses, s.slowedPasses), VoicePriority.INFO, key = "summary-$id")
        }
        _state.value = s.copy(phase = RidePhase.FINISHED, speedKmh = 0.0, stopping = false)
        sync.syncSoon()
    }

    // ------------------------------------------------------------------ SIMULATED multi-rider runs
    private var simRoute: SimRoute? = null

    /**
     * Simulates [riders] riders × [passesPerRider] passes over a route near the rider (or the bundled one), through
     * the real engine, and stores the passes and votes as SIMULATED with simulated rider ids (never uploaded).
     * The first run per spot also creates "before publishing" baseline passes; later runs (e.g. after an alert change)
     * continue the timeline so they are evaluated as "after change".
     */
    fun simulateRiders(riders: Int, passesPerRider: Int, newRoute: Boolean = false) {
        if (_sim.value.running || _state.value.active) return
        _sim.value = SimRunState(running = true, text = "Preparing a simulated route…", lastSummary = _sim.value.lastSummary)
        scope.launch {
            try {
                val s = settings.current()
                val cfg = s.engineConfig()
                val route = simRoute.takeIf { !newRoute } ?: buildSimRoute(cfg, seed = 1) { t -> _sim.update { it.copy(text = t) } }
                simRoute = route
                // fresh per-spot settings (an alert change made on the report card applies to the next run)
                val hz = hazards.withAlertSettings(route.hazards, simulated = true)
                val rows = spotAlerts.all(true).associateBy { it.hazardId }
                val now = System.currentTimeMillis()
                val runNo = settings.nextSimRun()
                val firstTime = hz.none { rows[it.id]?.publishedMs != null && (rows[it.id]?.publishedMs ?: 0) < now - 86_400_000L }
                val baselinePerRider = 2
                val sessions: List<com.brakebol.engine.demo.SimSession>
                val pubFor: (String) -> Long?
                if (firstTime) {
                    val (pub, base, live) = SimTimeline.firstRun(now, riders, passesPerRider, baselinePerRider, salt = runNo)
                    spotAlerts.insertIfAbsent(hz.map { SpotAlertEntity(it.id, true, pub) })
                    // a spot whose simulated row existed with a later publish time is moved back to this timeline
                    hz.forEach { h -> rows[h.id]?.let { r -> if (r.publishedMs == null || r.publishedMs > pub) spotAlerts.upsert(r.copy(publishedMs = pub)) } }
                    sessions = base + live
                    pubFor = { pub }
                } else {
                    val lastChange = rows.values.mapNotNull { it.changedMs }.maxOrNull() ?: 0L
                    sessions = SimTimeline.laterRun(maxOf(now, lastChange), riders, passesPerRider, salt = runNo)
                    pubFor = { id -> rows[id]?.publishedMs }
                }
                _sim.update { it.copy(text = "Simulating ${riders} riders × ${sessions.size / riders} passes…") }
                val result = withContext(Dispatchers.Default) {
                    MultiRiderSim(route.path, hz, cfg).run(sessions, seed = runNo, publishedAtMs = pubFor)
                }
                val rideId = "simbatch-$runNo"
                rides.upsert(RideEntity(rideId, startMs = sessions.minOf { it.startMs }, endMs = now, simulated = true, votingDone = true))
                contributions.insertPasses(result.passes.map { sp ->
                    val p = sp.record
                    PassEntity(UUID.randomUUID().toString(), rideId, p.hazardId, p.timeMs, p.approachSpeedKmh, p.spotSpeedKmh,
                        p.safeSpeedKmh, p.alerted, p.alertLevel?.name?.lowercase(), p.rain, p.fog, sp.jolted, simulated = true,
                        synced = true, riderId = sp.riderId, profile = PassProfile.encode(p.profile), alertAtM = p.alertAtM,
                        wordingVariant = p.wordingVariant, spotMultiplier = p.spotMultiplier, published = p.published)
                })
                contributions.insertVotes(result.votes.map { v ->
                    VoteEntity(UUID.randomUUID().toString(), rideId, v.hazardId, v.risky, v.reason?.key, v.timeMs, simulated = true,
                        synced = true, riderId = v.riderId)
                })
                val summary = "SIMULATED run $runNo: ${riders} riders, ${result.sessions} rides, ${result.passes.size} passes " +
                    "(${result.baselinePasses} before publishing), ${result.alerts} alerts, ${result.votes.size} votes · " + route.note
                _sim.value = SimRunState(running = false, text = "", lastSummary = summary)
            } catch (e: Exception) {
                Timber.e(e, "simulation failed")
                _sim.value = SimRunState(running = false, error = e.message ?: "Simulation failed", lastSummary = _sim.value.lastSummary)
            }
        }
    }

    /** Removes all SIMULATED multi-rider data and the simulated timeline (real data is untouched). */
    fun clearSimulatedRiders() = scope.launch {
        contributions.deleteSimRiderPasses(); contributions.deleteSimRiderVotes(); spotAlerts.deleteSimulated()
        rides.deleteSimBatches()
        simRoute = null
        _sim.value = SimRunState(lastSummary = "Simulated riders cleared")
    }
}
