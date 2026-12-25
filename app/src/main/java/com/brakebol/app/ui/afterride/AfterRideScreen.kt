package com.brakebol.app.ui.afterride

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.brakebol.app.data.local.ContributionDao
import com.brakebol.app.data.local.RideDao
import com.brakebol.app.data.local.RideEntity
import com.brakebol.app.data.local.VoteEntity
import com.brakebol.app.data.location.LocationClient
import com.brakebol.app.data.prefs.SettingsRepository
import com.brakebol.app.data.repository.HazardRepository
import com.brakebol.app.data.sync.SyncScheduler
import com.brakebol.app.domain.HazardItem
import com.brakebol.app.ride.HindiSpeaker
import com.brakebol.app.ride.ListenResult
import com.brakebol.app.ride.RideSessionManager
import com.brakebol.app.ride.VoiceListener
import com.brakebol.app.ui.components.EmptyState
import com.brakebol.app.ui.components.HazardBadge
import com.brakebol.app.ui.components.LoadingState
import com.brakebol.app.ui.components.SectionCard
import com.brakebol.app.ui.components.SimulatedBanner
import com.brakebol.app.ui.components.StatBlock
import com.brakebol.app.ui.components.fmtDistance
import com.brakebol.app.ui.theme.Brand
import com.brakebol.engine.Messages
import com.brakebol.engine.PassProfile
import com.brakebol.engine.ProfilePoint
import com.brakebol.engine.VoteReason
import com.brakebol.engine.voice.AnswerKind
import com.brakebol.engine.voice.VoiceAnswerParser
import com.brakebol.engine.voice.VoicePriority
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class SpotVote(
    val hazard: HazardItem,
    /** Speed ~200 m before the spot (null if the ride started closer). */
    val approachKmh: Double?,
    val spotKmh: Double,
    val safeKmh: Double,
    val alerted: Boolean,
    val alertAtM: Double?,
    val profile: List<ProfilePoint>,
    val risky: Boolean? = null,
    val reason: VoteReason? = null,
) {
    val success: Boolean get() = spotKmh <= safeKmh
}

/** Hands-free question state shown on screen. */
data class VoiceQa(
    val active: Boolean = false,
    val spotId: String? = null,
    val text: String = "",
    val heard: String? = null,
)

data class AfterRideUi(
    val loading: Boolean = true,
    val ride: RideEntity? = null,
    val spots: List<SpotVote> = emptyList(),
    val saved: Boolean = false,
    val voiceAnswersOn: Boolean = false,
    val voice: VoiceQa = VoiceQa(),
) {
    val alerted get() = spots.count { it.alerted }
    val slowed get() = spots.count { it.alerted && it.success }
}

@HiltViewModel
class AfterRideViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val rides: RideDao,
    private val contributions: ContributionDao,
    private val hazards: HazardRepository,
    private val sync: SyncScheduler,
    private val settings: SettingsRepository,
    private val speaker: HindiSpeaker,
    private val listener: VoiceListener,
    private val location: LocationClient,
    manager: RideSessionManager,
) : ViewModel() {
    private val rideId: String = checkNotNull(handle["rideId"])
    private val _ui = MutableStateFlow(AfterRideUi())
    val ui = _ui.asStateFlow()
    private var voiceJob: Job? = null

    init {
        manager.acknowledgeFinished()
        viewModelScope.launch {
            val ride = rides.ride(rideId)
            val passes = contributions.passesForRide(rideId)
            val items = hazards.byIds(passes.map { it.hazardId }.distinct()).associateBy { it.id }
            val spots = passes.distinctBy { it.hazardId }.mapNotNull { p ->
                items[p.hazardId]?.let { SpotVote(it, p.approachKmh, p.spotKmh, p.safeKmh, p.alerted, p.alertAtM, PassProfile.decode(p.profile)) }
            }
            val s = settings.current()
            _ui.value = AfterRideUi(false, ride, spots, voiceAnswersOn = s.voiceAnswers)
            if (s.voiceAnswers && listener.hasPermission() && spots.isNotEmpty() && ride?.votingDone == false) startVoice()
        }
    }

    fun hasMicPermission() = listener.hasPermission()

    fun vote(id: String, risky: Boolean) = _ui.update { u ->
        u.copy(spots = u.spots.map { if (it.hazard.id == id) it.copy(risky = risky, reason = if (risky) it.reason ?: defaultReason(it) else null) else it })
    }
    fun reason(id: String, r: VoteReason) = _ui.update { u -> u.copy(spots = u.spots.map { if (it.hazard.id == id) it.copy(reason = r) else it }) }

    private fun defaultReason(s: SpotVote) = VoteReason.fromKey(s.hazard.type.key)

    /** Never ask while moving: a fresh fix faster than walking pace pauses the questions. No fix = treat as stopped. */
    private suspend fun moving(): Boolean {
        if (!location.hasPermission()) return false
        val l = location.current(3_000) ?: return false
        return l.hasSpeed() && l.speed * 3.6 > 6
    }

    private fun setVoice(q: VoiceQa) = _ui.update { it.copy(voice = q) }

    /** Hands-free questions, one spot at a time; buttons keep working and skipping is always allowed. */
    fun startVoice() {
        if (voiceJob?.isActive == true) return
        voiceJob = viewModelScope.launch {
            try {
                if (moving()) { setVoice(VoiceQa(false, text = "Voice questions wait until you have stopped.")); return@launch }
                setVoice(VoiceQa(true, text = "Starting voice questions…"))
                speaker.awaitReady()
                speaker.sayAndWait(Messages.VOTE_START)
                val list = _ui.value.spots
                for ((i, spot) in list.withIndex()) {
                    if (_ui.value.spots.firstOrNull { it.hazard.id == spot.hazard.id }?.risky != null) continue // already answered on screen
                    if (moving()) { setVoice(VoiceQa(false, text = "Paused – you are moving. Answer on screen when stopped.")); return@launch }
                    askSpot(spot, i + 1, list.size)
                }
                val answered = _ui.value.spots.any { it.risky != null }
                if (answered) { save(); speaker.sayAndWait(Messages.VOTE_THANKS) }
                setVoice(VoiceQa(false, text = if (answered) "Votes saved by voice." else "No answers heard – you can still tap."))
            } finally {
                if (_ui.value.voice.active) setVoice(_ui.value.voice.copy(active = false))
            }
        }
    }

    fun stopVoice() { voiceJob?.cancel(); speaker.stop(); setVoice(VoiceQa(false, text = "Voice questions stopped.")) }

    private suspend fun listenOnce(spotId: String, prompt: String): List<String>? {
        setVoice(VoiceQa(true, spotId, prompt))
        speaker.sayAndWait(prompt)
        speaker.cue()
        setVoice(VoiceQa(true, spotId, "Listening… $prompt"))
        return when (val r = listener.listen()) {
            is ListenResult.Heard -> r.alternatives
            is ListenResult.Failed -> { setVoice(VoiceQa(true, spotId, r.message)); if (r.retryable) emptyList() else null }
            ListenResult.NoPermission, ListenResult.Unavailable -> null
        }
    }

    private suspend fun askSpot(spot: SpotVote, index: Int, total: Int) {
        val id = spot.hazard.id
        var attempt = 0
        while (attempt++ < 2) {
            val heard = listenOnce(id, Messages.voteQuestion(spot.hazard.type, index, total)) ?: run {
                setVoice(VoiceQa(false, text = "Speech recognition is not available – please answer on screen.")); throw kotlinx.coroutines.CancellationException()
            }
            if (_ui.value.spots.first { it.hazard.id == id }.risky != null) return // tapped meanwhile
            val a = VoiceAnswerParser.parseYesNo(heard)
            _ui.update { it.copy(voice = it.voice.copy(heard = heard.firstOrNull())) }
            when (a.kind) {
                AnswerKind.YES -> {
                    vote(id, true)
                    val reason = a.reason ?: askReason(id)
                    reason?.let { reason(id, it) }
                    return
                }
                AnswerKind.NO -> { vote(id, false); return }
                AnswerKind.SKIP -> { speaker.sayAndWait(Messages.VOTE_SKIPPED); return }
                AnswerKind.UNKNOWN -> if (attempt < 2) speaker.sayAndWait(Messages.VOTE_NOT_UNDERSTOOD)
            }
        }
        speaker.sayAndWait(Messages.VOTE_SKIPPED)
    }

    private suspend fun askReason(id: String): VoteReason? {
        repeat(2) {
            val heard = listenOnce(id, Messages.REASON_QUESTION) ?: return null
            val a = VoiceAnswerParser.parseReason(heard)
            _ui.update { it.copy(voice = it.voice.copy(heard = heard.firstOrNull())) }
            if (a.kind == AnswerKind.SKIP) return null
            if (a.reason != null) return a.reason
        }
        return null // keeps the default reason for the spot's type
    }

    private suspend fun save() {
        val u = _ui.value
        if (u.saved) return
        val now = System.currentTimeMillis()
        u.spots.filter { it.risky != null }.forEach {
            contributions.insertVote(VoteEntity(UUID.randomUUID().toString(), rideId, it.hazard.id, it.risky!!, it.reason?.key, now,
                simulated = u.ride?.simulated ?: false))
        }
        rides.markVoted(rideId)
        sync.syncSoon()
        _ui.update { it.copy(saved = true) }
    }

    /** Saves the answered spots (skipped spots get no vote) and closes the vote for this ride. */
    fun submit(done: () -> Unit) = viewModelScope.launch { voiceJob?.cancel(); speaker.stop(); save(); done() }

    fun skip(done: () -> Unit) = viewModelScope.launch { voiceJob?.cancel(); speaker.stop(); rides.markVoted(rideId); done() }

    override fun onCleared() { voiceJob?.cancel() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AfterRideScreen(onDone: () -> Unit, vm: AfterRideViewModel = hiltViewModel()) {
    val u by vm.ui.collectAsStateWithLifecycle()
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) vm.startVoice() }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        if (u.loading) { LoadingState("Loading your ride…"); return@Column }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text("Ride finished", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text("You're stopped, so it's safe to answer. Skipping is fine.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            u.ride?.let { r ->
                if (r.simulated) item { SimulatedBanner("SIMULATED ride – speeds are invented; votes are saved as simulated") }
                item {
                    SectionCard {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            StatBlock(fmtDistance(r.distanceM), "distance")
                            StatBlock("${r.alerts}", "alerts")
                            StatBlock("${u.spots.size}", "spots passed")
                            StatBlock("${r.maxSpeedKmh.toInt()}", "max km/h")
                        }
                        if (u.alerted > 0) Text("You slowed to the safe speed at ${u.slowed} of ${u.alerted} alerted spots.",
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            color = if (u.slowed * 5 >= u.alerted * 3) Brand.Safe else Brand.SaffronDeep)
                        Text(Messages.rideSummary(u.alerted, u.slowed), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (u.spots.isNotEmpty() && !u.saved) item { VoiceCard(u, vm, onAskMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }) }
            if (u.spots.isEmpty()) item {
                EmptyState(Icons.Rounded.EmojiEvents, "No spots on this ride", "You didn't pass any known hazard, so there is nothing to rate.")
            }
            items(u.spots, key = { it.hazard.id }) { s -> SpotCard(s, asking = u.voice.active && u.voice.spotId == s.hazard.id, vm) }
        }
        Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (u.spots.isEmpty() || u.saved) Button(onClick = { vm.skip(onDone) }, Modifier.weight(1f).height(54.dp)) { Text("Done") }
            else {
                OutlinedButton(onClick = { vm.skip(onDone) }, Modifier.weight(1f).height(54.dp)) { Text("Skip all") }
                Button(onClick = { vm.submit(onDone) }, Modifier.weight(1f).height(54.dp),
                    enabled = u.spots.any { it.risky != null }) { Text("Save votes") }
            }
        }
    }
}

@Composable
private fun VoiceCard(u: AfterRideUi, vm: AfterRideViewModel, onAskMic: () -> Unit) {
    SectionCard(container = MaterialTheme.colorScheme.secondaryContainer) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (u.voice.active) Icons.Rounded.Mic else Icons.Rounded.MicOff, null)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Answer by voice (हाँ / नहीं)", fontWeight = FontWeight.SemiBold)
                Text(u.voice.text.ifEmpty {
                    if (u.voiceAnswersOn) "Hands-free questions in Hindi – only while stopped. Buttons below always work."
                    else "Turn on voice answers in Profile → Voice, or start once here."
                }, style = MaterialTheme.typography.bodySmall)
                u.voice.heard?.let { Text("Heard: \u201C$it\u201D", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (u.voice.active) OutlinedButton(onClick = vm::stopVoice) { Text("Stop voice") }
            else Button(onClick = { if (vm.hasMicPermission()) vm.startVoice() else onAskMic() }) { Text("Ask me by voice") }
        }
        if (!vm.hasMicPermission()) Text("Needs the microphone only to hear your answer after the ride; nothing is recorded or uploaded.",
            style = MaterialTheme.typography.labelSmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpotCard(s: SpotVote, asking: Boolean, vm: AfterRideViewModel) {
    SectionCard(container = if (asking) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HazardBadge(s.hazard.type)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.hazard.hazard.name.ifBlank { s.hazard.type.english }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(s.hazard.sourceLabel + " · " + s.hazard.type.hindi, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (s.success) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel, if (s.success) "At safe speed" else "Above safe speed",
                tint = if (s.success) Brand.Safe else Brand.Danger, modifier = Modifier.size(34.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            StatBlock(s.approachKmh?.let { "${it.toInt()}" } ?: "–", "200 m before")
            StatBlock("${s.spotKmh.toInt()}", "at spot km/h")
            StatBlock("${s.safeKmh.toInt()}", "safe km/h")
            StatBlock(if (s.alerted) "Yes" else "No", s.alertAtM?.let { "alert @ ${it.toInt()} m" } ?: "alert played")
        }
        if (s.profile.size >= 3) ApproachChart(s)
        Text("Was this spot risky?", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(selected = s.risky == true, onClick = { vm.vote(s.hazard.id, true) }, label = { Text("Yes · हाँ") })
            FilterChip(selected = s.risky == false, onClick = { vm.vote(s.hazard.id, false) }, label = { Text("No · नहीं") })
        }
        if (s.risky == true) {
            Text("Why?", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VoteReason.entries.forEach { r ->
                    FilterChip(selected = s.reason == r, onClick = { vm.reason(s.hazard.id, r) }, label = { Text("${r.english} · ${r.hindi}") })
                }
            }
        }
    }
}

/** Speed vs distance on the approach: safe-speed line, 200 m mark and where the alert played. */
@Composable
private fun ApproachChart(s: SpotVote) {
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val safeC = Brand.Safe
    val alertC = Brand.Saffron
    val pts = s.profile
    val maxD = maxOf(250.0, pts.maxOf { it.distanceM })
    val minD = minOf(-20.0, pts.minOf { it.distanceM })
    val maxV = maxOf(s.safeKmh + 10, pts.maxOf { it.speedKmh } + 5)
    Column {
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            fun x(d: Double) = ((maxD - d) / (maxD - minD) * size.width).toFloat()   // approach runs left → right
            fun y(v: Double) = (size.height - v / maxV * size.height).toFloat()
            drawLine(grid, Offset(0f, size.height - 1), Offset(size.width, size.height - 1), 2f)
            drawLine(grid, Offset(x(0.0), 0f), Offset(x(0.0), size.height), 2f) // the spot
            drawLine(grid, Offset(x(200.0), 0f), Offset(x(200.0), size.height), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            drawLine(safeC, Offset(0f, y(s.safeKmh)), Offset(size.width, y(s.safeKmh)), 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 8f)))
            s.alertAtM?.let { a -> drawLine(alertC, Offset(x(a), 0f), Offset(x(a), size.height), 5f) }
            val path = androidx.compose.ui.graphics.Path()
            pts.sortedByDescending { it.distanceM }.forEachIndexed { i, p ->
                if (i == 0) path.moveTo(x(p.distanceM), y(p.speedKmh)) else path.lineTo(x(p.distanceM), y(p.speedKmh))
            }
            drawPath(path, line, style = Stroke(width = 6f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${maxD.toInt()} m before", style = MaterialTheme.typography.labelSmall)
            Text("— safe ${s.safeKmh.toInt()} km/h", style = MaterialTheme.typography.labelSmall, color = Brand.Safe)
            if (s.alertAtM != null) Text("| alert", style = MaterialTheme.typography.labelSmall, color = Brand.SaffronDeep)
            Text("spot", style = MaterialTheme.typography.labelSmall)
        }
    }
}
