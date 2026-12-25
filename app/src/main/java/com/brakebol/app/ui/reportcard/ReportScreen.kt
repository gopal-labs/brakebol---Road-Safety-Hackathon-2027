package com.brakebol.app.ui.reportcard

import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.brakebol.app.data.prefs.SettingsRepository
import com.brakebol.app.data.repository.ReportCardRepository
import com.brakebol.app.data.repository.SpotRow
import com.brakebol.app.ui.components.EmptyState
import com.brakebol.app.ui.components.ErrorState
import com.brakebol.app.ui.components.HazardBadge
import com.brakebol.app.ui.components.LabelPill
import com.brakebol.app.ui.components.LoadingState
import com.brakebol.app.ui.components.ScreenTitle
import com.brakebol.app.ui.components.SectionCard
import com.brakebol.app.ui.components.StatBlock
import com.brakebol.app.ui.theme.Brand
import com.brakebol.app.ui.theme.color
import com.brakebol.engine.Grade
import com.brakebol.engine.ReportCard
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class Scope(val label: String) { PHONE("This phone"), SERVER("All riders") }

sealed interface CardState {
    data object Loading : CardState
    data class Rows(val rows: List<SpotRow>) : CardState
    data class Error(val message: String) : CardState
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ReportViewModel @Inject constructor(
    private val repo: ReportCardRepository,
    private val settings: SettingsRepository,
    private val manager: com.brakebol.app.ride.RideSessionManager,
) : ViewModel() {
    val sim = manager.sim
    val message = MutableStateFlow<String?>(null)
    val appSettings = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.brakebol.app.data.prefs.AppSettings())
    val scope = MutableStateFlow(Scope.PHONE)
    val includeSimulated = MutableStateFlow(false)
    val grade = MutableStateFlow<Grade?>(null)
    private val retry = MutableStateFlow(0)
    val hasServer: StateFlow<Boolean> = settings.settings.map { it.backendUrl.isNotBlank() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val all: StateFlow<CardState> = combine(scope, includeSimulated, retry) { s, sim, _ -> s to sim }.flatMapLatest { (s, sim) ->
        if (s == Scope.PHONE) repo.local(sim).map { reports ->
            val labels = repo.sourceLabels(reports.map { it.first.spot.hazardId })
            CardState.Rows(with(repo) { reports.map { (r, simTl) -> r.toRow(labels[r.spot.hazardId] ?: "", simTl) } }) as CardState
        } else flow {
            emit(CardState.Loading)
            emit(repo.server(sim).fold({ CardState.Rows(it) }, { CardState.Error(it.message ?: "Server not reachable") }))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CardState.Loading)

    val state: StateFlow<CardState> = combine(all, grade) { st, g ->
        if (st is CardState.Rows && g != null) CardState.Rows(st.rows.filter { it.grade == g }) else st
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CardState.Loading)

    fun retry() { retry.value++ }

    /** The report card's "Change the alert" step for one spot. */
    fun applyChange(row: SpotRow, kind: com.brakebol.engine.AlertChangeKind) = viewModelScope.launch {
        val simulated = row.simulatedTimeline
        repo.applyChange(row.hazardId, kind, simulated).onSuccess {
            message.value = "${kind.english} applied to ${row.name}" + (if (simulated) " (SIMULATED rides only)" else "") +
                ". Later passes are graded as 'after change'."
        }.onFailure { message.value = it.message ?: "Could not change the alert" }
    }

    fun simulate() = viewModelScope.launch {
        val st = settings.current()
        includeSimulated.value = true
        manager.simulateRiders(st.simRiders, st.simPassesPerRider)
    }
    fun clearSimulated() = manager.clearSimulatedRiders()

    fun export(onReady: (Intent) -> Unit) = viewModelScope.launch {
        val rows = (state.value as? CardState.Rows)?.rows ?: return@launch
        val uri = repo.exportCsv(rows, scope.value.label + if (includeSimulated.value) " (incl. simulated)" else "")
        onReady(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_SUBJECT, "BrakeBol Warning Report Card")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Share report card"))
    }
}

@Composable
fun ReportScreen(vm: ReportViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val scope by vm.scope.collectAsStateWithLifecycle()
    val sim by vm.includeSimulated.collectAsStateWithLifecycle()
    val grade by vm.grade.collectAsStateWithLifecycle()
    val st by vm.state.collectAsStateWithLifecycle()
    val hasServer by vm.hasServer.collectAsStateWithLifecycle()
    val simState by vm.sim.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val app by vm.appSettings.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ScreenTitle("Report card", "Do the warnings make riders slow down?", Modifier.weight(1f))
            IconButton(onClick = { vm.export { ctx.startActivity(it) } }, enabled = (st as? CardState.Rows)?.rows?.isNotEmpty() == true) {
                Icon(Icons.Rounded.IosShare, "Export CSV")
            }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp)) {
            Scope.entries.forEachIndexed { i, s ->
                SegmentedButton(selected = scope == s, onClick = { vm.scope.value = s },
                    shape = SegmentedButtonDefaults.itemShape(i, Scope.entries.size), enabled = s == Scope.PHONE || hasServer) { Text(s.label) }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = grade == null, onClick = { vm.grade.value = null }, label = { Text("All") })
            Grade.entries.forEach { g -> FilterChip(selected = grade == g, onClick = { vm.grade.value = if (grade == g) null else g }, label = { Text(g.english) }) }
        }
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Include simulated rides", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(checked = sim, onCheckedChange = { vm.includeSimulated.value = it })
        }
        if (scope == Scope.PHONE && (sim || app.demoMode)) SimulationBar(simState, app.simRiders, app.simPassesPerRider, vm::simulate, vm::clearSimulated)
        msg?.let { m ->
            Text(m, Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
        }
        when (val s = st) {
            CardState.Loading -> LoadingState("Loading report card…")
            is CardState.Error -> ErrorState(s.message, onRetry = vm::retry)
            is CardState.Rows -> if (s.rows.isEmpty()) EmptyState(Icons.Rounded.Assessment, "No graded spots yet",
                if (scope == Scope.PHONE) "Each time you ride past a hazard, BrakeBol logs your speed 200 m before it and at the spot. Grades appear here after 5 alerted passes."
                else "No riders have uploaded passes for these filters yet.")
            else LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text("Grades follow the spec: under 5 alerted passes = Not enough data; 60%+ at safe speed = Warning works; below = Change the alert; still below after a change = Fix the road.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(s.rows, key = { it.hazardId }) { row -> SpotCard(row, canAct = scope == Scope.PHONE, onChange = { k -> vm.applyChange(row, k) }) }
            }
        }
    }
}

@Composable
private fun SimulationBar(st: com.brakebol.app.ride.SimRunState, riders: Int, passes: Int, onRun: () -> Unit, onClear: () -> Unit) {
    com.brakebol.app.ui.components.SimulatedBanner(
        if (st.running) "SIMULATING… ${st.text}" else "SIMULATED riders: $riders riders × $passes passes per run",
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp))
    Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.OutlinedButton(onClick = onRun, enabled = !st.running) {
            Text(if (st.running) "Running…" else "Simulate riders")
        }
        androidx.compose.material3.TextButton(onClick = onClear, enabled = !st.running) { Text("Clear simulated") }
    }
    (st.error ?: st.lastSummary)?.let {
        Text(it, Modifier.padding(horizontal = 18.dp), style = MaterialTheme.typography.labelSmall,
            color = if (st.error != null) MaterialTheme.colorScheme.error else Brand.Simulated)
    }
}

@Composable
private fun SpotCard(r: SpotRow, canAct: Boolean, onChange: (com.brakebol.engine.AlertChangeKind) -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HazardBadge(r.type, 40.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(r.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(r.sourceLabel + " · safe ${r.safeSpeedKmh.toInt()} km/h", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LabelPill(r.grade.english, r.grade.color())
        }
        LadderStrip(r)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            StatBlock("${r.passes}", "passes")
            StatBlock("${r.alertedPasses}", "alerted")
            StatBlock(r.avgApproachKmh?.let { "${it.toInt()}" } ?: "–", "avg approach km/h")
            StatBlock(ReportCard.pct(r.safeShare), "at safe speed")
        }
        CompareBars(r)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LabelPill("Votes: ${r.voteLabel}" + if (r.voteRiders > 0) " · ${r.votesYes}/${r.votesNo} of ${r.voteRiders} riders" else "",
                when (r.voteLabel) { "Risky" -> Brand.Danger; "Low risk" -> Brand.Safe; else -> androidx.compose.ui.graphics.Color.Gray })
            r.brokenRoad?.let { if (it) LabelPill("Broken road (${r.brokenRiders} riders)", Brand.SaffronDeep) }
        }
        Text(r.advice, style = MaterialTheme.typography.bodyMedium)
        Text(r.baselineNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (r.changed) Text("Alert changed: ${r.changeKind?.english ?: "change"}" + (r.changedAtMs?.let {
            " on " + java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)) } ?: "") +
            " · passes after it are graded on their own.", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
        if (canAct && r.canChange) {
            Text("The warning is not working well enough here. Change it once – if it is still below 60% after the change, the grade becomes Fix the road.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Button(onClick = { onChange(com.brakebol.engine.AlertChangeKind.EARLIER_TIMING) }) { Text("Warn earlier (×1.5)") }
                androidx.compose.material3.OutlinedButton(onClick = { onChange(com.brakebol.engine.AlertChangeKind.NEW_WORDING) }) { Text("New wording") }
            }
            if (r.simulatedTimeline) Text("Applies to SIMULATED rides of this spot only.", style = MaterialTheme.typography.labelSmall, color = Brand.Simulated)
        }
        if (r.simulatedPasses > 0 || r.simulatedTimeline) Text("SIMULATED: ${r.simulatedPasses} simulated passes included" +
            if (r.simulatedTimeline) " · simulated timeline" else "", style = MaterialTheme.typography.labelMedium, color = Brand.Simulated)
    }
}

/** The spec ladder with the current step highlighted. */
@Composable
private fun LadderStrip(r: SpotRow) {
    val steps = listOf("Not enough data", "Warning works / Change the alert", "After change: works / Fix the road")
    val at = when {
        r.changed && r.grade != Grade.NOT_ENOUGH_DATA -> 2
        r.changed -> 2
        r.grade == Grade.NOT_ENOUGH_DATA -> 0
        else -> 1
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        steps.forEachIndexed { i, label ->
            val on = i == at
            androidx.compose.material3.Surface(Modifier.weight(1f), shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                color = if (on) r.grade.color().copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainerHighest) {
                Text(label, Modifier.padding(6.dp), style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                    color = if (on) r.grade.color() else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Share at safe speed: baseline (no alert) vs with the alert, and before vs after an alert change. */
@Composable
private fun CompareBars(r: SpotRow) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Riders at or below the safe speed at the spot", style = MaterialTheme.typography.labelLarge)
        Bar("Baseline (before publishing, no alert)", r.baselineShare, r.baselinePasses, androidx.compose.ui.graphics.Color.Gray,
            empty = "No baseline")
        if (r.changed) {
            Bar("With alert – before change", r.beforeChangeShare, r.beforeChangeAlerted, Brand.SaffronDeep)
            Bar("With alert – after change (${r.changeKind?.english?.lowercase() ?: "change"})", r.afterChangeShare, r.afterChangeAlerted, r.grade.color())
        } else Bar("With alert", r.safeShare, r.alertedPasses, r.grade.color())
    }
}

@Composable
private fun Bar(label: String, share: Double?, n: Int, color: androidx.compose.ui.graphics.Color, empty: String = "No alerted passes yet") {
    Column {
        Row { Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Text(if (share == null) empty else "${ReportCard.pct(share)} of $n", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold) }
        androidx.compose.material3.LinearProgressIndicator(progress = { (share ?: 0.0).toFloat() }, color = color,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.fillMaxWidth().height(8.dp))
    }
}
