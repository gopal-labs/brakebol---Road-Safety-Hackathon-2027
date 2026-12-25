package com.brakebol.app.ui.map

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.brakebol.app.data.location.LocationClient
import com.brakebol.app.data.prefs.SettingsRepository
import com.brakebol.app.data.repository.HazardRepository
import com.brakebol.app.data.repository.OsmAreaRepository
import com.brakebol.app.domain.AreaStatus
import com.brakebol.app.domain.HazardItem
import com.brakebol.app.domain.SourceFilter
import com.brakebol.app.ui.components.HazardBadge
import com.brakebol.app.ui.components.LabelPill
import com.brakebol.app.ui.components.icon
import com.brakebol.app.ui.theme.Brand
import com.brakebol.app.ui.theme.color
import com.brakebol.engine.HazardSource
import com.brakebol.engine.HazardType
import com.brakebol.engine.VoteLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import javax.inject.Inject

data class Camera(val lat: Double, val lon: Double, val zoom: Double)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class MapViewModel @Inject constructor(
    private val hazards: HazardRepository,
    private val osm: OsmAreaRepository,
    private val location: LocationClient,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val centre = MutableStateFlow<Camera?>(null)
    val filters = MutableStateFlow(SourceFilter.entries.toSet())
    val area: StateFlow<AreaStatus> = osm.status
    val me = MutableStateFlow<Pair<Double, Double>?>(null)
    /** One-shot camera moves requested by the VM (initial position, "my location"). */
    val moveTo = MutableSharedFlow<Camera>(replay = 1, extraBufferCapacity = 1)

    val visible: StateFlow<List<HazardItem>> = centre.debounce(250).flatMapLatest { c ->
        if (c == null) kotlinx.coroutines.flow.flowOf(emptyList()) else hazards.observeNear(c.lat, c.lon, radiusFor(c.zoom))
    }.combine(filters) { list, f ->
        val allowed = f.flatMap { it.sources }.toSet()
        list.filter { it.source in allowed }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private fun radiusFor(zoom: Double) = when { zoom >= 15 -> 2_500.0; zoom >= 13 -> 6_000.0; else -> 12_000.0 }

    init {
        viewModelScope.launch {
            val last = settings.lastArea.first()
            moveTo.tryEmit(if (last != null) Camera(last.first, last.second, 14.5) else Camera(22.6, 79.0, 4.2))
            locate()
        }
    }

    fun locate() = viewModelScope.launch {
        val l = location.current(6_000) ?: return@launch
        me.value = l.latitude to l.longitude
        settings.setLastArea(l.latitude, l.longitude)
        moveTo.tryEmit(Camera(l.latitude, l.longitude, 15.0))
    }

    fun onCameraIdle(c: Camera) {
        centre.value = c
        if (c.zoom >= 13.5) viewModelScope.launch {
            if (!osm.isCovered(c.lat, c.lon, 1_500.0)) osm.ensureArea(c.lat, c.lon, 1_500.0)
        }
    }

    fun toggle(f: SourceFilter) = filters.value.let { s -> filters.value = if (f in s) s - f else s + f }
}

private const val STYLE_JSON = """{
 "version": 8,
 "sources": {"osm": {"type": "raster", "tiles": ["https://tile.openstreetmap.org/{z}/{x}/{y}.png"], "tileSize": 256,
   "maxzoom": 19, "attribution": "© OpenStreetMap contributors"}},
 "layers": [{"id": "osm", "type": "raster", "source": "osm"}]
}"""

@Composable
private fun rememberTypeIcons(): Map<HazardType, Bitmap> {
    val density = LocalDensity.current
    val dir = LocalLayoutDirection.current
    val painters = HazardType.entries.associateWith { rememberVectorPainter(it.icon()) }
    return remember {
        val px = with(density) { 34.dp.toPx() }
        painters.mapValues { (t, p) ->
            val img = ImageBitmap(px.toInt(), px.toInt())
            CanvasDrawScope().draw(density, dir, Canvas(img), Size(px, px)) {
                drawCircle(Color.White, px / 2, Offset(px / 2, px / 2))
                drawCircle(t.color(), px / 2 - px * 0.08f, Offset(px / 2, px / 2))
                val pad = px * 0.22f
                translate(pad, pad) { with(p) { draw(Size(px - 2 * pad, px - 2 * pad), colorFilter = ColorFilter.tint(Color.White)) } }
            }
            img.asAndroidBitmap()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(vm: MapViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val visible by vm.visible.collectAsStateWithLifecycle()
    val filters by vm.filters.collectAsStateWithLifecycle()
    val area by vm.area.collectAsStateWithLifecycle()
    val me by vm.me.collectAsStateWithLifecycle()
    val selected = remember { mutableStateOf<HazardItem?>(null) }
    val icons = rememberTypeIcons()
    val currentVisible by rememberUpdatedState(visible)

    val mapView = remember { MapView(ctx).apply { onCreate(null) } }
    val mapRef = remember { mutableStateOf<MapLibreMap?>(null) }
    val styleRef = remember { mutableStateOf<Style?>(null) }

    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); mapView.onStop(); mapView.onDestroy() }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { map ->
            mapRef.value = map
            map.uiSettings.isAttributionEnabled = true
            map.uiSettings.isLogoEnabled = false
            map.uiSettings.isRotateGesturesEnabled = false
            map.setStyle(Style.Builder().fromJson(STYLE_JSON)) { style ->
                icons.forEach { (t, b) -> style.addImage("type-${t.key}", b) }
                style.addSource(GeoJsonSource("me"))
                style.addLayer(CircleLayer("me-halo", "me").withProperties(
                    PropertyFactory.circleRadius(16f), PropertyFactory.circleColor("#330B5563")))
                style.addLayer(CircleLayer("me-dot", "me").withProperties(
                    PropertyFactory.circleRadius(7f), PropertyFactory.circleColor("#0B5563"),
                    PropertyFactory.circleStrokeColor("#FFFFFF"), PropertyFactory.circleStrokeWidth(2.5f)))
                style.addSource(GeoJsonSource("hazards"))
                style.addLayer(SymbolLayer("hazards-layer", "hazards").withProperties(
                    PropertyFactory.iconImage(Expression.get("icon")),
                    PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true)))
                styleRef.value = style
            }
            map.addOnCameraIdleListener {
                val c = map.cameraPosition
                c.target?.let { vm.onCameraIdle(Camera(it.latitude, it.longitude, c.zoom)) }
            }
            map.addOnMapClickListener { ll ->
                val pt = map.projection.toScreenLocation(ll)
                val f = map.queryRenderedFeatures(pt, "hazards-layer").firstOrNull()
                val id = f?.getStringProperty("id")
                selected.value = id?.let { i -> currentVisible.firstOrNull { it.id == i } }
                id != null
            }
        }
    }
    LaunchedEffect(Unit) {
        vm.moveTo.collect { c ->
            val map = mapRef.value
            if (map != null) map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(c.lat, c.lon), c.zoom))
            else mapView.getMapAsync { it.cameraPosition = CameraPosition.Builder().target(LatLng(c.lat, c.lon)).zoom(c.zoom).build() }
        }
    }
    LaunchedEffect(visible, styleRef.value) {
        val src = styleRef.value?.getSourceAs<GeoJsonSource>("hazards") ?: return@LaunchedEffect
        src.setGeoJson(FeatureCollection.fromFeatures(visible.map { h ->
            Feature.fromGeometry(Point.fromLngLat(h.hazard.lon, h.hazard.lat)).apply {
                addStringProperty("id", h.id); addStringProperty("icon", "type-${h.type.key}")
            }
        }))
    }
    LaunchedEffect(me, styleRef.value) {
        val m = me ?: return@LaunchedEffect
        styleRef.value?.getSourceAs<GeoJsonSource>("me")?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(m.second, m.first)))
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ mapView }, Modifier.fillMaxSize())
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SourceFilter.entries.forEach { f ->
                    FilterChip(selected = f in filters, onClick = { vm.toggle(f) }, label = { Text(f.label) },
                        colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surface))
                }
            }
            Surface(Modifier.padding(12.dp), shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f), shadowElevation = 2.dp) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (area is AreaStatus.Loading) { CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
                    Text(when (val a = area) {
                        AreaStatus.Loading -> "Loading OpenStreetMap hazards…"
                        is AreaStatus.Failed -> if (a.offlineCopy) "Offline · saved hazards" else "Couldn't load hazards"
                        is AreaStatus.Throttled -> "${visible.size} spots · more in ${a.retryInS}s"
                        else -> "${visible.size} spots in view"
                    }, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Text("© OpenStreetMap contributors", Modifier.align(Alignment.BottomStart).padding(8.dp),
            style = MaterialTheme.typography.labelSmall, color = Color(0xFF333333))
        FloatingActionButton(onClick = { vm.locate() }, Modifier.align(Alignment.BottomEnd).padding(16.dp).navigationBarsPadding()) {
            Icon(Icons.Rounded.MyLocation, "My location")
        }
    }

    selected.value?.let { h ->
        ModalBottomSheet(onDismissRequest = { selected.value = null }) { HazardDetails(h) }
    }
}

@Composable
private fun HazardDetails(h: HazardItem) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HazardBadge(h.type, 52.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(h.hazard.name.ifBlank { h.type.english }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("${h.type.english} · ${h.type.hindi}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LabelPill(h.sourceLabel, MaterialTheme.colorScheme.primary)
            LabelPill(h.hazard.label.english, when (h.hazard.label) { VoteLabel.RISKY -> Brand.Danger; VoteLabel.LOW_RISK -> Brand.Safe; else -> Color.Gray })
            if (h.hazard.knownDangerous) LabelPill("Known dangerous", Brand.Danger)
            if (h.broken) LabelPill("Broken road", Brand.SaffronDeep)
        }
        HorizontalDivider()
        Detail("Safe speed", "${h.hazard.safeSpeedKmh.toInt()} km/h (−20% in rain or fog)")
        Detail("Applies to", h.hazard.headingDeg?.let { "One direction (heading ${it.toInt()}°)" } ?: "Both directions")
        Detail("Rider votes", if (h.riders == 0) "No votes yet" else "${h.votesYes} yes · ${h.votesNo} no · ${h.riders} riders")
        h.hazard.zones?.takeIf { it.isNotEmpty() }?.let { z -> Detail("Zone", z.joinToString { it.english }) }
        if (h.source == HazardSource.OSM) Text("Map data © OpenStreetMap contributors (ODbL). Sharp curves are computed from road geometry.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (h.localOnly) Text("Your report – waiting for other riders to confirm.", style = MaterialTheme.typography.bodySmall, color = Brand.SaffronDeep)
    }
}

@Composable
private fun Detail(k: String, v: String) {
    Row { Text(k, Modifier.width(110.dp), color = MaterialTheme.colorScheme.onSurfaceVariant); Text(v, fontWeight = FontWeight.Medium) }
}
