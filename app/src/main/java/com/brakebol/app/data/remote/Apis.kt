package com.brakebol.app.data.remote

import com.brakebol.app.data.remote.dto.HealthDto
import com.brakebol.app.data.remote.dto.HazardsDto
import com.brakebol.app.data.remote.dto.OpenMeteoDto
import com.brakebol.app.data.remote.dto.PointsDto
import com.brakebol.app.data.remote.dto.ReportCardDto
import com.brakebol.app.data.remote.dto.UploadDto
import com.brakebol.app.data.remote.dto.UploadResultDto
import okhttp3.ResponseBody
import retrofit2.http.Body
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query
import retrofit2.http.Url

/** BrakeBol server (self-hosted FastAPI). The rider sets the base URL, so every call takes a full [Url]. */
interface BrakeBolApi {
    @GET suspend fun health(@Url url: String): HealthDto

    @GET suspend fun hazards(
        @Url url: String,
        @Query("min_lat") minLat: Double, @Query("min_lon") minLon: Double,
        @Query("max_lat") maxLat: Double, @Query("max_lon") maxLon: Double,
    ): HazardsDto

    @POST suspend fun upload(@Url url: String, @Body body: UploadDto): UploadResultDto

    @GET suspend fun reportCard(@Url url: String, @Query("include_simulated") includeSimulated: Boolean): ReportCardDto

    @GET suspend fun points(@Url url: String): PointsDto
}

/** Overpass API (OpenStreetMap data). POST form field `data` = Overpass QL. Raw JSON is parsed by the engine. */
interface OverpassApi {
    @FormUrlEncoded
    @POST
    suspend fun query(@Url url: String, @Field("data") data: String): ResponseBody
}

/** Open-Meteo current weather (free for non-commercial use, data CC BY 4.0). */
interface OpenMeteoApi {
    @GET("v1/forecast")
    suspend fun current(
        @Query("latitude") lat: Double,
        @Query("longitude") lon: Double,
        @Query("current") current: String = "precipitation,rain,showers,weather_code,visibility,is_day,temperature_2m",
        @Query("timezone") timezone: String = "auto",
    ): OpenMeteoDto
}
