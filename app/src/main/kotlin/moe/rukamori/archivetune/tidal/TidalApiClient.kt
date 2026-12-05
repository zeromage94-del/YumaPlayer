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
data class TidalTrack(
    val id: String,
    val title: String,
    val version: String? = null,
    val duration: Int = 0,
    val audioQuality: String? = null,
    val artists: List<TidalArtist> = emptyList(),
    val artist: TidalArtist? = null,
    val album: TidalAlbum? = null,
    val isrc: String? = null,
    val mediaMetadata: TidalMediaMetadata? = null,
    val cover: String? = null,
    val copyright: String? = null,
    val streamStartDate: String? = null,
    val bpm: Int? = null,
    val replayGain: Double? = null,
)

@Serializable
data class TidalArtist(
    val id: String,
    val name: String,
    val type: String? = null,
)

@Serializable
data class TidalAlbum(
    val id: String,
    val title: String,
    val cover: String? = null,
    val numberOfTracks: Int? = null,
    val duration: Int? = null,
)

@Serializable
data class TidalMediaMetadata(
    val tags: List<String> = emptyList(),
)

@Serializable
data class TidalPlaylist(
    val uuid: String,
    val title: String,
    val numberOfTracks: Int,
    val items: List<TidalPlaylistItem> = emptyList(),
)

@Serializable
data class TidalPlaylistItem(
    val item: TidalTrack,
)

@Serializable
data class TidalSearchResult(
    val items: List<TidalTrack> = emptyList(),
)

@Serializable
data class TidalPlaybackInfo(
    val manifest: String,
    val manifestMimeType: String,
    val audioQuality: String,
    val bitDepth: Int? = null,
    val sampleRate: Int? = null,
    val urls: List<String>? = null,
    val mimeType: String? = null,
    val codecs: String? = null,
)

@Serializable
data class TidalErrorResponse(
    val status: Int,
    val subStatus: Int? = null,
    val message: String? = null,
    val error: String? = null,
    val errorDescription: String? = null,
)

class TidalApiClient(
    private val token: String,
    private val countryCode: String = "BR",
) {
    private val json = Json(JsonConfiguration.Stable.copy(isLenient = true, ignoreUnknownKeys = true))
    private val cleanToken = token.replace(Regex("^Bearer\\s+", RegexOption.IGNORE_CASE), "").trim()

    companion object {
        private const val BASE_URL = "https://api.tidal.com/v1"
        private const val CONNECT_TIMEOUT = 18000
        private const val READ_TIMEOUT = 30000
        private const val CHUNK_SIZE = 10 * 1024 * 1024 // 10 MB
    }

    private fun createConnection(urlString: String): HttpURLConnection {
        val url = URL(urlString)
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("Authorization", "Bearer $cleanToken")
        connection.setRequestProperty("Accept", "application/json")
        connection.connectTimeout = CONNECT_TIMEOUT
        connection.readTimeout = READ_TIMEOUT
        connection.doInput = true
        return connection
    }

    private fun handleResponse(connection: HttpURLConnection): String {
        val responseCode = connection.responseCode
        val inputStream = if (responseCode >= 400) connection.errorStream else connection.inputStream
        return inputStream?.bufferedReader()?.use { it.readText() } ?: ""
    }

    private fun parseJsonOrThrow(response: String, statusCode: Int): String {
        if (statusCode >= 400) {
            val error = try {
                json.decodeFromString(TidalErrorResponse.serializer(), response)
            } catch (e: Exception) {
                TidalErrorResponse(status = statusCode, message = response)
            }
            throw TidalApiException(
                statusCode = statusCode,
                message = error.message ?: error.error ?: error.errorDescription ?: "HTTP $statusCode",
                subStatus = error.subStatus,
            )
        }
        return response
    }

    suspend fun getPlaylist(uuid: String): TidalPlaylist = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/playlists/$uuid?countryCode=${countryCode}"
        val connection = createConnection(url)
        try {
            val response = handleResponse(connection)
            parseJsonOrThrow(response, connection.responseCode)
            json.decodeFromString(TidalPlaylist.serializer(), response)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun getPlaylistItems(uuid: String, offset: Int = 0, limit: Int = 100): List<TidalTrack> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/playlists/$uuid/items?offset=$offset&limit=$limit&countryCode=${countryCode}"
        val connection = createConnection(url)
        try {
            val response = handleResponse(connection)
            parseJsonOrThrow(response, connection.responseCode)
            val result = json.decodeFromString(TidalPlaylist.serializer(), response)
            result.items.map { it.item }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun getAlbum(albumId: String): TidalAlbum = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/albums/$albumId?countryCode=${countryCode}"
        val connection = createConnection(url)
        try {
            val response = handleResponse(connection)
            parseJsonOrThrow(response, connection.responseCode)
            json.decodeFromString(TidalAlbum.serializer(), response)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun getAlbumTracks(albumId: String, limit: Int = 100): List<TidalTrack> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/albums/$albumId/tracks?limit=$limit&countryCode=${countryCode}"
        val connection = createConnection(url)
        try {
            val response = handleResponse(connection)
            parseJsonOrThrow(response, connection.responseCode)
            json.decodeFromString(TidalSearchResult.serializer(), response).items
        } finally {
            connection.disconnect()
        }
    }

    suspend fun getTrack(trackId: String): TidalTrack = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/tracks/$trackId?countryCode=${countryCode}"
        val connection = createConnection(url)
        try {
            val response = handleResponse(connection)
            parseJsonOrThrow(response, connection.responseCode)
            json.decodeFromString(TidalTrack.serializer(), response)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun searchTracks(query: String, limit: Int = 20): List<TidalTrack> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/search/tracks?query=${URLEncoder.encode(query, "UTF-8")}&limit=$limit&countryCode=${countryCode}"
        val connection = createConnection(url)
        try {
            val response = handleResponse(connection)
            parseJsonOrThrow(response, connection.responseCode)
            json.decodeFromString(TidalSearchResult.serializer(), response).items
        } finally {
            connection.disconnect()
        }
    }

    suspend fun getPlaybackInfo(trackId: String, quality: String): TidalPlaybackInfo = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/tracks/$trackId/playbackinfopostpaywall?audioquality=$quality&playbackmode=STREAM&assetpresentation=FULL&countryCode=${countryCode}"
        val connection = createConnection(url)
        try {
            val response = handleResponse(connection)
            parseJsonOrThrow(response, connection.responseCode)
            json.decodeFromString(TidalPlaybackInfo.serializer(), response)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun downloadBinaryRange(url: String, range: String): ByteArray = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("Authorization", "Bearer $cleanToken")
        connection.setRequestProperty("Accept", "*/*")
        connection.setRequestProperty("Range", range)
        connection.connectTimeout = CONNECT_TIMEOUT
        connection.readTimeout = READ_TIMEOUT
        connection.doInput = true

        try {
            if (connection.responseCode !in 200..299) {
                throw TidalApiException(connection.responseCode, "Download failed: HTTP ${connection.responseCode}")
            }
            connection.inputStream?.readAllBytes() ?: ByteArray(0)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun downloadBinaryFull(url: String): ByteArray = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("Authorization", "Bearer $cleanToken")
        connection.setRequestProperty("Accept", "*/*")
        connection.connectTimeout = CONNECT_TIMEOUT
        connection.readTimeout = READ_TIMEOUT
        connection.doInput = true

        try {
            if (connection.responseCode !in 200..299) {
                throw TidalApiException(connection.responseCode, "Download failed: HTTP ${connection.responseCode}")
            }
            connection.inputStream?.readAllBytes() ?: ByteArray(0)
        } finally {
            connection.disconnect()
        }
    }
}

class TidalApiException(
    val statusCode: Int,
    val message: String,
    val subStatus: Int? = null,
) : Exception(message)