package com.brakebol.app.ui.riding

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.brakebol.app.ride.MapHazard
import com.brakebol.app.ui.theme.color
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

private const val RIDE_STYLE = """{
 "version": 8,
 "sources": {"osm": {"type": "raster", "tiles": ["https://tile.openstreetmap.org/{z}/{x}/{y}.png"], "tileSize": 256,
   "maxzoom": 19, "attribution": "© OpenStreetMap contributors"}},
 "layers": [{"id": "osm", "type": "raster", "source": "osm"}]
}"""

/** Navigation-style arrow for the rider marker (points up = north before rotation). */
private fun arrowBitmap(px: Int, fill: Int): Bitmap {
    val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(b)
    val p = Path().apply {
        moveTo(px / 2f, px * 0.08f); lineTo(px * 0.86f, px * 0.9f); lineTo(px / 2f, px * 0.7f); lineTo(px * 0.14f, px * 0.9f); close()
    }
    c.drawCircle(px / 2f, px / 2f, px * 0.48f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x553B82F6 })
    c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill; style = Paint.Style.FILL })
    c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; style = Paint.Style.STROKE; strokeWidth = px * 0.06f; strokeJoin = Paint.Join.ROUND })
    return b
}

private fun hex(c: androidx.compose.ui.graphics.Color) = String.format("#%06X", 0xFFFFFF and c.toArgb())

/**
 * Glanceable live map for the riding screen: OSM tiles (attribution shown), the planned route of a simulated ride or
 * the recent track of a real ride, hazards (those ahead in the travel direction highlighted, the next one ringed) and
 * the rider as an arrow. Course-up camera that follows the rider; no gestures (nothing to fiddle with while riding).
 */
@Composable
fun RideMap(
    lat: Double?, lon: Double?, bearing: Double?, route: List<Pair<Double, Double>>, trail: List<Pair<Double, Double>>,
    hazards: List<MapHazard>, modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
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
        // addObserver replays ON_START / ON_RESUME up to the current state
        onDispose {
            lifecycle.removeObserver(obs)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            mapView.onStop(); mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { map ->
            mapRef.value = map
            map.uiSettings.apply {
                setAllGesturesEnabled(false); isAttributionEnabled = true; isLogoEnabled = false; isCompassEnabled = false
            }
            map.setStyle(Style.Builder().fromJson(RIDE_STYLE)) { style ->
                style.addImage("rider", arrowBitmap(96, 0xFF0B5563.toInt()))
                style.addSource(GeoJsonSource("route"))
                style.addLayer(LineLayer("route-casing", "route").withProperties(
                    PropertyFactory.lineColor("#FFFFFF"), PropertyFactory.lineWidth(9f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)))
                style.addLayer(LineLayer("route-line", "route").withProperties(
                    PropertyFactory.lineColor("#2563EB"), PropertyFactory.lineWidth(5.5f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)))
                style.addSource(GeoJsonSource("trail"))
                style.addLayer(LineLayer("trail-line", "trail").withProperties(
                    PropertyFactory.lineColor("#0B5563"), PropertyFactory.lineWidth(5f), PropertyFactory.lineOpacity(0.8f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)))
                style.addSource(GeoJsonSource("hazards"))
                style.addLayer(CircleLayer("hz-next-ring", "hazards").withProperties(
                    PropertyFactory.circleRadius(19f), PropertyFactory.circleColor("#00000000"),
                    PropertyFactory.circleStrokeColor("#C62828"), PropertyFactory.circleStrokeWidth(4f))
                    .withFilter(Expression.eq(Expression.get("next"), true)))
                style.addLayer(CircleLayer("hz", "hazards").withProperties(
                    PropertyFactory.circleRadius(Expression.get("r")), PropertyFactory.circleColor(Expression.get("color")),
                    PropertyFactory.circleOpacity(Expression.get("o")),
                    PropertyFactory.circleStrokeColor("#FFFFFF"), PropertyFactory.circleStrokeWidth(2.5f)))
                style.addSource(GeoJsonSource("me"))
                style.addLayer(SymbolLayer("me-arrow", "me").withProperties(
                    PropertyFactory.iconImage("rider"), PropertyFactory.iconSize(0.62f),
                    PropertyFactory.iconRotate(Expression.get("brg")),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true)))
                styleRef.value = style
            }
        }
    }

    LaunchedEffect(route, styleRef.value) {
        val src = styleRef.value?.getSourceAs<GeoJsonSource>("route") ?: return@LaunchedEffect
        if (route.size >= 2) src.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(route.map { Point.fromLngLat(it.second, it.first) })))
        else src.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    }
    LaunchedEffect(trail.size / 3, styleRef.value) {
        val src = styleRef.value?.getSourceAs<GeoJsonSource>("trail") ?: return@LaunchedEffect
        if (trail.size >= 2) src.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(trail.map { Point.fromLngLat(it.second, it.first) })))
    }
    LaunchedEffect(hazards, styleRef.value) {
        val src = styleRef.value?.getSourceAs<GeoJsonSource>("hazards") ?: return@LaunchedEffect
        src.setGeoJson(FeatureCollection.fromFeatures(hazards.map { h ->
            Feature.fromGeometry(Point.fromLngLat(h.lon, h.lat)).apply {
                addStringProperty("color", hex(h.type.color()))
                addNumberProperty("r", if (h.next) 12f else if (h.ahead) 10f else 6f)
                addNumberProperty("o", if (h.ahead || h.next) 1f else 0.45f)
                addBooleanProperty("next", h.next)
            }
        }))
    }
    LaunchedEffect(lat, lon, bearing, styleRef.value) {
        val la = lat ?: return@LaunchedEffect; val lo = lon ?: return@LaunchedEffect
        styleRef.value?.getSourceAs<GeoJsonSource>("me")?.setGeoJson(
            Feature.fromGeometry(Point.fromLngLat(lo, la)).apply { addNumberProperty("brg", bearing ?: 0.0) })
        val map = mapRef.value ?: return@LaunchedEffect
        // course-up, rider in the lower third so more of the road ahead is visible
        map.setPadding(0, 220, 0, 0)
        map.easeCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder()
            .target(LatLng(la, lo)).zoom(16.4).bearing(bearing ?: map.cameraPosition.bearing).tilt(0.0).build()), 900)
    }

    AndroidView({ mapView }, modifier)
}
