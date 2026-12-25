package com.brakebol.app.ui.riding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLocationAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.GpsOff
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.brakebol.app.ride.RidePhase
import com.brakebol.app.ride.RideSessionManager
import com.brakebol.app.ride.RideState
import com.brakebol.app.ui.components.FullScreenCenter
import com.brakebol.app.ui.components.HazardBadge
import com.brakebol.app.ui.components.SimulatedBanner
import com.brakebol.app.ui.components.fmtDistance
import com.brakebol.app.ui.components.fmtDuration
import com.brakebol.app.ui.theme.Brand
import com.brakebol.app.ui.theme.SpeedStyle
import com.brakebol.engine.AlertLevel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import javax.inject.Inject

@HiltViewModel
class RidingViewModel @Inject constructor(private val manager: RideSessionManager) : ViewModel() {
    val state = manager.state
    fun stop() = manager.stop()
    fun setSimSpeed(x: Int) = manager.setSimSpeed(x)
}

/** Full-screen riding view: speed and next hazard only. No buttons while moving; a big Stop when stationary. */
@Composable
fun RidingScreen(onFinished: (String) -> Unit, onClose: () -> Unit, onReport: () -> Unit, vm: RidingViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    LaunchedEffect(s.phase, s.rideId) {
        if (s.phase == RidePhase.FINISHED) { val id = s.rideId; if (id != null) onFinished(id) else onClose() }
        if (s.phase == RidePhase.IDLE) onClose()
    }
    BackHandler { onClose() } // the ride keeps running in the background service
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        if (s.phase == RidePhase.PREPARING) {
            FullScreenCenter {
                CircularProgressIndicator(Modifier.size(56.dp))
                Spacer(Modifier.height(18.dp))
                Text(s.preparingText, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
                if (s.simulated) SimulatedBanner(modifier = Modifier.padding(24.dp))
            }
            return@Surface
        }
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Rounded.KeyboardArrowDown, "Minimise") }
                Text(if (s.simulated) "Demo ride" else "Riding", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                if (s.simulated) SimSpeedChips(s.simSpeed, vm::setSimSpeed) else GpsPill(s)
            }
            if (s.simulated) {
                SimulatedBanner("SIMULATED ride – speeds are invented" + if (s.demoNote.isNotEmpty()) " · ${s.demoNote}" else "")
                LinearProgressIndicator(progress = { s.demoProgress.toFloat() }, modifier = Modifier.fillMaxWidth())
            }
            // glanceable live map with the current street
            Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(22.dp))) {
                RideMap(s.lat, s.lon, s.bearingDeg, s.route, s.trail, s.mapHazards, Modifier.fillMaxSize())
                StreetBanner(s, Modifier.align(Alignment.TopStart).padding(10.dp))
                Text("© OpenStreetMap contributors", Modifier.align(Alignment.BottomEnd)
                    .background(Color.White.copy(alpha = 0.75f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall, color = Color(0xFF333333))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${s.speedKmh.toInt()}", style = SpeedStyle, color = speedColor(s))
                    Text("km/h", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${fmtDistance(s.distanceM)} · ${fmtDuration(now - s.startMs)}", style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${s.alerts} alerts · slowed at ${s.slowedPasses}/${s.alertedPasses}", style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    s.weather?.let { w -> if (w.rain || w.fog) Text(if (w.rain) "बारिश – rain mode on" else "कोहरा – fog mode on",
                        color = Brand.SaffronDeep, fontWeight = FontWeight.SemiBold) }
                }
            }
            NextHazardCard(s)
            AnimatedVisibility(s.lastAlert != null && now - (s.lastAlert?.timeMs ?: 0) < 12_000 &&
                (!s.simulated || (s.lastFixMs - (s.lastAlert?.timeMs ?: 0)) < 12_000L * s.simSpeed)) {
                val a = s.lastAlert!!
                Surface(color = if (a.level == AlertLevel.GENTLE || a.level == null) MaterialTheme.colorScheme.secondaryContainer else Brand.Saffron,
                    contentColor = if (a.level == AlertLevel.GENTLE || a.level == null) MaterialTheme.colorScheme.onSecondaryContainer else Color(0xFF1F1300),
                    shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(a.text, Modifier.padding(14.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
            }
            if (s.areaNote.isNotEmpty() && !s.simulated) Text(s.areaNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (s.stationary || s.stopping) {
                Button(onClick = vm::stop, enabled = !s.stopping, modifier = Modifier.fillMaxWidth().height(72.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Brand.Danger, contentColor = Color.White), shape = RoundedCornerShape(22.dp)) {
                    Icon(Icons.Rounded.Stop, null, Modifier.size(34.dp)); Spacer(Modifier.width(10.dp))
                    Text(if (s.stopping) "Stopping…" else "STOP RIDE", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
                }
                if (!s.stopping) OutlinedButton(onClick = onReport, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Icon(Icons.Rounded.AddLocationAlt, null); Spacer(Modifier.width(8.dp)); Text("Report a hazard here")
                }
            } else if (s.simulated) {
                TextButton(onClick = vm::stop, modifier = Modifier.fillMaxWidth()) { Text("End simulation (the simulated rider brakes to a stop)") }
            } else {
                Text("Stop appears when you are stationary", Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Current road from OpenStreetMap: name (Hindi name under it) and road number, or "Unnamed road · type". */
@Composable
private fun StreetBanner(s: RideState, modifier: Modifier = Modifier) {
    val st = s.street
    Surface(modifier, shape = RoundedCornerShape(14.dp), color = Brand.TealDark.copy(alpha = 0.92f), contentColor = Color.White,
        shadowElevation = 3.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(if (s.simulated) "SIMULATED · ON" else "ON", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.75f))
            if (st == null) Text(s.streetNote.ifEmpty { "Finding your road…" }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            else {
                Text(st.primary, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                val sub = listOfNotNull(st.hindi, st.ref, if (!st.named) com.brakebol.engine.osm.StreetName.highwayLabel(st.highway) else null)
                if (sub.isNotEmpty()) Text(sub.joinToString(" · "), style = MaterialTheme.typography.titleSmall, color = Color.White.copy(alpha = 0.9f), maxLines = 1)
            }
        }
    }
}

@Composable
private fun SimSpeedChips(current: Int, onSet: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(1, 3, 5).forEach { x ->
            androidx.compose.material3.FilterChip(selected = current == x, onClick = { onSet(x) }, label = { Text("${x}×") })
        }
    }
}

@Composable
private fun speedColor(s: RideState): Color {
    val n = s.next ?: return MaterialTheme.colorScheme.onBackground
    return if (n.distanceM < 300 && s.speedKmh > n.effectiveSafeKmh + 5) Brand.Danger else MaterialTheme.colorScheme.onBackground
}

@Composable
private fun GpsPill(s: RideState) {
    val ok = s.gpsOk
    Row(Modifier.background((if (ok) Brand.Safe else Brand.Danger).copy(alpha = 0.12f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Rounded.GpsFixed else Icons.Rounded.GpsOff, null, Modifier.size(16.dp), tint = if (ok) Brand.Safe else Brand.Danger)
        Spacer(Modifier.width(6.dp))
        Text(when {
            s.simulated -> "Simulated GPS"
            s.lastFixMs == 0L -> "Waiting for GPS"
            !ok -> "Weak GPS ±${s.accuracyM?.toInt() ?: "?"} m"
            else -> "GPS ±${s.accuracyM?.toInt() ?: "?"} m"
        }, style = MaterialTheme.typography.labelMedium, color = if (ok) Brand.Safe else Brand.Danger)
    }
}

@Composable
private fun NextHazardCard(s: RideState) {
    val n = s.next
    Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            if (n == null) {
                Icon(Icons.Rounded.CheckCircle, null, Modifier.size(52.dp), tint = Brand.Safe)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("No hazard ahead", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("${s.hazardsLoaded} spots loaded nearby", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                HazardBadge(n.hazard.type, 56.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(n.hazard.type.english, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(n.hazard.type.hindi + " · safe ${n.effectiveSafeKmh.toInt()} km/h", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(n.hazard.source.english, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(fmtDistance(n.distanceM), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
            }
        }
    }
}
