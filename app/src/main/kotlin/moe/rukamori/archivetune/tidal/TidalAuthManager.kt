/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.tidal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonConfiguration
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

@Serializable
data class TidalDeviceAuthSession(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String,
    val expiresIn: Int,
    val interval: Int,
    val clientProfile: String,
    val profileLabel: String? = null,
)

@Serializable
data class TidalDevicePollResponse(
    val status: String, // "pending", "authorized", "expired", "error"
    val access_token: String? = null,
    val refresh_token: String? = null,
    val expires_in: Int? = null,
    val expires_at: Long? = null,
    val user_id: String? = null,
    val country_code: String? = null,
    val username: String? = null,
    val clientProfile: String? = null,
    val tierRole: String? = null,
    val error: String? = null,
    val error_description: String? = null,
)

@Serializable
data class TidalTokenRefreshResponse(
    val access_token: String,
    val refresh_token: String? = null,
    val expires_in: Int? = null,
    val expires_at: Long? = null,
    val user_id: String? = null,
    val country_code: String? = null,
)

object TidalAuthManager {
    private const val LOSSLESS_PRIMARY = TidalOAuthProfile(
        id = "4N3n6Q1x95LL5K7p",
        secret = "oKOXfJW371cX6xaZ0PyhgGNBdNLlBZd4AKKYougMjik=",
        scope = "r_usr+w_usr+w_sub",
        tierRole = "lossless_primary",
        label = "TIDAL Principal (FLAC 16/24-bit)",
    )
    private const val HIRES_COMPANION = TidalOAuthProfile(
        id = "fX2JxdmntZWK0ixT",
        secret = "1Nn9AfDAjxrgJFJbKNWLeAyKGVGmINuXPPLHVXAvxAg=",
        scope = "r_usr+w_usr+w_sub",
        tierRole = "hires_24bit",
        label = "TIDAL Hi-Res 24-bit Companion",
    )

    private val json = Json(JsonConfiguration.Stable.copy(isLenient = true, ignoreUnknownKeys = true))
    private const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    @Serializable
    private data class TidalOAuthProfile(
        val id: String,
        val secret: String,
        val scope: String,
        val tierRole: String,
        val label: String,
    )

    suspend fun startDeviceAuth(
        preferredProfile: String = "lossless_primary"
    ): TidalDeviceAuthSession = withContext(Dispatchers.IO) {
        val order = if (preferredProfile == "hires_companion") {
            listOf(HIRES_COMPANION, LOSSLESS_PRIMARY)
        } else {
            listOf(LOSSLESS_PRIMARY, HIRES_COMPANION)
        }

        var lastErr = "Failed to start TIDAL device auth"
        for (profile in order) {
            val res = try {
                val url = URL("https://auth.tidal.com/v1/oauth2/device_authorization")
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "POST"
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", BROWSER_UA)
                connection.doOutput = true
                connection.connectTimeout = 15000
                connection.readTimeout = 30000

                val postData = "client_id=${java.net.URLEncoder.encode(profile.id, "UTF-8")}&scope=${profile.scope}"
                connection.outputStream.use { it.write(postData.toByteArray()) }

                val responseCode = connection.responseCode
                val inputStream = if (responseCode >= 400) connection.errorStream else connection.inputStream
                val response = inputStream?.bufferedReader()?.use { it.readText() } ?: ""
                connection.disconnect()

                if (responseCode !in 200..299) {
                    throw Exception("HTTP $responseCode: $response")
                }
                response
            } catch (e: Exception) {
                lastErr = e.message ?: "Unknown error"
                continue
            }

            try {
                val data = json.decodeFromString(TidalDeviceAuthResponse.serializer(), res)
                val rawUri = data.verificationUriComplete ?: "${data.verificationUri}/${data.userCode}"
                val fullUri = if (rawUri.startsWith("http")) rawUri else "https://$rawUri"
                return@withContext TidalDeviceAuthSession(
                    deviceCode = data.deviceCode,
                    userCode = data.userCode,
                    verificationUri = if (data.verificationUri.startsWith("http")) data.verificationUri else "https://${data.verificationUri}",
                    verificationUriComplete = fullUri,
                    expiresIn = data.expiresIn,
                    interval = kotlin.math.max(2, data.interval),
                    clientProfile = profile.tierRole,
                    profileLabel = profile.label,
                )
            } catch (e: Exception) {
                lastErr = e.message ?: "Parse error"
            }
        }
        throw Exception(lastErr)
    }

    @Serializable
    private data class TidalDeviceAuthResponse(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String? = null,
        val expiresIn: Int,
        val interval: Int,
    )

    suspend fun pollDeviceAuth(
        deviceCode: String,
        clientProfile: String = "lossless_primary"
    ): TidalDevicePollResponse = withContext(Dispatchers.IO) {
        val profile = if (clientProfile == "hires_24bit") HIRES_COMPANION else LOSSLESS_PRIMARY
        val basic = android.util.Base64.encodeToString("${profile.id}:${profile.secret}".toByteArray(), android.util.Base64.NO_WRAP)

        val url = URL("https://auth.tidal.com/v1/oauth2/token")
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.setRequestProperty("Authorization", "Basic $basic")
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", BROWSER_UA)
        connection.doOutput = true
        connection.connectTimeout = 15000
        connection.readTimeout = 30000

        val postData =
            "client_id=${java.net.URLEncoder.encode(profile.id, "UTF-8")}" +
            "&device_code=${java.net.URLEncoder.encode(deviceCode, "UTF-8")}" +
            "&grant_type=${java.net.URLEncoder.encode("urn:ietf:params:oauth:grant-type:device_code", "UTF-8")}" +
            "&scope=${profile.scope}"

        try {
            connection.outputStream.use { it.write(postData.toByteArray()) }

            val responseCode = connection.responseCode
            val inputStream = if (responseCode >= 400) connection.errorStream else connection.inputStream
            val response = inputStream?.bufferedReader()?.use { it.readText() } ?: ""

            if (responseCode !in 200..299) {
                val errorData = try {
                    json.decodeFromString(TidalDevicePollResponse.serializer(), response)
                } catch (e: Exception) {
                    TidalDevicePollResponse(status = "error", error = "HTTP $responseCode")
                }
                return@withContext errorData
            }

            val data = json.decodeFromString(TidalDevicePollResponse.serializer(), response)
            val expiresIn = data.expires_in ?: 86400
            return@withContext TidalDevicePollResponse(
                status = data.status,
                access_token = data.access_token,
                refresh_token = data.refresh_token,
                expires_in = expiresIn,
                expires_at = data.expires_at ?: (System.currentTimeMillis() / 1000 + expiresIn),
                user_id = data.user_id,
                country_code = data.country_code ?: "BR",
                username = data.username,
                clientProfile = profile.tierRole,
                tierRole = profile.tierRole,
            )
        } catch (e: Exception) {
            return@withContext TidalDevicePollResponse(
                status = "error",
                error = e.message ?: "Network error",
            )
        } finally {
            connection.disconnect()
        }
    }

    suspend fun refreshToken(refreshToken: String): TidalTokenRefreshResponse = withContext(Dispatchers.IO) {
        var lastErr = "Failed to refresh TIDAL token"
        for (profile in listOf(LOSSLESS_PRIMARY, HIRES_COMPANION)) {
            val basic = android.util.Base64.encodeToString("${profile.id}:${profile.secret}".toByteArray(), android.util.Base64.NO_WRAP)

            val url = URL("https://auth.tidal.com/v1/oauth2/token")
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.setRequestProperty("Authorization", "Basic $basic")
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("Accept", "application/json")
            connection.doOutput = true
            connection.connectTimeout = 15000
            connection.readTimeout = 30000

            val postData =
                "client_id=${java.net.URLEncoder.encode(profile.id, "UTF-8")}" +
                "&refresh_token=${java.net.URLEncoder.encode(refreshToken, "UTF-8")}" +
                "&grant_type=refresh_token" +
                "&scope=${profile.scope}"

            try {
                connection.outputStream.use { it.write(postData.toByteArray()) }

                val responseCode = connection.responseCode
                val inputStream = if (responseCode >= 400) connection.errorStream else connection.inputStream
                val response = inputStream?.bufferedReader()?.use { it.readText() } ?: ""

                if (responseCode !in 200..299) {
                    lastErr = "HTTP $responseCode: $response"
                    continue
                }

                val data = json.decodeFromString(TidalTokenRefreshResponse.serializer(), response)
                val expiresIn = data.expires_in ?: 86400
                return@withContext TidalTokenRefreshResponse(
                    access_token = data.access_token,
                    refresh_token = data.refresh_token ?: refreshToken,
                    expires_at = data.expires_at ?: (System.currentTimeMillis() / 1000 + expiresIn),
                    user_id = data.user_id,
                    country_code = data.country_code ?: "BR",
                )
            } catch (e: Exception) {
                lastErr = e.message ?: "Network error"
            } finally {
                connection.disconnect()
            }
        }
        throw Exception(lastErr)
    }
}