package com.example.core.network

import com.squareup.moshi.JsonClass
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query
import retrofit2.http.Url
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class FrankfurterResponse(
    val amount: Double = 1.0,
    val base: String = "USD",
    val date: String = "",
    val rates: Map<String, Double> = emptyMap()
)

interface CurrencyApiService {
    @GET("latest")
    suspend fun getLatestRates(
        @Query("from") baseCurrency: String
    ): FrankfurterResponse
}

@JsonClass(generateAdapter = true)
data class AnalyticsEventPayload(
    val installId: String,
    val eventType: String,
    val appVersionCode: Int,
    val eventKey: String
)

@JsonClass(generateAdapter = true)
data class OwnerAnalyticsResponse(
    val activeUsers24h: Int = 0,
    val activeUsers30d: Int = 0,
    val totalInstallations: Int = 0,
    val totalApkDownloads: Int = 0,
    val totalMediaDownloads: Int = 0,
    val dailyTrend: List<DailyTrendPoint> = emptyList(),
    val monthlyTrend: List<MonthlyTrendPoint> = emptyList(),
    val updatedAtIso: String = ""
)

@JsonClass(generateAdapter = true)
data class DailyTrendPoint(
    val date: String = "",
    val activeUsers: Int = 0,
    val apkDownloads: Int = 0
)

@JsonClass(generateAdapter = true)
data class MonthlyTrendPoint(
    val month: String = "",
    val activeUsers: Int = 0,
    val apkDownloads: Int = 0
)

interface OwnerAnalyticsApiService {
    @POST
    suspend fun sendEvent(
        @Url url: String,
        @Body payload: AnalyticsEventPayload
    )

    @GET
    suspend fun fetchOwnerAnalytics(
        @Url url: String,
        @Header("Authorization") bearerToken: String,
        @Query("rangeDays") rangeDays: Int
    ): OwnerAnalyticsResponse
}

object NetworkClients {
    val sharedConnectionPool: ConnectionPool by lazy {
        ConnectionPool(8, 5, TimeUnit.MINUTES)
    }

    /**
     * General API client for Retrofit services (currency, analytics, update manifests).
     */
    val okHttpClient: OkHttpClient by lazy {
        val logger = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
        }
        OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor(logger)
            .build()
    }

    /**
     * Blazing-fast client strictly for link HEAD probes, server_config.json, and remote format extraction.
     * Short connect (5s), hard read (10s), and overall call (12s) timeouts guarantee "Fetching Formats" never hangs.
     */
    val fastExtractorClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * Dedicated binary streaming client for media and APK update downloads (HTTP/2 + connection pooling,
     * no interceptor logging overhead to eliminate GC stutter during multi-MB/s parallel chunks).
     */
    val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    val moshi: com.squareup.moshi.Moshi by lazy {
        com.squareup.moshi.Moshi.Builder()
            .add(com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory())
            .build()
    }

    val currencyApi: CurrencyApiService by lazy {
        Retrofit.Builder()
            .baseUrl("https://api.frankfurter.app/")
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(CurrencyApiService::class.java)
    }

    val ownerAnalyticsApi: OwnerAnalyticsApiService by lazy {
        Retrofit.Builder()
            .baseUrl("https://localhost/") // Overridden via @Url on HTTPS calls
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(OwnerAnalyticsApiService::class.java)
    }
}
