package com.brakebol.app.ui.ride

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.HowToVote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.brakebol.app.data.local.RideDao
import com.brakebol.app.data.local.RideEntity
import com.brakebol.app.data.location.LocationClient
import com.brakebol.app.data.prefs.AppSettings
import com.brakebol.app.data.prefs.SettingsRepository
import com.brakebol.app.data.repository.HazardRepository
import com.brakebol.app.data.repository.OsmAreaRepository
import com.brakebol.app.data.repository.WeatherRepository
import com.brakebol.app.domain.AreaStatus
import com.brakebol.app.domain.EffectiveWeather
import com.brakebol.app.domain.HazardItem
import com.brakebol.app.domain.WeatherMode
import com.brakebol.app.ride.HindiSpeaker
import com.brakebol.app.ride.RidePhase
import com.brakebol.app.ride.RideSessionManager
import com.brakebol.app.ride.RideState
import com.brakebol.app.ride.VoiceStatus
import com.brakebol.app.ui.components.HazardBadge
import com.brakebol.app.ui.components.SectionCard
import com.brakebol.app.ui.components.StatBlock
import com.brakebol.app.ui.components.fmtDistance
import com.brakebol.app.ui.components.fmtDuration
import com.brakebol.app.ui.theme.Brand
import com.brakebol.engine.HazardType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class RideViewModel @Inject constructor(
    private val manager: RideSessionManager,
    private val settings: SettingsRepository,
    private val weather: WeatherRepository,
    private val osm: OsmAreaRepository,
    private val hazards: HazardRepository,
    private val location: LocationClient,
    speaker: HindiSpeaker,
    rides: RideDao,
) : ViewModel() {
    val ride: StateFlow<RideState> = manager.state
    val settingsState: StateFlow<AppSettings> = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())
    val weatherState: StateFlow<EffectiveWeather?> = weather.effective.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val area: StateFlow<AreaStatus> = osm.status
    val voice = speaker.status
    val nearby: StateFlow<List<HazardItem>?> = settings.lastArea.flatMapLatest { a ->
        if (a == null) flowOf(null) else hazards.observeNear(a.first, a.second, 2_500.0)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val lastRide: StateFlow<RideEntity?> = rides.lastRide().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val pendingVote: StateFlow<RideEntity?> = rides.pendingVoteRide().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    init { speaker.init(); refreshArea(false) }

    fun hasLocation() = location.hasFinePermission()

    fun refreshArea(force: Boolean) = viewModelScope.launch {
        val loc = location.current(6_000) ?: return@launch
        settings.setLastArea(loc.latitude, loc.longitude)
        launch { weather.refresh(loc.latitude, loc.longitude, force) }
        osm.ensureArea(loc.latitude, loc.longitude, force = false)
    }

    fun setWeather(m: WeatherMode) = viewModelScope.launch { settings.setWeatherMode(m) }
    fun startReal() = manager.startReal()
    fun startDemo() = manager.startDemo()
    val sim = manager.sim
    fun setSimSpeed(x: Int) = manager.setSimSpeed(x)
    fun setSimRiders(n: Int) = viewModelScope.launch { settings.setSim(riders = n) }
    fun setSimPasses(n: Int) = viewModelScope.launch { settings.setSim(passes = n) }
    fun simulateRiders(newRoute: Boolean) = viewModelScope.launch {
        val st = settings.current(); manager.simulateRiders(st.simRiders, st.simPassesPerRider, newRoute)
    }
}

@Composable
fun RideScreen(onOpenRiding: () -> Unit, onOpenAfterRide: (String) -> Unit, vm: RideViewModel = hiltViewModel()) {
    val ride by vm.ride.collectAsStateWithLifecycle()
    val s by vm.settingsState.collectAsStateWithLifecycle()
    val w by vm.weatherState.collectAsStateWithLifecycle()
    val area by vm.area.collectAsStateWithLifecycle()
    val nearby by vm.nearby.collectAsStateWithLifecycle()
    val last by vm.lastRide.collectAsStateWithLifecycle()
    val pending by vm.pendingVote.collectAsStateWithLifecycle()
    val voice by vm.voice.collectAsStateWithLifecycle()
    val simState by vm.sim.collectAsStateWithLifecycle()
    var askedNotif by remember { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var pendingStart by remember { mutableStateOf<Int?>(null) } // 1 = real, 0 = demo, 2 = simulate riders
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val start = pendingStart; pendingStart = null
        if (res[Manifest.permission.ACCESS_FINE_LOCATION] == true) { vm.refreshArea(false); if (start == 1) { vm.startReal(); onOpenRiding() } }
        if (start == 0) { vm.startDemo(); onOpenRiding() } // demo works without location (bundled route)
        if (start == 2) vm.simulateRiders(false)
    }
    /** true = real ride, false = demo ride, null = simulate N riders (no ride screen). */
    fun begin(real: Boolean?) {
        val code = when (real) { true -> 1; false -> 0; null -> 2 }
        if (real != null && Build.VERSION.SDK_INT >= 33 && !askedNotif) { askedNotif = true; notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        if (!vm.hasLocation()) { pendingStart = code; permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)); return }
        when (real) { true -> { vm.startReal(); onOpenRiding() }; false -> { vm.startDemo(); onOpenRiding() }; null -> vm.simulateRiders(false) }
    }
    LaunchedEffect(ride.phase) { if (ride.phase == RidePhase.FINISHED) ride.rideId?.let(onOpenAfterRide) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("BrakeBol", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
                Text(greeting(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            WeatherChip(w, s.weatherMode, vm::setWeather)
        }

        if (ride.active) ActiveRideCard(ride, onOpenRiding)
        else StartRideHero(voice, onStart = { begin(true) })

        if (s.demoMode && !ride.active) {
            OutlinedButton(onClick = { begin(false) }, modifier = Modifier.fillMaxWidth().height(52.dp),
                border = BorderStroke(1.5.dp, Brand.Simulated), colors = ButtonDefaults.outlinedButtonColors(contentColor = Brand.Simulated)) {
                Icon(Icons.Rounded.Science, null); Spacer(Modifier.width(8.dp)); Text("Try a demo ride  ·  SIMULATED", fontWeight = FontWeight.SemiBold)
            }
            SimulationCard(s, simState, vm::setSimSpeed, vm::setSimRiders, vm::setSimPasses, onRun = { begin(null) })
        }

        pending?.let { p ->
            SectionCard(container = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.HowToVote, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Were the spots risky?", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onTertiaryContainer)
                        Text("Rate the spots from your last ride${if (p.simulated) " (simulated)" else ""} – takes 20 seconds.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    }
                    IconButton(onClick = { onOpenAfterRide(p.id) }) { Icon(Icons.Rounded.ChevronRight, "Rate spots") }
                }
            }
        }

        NearbyCard(nearby, area, onRefresh = { vm.refreshArea(true) })
        last?.let { LastRideCard(it) }
        Spacer(Modifier.height(8.dp))
    }
}

private fun greeting(): String {
    val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    return when { h < 12 -> "Good morning · ride safe"; h < 17 -> "Good afternoon · ride safe"; else -> "Good evening · ride safe" }
}

@Composable
private fun StartRideHero(voice: VoiceStatus, onStart: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.background(Brush.linearGradient(listOf(Brand.Teal, Brand.TealDark))).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Ready when you are", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.titleMedium)
            Box(
                Modifier.size(188.dp).clip(CircleShape).background(Brand.Saffron),
                contentAlignment = Alignment.Center,
            ) {
                Button(onClick = onStart, modifier = Modifier.size(172.dp), shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Brand.Saffron, contentColor = Color(0xFF1F1300))) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(56.dp))
                        Text("START RIDE", fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
            Text("Real GPS · Hindi voice alerts · works offline once hazards are saved",
                color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall)
            if (voice != VoiceStatus.READY && voice != VoiceStatus.CHECKING)
                Text(voice.text + " (see Profile)", color = Brand.Saffron, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ActiveRideCard(ride: RideState, onOpen: () -> Unit) {
    SectionCard(container = MaterialTheme.colorScheme.primaryContainer) {
        Text(if (ride.simulated) "SIMULATED demo ride running" else "Ride in progress", style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Text(if (ride.phase == RidePhase.PREPARING) ride.preparingText else
            "${ride.speedKmh.toInt()} km/h · ${ride.alerts} alerts · ${fmtDistance(ride.distanceM)}",
            color = MaterialTheme.colorScheme.onPrimaryContainer)
        Button(onClick = onOpen, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Open ride screen") }
    }
}

@Composable
private fun WeatherChip(w: EffectiveWeather?, mode: WeatherMode, onSet: (WeatherMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val icon = when { w?.rain == true -> Icons.Rounded.Grain; w?.fog == true -> Icons.Rounded.Cloud; else -> Icons.Rounded.WbSunny }
    val label = when { w == null -> "Weather"; w.rain && w.fog -> "Rain + fog"; w.rain -> "Rain"; w.fog -> "Fog"; else -> "Clear" } +
        if (mode == WeatherMode.AUTO) " · Auto" else ""
    Box {
        AssistChip(onClick = { open = true }, label = { Text(label) }, leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) },
            trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null) },
            colors = if (w?.rain == true || w?.fog == true) AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
            else AssistChipDefaults.assistChipColors())
        DropdownMenu(open, onDismissRequest = { open = false }) {
            Text(w?.sourceText ?: "No weather yet", Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            WeatherMode.entries.forEach { m ->
                DropdownMenuItem(text = {
                    Text(when (m) { WeatherMode.AUTO -> "Auto (Open-Meteo)"; else -> m.label } + if (m == mode) "  ✓" else "")
                }, onClick = { onSet(m); open = false })
            }
            Text("Rain/fog: alerts come 40% earlier and\nsafe speeds drop 20%.", Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun NearbyCard(nearby: List<HazardItem>?, area: AreaStatus, onRefresh: () -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Hazards near you", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (area is AreaStatus.Loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, "Refresh hazards") }
        }
        when {
            nearby == null -> Text("Allow location to load hazards from OpenStreetMap for wherever you are.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("${nearby.size}", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black)
                    Spacer(Modifier.width(8.dp))
                    Text("within 2.5 km", Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val byType = nearby.groupingBy { it.type }.eachCount()
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    HazardType.entries.filter { (byType[it] ?: 0) > 0 }.take(5).forEach { t ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            HazardBadge(t, 34.dp)
                            Text("${byType[t]}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        val note = when (area) {
            is AreaStatus.Ready -> if (area.fetchedNew) "Updated from OpenStreetMap just now" else "Saved for offline use"
            is AreaStatus.Failed -> if (area.offlineCopy) "Offline – showing saved hazards" else "Couldn't reach OpenStreetMap: ${area.message}"
            is AreaStatus.Throttled -> "Next OpenStreetMap download in ${area.retryInS}s (fair-use limit)"
            AreaStatus.Loading -> "Downloading hazards from OpenStreetMap…"
            AreaStatus.Idle -> "Source: OpenStreetMap + rider reports + sensors"
        }
        Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun LastRideCard(r: RideEntity) {
    SectionCard(title = if (r.simulated) "Last ride · SIMULATED" else "Last ride") {
        Text(SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(Date(r.startMs)),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            StatBlock(fmtDistance(r.distanceM), "distance")
            StatBlock(fmtDuration((r.endMs ?: r.startMs) - r.startMs), "time")
            StatBlock("${r.alerts}", "alerts")
            StatBlock("${r.maxSpeedKmh.toInt()}", "max km/h")
        }
    }
}


/** Demo speed and the SIMULATED multi-rider run (feeds votes, jolts and report-card grades with simulated data). */
@Composable
private fun SimulationCard(
    s: AppSettings, st: com.brakebol.app.ride.SimRunState, onSpeed: (Int) -> Unit, onRiders: (Int) -> Unit, onPasses: (Int) -> Unit, onRun: () -> Unit,
) {
    SectionCard(container = Brand.SimulatedBg) {
        Text("Simulation · SIMULATED data", fontWeight = FontWeight.Bold, color = Brand.Simulated)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Demo ride speed", Modifier.weight(1f), color = Brand.Simulated)
            listOf(1, 3, 5).forEach { x ->
                androidx.compose.material3.FilterChip(selected = s.simSpeed == x, onClick = { onSpeed(x) }, label = { Text("${x}×") },
                    modifier = Modifier.padding(start = 6.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Riders", Modifier.weight(1f), color = Brand.Simulated)
            IconButton(onClick = { onRiders(s.simRiders - 1) }) { Text("−", style = MaterialTheme.typography.titleLarge, color = Brand.Simulated) }
            Text("${s.simRiders}", fontWeight = FontWeight.Bold, color = Brand.Simulated)
            IconButton(onClick = { onRiders(s.simRiders + 1) }) { Text("+", style = MaterialTheme.typography.titleLarge, color = Brand.Simulated) }
            Text("Passes", Modifier.padding(start = 8.dp), color = Brand.Simulated)
            IconButton(onClick = { onPasses(s.simPassesPerRider - 1) }) { Text("−", style = MaterialTheme.typography.titleLarge, color = Brand.Simulated) }
            Text("${s.simPassesPerRider}", fontWeight = FontWeight.Bold, color = Brand.Simulated)
            IconButton(onClick = { onPasses(s.simPassesPerRider + 1) }) { Text("+", style = MaterialTheme.typography.titleLarge, color = Brand.Simulated) }
        }
        Text("Runs ${s.simRiders} simulated riders × ${s.simPassesPerRider} passes over a route near you through the real warning engine. " +
            "The first run adds 2 passes per rider from before the spots were published (no alert) as a baseline. " +
            "Then open Report → Include simulated rides.", style = MaterialTheme.typography.bodySmall, color = Brand.Simulated)
        OutlinedButton(onClick = onRun, enabled = !st.running, modifier = Modifier.fillMaxWidth()) {
            if (st.running) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
            Text(if (st.running) st.text.ifEmpty { "Simulating…" } else "Simulate ${s.simRiders} riders")
        }
        (st.error ?: st.lastSummary)?.let { Text(it, style = MaterialTheme.typography.labelSmall,
            color = if (st.error != null) MaterialTheme.colorScheme.error else Brand.Simulated) }
    }
}
