package com.example

import com.example.data.models.ToolCatalog
import com.example.features.downloader.MediaDownloaderEngine
import com.example.features.downloader.providers.DownloadOptionType
import com.example.features.downloader.providers.FacebookMediaProvider
import com.example.features.downloader.providers.InstagramMediaProvider
import com.example.features.downloader.providers.MediaPlatform
import com.example.features.downloader.providers.TikTokMediaProvider
import com.example.features.utilities.CalculatorEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun calculator_evaluatesArithmeticPercentagesAndDivisionByZero() {
        assertEquals(14.0, CalculatorEngine.evaluate("2 + 3 * 4").getOrThrow(), 1e-6)
        assertEquals(20.0, CalculatorEngine.evaluate("(2 + 3) × 4").getOrThrow(), 1e-6)
        assertEquals(0.5, CalculatorEngine.evaluate("50%").getOrThrow(), 1e-6)
        assertEquals(30.0, CalculatorEngine.evaluate("200 * 15%").getOrThrow(), 1e-6)
        assertEquals(2.75, CalculatorEngine.evaluate("5.5 ÷ 2").getOrThrow(), 1e-6)
        assertTrue(CalculatorEngine.evaluate("10 / 0").isFailure)
        assertTrue(CalculatorEngine.evaluate("   ").isFailure)
    }

    @Test
    fun toolCatalog_containsOnlyCalculatorAndCurrencyExchange() {
        assertEquals(2, ToolCatalog.allTools.size)
        assertEquals(listOf("calculator", "currency"), ToolCatalog.allTools.map { it.id })
    }

    @Test
    fun downloaderUrlValidator_enforcesHttpsAndClassifiesSocialPlatforms() {
        val shareText = "Watch this! https://vt.tiktok.com/ZSNxYz123/ #video"
        val tiktok = MediaDownloaderEngine.validateAndClassifyUrl(shareText)
        assertTrue(tiktok.isValid)
        assertEquals("https://vt.tiktok.com/ZSNxYz123/", tiktok.normalizedUrl)
        assertEquals(MediaPlatform.TIKTOK, tiktok.platform)

        val fb = MediaDownloaderEngine.validateAndClassifyUrl("https://fb.watch/abc123/")
        assertTrue(fb.isValid)
        assertEquals(MediaPlatform.FACEBOOK, fb.platform)

        val ig = MediaDownloaderEngine.validateAndClassifyUrl("https://www.instagram.com/reel/XYZ/")
        assertTrue(ig.isValid)
        assertEquals(MediaPlatform.INSTAGRAM, ig.platform)

        val directHttps = MediaDownloaderEngine.validateAndClassifyUrl("https://cdn.example.com/clip.mp4")
        assertTrue(directHttps.isValid)
        assertEquals(MediaPlatform.DIRECT, directHttps.platform)

        val directHttpRejected = MediaDownloaderEngine.validateAndClassifyUrl("http://cdn.example.com/clip.mp4")
        assertFalse(directHttpRejected.isValid)

        val ftpRejected = MediaDownloaderEngine.validateAndClassifyUrl("ftp://example.com/file.mp4")
        assertFalse(ftpRejected.isValid)

        assertFalse(MediaDownloaderEngine.validateAndClassifyUrl("   ").isValid)
    }

    @Test
    fun tikTokProvider_alwaysExposesHdMp4AndMp3WithDirectAudioAndFallback() {
        val parsed = TikTokMediaProvider.ParsedTikTokMedia(
            title = "Mountain Sunrise",
            coverUrl = "https://img.example.com/cover.jpg",
            authorHandle = "alpine_shots",
            durationMs = 24_000L,
            hdVideoUrl = "https://cdn.example.com/hd.mp4",
            fullQualityUrl = "https://cdn.example.com/play.mp4",
            standardMp4Urls = listOf("https://cdn.example.com/wm.mp4"),
            directAudioUrl = "https://cdn.example.com/audio.mp3",
            hdSizeBytes = 4_096_000L,
            standardSizeBytes = 2_048_000L
        )

        val options = TikTokMediaProvider.buildOptionsFromMedia(parsed)
        assertEquals(
            listOf(DownloadOptionType.HD_DOWNLOAD, DownloadOptionType.MP4, DownloadOptionType.JUST_MP3),
            options.map { it.type }
        )
        assertEquals("https://cdn.example.com/hd.mp4", options[0].candidateUrls.first())
        assertEquals("https://cdn.example.com/play.mp4", options[1].candidateUrls.first())
        val mp3Option = options[2]
        assertFalse(mp3Option.requiresAudioExtraction)
        assertEquals("audio/mpeg", mp3Option.mimeType)
        assertEquals(listOf("https://cdn.example.com/audio.mp3"), mp3Option.candidateUrls)
        assertTrue(mp3Option.fallbackExtractionUrls.contains("https://cdn.example.com/hd.mp4"))

        // Even when only a single MP4 stream is exposed, HD, MP4, and Just MP3 remain available
        val singleStream = TikTokMediaProvider.ParsedTikTokMedia(
            title = "Single",
            fullQualityUrl = "https://cdn.example.com/same.mp4"
        )
        val singleOptions = TikTokMediaProvider.buildOptionsFromMedia(singleStream)
        assertEquals(
            listOf(DownloadOptionType.HD_DOWNLOAD, DownloadOptionType.MP4, DownloadOptionType.JUST_MP3),
            singleOptions.map { it.type }
        )
    }

    @Test
    fun facebookAndInstagramProviders_parsePublicStreamsAndRejectPrivatePosts() {
        val fbHtml = """
            <html>
              <head>
                <meta property="og:title" content="City Rain | Facebook" />
                <meta property="og:image" content="https://scontent.example.com/thumb.jpg" />
              </head>
              <body>
                <script>{"browser_native_hd_url":"https:\/\/video.fbcdn.net\/hd.mp4?_nc_cat=1\u0026oe=123","browser_native_sd_url":"https:\/\/video.fbcdn.net\/sd.mp4?_nc_cat=1\u0026oe=456","playable_duration_in_ms":19000}</script>
              </body>
            </html>
        """.trimIndent()

        val fbResolved = FacebookMediaProvider.parseFacebookHtml(fbHtml, "https://www.facebook.com/reel/1")
        assertNotNull(fbResolved)
        fbResolved!!
        assertEquals("City Rain", fbResolved.title)
        assertEquals(19_000L, fbResolved.durationMs)
        assertEquals(
            listOf(DownloadOptionType.HD_DOWNLOAD, DownloadOptionType.MP4, DownloadOptionType.JUST_MP3),
            fbResolved.options.map { it.type }
        )
        assertEquals("https://video.fbcdn.net/hd.mp4?_nc_cat=1&oe=123", fbResolved.options[0].candidateUrls.first())
        assertEquals("https://video.fbcdn.net/sd.mp4?_nc_cat=1&oe=456", fbResolved.options[1].candidateUrls.first())

        val igHtml = """
            <html><head>
              <meta property="og:title" content="Reel Clip" />
              <meta property="og:video:secure_url" content="https://scontent.cdninstagram.com/reel.mp4?a=1&amp;b=2" />
            </head></html>
        """.trimIndent()
        val igResolved = InstagramMediaProvider.parseInstagramHtml(igHtml, "https://www.instagram.com/reel/abc/")
        assertNotNull(igResolved)
        assertEquals("Reel Clip", igResolved!!.title)
        assertEquals(
            listOf(DownloadOptionType.HD_DOWNLOAD, DownloadOptionType.MP4, DownloadOptionType.JUST_MP3),
            igResolved.options.map { it.type }
        )
        assertEquals("https://scontent.cdninstagram.com/reel.mp4?a=1&b=2", igResolved.options[0].candidateUrls.first())

        // Private / login wall HTML without video URLs returns null honestly
        assertNull(FacebookMediaProvider.parseFacebookHtml("<html><title>Log into Facebook</title></html>", "https://fb.watch/x"))
        assertNull(InstagramMediaProvider.parseInstagramHtml("<html><title>Login • Instagram</title></html>", "https://instagram.com/p/x"))
    }

    @Test
    fun mediaDownloader_generatesUniqueFilenamesOnCollision() {
        val existing = setOf("TikTok_clip.mp4", "TikTok_clip (1).mp4")
        val next = MediaDownloaderEngine.generateUniqueFileName("TikTok_clip.mp4") { it in existing }
        assertEquals("TikTok_clip (2).mp4", next)
    }

    @Test
    fun manifestValidator_validatesFirestoreReleaseFieldsAndRejectsDowngrades() {
        val validSha = "0123456789abcdef".repeat(4)
        val ok = com.example.updater.ManifestValidator.fromReleaseFields(
            versionCode = 2L,
            versionName = "1.0.1",
            minimumSupportedVersion = 1L,
            packageId = "com.aistudio.omnikit.vqmzrt",
            apkUrl = "https://releases.example.com/Omnikit-v1.0.1.apk",
            sha256 = validSha,
            mandatory = true,
            releaseNotesRaw = "Faster Reels\nUI polish",
            expectedPackageId = "com.aistudio.omnikit.vqmzrt",
            currentVersionCode = 1L
        )
        assertTrue(ok.isSuccess)
        val manifest = ok.getOrThrow()
        assertEquals(listOf("Faster Reels", "UI polish"), manifest.releaseNotes)
        assertTrue(com.example.updater.ManifestValidator.isUpdateAvailable(manifest, 1L))

        val badHttp = com.example.updater.ManifestValidator.fromReleaseFields(
            versionCode = 2L,
            versionName = "1.0.1",
            minimumSupportedVersion = 1L,
            packageId = "com.aistudio.omnikit.vqmzrt",
            apkUrl = "http://releases.example.com/Omnikit-v1.0.1.apk",
            sha256 = validSha,
            mandatory = false,
            releaseNotesRaw = "",
            expectedPackageId = "com.aistudio.omnikit.vqmzrt",
            currentVersionCode = 1L
        )
        assertTrue(badHttp.isFailure)

        val downgrade = com.example.updater.ManifestValidator.fromReleaseFields(
            versionCode = 1L,
            versionName = "1.0.0",
            minimumSupportedVersion = 1L,
            packageId = "com.aistudio.omnikit.vqmzrt",
            apkUrl = "https://releases.example.com/Omnikit-v1.0.0.apk",
            sha256 = validSha,
            mandatory = false,
            releaseNotesRaw = "",
            expectedPackageId = "com.aistudio.omnikit.vqmzrt",
            currentVersionCode = 2L
        )
        assertTrue(downgrade.isFailure)
    }

    @Test
    fun ytDlpEngine_buildsOnlyAvailableResolutionsAndMergesBestAudio() {
        val formats = listOf(
            com.example.features.downloader.ParsedFormatInfo(
                formatId = "137", ext = "mp4", vcodec = "avc1.640028", acodec = "none",
                width = 1920, height = 1080, fps = 60, fileSizeBytes = 25_000_000L, abrKbps = 0, tbrKbps = 3200
            ),
            com.example.features.downloader.ParsedFormatInfo(
                formatId = "22", ext = "mp4", vcodec = "avc1.64001F", acodec = "mp4a.40.2",
                width = 1280, height = 720, fps = 30, fileSizeBytes = 12_000_000L, abrKbps = 128, tbrKbps = 1600
            ),
            com.example.features.downloader.ParsedFormatInfo(
                formatId = "140", ext = "m4a", vcodec = "none", acodec = "mp4a.40.2",
                width = 0, height = 0, fps = 0, fileSizeBytes = 2_000_000L, abrKbps = 128, tbrKbps = 128
            )
        )
        val options = com.example.features.downloader.YtDlpEngine.buildQualityOptions(formats, 60_000L)
        val videoIds = options.filter { !it.isAudioOnly }.map { it.id }
        assertEquals(listOf("video_1080", "video_720"), videoIds)
        assertFalse(videoIds.contains("video_2160"))
        assertFalse(videoIds.contains("video_1440"))
        assertEquals(
            "bestvideo[height<=1080]+bestaudio/best[height<=1080]/best",
            options.first { it.id == "video_1080" }.formatSelector
        )
        val audioIds = options.filter { it.isAudioOnly }.map { it.id }
        assertTrue(audioIds.containsAll(listOf("audio_mp3_320", "audio_mp3_192", "audio_mp3_128", "audio_orig_m4a")))
    }

    @Test
    fun ytDlpEngine_parsesProgressWithoutNegativePercentGlitches() {
        val indeterminate = com.example.features.downloader.YtDlpEngine.parseProgressLine(-1f, 0L, "[download] Destination: out.mp4")
        assertEquals(-1, indeterminate.percent)
        assertFalse(indeterminate.isMerging)

        val live = com.example.features.downloader.YtDlpEngine.parseProgressLine(
            42.7f, 18L, "[download]  42.7% of   50.00MiB at    3.42MiB/s ETA 00:18"
        )
        assertEquals(42, live.percent)
        assertEquals("3.42MiB/s", live.speedText)
        assertEquals("00:18", live.etaText)
        assertFalse(live.isMerging)

        val merging = com.example.features.downloader.YtDlpEngine.parseProgressLine(
            -1f, 0L, "[Merger] Merging formats into \"video.mp4\""
        )
        assertTrue(merging.isMerging)
        assertEquals(99, merging.percent)
    }
}
