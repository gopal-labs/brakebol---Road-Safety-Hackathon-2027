package com.brakebol.app.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.brakebol.app.data.local.ContributionDao
import com.brakebol.app.data.local.RideDao
import com.brakebol.app.data.prefs.AppSettings
import com.brakebol.app.data.prefs.HourRange
import com.brakebol.app.data.prefs.SettingsRepository
import com.brakebol.app.data.remote.dto.PointsDto
import com.brakebol.app.data.repository.OsmAreaRepository
import com.brakebol.app.data.repository.SyncRepository
import com.brakebol.app.domain.SyncStatus
import com.brakebol.app.ride.HindiSpeaker
import com.brakebol.app.ride.RideSessionManager
import com.brakebol.app.ride.VoiceStatus
import com.brakebol.app.ui.components.SectionCard
import com.brakebol.app.ui.components.StatBlock
import com.brakebol.app.ui.components.fmtDistance
import com.brakebol.app.ui.theme.Brand
import com.brakebol.engine.Contribution
import com.brakebol.engine.ContributionStatus
import com.brakebol.engine.Points
import com.brakebol.engine.PointsSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import kotlin.math.roundToInt

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val sync: SyncRepository,
    private val osm: OsmAreaRepository,
    private val speaker: HindiSpeaker,
    private val manager: RideSessionManager,
    private val listener: com.brakebol.app.ride.VoiceListener,
    contributions: ContributionDao,
    rides: RideDao,
) : ViewModel() {
    private fun <T> kotlinx.coroutines.flow.Flow<T>.state(init: T) = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), init)
    val s: StateFlow<AppSettings> = settings.settings.state(AppSettings())
    val syncStatus: StateFlow<SyncStatus?> = sync.status.state(null)
    val pending: StateFlow<Int> = sync.pendingUploads.state(0)
    val voice = speaker.status
    val tiles: StateFlow<Int> = osm.tileCount().state(0)
    val rideCount: StateFlow<Int> = rides.realRideCount().state(0)
    val distance: StateFlow<Double> = rides.realDistance().state(0.0)
    val deviceId = MutableStateFlow("")
    val message = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)

    /** Server points when a server is set and has answered; otherwise this phone's own reports (all pending until confirmed). */
    val points: StateFlow<Pair<PointsSummary, Boolean>> = combine(sync.points, contributions.reportsFlow(), settings.settings) { server, reports, st ->
        if (st.backendUrl.isNotBlank() && server != null) server.toSummary() to true
        else Points.summarize(reports.filter { !it.simulated }.map {
            Contribution(it.hazardId, it.timeMs / 86_400_000L, ContributionStatus.fromKey(it.status), it.timeMs)
        }) to false
    }.state(PointsSummary(0, 0, 0, 0, 1.0, false) to false)

    private fun PointsDto.toSummary() = PointsSummary(points, confirmed, wrong, pending, trust, verified)

    init { viewModelScope.launch { deviceId.value = settings.deviceId() } }

    fun saveAndTest(url: String) = viewModelScope.launch {
        busy.value = true
        val clean = url.trim().trimEnd('/')
        if (clean.isEmpty()) { settings.setBackendUrl(""); message.value = "Server removed – data stays on this phone"; busy.value = false; return@launch }
        val r = sync.test(clean)
        r.onSuccess {
            settings.setBackendUrl(clean)
            message.value = "Connected · ${it.app ?: "BrakeBol server"} ${it.version ?: ""} · ${it.hazards} spots"
            sync.syncNow()
        }.onFailure { message.value = "Not saved – ${it.message ?: "server not reachable"}" }
        busy.value = false
    }

    fun syncNow() = viewModelScope.launch {
        busy.value = true
        message.value = when (val o = sync.syncNow()) {
            SyncRepository.Outcome.NoServer -> "Set a server URL first – without one, everything stays on this phone."
            is SyncRepository.Outcome.Done -> "Synced: uploaded ${o.uploaded}, ${o.hazards} spots from the server"
            is SyncRepository.Outcome.Failed -> "Sync failed: ${o.message} (will retry automatically)"
        }
        busy.value = false
    }

    fun testVoice() { manager.testVoice() }
    fun recheckVoice() = speaker.recheck()
    fun installVoice() = speaker.installVoiceIntent()
    fun setRate(v: Float) = viewModelScope.launch { settings.setSpeechRate(v); speaker.rate = v }
    fun setVoiceOn(v: Boolean) = viewModelScope.launch { settings.setVoice(enabled = v); speaker.enabled = v }
    fun setConfirmations(v: Boolean) = viewModelScope.launch { settings.setVoice(confirmations = v) }
    fun setDistancePrefix(v: Boolean) = viewModelScope.launch { settings.setVoice(distancePrefix = v) }
    fun setSummary(v: Boolean) = viewModelScope.launch { settings.setVoice(summary = v) }
    fun setVoiceAnswers(v: Boolean) = viewModelScope.launch { settings.setVoice(answers = v) }
    fun hasMic() = listener.hasPermission()
    fun recognizerAvailable() = listener.available()
    fun setMultiplier(v: Double) = viewModelScope.launch { settings.setMultiplier(v) }
    fun setDemo(v: Boolean) = viewModelScope.launch { settings.setDemoMode(v) }
    fun setJolts(v: Boolean) = viewModelScope.launch { settings.setJoltSensing(v) }
    fun setHours(which: String, r: HourRange) = viewModelScope.launch { settings.setHours(which, r) }
    fun clearOsm() = viewModelScope.launch { osm.clearCache(); message.value = "Saved OpenStreetMap hazards cleared" }
}

@Composable
fun ProfileScreen(onAbout: () -> Unit, vm: ProfileViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val s by vm.s.collectAsStateWithLifecycle()
    val pts by vm.points.collectAsStateWithLifecycle()
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle()
    val voice by vm.voice.collectAsStateWithLifecycle()
    val tiles by vm.tiles.collectAsStateWithLifecycle()
    val rides by vm.rideCount.collectAsStateWithLifecycle()
    val dist by vm.distance.collectAsStateWithLifecycle()
    val device by vm.deviceId.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var url by remember(s.backendUrl) { mutableStateOf(s.backendUrl) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Profile", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        PointsCard(pts.first, pts.second, rides, dist, device)

        SectionCard(title = "Server & sync") {
            Text("Optional. Point BrakeBol at your own server to share votes and see everyone's report card. Without one, all data stays on this phone.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Server URL") }, singleLine = true,
                placeholder = { Text("http://192.168.1.10:8000") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { vm.saveAndTest(url) }, enabled = !busy) { Text("Save & test") }
                OutlinedButton(onClick = vm::syncNow, enabled = !busy) { Text("Sync now") }
            }
            Text("$pending waiting to upload" + (syncStatus?.let { " · last sync ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.lastMs))}: ${it.message}" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = if (syncStatus?.ok == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            msg?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
        }

        SectionCard(title = "Voice") {
            Text(voice.text, color = if (voice == VoiceStatus.READY) Brand.Safe else MaterialTheme.colorScheme.error, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = vm::testVoice) { Text("Test alert voice") }
                if (voice != VoiceStatus.READY) OutlinedButton(onClick = { runCatching { ctx.startActivity(vm.installVoice()) }; vm.recheckVoice() }) { Text("Install Hindi voice") }
            }
            var rate by remember(s.speechRate) { mutableFloatStateOf(s.speechRate) }
            Text("Speaking speed: ${(rate * 100).roundToInt()}%", style = MaterialTheme.typography.bodyMedium)
            Slider(rate, { rate = it }, valueRange = 0.6f..1.4f, steps = 7, onValueChangeFinished = { vm.setRate(rate) })
            HorizontalDivider()
            ToggleRow("Voice alerts", "Hindi speech for warnings, ride start, break reminder. Off = beep + on-screen text only.", s.voiceEnabled, vm::setVoiceOn)
            ToggleRow("Distance in warnings", "Says \u201C200 मीटर बाद,\u201D before the warning (the warning sentence itself is unchanged).",
                s.voiceDistancePrefix, vm::setDistancePrefix)
            ToggleRow("Praise when you slow down", "\u201Cशाबाश, गति सही है\u201D after an alerted spot passed at a safe speed.", s.voiceConfirmations, vm::setConfirmations)
            ToggleRow("Ride summary", "\u201Cआज आपने 6 में से 5 जगह गति कम की\u201D when the ride ends.", s.voiceSummary, vm::setSummary)
            var askMic by remember { mutableStateOf(false) }
            val micLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
                vm.setVoiceAnswers(ok)
                if (!ok) vm.message.value = "Microphone not allowed – after-ride questions stay on screen."
            }
            ToggleRow("Answer after-ride questions by voice", "Asks each spot's question in Hindi after the ride, only when you are stopped, " +
                "and listens for हाँ / नहीं and a reason. Buttons always remain." + if (!vm.recognizerAvailable()) " (No speech recogniser found on this phone.)" else "",
                s.voiceAnswers) { on -> if (on && !vm.hasMic()) askMic = true else vm.setVoiceAnswers(on) }
            if (askMic) androidx.compose.material3.AlertDialog(
                onDismissRequest = { askMic = false },
                title = { Text("Use the microphone after rides?") },
                text = { Text("BrakeBol listens only after a ride, while you are stopped, to hear your answer (हाँ / नहीं and a reason). " +
                    "Speech is turned into text by your phone's speech service; BrakeBol saves only the vote, never audio.") },
                confirmButton = { TextButton(onClick = { askMic = false; micLauncher.launch(android.Manifest.permission.RECORD_AUDIO) }) { Text("Continue") } },
                dismissButton = { TextButton(onClick = { askMic = false }) { Text("Not now") } },
            )
        }

        SectionCard(title = "Alerts") {
            var mult by remember(s.alertDistanceMultiplier) { mutableFloatStateOf(s.alertDistanceMultiplier.toFloat()) }
            Text("Alert distance: ×${"%.1f".format(mult)}" + if (mult <= 1.0f) " (standard)" else " (earlier)", style = MaterialTheme.typography.bodyMedium)
            Slider(mult, { mult = it }, valueRange = 1f..2f, steps = 9, onValueChangeFinished = { vm.setMultiplier(mult.toDouble()) })
            Text("Only makes alerts earlier – never later than the safety formula.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
            Text("Stronger crossing warnings during these hours (and always after dark):", style = MaterialTheme.typography.bodyMedium)
            HourRow("School (morning)", s.schoolMorning) { vm.setHours("school_am", it) }
            HourRow("School (afternoon)", s.schoolAfternoon) { vm.setHours("school_pm", it) }
            HourRow("Market", s.market) { vm.setHours("market", it) }
            HorizontalDivider()
            ToggleRow("Road jolt sensing", "Uses the accelerometer and gyroscope to spot broken road (above 10 km/h).", s.joltSensing, vm::setJolts)
            ToggleRow("Demo mode", "Shows the SIMULATED demo ride on the Ride tab.", s.demoMode, vm::setDemo)
        }

        SectionCard(title = "Offline map data") {
            Text("$tiles OpenStreetMap areas saved (≈2 km squares). Rides use saved hazards when offline.",
                style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = vm::clearOsm) { Text("Clear saved hazards") }
        }

        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).clickable(onClick = onAbout)
            .background(MaterialTheme.colorScheme.surfaceContainerLow).padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("About, credits & privacy", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("BrakeBol ${com.brakebol.app.BuildConfig.VERSION_NAME} · OpenStreetMap, Open-Meteo, MapLibre", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null)
        }
        Spacer(Modifier.height(8.dp))
    }
    LaunchedEffect(Unit) { vm.recheckVoice() }
}

@Composable
private fun PointsCard(p: PointsSummary, fromServer: Boolean, rides: Int, dist: Double, device: String) {
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge)
        .background(Brush.linearGradient(listOf(Brand.Teal, Brand.Navy))).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(54.dp).clip(CircleShape).background(Brand.Saffron), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.WorkspacePremium, null, tint = Color(0xFF1F1300), modifier = Modifier.size(32.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("${p.points} points", style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Black)
                Text("Rider ${device.take(8)}", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.8f))
            }
        }
        if (p.verified) Row(Modifier.clip(CircleShape).background(Color.White).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Verified, null, tint = Brand.Teal, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
            Text("Verified contributor", color = Brand.Teal, fontWeight = FontWeight.Bold)
        } else Text("Verified contributor badge: 5 confirmed reports with good trust (${p.confirmed}/5)",
            style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.85f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            WhiteStat("${p.confirmed}", "confirmed"); WhiteStat("${p.pending}", "pending"); WhiteStat("${(p.trust * 100).roundToInt()}%", "trust")
            WhiteStat("$rides", "real rides"); WhiteStat(fmtDistance(dist), "ridden")
        }
        Text((if (fromServer) "From your server. " else "This phone only. ") +
            "Points come only from reports other riders or sensors confirm – never for speed or distance. Max 30 a day. No real rewards in this version.",
            style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.8f))
    }
}

@Composable
private fun WhiteStat(v: String, l: String) {
    Column {
        Text(v, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(l, color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ToggleRow(title: String, body: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange)
    }
}

@Composable
private fun HourRow(label: String, r: HourRange, onChange: (HourRange) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Stepper("%02d".format(r.start), { if (r.start > 0) onChange(r.copy(start = r.start - 1)) }, { if (r.start + 1 < r.end) onChange(r.copy(start = r.start + 1)) })
        Text("–")
        Stepper("%02d".format(r.end), { if (r.end - 1 > r.start) onChange(r.copy(end = r.end - 1)) }, { if (r.end < 24) onChange(r.copy(end = r.end + 1)) })
    }
}

@Composable
private fun Stepper(v: String, minus: () -> Unit, plus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = minus, Modifier.size(32.dp)) { Icon(Icons.Rounded.Remove, "Earlier", Modifier.size(18.dp)) }
        Text("$v:00", fontWeight = FontWeight.SemiBold)
        IconButton(onClick = plus, Modifier.size(32.dp)) { Icon(Icons.Rounded.Add, "Later", Modifier.size(18.dp)) }
    }
}
