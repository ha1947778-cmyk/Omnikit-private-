package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.R
import com.example.analytics.AnalyticsTracker
import com.example.core.database.OmnikitDatabase
import com.example.core.network.NetworkClients
import com.example.core.preferences.UserPreferencesRepository
import com.example.data.repository.OmnikitRepository
import com.example.features.downloader.DownloadQueueRepository
import com.example.features.downloader.RemoteExtractorClient
import com.example.features.downloader.ServerConfigRepository
import com.example.owner.OwnerRepository
import com.example.updater.ApkUpdateManager
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore

class OmnikitContainer(private val appContext: Context) {
    val database: OmnikitDatabase by lazy {
        Room.databaseBuilder(
            appContext,
            OmnikitDatabase::class.java,
            "omnikit_database.db"
        )
            .addMigrations(OmnikitDatabase.MIGRATION_1_2, OmnikitDatabase.MIGRATION_2_3)
            .fallbackToDestructiveMigration(false)
            .build()
    }

    val preferencesRepository: UserPreferencesRepository by lazy {
        UserPreferencesRepository(appContext)
    }

    private fun ensureFirebaseApp(): FirebaseApp? {
        val existing = FirebaseApp.getApps(appContext).firstOrNull()
        if (existing != null) return existing
        return runCatching { FirebaseApp.initializeApp(appContext) }.getOrNull()
    }

    val firestore: FirebaseFirestore? by lazy {
        val app = ensureFirebaseApp() ?: return@lazy null
        runCatching {
            FirebaseFirestore.getInstance(
                app,
                appContext.getString(R.string.firestore_database_id)
            )
        }.getOrNull()
    }

    val omnikitRepository: OmnikitRepository by lazy {
        OmnikitRepository(
            dao = database.omnikitDao(),
            firestore = firestore
        )
    }

    val downloadQueueRepository: DownloadQueueRepository by lazy {
        DownloadQueueRepository(
            context = appContext,
            dao = database.omnikitDao()
        )
    }

    val serverConfigRepository: ServerConfigRepository by lazy {
        ServerConfigRepository(
            context = appContext,
            fastClient = NetworkClients.fastExtractorClient,
            preferencesRepository = preferencesRepository
        )
    }

    val remoteExtractorClient: RemoteExtractorClient by lazy {
        RemoteExtractorClient(
            fastClient = NetworkClients.fastExtractorClient,
            serverConfigRepository = serverConfigRepository
        )
    }

    val analyticsTracker: AnalyticsTracker by lazy {
        AnalyticsTracker(
            preferencesRepository = preferencesRepository,
            analyticsApi = NetworkClients.ownerAnalyticsApi
        )
    }

    val ownerRepository: OwnerRepository by lazy {
        OwnerRepository(
            firestore = firestore,
            analyticsApi = NetworkClients.ownerAnalyticsApi,
            preferencesRepository = preferencesRepository
        )
    }

    val apkUpdateManager: ApkUpdateManager by lazy {
        ApkUpdateManager(
            context = appContext,
            okHttpClient = NetworkClients.downloadClient
        )
    }
}
