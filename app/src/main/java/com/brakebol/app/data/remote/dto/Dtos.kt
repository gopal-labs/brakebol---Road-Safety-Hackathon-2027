package com.brakebol.app.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class HealthDto(val ok: Boolean = false, val app: String? = null, val version: String? = null, val hazards: Int = 0, val db: String? = null)

@Serializable
data class ServerHazardDto(
    val id: String,
    val name: String = "",
    val lat: Double,
    val lon: Double,
    @SerialName("heading_deg") val headingDeg: Double? = null,
    val type: String,
    @SerialName("safe_speed_kmh") val safeSpeedKmh: Double,
    val source: String,
    @SerialName("known_dangerous") val knownDangerous: Boolean = false,
    val label: String = "unverified",
    @SerialName("votes_yes") val votesYes: Int = 0,
    @SerialName("votes_no") val votesNo: Int = 0,
    val riders: Int = 0,
    val broken: Boolean = false,
    @SerialName("published_ms") val publishedMs: Long? = null,
)

@Serializable
data class HazardsDto(val hazards: List<ServerHazardDto> = emptyList(), @SerialName("server_time_ms") val serverTimeMs: Long = 0)

@Serializable
data class OsmHazardDto(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    @SerialName("heading_deg") val headingDeg: Double?,
    val type: String,
    @SerialName("safe_speed_kmh") val safeSpeedKmh: Double,
    @SerialName("known_dangerous") val knownDangerous: Boolean,
    val source: String = "openstreetmap",
)

@Serializable
data class PassDto(
    @SerialName("client_id") val clientId: String,
    @SerialName("hazard_id") val hazardId: String,
    @SerialName("time_ms") val timeMs: Long,
    @SerialName("approach_kmh") val approachKmh: Double?,
    @SerialName("spot_kmh") val spotKmh: Double,
    @SerialName("safe_kmh") val safeKmh: Double,
    val alerted: Boolean,
    @SerialName("alert_level") val alertLevel: String?,
    val rain: Boolean,
    val fog: Boolean,
    val jolted: Boolean,
    val simulated: Boolean,
)

@Serializable
data class VoteDto(
    @SerialName("client_id") val clientId: String,
    @SerialName("hazard_id") val hazardId: String,
    val risky: Boolean,
    val reason: String?,
    @SerialName("time_ms") val timeMs: Long,
    val simulated: Boolean,
)

@Serializable
data class JoltDto(
    @SerialName("client_id") val clientId: String,
    val lat: Double,
    val lon: Double,
    @SerialName("time_ms") val timeMs: Long,
    @SerialName("speed_kmh") val speedKmh: Double,
    val magnitude: Double,
    @SerialName("hazard_id") val hazardId: String?,
    val simulated: Boolean,
)

@Serializable
data class ReportDto(
    @SerialName("client_id") val clientId: String,
    @SerialName("hazard_id") val hazardId: String,
    val lat: Double,
    val lon: Double,
    val type: String,
    @SerialName("time_ms") val timeMs: Long,
    val simulated: Boolean,
)

@Serializable
data class UploadDto(
    @SerialName("device_id") val deviceId: String,
    @SerialName("batch_id") val batchId: String,
    val hazards: List<OsmHazardDto>,
    val passes: List<PassDto>,
    val votes: List<VoteDto>,
    val jolts: List<JoltDto>,
    val reports: List<ReportDto>,
)

@Serializable
data class UploadResultDto(
    @SerialName("batch_id") val batchId: String = "",
    @SerialName("duplicate_batch") val duplicateBatch: Boolean = false,
    @SerialName("registered_osm_hazards") val registeredOsmHazards: Int = 0,
)

@Serializable
data class ServerSpotDto(
    @SerialName("hazard_id") val hazardId: String,
    val name: String = "",
    val type: String,
    @SerialName("safe_speed_kmh") val safeSpeedKmh: Double = 0.0,
    val source: String = "",
    @SerialName("source_label") val sourceLabel: String = "",
    val label: String = "unverified",
    @SerialName("votes_yes") val votesYes: Int = 0,
    @SerialName("votes_no") val votesNo: Int = 0,
    val passes: Int = 0,
    @SerialName("alerted_passes") val alertedPasses: Int = 0,
    @SerialName("avg_approach_kmh") val avgApproachKmh: Double? = null,
    @SerialName("share_at_safe_speed") val shareAtSafeSpeed: Double? = null,
    val grade: String = "not_enough_data",
    @SerialName("grade_text") val gradeText: String = "",
    val advice: String = "",
    @SerialName("baseline_note") val baselineNote: String = "",
)

@Serializable
data class ReportCardDto(val spots: List<ServerSpotDto> = emptyList())

@Serializable
data class ContributionDto(@SerialName("hazard_id") val hazardId: String, val status: String)

@Serializable
data class PointsDto(
    val points: Int = 0,
    val confirmed: Int = 0,
    val wrong: Int = 0,
    val pending: Int = 0,
    val trust: Double = 1.0,
    val verified: Boolean = false,
    val contributions: List<ContributionDto> = emptyList(),
)

@Serializable
data class OpenMeteoCurrentDto(
    val precipitation: Double = 0.0,
    val rain: Double = 0.0,
    val showers: Double = 0.0,
    @SerialName("weather_code") val weatherCode: Int = 0,
    val visibility: Double? = null,
    @SerialName("is_day") val isDay: Int? = null,
    @SerialName("temperature_2m") val temperature: Double? = null,
)

@Serializable
data class OpenMeteoDto(val current: OpenMeteoCurrentDto)
