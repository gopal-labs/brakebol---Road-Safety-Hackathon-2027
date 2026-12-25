package com.brakebol.app.ui.onboarding

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.brakebol.app.R
import com.brakebol.app.data.prefs.SettingsRepository
import com.brakebol.app.ride.HindiSpeaker
import com.brakebol.app.ride.RideSessionManager
import com.brakebol.app.ride.VoiceStatus
import com.brakebol.app.ui.components.SectionCard
import com.brakebol.app.ui.theme.Brand
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val speaker: HindiSpeaker,
    private val ride: RideSessionManager,
) : ViewModel() {
    val voice = speaker.status
    init { speaker.init() }
    fun testVoice() { ride.testVoice() }
    fun installVoice() = speaker.installVoiceIntent()
    fun recheckVoice() = speaker.recheck()
    fun finish(done: () -> Unit) = viewModelScope.launch { settings.setOnboardingDone(); done() }
}

private data class Page(val icon: ImageVector?, val title: String, val hindi: String, val body: String)

private val pages = listOf(
    Page(null, "Hindi alerts before risky spots", "आगे स्पीड ब्रेकर है, गति धीमी करें",
        "BrakeBol watches the road ahead while you ride and speaks a short Hindi warning before sharp curves, speed breakers, bad road and busy crossings – early enough to brake gently."),
    Page(Icons.Rounded.Shield, "Works wherever you ride", "OpenStreetMap + riders + sensors",
        "Hazards come live from OpenStreetMap for any town or highway, plus spots confirmed by other riders and by phone sensors. After a ride you can say whether a spot was really risky. You get a random ID – no name, no phone number, and full routes never leave your phone."),
)

@Composable
fun OnboardingScreen(onDone: () -> Unit, vm: OnboardingViewModel = hiltViewModel()) {
    val pager = rememberPagerState { 3 }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        HorizontalPager(pager, Modifier.weight(1f)) { i ->
            if (i < 2) InfoPage(pages[i], first = i == 0) else PermissionsPage(vm)
        }
        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(3) { i ->
                    Box(Modifier.size(if (pager.currentPage == i) 22.dp else 8.dp, 8.dp).clip(CircleShape)
                        .background(if (pager.currentPage == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))
                }
            }
            Spacer(Modifier.weight(1f))
            if (pager.currentPage < 2) {
                TextButton(onClick = { scope.launch { pager.animateScrollToPage(2) } }) { Text("Skip") }
                Button(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }) { Text("Next") }
            } else Button(onClick = { vm.finish(onDone) }) { Text("Start using BrakeBol") }
        }
    }
}

@Composable
private fun InfoPage(p: Page, first: Boolean) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (first) Image(painterResource(R.drawable.ic_brand_full), null, Modifier.size(132.dp).clip(CircleShape))
        else Box(Modifier.size(132.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(p.icon!!, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.height(28.dp))
        if (first) Text("BrakeBol", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
        Text(p.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text(p.hindi, style = MaterialTheme.typography.titleMedium, color = Brand.SaffronDeep, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(16.dp))
        Text(p.body, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PermissionsPage(vm: OnboardingViewModel) {
    val ctx = LocalContext.current
    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    var tick by remember { mutableIntStateOf(0) }
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val voice by vm.voice.collectAsStateWithLifecycle()
    val locOk = remember(tick) { granted(Manifest.permission.ACCESS_FINE_LOCATION) }
    val notifOk = remember(tick) { Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS) }
    LaunchedEffect(Unit) { vm.recheckVoice() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Set up your phone", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Three quick things so alerts work during a ride.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        PermissionCard(Icons.Rounded.LocationOn, "Location (precise)",
            "Needed to know which hazard is ahead of you. Used only while a ride is running – BrakeBol shows a notification the whole time, so it never needs \"Allow all the time\" background access.",
            locOk, "Allow location") {
            locLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
        if (Build.VERSION.SDK_INT >= 33) PermissionCard(Icons.Rounded.Notifications, "Notifications",
            "Shows the ride-in-progress notification that keeps alerts running with the screen off.", notifOk, "Allow notifications") {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.RecordVoiceOver, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Hindi voice", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(voice.text, style = MaterialTheme.typography.bodyMedium,
                        color = if (voice == VoiceStatus.READY) Brand.Safe else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (voice == VoiceStatus.READY) Icon(Icons.Rounded.CheckCircle, null, tint = Brand.Safe)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = vm::testVoice) { Text("Test alert voice") }
                if (voice == VoiceStatus.MISSING_DATA || voice == VoiceStatus.NOT_SUPPORTED)
                    OutlinedButton(onClick = { runCatching { ctx.startActivity(vm.installVoice()) } }) { Text("Install") }
            }
        }
        Text("You can change all of this later in Profile.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PermissionCard(icon: ImageVector, title: String, body: String, granted: Boolean, action: String, onClick: () -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.Top) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (granted) Icon(Icons.Rounded.CheckCircle, "Allowed", tint = Brand.Safe)
        }
        if (!granted) Button(onClick = onClick) { Text(action) }
    }
}
