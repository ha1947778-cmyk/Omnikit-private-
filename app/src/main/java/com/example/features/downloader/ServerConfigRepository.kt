package com.example.features.downloader

import android.content.Context
import com.example.core.preferences.UserPreferencesRepository
import com.example.core.security.SecurityUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class ExtractorEndpoint(
    val name: String,
    val url: String,
    val type: String = "omnikit" // "omnikit" | "cobalt"
)

data class ServerConfig(
    val version: Int = 1,
    val updatedAt: String = "",
    val endpoints: List<ExtractorEndpoint> = emptyList()
)

object ServerConfigParser {
    fun parse(rawJson: String): Result<ServerConfig> = runCatching {
        val root = JSONObject(rawJson)
        val version = root.optInt("version", 1)
        val updatedAt = root.optString("updatedAt", "").trim()
        val arr: JSONArray? = root.optJSONArray("endpoints")
        val endpoints = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val rawUrl = item.optString("url", "").trim().trimEnd('/')
                    val safeUrl = SecurityUtils.sanitizeHttpsUrl(rawUrl) ?: continue
                    val name = item.optString("name", "").trim().ifBlank { "Endpoint ${i + 1}" }
                    val type = item.optString("type", "omnikit").trim().lowercase()
                    add(ExtractorEndpoint(name = name, url = safeUrl, type = type))
                }
            }
        }
        ServerConfig(version = version, updatedAt = updatedAt, endpoints = endpoints)
    }
}

class ServerConfigRepository(
    private val context: Context,
    private val fastClient: OkHttpClient,
    private val preferencesRepository: UserPreferencesRepository
) {
    /**
     * Returns ordered extractor endpoints:
     * 1. User's custom server URL (if configured in Settings)
     * 2. Cached/remote server_config.json endpoints
     * 3. Bundled assets/server_config.json fallback
     */
    suspend fun getOrderedEndpoints(): List<ExtractorEndpoint> = withContext(Dispatchers.IO) {
        val prefs = preferencesRepository.preferencesFlow.first()
        val result = mutableListOf<ExtractorEndpoint>()
        val seen = mutableSetOf<String>()

        fun addIfValid(endpoint: ExtractorEndpoint) {
            val normalized = endpoint.url.trimEnd('/').lowercase()
            if (normalized.startsWith("https://") && seen.add(normalized)) {
                result.add(endpoint.copy(url = endpoint.url.trimEnd('/')))
            }
        }

        // 1. Custom URL always wins first
        SecurityUtils.sanitizeHttpsUrl(prefs.customExtractorServerUrl)?.let { custom ->
            addIfValid(ExtractorEndpoint(name = "Custom Server", url = custom, type = "omnikit"))
        }

        // 2. Cached remote server_config.json
        if (prefs.cachedServerConfigJson.isNotBlank()) {
            ServerConfigParser.parse(prefs.cachedServerConfigJson).getOrNull()?.endpoints?.forEach(::addIfValid)
        }

        // 3. Bundled assets/server_config.json fallback
        loadBundledConfig()?.endpoints?.forEach(::addIfValid)

        result
    }

    /**
     * Refreshes the lightweight public server_config.json and caches it locally in DataStore.
     */
    suspend fun refreshRemoteConfig(overrideConfigUrl: String? = null): Result<ServerConfig> =
        withContext(Dispatchers.IO) {
            val prefs = preferencesRepository.preferencesFlow.first()
            val candidateUrl = (overrideConfigUrl ?: prefs.serverConfigUrl)
                .ifBlank { DEFAULT_CONFIG_URL }
            val safeUrl = SecurityUtils.sanitizeHttpsUrl(candidateUrl)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("Config URL must be a valid HTTPS link.")
                )
            runCatching {
                val request = Request.Builder()
                    .url(safeUrl)
                    .header("Accept", "application/json")
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build()
                fastClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("Failed to fetch server_config.json (HTTP ${resp.code}).")
                    }
                    val body = resp.body?.string().orEmpty()
                    val parsed = ServerConfigParser.parse(body).getOrThrow()
                    if (parsed.endpoints.isEmpty()) {
                        error("server_config.json contains no valid HTTPS endpoints.")
                    }
                    preferencesRepository.saveCachedServerConfigJson(body)
                    parsed
                }
            }
        }

    /**
     * Executes a lightweight GET /ping (with HEAD fallback on root) to measure real server latency in ms.
     */
    suspend fun pingEndpoint(rawUrl: String): Result<Long> = withContext(Dispatchers.IO) {
        val safeBase = SecurityUtils.sanitizeHttpsUrl(rawUrl.trim().trimEnd('/'))
            ?: return@withContext Result.failure(IllegalArgumentException("Enter a valid HTTPS server URL."))
        runCatching {
            val start = System.currentTimeMillis()
            val pingReq = Request.Builder()
                .url("$safeBase/ping")
                .header("Accept", "application/json")
                .get()
                .build()
            fastClient.newCall(pingReq).execute().use { resp ->
                if (resp.isSuccessful || resp.code in 200..399) {
                    return@runCatching (System.currentTimeMillis() - start).coerceAtLeast(1L)
                }
                // Fallback: try root HEAD in case server is a generic cobalt endpoint without /ping
                val rootReq = Request.Builder()
                    .url(safeBase)
                    .head()
                    .build()
                val rootStart = System.currentTimeMillis()
                fastClient.newCall(rootReq).execute().use { rootResp ->
                    if (rootResp.code in 200..405) {
                        return@runCatching (System.currentTimeMillis() - rootStart).coerceAtLeast(1L)
                    }
                    error("Server returned HTTP ${resp.code}.")
                }
            }
        }
    }

    private fun loadBundledConfig(): ServerConfig? {
        return runCatching {
            context.assets.open("server_config.json").bufferedReader().use { it.readText() }
                .let { ServerConfigParser.parse(it).getOrNull() }
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_CONFIG_URL = ""
    }
}
