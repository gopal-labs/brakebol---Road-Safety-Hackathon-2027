package com.brakebol.app.domain

import com.brakebol.app.data.local.HazardWithStatus
import com.brakebol.engine.Hazard
import com.brakebol.engine.HazardSource
import com.brakebol.engine.HazardType
import com.brakebol.engine.VoteLabel
import com.brakebol.engine.Zone

/** Hazard as the UI shows it: engine hazard + where it came from + what riders said about it. */
data class HazardItem(
    val hazard: Hazard,
    val votesYes: Int,
    val votesNo: Int,
    val riders: Int,
    val broken: Boolean,
    val localOnly: Boolean,
) {
    val id get() = hazard.id
    val type: HazardType get() = hazard.type
    val source: HazardSource get() = hazard.source
    /** "OpenStreetMap" / "Community report" / "Sensor" (+ "· verified" once 5+ riders call it risky). */
    val sourceLabel: String get() = hazard.source.english + if (hazard.label == VoteLabel.RISKY) " · verified" else ""
}

fun HazardWithStatus.toItem(): HazardItem {
    val src = HazardSource.fromKey(source)
    val h = Hazard(
        id = id, lat = lat, lon = lon, headingDeg = headingDeg, type = HazardType.fromKey(type), safeSpeedKmh = safeSpeedKmh,
        source = src, knownDangerous = knownDangerous, label = VoteLabel.fromKey(label ?: "unverified"),
        name = name.ifBlank { HazardType.fromKey(type).english },
        zones = if (zones == null && src == HazardSource.OSM && type == "crossing") emptySet() else Zone.parse(zones),
    )
    return HazardItem(h, votesYes ?: 0, votesNo ?: 0, riders ?: 0, broken ?: false, localOnly)
}

/** Source filter used by the Map tab chips. */
enum class SourceFilter(val label: String, val sources: Set<HazardSource>) {
    OSM("OpenStreetMap", setOf(HazardSource.OSM)),
    COMMUNITY("Community", setOf(HazardSource.RIDER_REPORT, HazardSource.OFFICIAL)),
    SENSOR("Sensor", setOf(HazardSource.SENSOR_JOLTS)),
}

enum class WeatherMode(val label: String) { AUTO("Auto"), CLEAR("Clear"), RAIN("Rain"), FOG("Fog") }

data class EffectiveWeather(val rain: Boolean, val fog: Boolean, val isDark: Boolean, val sourceText: String, val auto: Boolean)

/** Result of making sure OSM hazards around a point are cached. */
sealed interface AreaStatus {
    data object Idle : AreaStatus
    data object Loading : AreaStatus
    data class Ready(val fetchedNew: Boolean, val hazards: Int, val tiles: Int) : AreaStatus
    data class Throttled(val retryInS: Long) : AreaStatus
    data class Failed(val message: String, val offlineCopy: Boolean) : AreaStatus
}

data class SyncStatus(val lastMs: Long, val ok: Boolean, val message: String)
