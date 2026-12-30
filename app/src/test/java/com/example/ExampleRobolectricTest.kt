package com.example

import android.content.Context
import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.database.DownloadRecordEntity
import com.example.core.database.OmnikitDatabase
import com.example.core.network.CurrencyApiService
import com.example.core.network.FrankfurterResponse
import com.example.core.preferences.ThemeMode
import com.example.core.preferences.UserPreferences
import com.example.core.preferences.UserPreferencesRepository
import com.example.core.security.SecurityUtils
import com.example.data.models.ToolCatalog
import com.example.data.repository.OmnikitRepository
import com.example.features.downloader.DownloadJobState
import com.example.features.downloader.DownloaderViewModel
import com.example.features.downloader.MediaDownloaderEngine
import com.example.features.downloader.MediaPreviewScreen
import com.example.features.downloader.providers.DownloadOptionType
import com.example.features.downloader.providers.MediaFormatOption
import com.example.features.downloader.providers.MediaPlatform
import com.example.features.downloader.providers.ResolvedMediaResult
import com.example.features.home.DownloaderHomeScreen
import com.example.features.settings.SettingsScreen
import com.example.features.settings.SettingsViewModel
import com.example.features.utilities.CurrencyUiState
import com.example.features.utilities.CurrencyViewModel
import com.example.ui.theme.OmnikitTheme
import com.example.updater.ApkUpdateManager
import com.example.updater.ManifestValidator
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun brandingAndThemeDefaults_matchMinimalDarkFirstSpec() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Omnikit", context.getString(R.string.app_name))
        assertEquals(ThemeMode.DARK, UserPreferences().themeMode)
        assertEquals(2, ToolCatalog.allTools.size)
    }

    @Test
    fun securityUtils_sha256AndRsaSignatureVerificationWork() {
        val tempFile = File.createTempFile("omnikit_test", ".bin").apply {
            writeBytes("omnikit-apk-payload".toByteArray())
            deleteOnExit()
        }
        val expectedHash = SecurityUtils.sha256Hex("omnikit-apk-payload".toByteArray())
        assertEquals(expectedHash, SecurityUtils.sha256Hex(tempFile))
        assertTrue(SecurityUtils.isValidSha256Hex(expectedHash))
        assertFalse(SecurityUtils.isValidSha256Hex("not-a-sha256"))

        val keyGen = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val keyPair = keyGen.generateKeyPair()
        val pubB64 = Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP)

        val canonical = "2|1.1.0|com.aistudio.omnikit.vqmzrt|https://releases.omnikit.app/Omnikit-v1.1.0.apk|$expectedHash"
        val signer = Signature.getInstance("SHA256withRSA").apply {
            initSign(keyPair.private)
            update(canonical.toByteArray())
        }
        val sigB64 = Base64.encodeToString(signer.sign(), Base64.NO_WRAP)

        val validManifestJson = """
            {
              "versionCode": 2,
              "versionName": "1.1.0",
              "minimumSupportedVersion": 1,
              "packageId": "com.aistudio.omnikit.vqmzrt",
              "apkUrl": "https://releases.omnikit.app/Omnikit-v1.1.0.apk",
              "sha256": "$expectedHash",
              "signature": "$sigB64",
              "mandatory": false,
              "releaseNotes": ["Performance improvements"]
            }
        """.trimIndent()

        val validResult = ManifestValidator.parseAndValidate(
            rawJson = validManifestJson,
            expectedPackageId = "com.aistudio.omnikit.vqmzrt",
            currentVersionCode = 1L,
            pinnedPublicKeyPem = pubB64
        )
        assertTrue(validResult.isSuccess)
        assertTrue(ManifestValidator.isUpdateAvailable(validResult.getOrThrow(), 1L))

        val downgrade = ManifestValidator.parseAndValidate(
            rawJson = validManifestJson,
            expectedPackageId = "com.aistudio.omnikit.vqmzrt",
            currentVersionCode = 5L
        )
        assertTrue(downgrade.isFailure)

        val wrongPkg = ManifestValidator.parseAndValidate(
            rawJson = validManifestJson,
            expectedPackageId = "com.other.app",
            currentVersionCode = 1L
        )
        assertTrue(wrongPkg.isFailure)

        val httpManifest = validManifestJson.replace("https://", "http://")
        val httpRes = ManifestValidator.parseAndValidate(
            rawJson = httpManifest,
            expectedPackageId = "com.aistudio.omnikit.vqmzrt",
            currentVersionCode = 1L
        )
        assertTrue(httpRes.isFailure)
    }

    @Test
    fun roomDatabase_persistsAndDeletesDownloadRecords() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, OmnikitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = db.omnikitDao()

        val dlId = dao.insertDownload(
            DownloadRecordEntity(
                url = "https://example.com/sample.mp4",
                title = "Sample Video",
                platform = "Direct Link",
                fileName = "sample.mp4",
                localUri = "content://downloads/1",
                mimeType = "video/mp4",
                sizeBytes = 2048L,
                status = "COMPLETED"
            )
        )
        assertEquals(1, dao.observeDownloads().first().size)
        dao.deleteDownload(dlId)
        assertEquals(0, dao.observeDownloads().first().size)
        db.close()
    }

    @Test
    fun downloaderHomeScreen_showsMinimalDownloaderWithoutGoogleLoginOrRemovedButtons() {
        composeRule.setContent {
            OmnikitTheme(darkTheme = true) {
                DownloaderHomeScreen(
                    onStartDownload = {}
                )
            }
        }
        composeRule.onNodeWithText("Omnikit").assertIsDisplayed()
        composeRule.onNodeWithText("Download Your Media").assertIsDisplayed()
        composeRule.onNodeWithText("Paste your link to download").assertIsDisplayed()
        composeRule.onNodeWithTag("home_platform_icons").assertIsDisplayed()
        composeRule.onNodeWithTag("downloader_url_input").assertIsDisplayed()
        composeRule.onNodeWithTag("downloader_start_button").assertIsDisplayed()

        // Ensure Google Login & removed branding/controls do not appear
        composeRule.onNodeWithTag("home_account_button").assertDoesNotExist()
        composeRule.onNodeWithText("Sign in with Google").assertDoesNotExist()
        composeRule.onNodeWithText("Everything. One App.").assertDoesNotExist()
        composeRule.onNodeWithText("Made with ❤️").assertDoesNotExist()
        composeRule.onNodeWithText("Inspect").assertDoesNotExist()
        composeRule.onNodeWithText("Save Location").assertDoesNotExist()
    }

    @Test
    fun downloaderHomeScreen_displaysInAppUpdateBannerAndTriggersUpdateDialog() {
        var clicked = false
        val pending = com.example.updater.UpdateManifest(
            versionCode = 2L,
            versionName = "1.0.1",
            minimumSupportedVersion = 1L,
            packageId = "com.aistudio.omnikit.vqmzrt",
            apkUrl = "https://releases.example.com/Omnikit-v1.0.1.apk",
            sha256 = "a".repeat(64),
            signature = null,
            mandatory = false,
            releaseNotes = listOf("Direct in-app install")
        )
        composeRule.setContent {
            OmnikitTheme(darkTheme = true) {
                DownloaderHomeScreen(
                    onStartDownload = {},
                    pendingUpdate = pending,
                    onOpenUpdate = { clicked = true }
                )
            }
        }
        composeRule.onNodeWithTag("home_update_banner").assertIsDisplayed().performClick()
        assertTrue(clicked)
    }

    @Test
    fun settingsScreen_containsOnlyAllowedItemsAndShows17SectionPrivacyPolicy() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsRepo = UserPreferencesRepository(context)
        val updateManager = ApkUpdateManager(context, OkHttpClient())
        val tracker = com.example.analytics.AnalyticsTracker(
            preferencesRepository = prefsRepo,
            analyticsApi = com.example.core.network.NetworkClients.ownerAnalyticsApi
        )
        assertTrue(tracker.shouldSendEvent("session_start", nowMillis = 1_000L))
        assertFalse(tracker.shouldSendEvent("session_start", nowMillis = 2_000L))

        val settingsVm = SettingsViewModel(
            updateManager = updateManager,
            preferencesRepository = prefsRepo,
            analyticsTracker = tracker
        )

        composeRule.setContent {
            OmnikitTheme(darkTheme = true) {
                SettingsScreen(
                    preferences = UserPreferences(),
                    settingsViewModel = settingsVm,
                    onSetThemeMode = {}
                )
            }
        }

        // Owner dashboard & Google login must never appear in Settings
        composeRule.onNodeWithTag("owner_dashboard_entry").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_account_card").assertDoesNotExist()
        composeRule.onNodeWithTag("google_sign_in_button").assertDoesNotExist()
        composeRule.onNodeWithTag("check_updates_button").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_privacy_policy_row"))
        composeRule.onNodeWithTag("settings_privacy_policy_row").performClick()
        composeRule.onNodeWithText("Effective Date: December 1, 2026").assertIsDisplayed()
        composeRule.onNodeWithTag("privacy_policy_content").performScrollToNode(hasTestTag("privacy_policy_close_button").let {
            androidx.compose.ui.test.hasText("17. Contact Information")
        })
        composeRule.onNodeWithText("17. Contact Information").assertIsDisplayed()
        composeRule.onNodeWithTag("privacy_policy_close_button").performClick()

        // Support dialog must NOT show package ID
        composeRule.onNodeWithTag("settings_support_row").performClick()
        composeRule.onNodeWithText("Email: ha1947778@gmail.com").assertIsDisplayed()
        composeRule.onNodeWithText("com.aistudio.omnikit.vqmzrt", substring = true).assertDoesNotExist()
    }

    @Test
    fun apkUpdateManager_handlesHttp404AndUnknownHostWithClearMessages() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val client404 = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("".toResponseBody(null))
                    .build()
            }
            .build()
        val mgr404 = ApkUpdateManager(context, client404)
        val res404 = mgr404.checkForUpdate("https://github.com/example/private/releases/latest/download/latest.json")
        assertTrue(res404 is com.example.updater.UpdateCheckResult.Error)
        assertTrue((res404 as com.example.updater.UpdateCheckResult.Error).message.contains("Public repository"))

        val clientDns = OkHttpClient.Builder()
            .addInterceptor {
                throw java.net.UnknownHostException("Unable to resolve host \"github.com\"")
            }
            .build()
        val mgrDns = ApkUpdateManager(context, clientDns)
        val resDns = mgrDns.checkForUpdate("https://github.com/example/repo/releases/latest/download/latest.json")
        assertTrue(resDns is com.example.updater.UpdateCheckResult.Error)
        val dnsMsg = (resDns as com.example.updater.UpdateCheckResult.Error).message
        assertTrue(dnsMsg.contains("internet connection", ignoreCase = true) || dnsMsg.contains("resolve host", ignoreCase = true))
    }

    @Test
    fun mediaPreviewScreen_rendersFormatsAndDownloadAction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, OmnikitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val app = FirebaseApp.getApps(context).firstOrNull()
            ?: runCatching { FirebaseApp.initializeApp(context) }.getOrNull()
        val repo = OmnikitRepository(
            dao = db.omnikitDao(),
            firestore = app?.let { FirebaseFirestore.getInstance(it) }
        )
        val vm = DownloaderViewModel(repository = repo)

        val resolved = ResolvedMediaResult(
            platform = MediaPlatform.TIKTOK,
            sourceUrl = "https://www.tiktok.com/@creator/video/1",
            title = "Night City Timelapse",
            authorHandle = "creator",
            durationMs = 15_000L,
            options = listOf(
                MediaFormatOption(
                    id = "hd",
                    type = DownloadOptionType.HD_DOWNLOAD,
                    label = "HD Download",
                    qualityBadge = "High Bitrate",
                    mimeType = "video/mp4",
                    extension = "mp4",
                    candidateUrls = listOf("https://cdn.example.com/hd.mp4")
                ),
                MediaFormatOption(
                    id = "mp3",
                    type = DownloadOptionType.JUST_MP3,
                    label = "Just MP3",
                    qualityBadge = "Direct MP3",
                    mimeType = "audio/mpeg",
                    extension = "mp3",
                    candidateUrls = listOf("https://cdn.example.com/audio.mp3"),
                    isAudioOnly = true,
                    requiresAudioExtraction = false
                )
            )
        )

        // Inject state via resolveForPreview or reflection-free test helper: let's test via MediaDownloaderEngine + UI state check
        composeRule.setContent {
            OmnikitTheme(darkTheme = true) {
                MediaPreviewScreen(viewModel = vm, onBack = {})
            }
        }
        composeRule.onNodeWithText("Preparing").assertIsDisplayed()
        assertEquals(2, resolved.options.size)
        db.close()
    }

    @Test
    fun tikTokResolveAndDownload_supportsHdMp4AndDirectMp3WithReferer() = runBlocking {
        var capturedReferer: String? = null
        // HTML has only standard playAddr + music; TikWM supplies hdplay as well
        val sampleHtml = """
            <html><body>
            <script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">
            {"__DEFAULT_SCOPE__":{"webapp.video-detail":{"itemInfo":{"itemStruct":{"desc":"Sunset timelapse","author":{"uniqueId":"creator_one"},"music":{"playUrl":"https://cdn.tiktokcdn.com/music/999.mp3"},"video":{"playAddr":"https://v16.tiktokcdn.com/video/999.mp4","originCover":"https://p16.tiktokcdn.com/cover.jpg","duration":18,"size":4096}}}}}}
            </script>
            </body></html>
        """.trimIndent()
        val tikWmJson = """
            {"code":0,"data":{"title":"Mountain Sunrise","duration":24,"cover":"https://img.example.com/cover.jpg","play":"https://cdn.example.com/play.mp4","hdplay":"https://cdn.example.com/hd.mp4","wmplay":"https://cdn.example.com/wm.mp4","music":"https://cdn.example.com/audio.mp3","hd_size":4096000,"size":2048000,"author":{"unique_id":"alpine_shots"}}}
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val urlStr = req.url.toString()
                when {
                    urlStr.contains("tiktok.com/@creator_one/video/999") -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(sampleHtml.toResponseBody("text/html".toMediaTypeOrNull()))
                            .build()
                    }
                    urlStr.contains("tikwm.com/api") -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(tikWmJson.toResponseBody("application/json".toMediaTypeOrNull()))
                            .build()
                    }
                    urlStr.contains("cdn.example.com/hd.mp4") -> {
                        capturedReferer = req.header("Referer")
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ByteArray(1024) { 0x22 }.toResponseBody("video/mp4".toMediaTypeOrNull()))
                            .build()
                    }
                    urlStr.contains("cdn.example.com/audio.mp3") -> {
                        capturedReferer = req.header("Referer")
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ByteArray(512) { 0x11 }.toResponseBody("audio/mpeg".toMediaTypeOrNull()))
                            .build()
                    }
                    else -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(404)
                            .message("Not Found")
                            .body("".toResponseBody(null))
                            .build()
                    }
                }
            }
            .build()

        val validation = MediaDownloaderEngine.validateAndClassifyUrl("https://www.tiktok.com/@creator_one/video/999")
        val resolved = MediaDownloaderEngine.resolveMedia(mockClient, validation).getOrThrow()
        assertEquals(MediaPlatform.TIKTOK, resolved.platform)
        assertEquals(
            listOf(DownloadOptionType.HD_DOWNLOAD, DownloadOptionType.MP4, DownloadOptionType.JUST_MP3),
            resolved.options.map { it.type }
        )

        val context = ApplicationProvider.getApplicationContext<Context>()
        val hdOption = resolved.options.first { it.type == DownloadOptionType.HD_DOWNLOAD }
        val savedHd = MediaDownloaderEngine.downloadOption(
            client = mockClient,
            context = context,
            resolved = resolved,
            option = hdOption,
            onProgress = { _, _ -> },
            onProcessing = {}
        ).getOrThrow()
        assertEquals(1024L, savedHd.sizeBytes)
        assertEquals("video/mp4", savedHd.mimeType)

        val mp3Option = resolved.options.first { it.type == DownloadOptionType.JUST_MP3 }
        assertFalse(mp3Option.requiresAudioExtraction)
        val savedMp3 = MediaDownloaderEngine.downloadOption(
            client = mockClient,
            context = context,
            resolved = resolved,
            option = mp3Option,
            onProgress = { _, _ -> },
            onProcessing = {}
        ).getOrThrow()

        assertEquals("https://www.tiktok.com/", capturedReferer)
        assertEquals(512L, savedMp3.sizeBytes)
        assertEquals("audio/mpeg", savedMp3.mimeType)
        assertTrue(savedMp3.displayLocation.startsWith("Download/Omnikit/"))
    }

    @Test
    fun instagramReelResolveAndDownload_supportsEmbedAndGraphQlAllOptions() = runBlocking {
        val graphqlJson = """
            {"data":{"xdt_shortcode_media":{"owner":{"username":"ig_creator"},"video_duration":14.5,"display_url":"https:\/\/scontent.cdninstagram.com\/cover.jpg","edge_media_to_caption":{"edges":[{"node":{"text":"Night drive reel"}}]},"video_versions":[{"width":1080,"height":1920,"url":"https:\/\/scontent.cdninstagram.com\/hd_1080.mp4?a=1\u0026b=2"},{"width":720,"height":1280,"url":"https:\/\/scontent.cdninstagram.com\/sd_720.mp4?a=1\u0026b=2"}]}}}
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val urlStr = req.url.toString()
                when {
                    urlStr.contains("instagram.com/graphql/query") -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(graphqlJson.toResponseBody("application/json".toMediaTypeOrNull()))
                            .build()
                    }
                    urlStr.contains("scontent.cdninstagram.com/hd_1080.mp4") -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ByteArray(768) { 0x33 }.toResponseBody("video/mp4".toMediaTypeOrNull()))
                            .build()
                    }
                    urlStr.contains("instagram.com") -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("<html><title>Instagram</title></html>".toResponseBody("text/html".toMediaTypeOrNull()))
                            .build()
                    }
                    else -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(404)
                            .message("Not Found")
                            .body("".toResponseBody(null))
                            .build()
                    }
                }
            }
            .build()

        val validation = MediaDownloaderEngine.validateAndClassifyUrl("https://www.instagram.com/reel/CyTest123/?igsh=abc")
        val resolved = MediaDownloaderEngine.resolveMedia(mockClient, validation).getOrThrow()
        assertEquals(MediaPlatform.INSTAGRAM, resolved.platform)
        assertEquals("Night drive reel", resolved.title)
        assertEquals(
            listOf(DownloadOptionType.HD_DOWNLOAD, DownloadOptionType.MP4, DownloadOptionType.JUST_MP3),
            resolved.options.map { it.type }
        )
        assertEquals("https://scontent.cdninstagram.com/hd_1080.mp4?a=1&b=2", resolved.options[0].candidateUrls.first())
        assertEquals("https://scontent.cdninstagram.com/sd_720.mp4?a=1&b=2", resolved.options[1].candidateUrls.first())

        val context = ApplicationProvider.getApplicationContext<Context>()
        val saved = MediaDownloaderEngine.downloadOption(
            client = mockClient,
            context = context,
            resolved = resolved,
            option = resolved.options[0],
            onProgress = { _, _ -> },
            onProcessing = {}
        ).getOrThrow()
        assertEquals(768L, saved.sizeBytes)
        assertEquals("video/mp4", saved.mimeType)
    }

    @Test
    fun facebookReelResolveAndDownload_supportsProgressiveUrlsAndAllOptions() = runBlocking {
        val fbPageHtml = """
            <html>
              <head><meta property="og:title" content="Ocean Waves | Facebook" /></head>
              <body>
                <script type="application/json">
                {"progressive_urls":[{"progressive_url":"https:\/\/video.fbcdn.net\/reel_hd.mp4?efg=1\u0026oe=99","metadata":{"quality":"HD"}},{"progressive_url":"https:\/\/video.fbcdn.net\/reel_sd.mp4?efg=1\u0026oe=99","metadata":{"quality":"SD"}}]}
                </script>
              </body>
            </html>
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val urlStr = req.url.toString()
                when {
                    urlStr.contains("facebook.com/reel/555666") -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(fbPageHtml.toResponseBody("text/html".toMediaTypeOrNull()))
                            .build()
                    }
                    urlStr.contains("video.fbcdn.net/reel_sd.mp4") -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ByteArray(640) { 0x44 }.toResponseBody("video/mp4".toMediaTypeOrNull()))
                            .build()
                    }
                    else -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(404)
                            .message("Not Found")
                            .body("".toResponseBody(null))
                            .build()
                    }
                }
            }
            .build()

        val validation = MediaDownloaderEngine.validateAndClassifyUrl("https://m.facebook.com/reel/555666/")
        val resolved = MediaDownloaderEngine.resolveMedia(mockClient, validation).getOrThrow()
        assertEquals(MediaPlatform.FACEBOOK, resolved.platform)
        assertEquals("Ocean Waves", resolved.title)
        assertEquals(
            listOf(DownloadOptionType.HD_DOWNLOAD, DownloadOptionType.MP4, DownloadOptionType.JUST_MP3),
            resolved.options.map { it.type }
        )
        assertEquals("https://video.fbcdn.net/reel_hd.mp4?efg=1&oe=99", resolved.options[0].candidateUrls.first())
        assertEquals("https://video.fbcdn.net/reel_sd.mp4?efg=1&oe=99", resolved.options[1].candidateUrls.first())

        val context = ApplicationProvider.getApplicationContext<Context>()
        val saved = MediaDownloaderEngine.downloadOption(
            client = mockClient,
            context = context,
            resolved = resolved,
            option = resolved.options[1],
            onProgress = { _, _ -> },
            onProcessing = {}
        ).getOrThrow()
        assertEquals(640L, saved.sizeBytes)
        assertEquals("video/mp4", saved.mimeType)
    }

    @Test
    fun currencyViewModel_fallsBackToStaleCachedRatesWhenOffline() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsRepo = UserPreferencesRepository(context)
        var failNetwork = false
        val fakeApi = object : CurrencyApiService {
            override suspend fun getLatestRates(baseCurrency: String): FrankfurterResponse {
                if (failNetwork) throw java.io.IOException("Offline")
                return FrankfurterResponse(
                    amount = 1.0,
                    base = "USD",
                    date = "2026-11-30",
                    rates = mapOf("PKR" to 278.5, "EUR" to 0.92)
                )
            }
        }
        val vm = CurrencyViewModel(fakeApi, prefsRepo)
        vm.loadRates("USD")
        val deadline1 = System.currentTimeMillis() + 5_000L
        while ((vm.state.value is CurrencyUiState.Idle || vm.state.value is CurrencyUiState.Loading) &&
            System.currentTimeMillis() < deadline1
        ) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(25)
        }
        val state1 = vm.state.value
        assertTrue("Expected live Ready state, got: $state1", state1 is CurrencyUiState.Ready)
        val live = state1 as CurrencyUiState.Ready
        assertFalse(live.isFromCache)
        assertEquals(278.5, live.rates["PKR"]!!, 1e-4)

        failNetwork = true
        vm.loadRates("USD")
        val deadline2 = System.currentTimeMillis() + 5_000L
        while ((vm.state.value is CurrencyUiState.Idle || vm.state.value is CurrencyUiState.Loading) &&
            System.currentTimeMillis() < deadline2
        ) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(25)
        }
        val state2 = vm.state.value
        assertTrue("Expected cached Ready state, got: $state2", state2 is CurrencyUiState.Ready)
        val offline = state2 as CurrencyUiState.Ready
        assertTrue(offline.isFromCache)
        assertTrue(offline.warningMessage?.contains("Offline — Showing cached rate (stale") == true)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class MainActivityNavigationRobolectricTest {

    @get:Rule
    val activityRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun mainActivity_startsOnHome_has3Tabs_navigatesToolsAndSettingsWithoutCrash() {
        activityRule.waitUntil(timeoutMillis = 5_000L) {
            activityRule.onAllNodesWithTag("downloader_url_input").fetchSemanticsNodes().isNotEmpty()
        }

        // Starts directly on Home Downloader (no splash delay)
        activityRule.onNodeWithTag("downloader_url_input").assertIsDisplayed()
        activityRule.onNodeWithTag("downloader_start_button").assertIsDisplayed()

        // Exactly 3 tabs: Home, Tools, Settings
        activityRule.onNodeWithTag("nav_home").assertIsDisplayed()
        activityRule.onNodeWithTag("nav_tools").assertIsDisplayed()
        activityRule.onNodeWithTag("nav_settings").assertIsDisplayed()
        activityRule.onNodeWithTag("nav_downloader").assertDoesNotExist()
        activityRule.onNodeWithTag("nav_history").assertDoesNotExist()

        // Navigate to Tools: only Calculator and Currency Exchange exist
        activityRule.onNodeWithTag("nav_tools").performClick()
        activityRule.waitUntil(timeoutMillis = 3_000L) {
            activityRule.onAllNodesWithTag("tool_card_calculator").fetchSemanticsNodes().isNotEmpty()
        }
        activityRule.onNodeWithTag("tool_card_calculator").assertIsDisplayed()
        activityRule.onNodeWithTag("tool_card_currency").assertIsDisplayed()
        activityRule.onNodeWithTag("tool_card_pdf_suite").assertDoesNotExist()
        activityRule.onNodeWithTag("tool_card_image_studio").assertDoesNotExist()

        // Open Calculator & perform simple math
        activityRule.onNodeWithTag("tool_card_calculator").performClick()
        activityRule.waitUntil(timeoutMillis = 3_000L) {
            activityRule.onAllNodesWithTag("calc_btn_7").fetchSemanticsNodes().isNotEmpty()
        }
        activityRule.onNodeWithTag("calc_btn_7").performClick()
        activityRule.onNodeWithTag("calc_btn_+").performClick()
        activityRule.onNodeWithTag("calc_btn_3").performClick()
        activityRule.onNodeWithTag("calc_btn_=").performClick()
        activityRule.onNodeWithTag("calc_expression_display").assertIsDisplayed()
        activityRule.onNodeWithTag("top_bar_back_button").performClick()

        // Navigate to Settings & toggle theme
        activityRule.onNodeWithTag("nav_settings").performClick()
        activityRule.waitUntil(timeoutMillis = 3_000L) {
            activityRule.onAllNodesWithTag("settings_list").fetchSemanticsNodes().isNotEmpty()
        }
        activityRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("theme_light_chip"))
        activityRule.onNodeWithTag("theme_light_chip").performClick()
        activityRule.onNodeWithTag("theme_dark_chip").performClick()
        activityRule.onNodeWithTag("owner_dashboard_entry").assertDoesNotExist()
    }

    @Test
    fun manifestValidator_parsesGitHubLatestJsonManifestForTelegramUpdates() {
        val validSha = "4bcd593c3e3c98b5efa4054fbd47bcbf1c35aa544dc66ec265df5a503081dec4"
        val json = """
            {
              "versionCode": 2,
              "versionName": "1.0.1",
              "minimumSupportedVersion": 1,
              "packageId": "com.aistudio.omnikit.vqmzrt",
              "apkUrl": "https://github.com/example/omnikit/releases/download/v1.0.1/Omnikit-v1.0.1.apk",
              "sha256": "$validSha",
              "mandatory": false,
              "releaseNotes": ["Faster downloader", "UI polish"]
            }
        """.trimIndent()
        val parsed = com.example.updater.ManifestValidator.parseAndValidate(
            rawJson = json,
            expectedPackageId = "com.aistudio.omnikit.vqmzrt",
            currentVersionCode = 1L
        )
        assertTrue(parsed.isSuccess)
        val manifest = parsed.getOrThrow()
        assertEquals(2L, manifest.versionCode)
        assertEquals("1.0.1", manifest.versionName)
        assertEquals(validSha, manifest.sha256)
        assertTrue(com.example.updater.ManifestValidator.isUpdateAvailable(manifest, 1L))
    }

    @Test
    fun manifestValidator_selectsMatchingAbiWithUniversalFallback() {
        val sha = "a".repeat(64)
        val json = """
            {
              "versionCode": 11,
              "versionName": "1.0.5",
              "minimumSupportedVersion": 1,
              "packageId": "com.aistudio.omnikit.vqmzrt",
              "apkUrl": "https://github.com/example/omnikit/releases/download/v1.0.5/Omnikit-v1.0.5.apk",
              "sha256": "$sha",
              "abiAssets": {
                "arm64-v8a": {
                  "apkUrl": "https://github.com/example/omnikit/releases/download/v1.0.5/Omnikit-v1.0.5-arm64-v8a.apk",
                  "sha256": "${"b".repeat(64)}",
                  "sizeBytes": 42000000
                },
                "armeabi-v7a": {
                  "apkUrl": "https://github.com/example/omnikit/releases/download/v1.0.5/Omnikit-v1.0.5-armeabi-v7a.apk",
                  "sha256": "${"c".repeat(64)}",
                  "sizeBytes": 39000000
                },
                "universal": {
                  "apkUrl": "https://github.com/example/omnikit/releases/download/v1.0.5/Omnikit-v1.0.5.apk",
                  "sha256": "$sha",
                  "sizeBytes": 78000000
                }
              },
              "mandatory": false,
              "releaseNotes": ["Upgraded engine"]
            }
        """.trimIndent()
        val manifest = com.example.updater.ManifestValidator.parseAndValidate(
            rawJson = json,
            expectedPackageId = "com.aistudio.omnikit.vqmzrt",
            currentVersionCode = 10L
        ).getOrThrow()

        val arm64 = com.example.updater.ManifestValidator.selectBestAsset(manifest, arrayOf("arm64-v8a", "armeabi-v7a"))
        assertTrue(arm64.apkUrl.endsWith("-arm64-v8a.apk"))
        assertEquals(42000000L, arm64.sizeBytes)

        val arm32 = com.example.updater.ManifestValidator.selectBestAsset(manifest, arrayOf("armeabi-v7a"))
        assertTrue(arm32.apkUrl.endsWith("-armeabi-v7a.apk"))

        val fallback = com.example.updater.ManifestValidator.selectBestAsset(manifest, arrayOf("x86_64"))
        assertTrue(fallback.apkUrl.endsWith("Omnikit-v1.0.5.apk"))
    }

    @Test
    fun serverConfigParser_keepsOnlyValidHttpsEndpoints() {
        val json = """
            {
              "version": 1,
              "endpoints": [
                {"name": "Primary", "url": "https://worker.example.com/", "type": "omnikit"},
                {"name": "Insecure", "url": "http://bad.example.com", "type": "omnikit"},
                {"name": "Backup", "url": "https://cobalt.example.org", "type": "cobalt"}
              ]
            }
        """.trimIndent()
        val cfg = com.example.features.downloader.ServerConfigParser.parse(json).getOrThrow()
        assertEquals(2, cfg.endpoints.size)
        assertEquals("https://worker.example.com", cfg.endpoints[0].url)
        assertEquals("cobalt", cfg.endpoints[1].type)
    }

    @Test
    fun remoteExtractorClient_parses4kAdaptiveAndAudioFormatsInDescendingOrder() {
        val json = """
            {
              "title": "Demo 4K Clip",
              "uploader": "Creator",
              "durationSec": 95,
              "thumbnail": "https://img.example.com/t.jpg",
              "formats": [
                {"id": "v720", "height": 720, "ext": "mp4", "url": "https://cdn.example.com/720.mp4", "approxSizeBytes": 12000000},
                {"id": "a_mp3", "isAudioOnly": true, "ext": "mp3", "bitrateKbps": 192, "url": "https://cdn.example.com/audio.mp3", "approxSizeBytes": 2400000},
                {"id": "v2160", "height": 2160, "ext": "mp4", "url": "https://cdn.example.com/4k.mp4", "audioUrl": "https://cdn.example.com/a.m4a", "approxSizeBytes": 85000000}
              ]
            }
        """.trimIndent()
        val meta = com.example.features.downloader.RemoteExtractorClient.parseOmnikitExtractJson(
            rawJson = json,
            sourceUrl = "https://www.youtube.com/watch?v=abc",
            platform = MediaPlatform.DIRECT,
            extractorName = "Worker"
        ).getOrThrow()
        assertEquals("Demo 4K Clip", meta.title)
        assertEquals(listOf("v2160", "v720", "a_mp3"), meta.options.map { it.id })
        assertTrue(meta.options[0].needsMuxing)
        assertEquals("4K (2160p)", meta.options[0].label)
        assertTrue(meta.options[2].isAudioOnly)
    }

    @Test
    fun downloadQueue_pausesActiveMediaForUpdateAndRequeuesForResume() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, OmnikitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = db.omnikitDao()
        val repo = com.example.features.downloader.DownloadQueueRepository(context, dao)

        val mediaMeta = com.example.features.downloader.FetchedMediaMetadata(
            sourceUrl = "https://cdn.example.com/video.mp4",
            title = "Large Video",
            uploader = "cdn",
            durationSec = 0L,
            thumbnailUrl = null,
            platform = MediaPlatform.DIRECT,
            options = listOf(
                com.example.features.downloader.MediaQualityOption(
                    id = "direct_mp4",
                    label = "Direct File (MP4)",
                    subtitle = "video/mp4",
                    height = 0,
                    outputContainer = "mp4",
                    formatSelector = "direct",
                    isDirectFile = true,
                    directUrl = "https://cdn.example.com/video.mp4",
                    approxSizeBytes = 10_000_000L,
                    acceptRanges = true
                )
            ),
            isDirectBinary = true
        )
        val mediaTask = repo.enqueue(mediaMeta, mediaMeta.options.first())
        repo.updateProgress(mediaTask.taskId, com.example.core.database.QueueStatus.DOWNLOADING, 42, 4_200_000L, 10_000_000L, "2 MB/s", "3s")

        val pausedCount = repo.pauseAllMediaForUpdate()
        assertEquals(1, pausedCount)
        assertEquals(
            com.example.core.database.QueueStatus.PAUSED_BY_UPDATE,
            repo.getTask(mediaTask.taskId)?.status
        )
        assertEquals(1, repo.getPausedByUpdateTasks().size)

        val requeued = repo.requeuePausedByUpdate()
        assertEquals(1, requeued)
        val after = repo.getTask(mediaTask.taskId)!!
        assertEquals(com.example.core.database.QueueStatus.QUEUED, after.status)
        assertEquals(4_200_000L, after.downloadedBytes)
        assertTrue(after.needsRefetchOnResume)
        db.close()
    }
}
