package com.brakebol.app.ui.profile

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.brakebol.app.BuildConfig
import com.brakebol.app.R
import com.brakebol.app.ui.components.SectionCard

private data class Credit(val name: String, val what: String, val license: String, val url: String)

private val credits = listOf(
    Credit("OpenStreetMap", "Map tiles, roads, speed breakers, crossings, hazard tags", "© OpenStreetMap contributors · ODbL 1.0", "https://www.openstreetmap.org/copyright"),
    Credit("Overpass API", "Live OpenStreetMap queries (overpass-api.de, mail.ru mirror)", "Free public service · fair-use policy", "https://wiki.openstreetmap.org/wiki/Overpass_API"),
    Credit("Open-Meteo", "Rain, fog/visibility and day/night", "Free non-commercial API · data CC BY 4.0", "https://open-meteo.com/"),
    Credit("MapLibre Native", "Map rendering", "BSD 2-Clause", "https://maplibre.org/"),
    Credit("Jetpack Compose, Material 3, Navigation, Room, DataStore, WorkManager, Lifecycle, Core Splashscreen", "UI and app architecture", "Apache 2.0", "https://developer.android.com/jetpack"),
    Credit("Hilt / Dagger", "Dependency injection", "Apache 2.0", "https://dagger.dev/hilt/"),
    Credit("Kotlin, kotlinx.coroutines, kotlinx.serialization", "Language and libraries", "Apache 2.0", "https://kotlinlang.org/"),
    Credit("Retrofit, OkHttp", "Networking", "Apache 2.0", "https://square.github.io/retrofit/"),
    Credit("Google Play services Location", "Fused location (falls back to Android GPS)", "Android SDK license", "https://developers.google.com/android/guides/setup"),
    Credit("Timber", "Logging", "Apache 2.0", "https://github.com/JakeWharton/timber"),
    Credit("Android TextToSpeech", "Hindi voice (hi-IN) from the phone's speech engine", "Part of Android", "https://developer.android.com/reference/android/speech/tts/TextToSpeech"),
    Credit("Android SpeechRecognizer", "Hindi voice questions (hi-IN) through the phone's speech recognition service; may use Google's online recognizer if no offline Hindi pack is installed", "Part of Android", "https://developer.android.com/reference/android/speech/SpeechRecognizer"),
)

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    fun open(u: String) = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("About BrakeBol", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_brand_full), null, Modifier.size(64.dp).clip(CircleShape))
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("BrakeBol ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Hindi road-safety alerts for two-wheeler riders", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            SectionCard(title = "What it is (and isn't)") {
                Text("A proof of concept. BrakeBol warns before risky spots and measures whether riders slow down. It is not a substitute for attention, helmets or traffic rules. Thresholds are starting values that have not been field-calibrated. The break reminder is a 2-hour timer, not sleep detection. Demo rides are SIMULATED and are labelled everywhere.")
            }
            SectionCard(title = "Privacy") {
                Text("• You get a random device ID – no name, phone number, email or account.\n" +
                    "• Your full route never leaves the phone. Only data near hazards is uploaded: speed ~200 m before and at a spot, whether an alert played, your votes, jolts and reports.\n" +
                    "• Nothing is uploaded unless you set a server in Profile.\n" +
                    "• Your approximate area (rounded to ~100 m) is sent to OpenStreetMap's Overpass API and Open-Meteo to fetch hazards and weather.")
            }
            Text("Credits", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            credits.forEach { c ->
                SectionCard(modifier = Modifier.clickable { open(c.url) }) {
                    Text(c.name, fontWeight = FontWeight.SemiBold)
                    Text(c.what, style = MaterialTheme.typography.bodySmall)
                    Text(c.license, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text("Map data © OpenStreetMap contributors, available under the Open Database License. Weather data by Open-Meteo.com (CC BY 4.0).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        }
    }
}
