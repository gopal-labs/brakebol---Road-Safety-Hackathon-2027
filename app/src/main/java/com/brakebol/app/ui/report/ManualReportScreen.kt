package com.brakebol.app.ui.report

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.brakebol.app.data.location.LocationClient
import com.brakebol.app.data.repository.HazardRepository
import com.brakebol.app.data.sync.SyncScheduler
import com.brakebol.app.ride.RideSessionManager
import com.brakebol.app.ui.components.EmptyState
import com.brakebol.app.ui.components.HazardBadge
import com.brakebol.app.ui.components.LoadingState
import com.brakebol.app.ui.components.SimulatedBanner
import com.brakebol.app.ui.theme.color
import com.brakebol.engine.HazardType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ReportUi(
    val checking: Boolean = true,
    val moving: Boolean = false,
    val noFix: Boolean = false,
    val lat: Double = 0.0, val lon: Double = 0.0, val bearing: Double? = null,
    val simulated: Boolean = false,
    val type: HazardType? = null,
    val oneWay: Boolean = false,
    val saved: Boolean = false,
)

/** Manual hazard report – only offered when the rider is stationary (< 5 km/h). */
@HiltViewModel
class ManualReportViewModel @Inject constructor(
    private val manager: RideSessionManager,
    private val location: LocationClient,
    private val hazards: HazardRepository,
    private val sync: SyncScheduler,
) : ViewModel() {
    private val _ui = MutableStateFlow(ReportUi())
    val ui = _ui.asStateFlow()

    init { check() }

    fun check() = viewModelScope.launch {
        _ui.update { it.copy(checking = true) }
        val r = manager.state.value
        if (r.active && r.lat != null && r.lon != null) {
            _ui.update { it.copy(checking = false, moving = r.speedKmh >= 5.0, lat = r.lat, lon = r.lon, bearing = r.bearingDeg, simulated = r.simulated, noFix = false) }
            return@launch
        }
        val loc = location.current(8_000)
        if (loc == null) { _ui.update { it.copy(checking = false, noFix = true) }; return@launch }
        val speed = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
        _ui.update { it.copy(checking = false, noFix = false, moving = speed >= 5.0, lat = loc.latitude, lon = loc.longitude,
            bearing = if (loc.hasBearing()) loc.bearing.toDouble() else null) }
    }

    fun pick(t: HazardType) = _ui.update { it.copy(type = t) }
    fun oneWay(v: Boolean) = _ui.update { it.copy(oneWay = v) }

    fun save() = viewModelScope.launch {
        val u = _ui.value
        val t = u.type ?: return@launch
        if (manager.state.value.active && manager.state.value.speedKmh >= 5.0) { _ui.update { it.copy(moving = true) }; return@launch }
        hazards.addManualReport(u.lat, u.lon, t, if (u.oneWay) u.bearing else null, u.simulated)
        sync.syncSoon()
        _ui.update { it.copy(saved = true) }
    }
}

@Composable
fun ManualReportScreen(onDone: () -> Unit, vm: ManualReportViewModel = hiltViewModel()) {
    val u by vm.ui.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
            IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Report a hazard", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        when {
            u.checking -> LoadingState("Checking that you're stopped…")
            u.saved -> EmptyState(Icons.Rounded.CheckCircle, "Thanks – report saved",
                "Other riders will be asked about this spot. You earn points only when other riders or sensors confirm it.",
                action = "Done", onAction = onDone)
            u.noFix -> EmptyState(Icons.Rounded.TwoWheeler, "No location yet", "Reports need your position. Allow location and try again outside.",
                action = "Try again", onAction = { vm.check() })
            u.moving -> EmptyState(Icons.Rounded.TwoWheeler, "Please stop first", "For safety, reports can only be made when you are stationary.",
                action = "I've stopped", onAction = { vm.check() })
            else -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (u.simulated) SimulatedBanner("During a SIMULATED ride – this report is saved as simulated")
                Text("What is here?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                HazardType.entries.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { t ->
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                border = BorderStroke(if (u.type == t) 2.5.dp else 1.dp, if (u.type == t) t.color() else MaterialTheme.colorScheme.outlineVariant),
                                color = if (u.type == t) t.color().copy(alpha = 0.10f) else MaterialTheme.colorScheme.surface,
                                modifier = Modifier.weight(1f).clickable { vm.pick(t) },
                            ) {
                                Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    HazardBadge(t, 48.dp)
                                    Spacer(Modifier.height(8.dp))
                                    Text(t.english, fontWeight = FontWeight.SemiBold)
                                    Text(t.hindi, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                Text("Which direction?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(selected = !u.oneWay, onClick = { vm.oneWay(false) }, label = { Text("Both directions") })
                    FilterChip(selected = u.oneWay, enabled = u.bearing != null, onClick = { vm.oneWay(true) }, label = { Text("Only my direction") })
                }
                Text("Saved at your current position. Only the spot is shared – never your route.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (!u.checking && !u.saved && !u.moving && !u.noFix) {
            Button(onClick = vm::save, enabled = u.type != null, modifier = Modifier.fillMaxWidth().padding(18.dp).height(56.dp)) {
                Text("Save report", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
