package com.example.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.core.security.OperationType
import com.example.core.security.SecurityUtils
import com.example.core.security.handleFirestoreError
import com.example.core.utils.FormatUtils
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

data class AbiReleaseAsset(
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long = -1L
)

data class UpdateManifest(
    val versionCode: Long,
    val versionName: String,
    val minimumSupportedVersion: Long,
    val packageId: String?,
    val apkUrl: String,
    val sha256: String,
    val signature: String?,
    val mandatory: Boolean,
    val releaseNotes: List<String>,
    val abiAssets: Map<String, AbiReleaseAsset> = emptyMap()
)

sealed interface UpdateCheckResult {
    data object UpToDate : UpdateCheckResult
    data class UpdateAvailable(val manifest: UpdateManifest) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface UpdateDownloadProgress {
    data class Downloading(val bytesDownloaded: Long, val totalBytes: Long) : UpdateDownloadProgress
    data class ReadyToInstall(val apkFile: File, val needsUnknownSourcePermission: Boolean) : UpdateDownloadProgress
    data object Cancelled : UpdateDownloadProgress
    data class Error(val message: String) : UpdateDownloadProgress
}

object ManifestValidator {
    fun parseAndValidate(
        rawJson: String,
        expectedPackageId: String,
        currentVersionCode: Long,
        pinnedPublicKeyPem: String? = null
    ): Result<UpdateManifest> {
        return try {
            val json = JSONObject(rawJson)
            val versionCode = json.optLong("versionCode", -1L)
            val versionName = json.optString("versionName", "").trim()
            val minSupported = json.optLong("minimumSupportedVersion", 1L)
            val packageId = json.optString("packageId", "").trim().takeIf { it.isNotEmpty() }
            val apkUrl = json.optString("apkUrl", "").trim()
            val sha256 = json.optString("sha256", "").trim().lowercase()
            val signature = json.optString("signature", "").trim().takeIf { it.isNotEmpty() }
            val mandatory = json.optBoolean("mandatory", false)
            val notesArr = json.optJSONArray("releaseNotes")
            val notes = buildList {
                if (notesArr != null) {
                    for (i in 0 until notesArr.length()) {
                        val line = notesArr.optString(i).trim()
                        if (line.isNotEmpty()) add(line)
                    }
                }
            }

            if (versionCode <= 0L || versionName.isEmpty()) {
                return Result.failure(IllegalArgumentException("Invalid manifest: missing versionCode or versionName."))
            }
            if (packageId != null && packageId != expectedPackageId) {
                return Result.failure(SecurityException("Unsupported package ID in manifest ($packageId)."))
            }
            val safeUrl = SecurityUtils.sanitizeHttpsUrl(apkUrl)
                ?: return Result.failure(SecurityException("Update APK URL must use HTTPS."))
            if (!SecurityUtils.isValidSha256Hex(sha256)) {
                return Result.failure(IllegalArgumentException("Invalid SHA-256 checksum format in manifest."))
            }
            if (versionCode < currentVersionCode) {
                return Result.failure(SecurityException("Downgrade rejected (remote $versionCode < installed $currentVersionCode)."))
            }
            if (!pinnedPublicKeyPem.isNullOrBlank()) {
                val sig = signature
                    ?: return Result.failure(SecurityException("Missing manifest cryptographic signature."))
                val canonical = "$versionCode|$versionName|${packageId ?: expectedPackageId}|$safeUrl|$sha256".toByteArray()
                if (!SecurityUtils.verifyRsaSha256Signature(canonical, sig, pinnedPublicKeyPem)) {
                    return Result.failure(SecurityException("Invalid manifest signature."))
                }
            }

            val abiAssets = buildMap {
                val abiObj = json.optJSONObject("abiAssets")
                if (abiObj != null) {
                    val keys = abiObj.keys()
                    while (keys.hasNext()) {
                        val abi = keys.next().trim()
                        val entry = abiObj.optJSONObject(abi) ?: continue
                        val entryUrl = SecurityUtils.sanitizeHttpsUrl(entry.optString("apkUrl", "").trim()) ?: continue
                        val entrySha = entry.optString("sha256", "").trim().lowercase()
                        if (!SecurityUtils.isValidSha256Hex(entrySha)) continue
                        val entrySize = entry.optLong("sizeBytes", -1L)
                        put(abi, AbiReleaseAsset(apkUrl = entryUrl, sha256 = entrySha, sizeBytes = entrySize))
                    }
                }
            }

            Result.success(
                UpdateManifest(
                    versionCode = versionCode,
                    versionName = versionName,
                    minimumSupportedVersion = minSupported,
                    packageId = packageId,
                    apkUrl = safeUrl,
                    sha256 = sha256,
                    signature = signature,
                    mandatory = mandatory,
                    releaseNotes = notes,
                    abiAssets = abiAssets
                )
            )
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Invalid manifest JSON: ${e.message}"))
        }
    }

    fun fromFirestoreSnapshot(
        snapshot: DocumentSnapshot,
        expectedPackageId: String,
        currentVersionCode: Long
    ): Result<UpdateManifest> {
        return fromReleaseFields(
            versionCode = (snapshot.get("versionCode") as? Number)?.toLong() ?: -1L,
            versionName = snapshot.getString("versionName").orEmpty(),
            minimumSupportedVersion = (snapshot.get("minimumSupportedVersion") as? Number)?.toLong() ?: 1L,
            packageId = snapshot.getString("packageId"),
            apkUrl = snapshot.getString("apkUrl").orEmpty(),
            sha256 = snapshot.getString("sha256").orEmpty(),
            mandatory = snapshot.getBoolean("mandatory") ?: false,
            releaseNotesRaw = snapshot.getString("releaseNotes").orEmpty(),
            expectedPackageId = expectedPackageId,
            currentVersionCode = currentVersionCode
        )
    }

    fun fromReleaseFields(
        versionCode: Long,
        versionName: String,
        minimumSupportedVersion: Long,
        packageId: String?,
        apkUrl: String,
        sha256: String,
        mandatory: Boolean,
        releaseNotesRaw: String,
        expectedPackageId: String,
        currentVersionCode: Long
    ): Result<UpdateManifest> {
        return try {
            val cleanName = versionName.trim()
            val cleanPkg = packageId?.trim()?.takeIf { it.isNotEmpty() }
            val cleanSha = sha256.trim().lowercase()
            val notes = releaseNotesRaw.lines().map { it.trim() }.filter { it.isNotEmpty() }

            if (versionCode <= 0L || cleanName.isEmpty()) {
                return Result.failure(IllegalArgumentException("Published release is missing version info."))
            }
            if (cleanPkg != expectedPackageId) {
                return Result.failure(SecurityException("Unsupported package ID ($cleanPkg)."))
            }
            val safeUrl = SecurityUtils.sanitizeHttpsUrl(apkUrl)
                ?: return Result.failure(SecurityException("Release APK URL must use HTTPS."))
            if (!SecurityUtils.isValidSha256Hex(cleanSha)) {
                return Result.failure(IllegalArgumentException("Invalid release SHA-256 checksum."))
            }
            if (versionCode < currentVersionCode) {
                return Result.failure(SecurityException("Downgrade rejected (remote $versionCode < installed $currentVersionCode)."))
            }

            Result.success(
                UpdateManifest(
                    versionCode = versionCode,
                    versionName = cleanName,
                    minimumSupportedVersion = minimumSupportedVersion,
                    packageId = cleanPkg,
                    apkUrl = safeUrl,
                    sha256 = cleanSha,
                    signature = null,
                    mandatory = mandatory,
                    releaseNotes = notes
                )
            )
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Invalid release metadata: ${e.message}"))
        }
    }

    fun isUpdateAvailable(manifest: UpdateManifest, currentVersionCode: Long): Boolean {
        return manifest.versionCode > currentVersionCode
    }

    fun selectBestAsset(
        manifest: UpdateManifest,
        supportedAbis: Array<String>
    ): AbiReleaseAsset {
        for (abi in supportedAbis) {
            manifest.abiAssets[abi]?.let { return it }
        }
        manifest.abiAssets["universal"]?.let { return it }
        return AbiReleaseAsset(
            apkUrl = manifest.apkUrl,
            sha256 = manifest.sha256,
            sizeBytes = -1L
        )
    }
}

class ApkUpdateManager(
    private val context: Context,
    private val okHttpClient: OkHttpClient
) {
    fun observeLatestRelease(firestore: FirebaseFirestore): Flow<UpdateManifest?> = callbackFlow {
        val docRef = firestore.collection("app_releases").document("latest")
        val registration = docRef.addSnapshotListener { snapshot, error ->
            if (error != null) {
                handleFirestoreError(error, OperationType.GET, "app_releases/latest")
                close(error)
                return@addSnapshotListener
            }
            if (snapshot == null || !snapshot.exists()) {
                trySend(null)
                return@addSnapshotListener
            }
            val parsed = ManifestValidator.fromFirestoreSnapshot(
                snapshot = snapshot,
                expectedPackageId = context.packageName,
                currentVersionCode = BuildConfig.VERSION_CODE.toLong()
            )
            val manifest = parsed.getOrNull()?.takeIf {
                ManifestValidator.isUpdateAvailable(it, BuildConfig.VERSION_CODE.toLong())
            }
            trySend(manifest)
        }
        awaitClose { registration.remove() }
    }

    suspend fun checkForUpdateFromFirestore(firestore: FirebaseFirestore): UpdateCheckResult {
        return try {
            val snapshot = firestore.collection("app_releases")
                .document("latest")
                .get()
                .await()
            if (!snapshot.exists()) {
                return UpdateCheckResult.UpToDate
            }
            val parsed = ManifestValidator.fromFirestoreSnapshot(
                snapshot = snapshot,
                expectedPackageId = context.packageName,
                currentVersionCode = BuildConfig.VERSION_CODE.toLong()
            )
            parsed.fold(
                onSuccess = { manifest ->
                    if (ManifestValidator.isUpdateAvailable(manifest, BuildConfig.VERSION_CODE.toLong())) {
                        UpdateCheckResult.UpdateAvailable(manifest)
                    } else {
                        UpdateCheckResult.UpToDate
                    }
                },
                onFailure = { err ->
                    if (err is SecurityException && err.message?.contains("Downgrade") == true) {
                        UpdateCheckResult.UpToDate
                    } else {
                        UpdateCheckResult.Error(err.message ?: "Release validation failed.")
                    }
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "app_releases/latest")
            UpdateCheckResult.Error("Unable to check updates: ${e.localizedMessage ?: "Connection failed"}")
        }
    }

    private fun isNetworkConnected(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun formatNetworkFailure(url: String, error: Exception, prefix: String): String {
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty().ifBlank { "server" }
        return when (error) {
            is UnknownHostException -> {
                if (!isNetworkConnected()) {
                    "No internet connection. Turn on Wi-Fi or Mobile Data and allow network access for Omnikit."
                } else {
                    "Cannot resolve host \"$host\". Check your internet connection, disable Private DNS/VPN, or allow data access for Omnikit."
                }
            }
            is SocketTimeoutException -> {
                "Connection to \"$host\" timed out. Check your internet speed and try again."
            }
            is SSLHandshakeException -> {
                "Secure HTTPS connection to \"$host\" failed. Verify your phone date & time and network."
            }
            else -> "$prefix: ${error.localizedMessage ?: "Connection failed"}"
        }
    }

    suspend fun checkForUpdate(
        manifestUrl: String,
        pinnedPublicKeyPem: String? = null
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val safeUrl = SecurityUtils.sanitizeHttpsUrl(manifestUrl)
            ?: return@withContext UpdateCheckResult.Error(
                "No update channel is configured for this release build yet."
            )

        try {
            val request = Request.Builder()
                .url(safeUrl)
                .header("User-Agent", "Omnikit/${BuildConfig.VERSION_NAME}")
                .header("Accept", "application/json")
                .get()
                .build()
            okHttpClient.newCall(request).execute().use { response ->
                if (response.code == 401 || response.code == 403 || response.code == 404) {
                    return@withContext UpdateCheckResult.Error(
                        "Update release not accessible (HTTP ${response.code}). If your GitHub repo is Private, publish releases to a Public repository so updates can be fetched without login."
                    )
                }
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Error(
                        "Update server returned HTTP ${response.code}."
                    )
                }
                val body = response.body?.string().orEmpty()
                val parsed = ManifestValidator.parseAndValidate(
                    rawJson = body,
                    expectedPackageId = context.packageName,
                    currentVersionCode = BuildConfig.VERSION_CODE.toLong(),
                    pinnedPublicKeyPem = pinnedPublicKeyPem
                )
                parsed.fold(
                    onSuccess = { manifest ->
                        if (ManifestValidator.isUpdateAvailable(manifest, BuildConfig.VERSION_CODE.toLong())) {
                            UpdateCheckResult.UpdateAvailable(manifest)
                        } else {
                            UpdateCheckResult.UpToDate
                        }
                    },
                    onFailure = { err ->
                        UpdateCheckResult.Error(err.message ?: "Manifest validation failed.")
                    }
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            UpdateCheckResult.Error(
                formatNetworkFailure(safeUrl, e, "Network error while checking updates")
            )
        }
    }

    suspend fun downloadAndVerifyApk(
        manifest: UpdateManifest,
        onProgress: (UpdateDownloadProgress) -> Unit
    ): UpdateDownloadProgress = withContext(Dispatchers.IO) {
        val selectedAsset = ManifestValidator.selectBestAsset(manifest, Build.SUPPORTED_ABIS)
        val updatesDir = File(context.filesDir, "updates").apply { mkdirs() }
        // Clean previous partial APKs
        updatesDir.listFiles()?.forEach { it.delete() }
        val targetFile = File(updatesDir, "Omnikit-v${manifest.versionName}.apk")

        try {
            val request = Request.Builder()
                .url(selectedAsset.apkUrl)
                .header("User-Agent", "Omnikit/${BuildConfig.VERSION_NAME}")
                .get()
                .build()
            okHttpClient.newCall(request).execute().use { response ->
                if (response.code == 410 || response.code == 404 || response.code == 403) {
                    return@withContext UpdateDownloadProgress.Error("Download link expired or unavailable (HTTP ${response.code}).")
                }
                if (!response.isSuccessful) {
                    return@withContext UpdateDownloadProgress.Error("APK download failed (HTTP ${response.code}).")
                }
                val body = response.body
                    ?: return@withContext UpdateDownloadProgress.Error("Empty APK download response.")

                val totalBytes = body.contentLength().takeIf { it > 0L } ?: selectedAsset.sizeBytes
                val freeBytes = FormatUtils.availableBytes(updatesDir)
                if (totalBytes > 0 && freeBytes < totalBytes + 16L * 1024L * 1024L) {
                    return@withContext UpdateDownloadProgress.Error(
                        "Insufficient storage space. Free at least ${FormatUtils.formatFileSize(totalBytes)} and retry."
                    )
                }

                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var downloaded = 0L
                        var read = input.read(buffer)
                        while (read != -1) {
                            currentCoroutineContext().ensureActive()
                            output.write(buffer, 0, read)
                            downloaded += read
                            onProgress(UpdateDownloadProgress.Downloading(downloaded, totalBytes))
                            read = input.read(buffer)
                        }
                        output.flush()
                    }
                }
            }

            if (selectedAsset.sizeBytes > 0L && targetFile.length() != selectedAsset.sizeBytes) {
                targetFile.delete()
                return@withContext UpdateDownloadProgress.Error(
                    "Downloaded APK size mismatch. File discarded for your security."
                )
            }

            // 1. Verify SHA-256 checksum
            val actualHash = SecurityUtils.sha256Hex(targetFile)
            if (!actualHash.equals(selectedAsset.sha256, ignoreCase = true)) {
                targetFile.delete()
                return@withContext UpdateDownloadProgress.Error(
                    "APK checksum verification failed. File discarded for your security."
                )
            }

            // 2. Verify APK package ID, version, and signing certificate match
            val verificationError = verifyDownloadedArchive(targetFile, manifest.versionCode)
            if (verificationError != null) {
                targetFile.delete()
                return@withContext UpdateDownloadProgress.Error(verificationError)
            }

            val canInstall = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.packageManager.canRequestPackageInstalls()
            } else {
                true
            }

            UpdateDownloadProgress.ReadyToInstall(
                apkFile = targetFile,
                needsUnknownSourcePermission = !canInstall
            )
        } catch (e: CancellationException) {
            targetFile.delete()
            UpdateDownloadProgress.Cancelled
        } catch (e: Exception) {
            targetFile.delete()
            UpdateDownloadProgress.Error(
                formatNetworkFailure(selectedAsset.apkUrl, e, "Update download interrupted")
            )
        }
    }

    suspend fun verifyReadyApkFile(
        apkFile: File,
        expectedSha256: String,
        expectedSizeBytes: Long,
        expectedMinVersionCode: Long
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!apkFile.exists() || apkFile.length() == 0L) {
            return@withContext Result.failure(IllegalStateException("Downloaded APK file is missing or empty."))
        }
        if (expectedSizeBytes > 0L && apkFile.length() != expectedSizeBytes) {
            apkFile.delete()
            return@withContext Result.failure(
                SecurityException("Downloaded APK size mismatch. File discarded for your security.")
            )
        }
        val actualHash = SecurityUtils.sha256Hex(apkFile)
        if (!actualHash.equals(expectedSha256, ignoreCase = true)) {
            apkFile.delete()
            return@withContext Result.failure(
                SecurityException("APK checksum verification failed. File discarded for your security.")
            )
        }
        val verificationError = verifyDownloadedArchive(apkFile, expectedMinVersionCode)
        if (verificationError != null) {
            apkFile.delete()
            return@withContext Result.failure(SecurityException(verificationError))
        }
        Result.success(apkFile)
    }

    @Suppress("DEPRECATION")
    private fun verifyDownloadedArchive(apkFile: File, expectedMinVersionCode: Long): String? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archiveInfo: PackageInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            ?: return "Unsupported or corrupted APK package."

        if (archiveInfo.packageName != context.packageName) {
            return "Package ID mismatch (${archiveInfo.packageName}). Installation blocked."
        }

        val archiveVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode
        } else {
            archiveInfo.versionCode.toLong()
        }
        if (archiveVersion < expectedMinVersionCode || archiveVersion <= BuildConfig.VERSION_CODE.toLong()) {
            return "APK downgrade or version mismatch blocked."
        }

        // Verify signing certificate matches installed APK
        val installedInfo = pm.getPackageInfo(context.packageName, flags)
        val installedHashes = extractSignatureHashes(installedInfo)
        val archiveHashes = extractSignatureHashes(archiveInfo)
        if (installedHashes.isNotEmpty() && archiveHashes.isNotEmpty() && installedHashes.intersect(archiveHashes).isEmpty()) {
            return "APK signing certificate does not match Omnikit's release key. Installation blocked."
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun extractSignatureHashes(info: PackageInfo): Set<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            val sigs = if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
            sigs?.map { SecurityUtils.sha256Hex(it.toByteArray()) }?.toSet() ?: emptySet()
        } else {
            info.signatures?.map { SecurityUtils.sha256Hex(it.toByteArray()) }?.toSet() ?: emptySet()
        }
    }

    fun launchSystemPackageInstaller(apkFile: File): Result<Unit> {
        return try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildUnknownSourcesSettingsIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
