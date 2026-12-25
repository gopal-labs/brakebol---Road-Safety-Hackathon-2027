package com.brakebol.app.di

import android.content.Context
import androidx.room.Room
import com.brakebol.app.BuildConfig
import com.brakebol.app.data.local.BrakeBolDatabase
import com.brakebol.app.data.remote.BrakeBolApi
import com.brakebol.app.data.remote.OpenMeteoApi
import com.brakebol.app.data.remote.OverpassApi
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier @Retention(AnnotationRetention.BINARY) annotation class ApplicationScope
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class OverpassClient

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton
    fun json(): Json = Json { ignoreUnknownKeys = true; explicitNulls = true; encodeDefaults = true; coerceInputValues = true }

    @Provides @Singleton @ApplicationScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** One OkHttp client for the app: identifies BrakeBol (OSM / Overpass / Open-Meteo usage policies ask for this). */
    @Provides @Singleton
    fun okHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", BuildConfig.USER_AGENT).build()) }
        .apply {
            if (BuildConfig.DEBUG) addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC })
        }
        .build()

    /** Overpass answers can take up to the query timeout (25 s) plus transfer time. */
    @Provides @Singleton @OverpassClient
    fun overpassHttp(base: OkHttpClient): OkHttpClient = base.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()

    private fun retrofit(base: String, client: OkHttpClient, json: Json): Retrofit = Retrofit.Builder()
        .baseUrl(base).client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    @Provides @Singleton
    fun brakeBolApi(client: OkHttpClient, json: Json): BrakeBolApi =
        retrofit("https://localhost/", client, json).create(BrakeBolApi::class.java) // calls pass full URLs

    @Provides @Singleton
    fun overpassApi(@OverpassClient client: OkHttpClient, json: Json): OverpassApi =
        retrofit("https://overpass-api.de/", client, json).create(OverpassApi::class.java)

    @Provides @Singleton
    fun openMeteoApi(client: OkHttpClient, json: Json): OpenMeteoApi =
        retrofit("https://api.open-meteo.com/", client, json).create(OpenMeteoApi::class.java)

    @Provides @Singleton
    fun database(@ApplicationContext ctx: Context): BrakeBolDatabase =
        Room.databaseBuilder(ctx, BrakeBolDatabase::class.java, "brakebol.db").build()

    @Provides fun hazardDao(db: BrakeBolDatabase) = db.hazards()
    @Provides fun tileDao(db: BrakeBolDatabase) = db.tiles()
    @Provides fun rideDao(db: BrakeBolDatabase) = db.rides()
    @Provides fun contributionDao(db: BrakeBolDatabase) = db.contributions()
    @Provides fun spotAlertDao(db: BrakeBolDatabase) = db.spotAlerts()

    @Provides @Singleton
    fun fused(@ApplicationContext ctx: Context): FusedLocationProviderClient = LocationServices.getFusedLocationProviderClient(ctx)
}
