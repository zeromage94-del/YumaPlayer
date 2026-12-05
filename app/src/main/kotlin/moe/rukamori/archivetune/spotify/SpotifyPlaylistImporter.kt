/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.spotify

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonConfiguration
import moe.rukamori.archivetune.tidal.TidalApiClient
import moe.rukamori.archivetune.tidal.TidalTrack
import java.net.URLEncoder

@Serializable
data class SpotifyTrack(
    val id: String,
    val name: String,
    val artists: List<SpotifyArtist> = emptyList(),
    val album: SpotifyAlbum? = null,
    val duration_ms: Long = 0,
    val external_ids: SpotifyExternalIds? = null,
    val explicit: Boolean = false,
    val is_local: Boolean = false,
    val uri: String? = null,
)

@Serializable
data class SpotifyArtist(
    val id: String,
    val name: String,
)

@Serializable
data class SpotifyAlbum(
    val id: String,
    val name: String,
    val images: List<SpotifyImage> = emptyList(),
    val release_date: String? = null,
    val label: String? = null,
)

@Serializable
data class SpotifyImage(
    val url: String,
    val height: Int? = null,
    val width: Int? = null,
)

@Serializable
data class SpotifyExternalIds(
    val isrc: String? = null,
)

@Serializable
data class SpotifyPlaylist(
    val id: String,
    val name: String,
    val tracks: SpotifyPlaylistTracks,
    val images: List<SpotifyImage> = emptyList(),
    val owner: SpotifyOwner? = null,
    val external_urls: SpotifyExternalUrls? = null,
)

@Serializable
data class SpotifyPlaylistTracks(
    val total: Int = 0,
    val items: List<SpotifyPlaylistItem> = emptyList(),
    val next: String? = null,
)

@Serializable
data class SpotifyPlaylistItem(
    val track: SpotifyTrack? = null,
    val added_at: String? = null,
)

@Serializable
data class SpotifyOwner(
    val display_name: String? = null,
    val id: String? = null,
)

@Serializable
data class SpotifyExternalUrls(
    val spotify: String? = null,
)

@Serializable
data class SpotifySearchResult(
    val tracks: SpotifyTracks? = null,
    val albums: SpotifyAlbums? = null,
    val playlists: SpotifyPlaylists? = null,
)

@Serializable
data class SpotifyTracks(
    val items: List<SpotifyTrack> = emptyList(),
)

@Serializable
data class SpotifyAlbums(
    val items: List<SpotifyAlbum> = emptyList(),
)

@Serializable
data class SpotifyPlaylists(
    val items: List<SpotifyPlaylist> = emptyList(),
)

data class ImportedTrack(
    val spotifyTrack: SpotifyTrack,
    val tidalMatch: TidalTrack? = null,
    val matchConfidence: Double = 0.0,
    val matchMethod: MatchMethod = MatchMethod.NONE,
)

enum class MatchMethod {
    ISRC_EXACT,
    TITLE_ARTIST_DURATION,
    FUZZY,
    NONE,
}

class SpotifyPlaylistImporter(
    private val accessToken: String,
    private val tidalClient: TidalApiClient? = null,
) {
    private val json = Json(JsonConfiguration.Stable.copy(isLenient = true, ignoreUnknownKeys = true))
    private val cleanToken = accessToken.replace(Regex("^Bearer\\s+", RegexOption.IGNORE_CASE), "").trim()

    private fun createConnection(urlString: String): java.net.HttpURLConnection {
        val url = java.net.URL(urlString)
        val connection = url.openConnection() as java.net.HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("Authorization", "Bearer $cleanToken")
        connection.setRequestProperty("Accept", "application/json")
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
        connection.doInput = true
        return connection
    }

    private fun handleResponse(connection: java.net.HttpURLConnection): String {
        val responseCode = connection.responseCode
        val inputStream = if (responseCode >= 400) connection.errorStream else connection.inputStream
        return inputStream?.bufferedReader()?.use { it.readText() } ?: ""
    }

    suspend fun importPlaylist(playlistUrl: String): List<ImportedTrack> = withContext(Dispatchers.IO) {
        val playlistId = extractPlaylistId(playlistUrl)
            ?: throw IllegalArgumentException("Invalid Spotify playlist URL: $playlistUrl")

        val playlist = fetchPlaylist(playlistId)
        val tracks = fetchAllPlaylistTracks(playlistId)

        return@withContext tracks.mapIndexed { index, track ->
            val tidalMatch = if (tidalClient != null) {
                findTidalMatch(track)
            } else null

            val (confidence, method) = when {
                tidalMatch != null && track.external_ids?.isrc?.isNotBlank() == true &&
                        tidalMatch.isrc?.uppercase() == track.external_ids!!.isrc!!.uppercase() -> {
                    1.0 to MatchMethod.ISRC_EXACT
                }
                tidalMatch != null -> {
                    calculateMatchConfidence(track, tidalMatch!!) to MatchMethod.TITLE_ARTIST_DURATION
                }
                else -> 0.0 to MatchMethod.NONE
            }

            ImportedTrack(
                spotifyTrack = track,
                tidalMatch = tidalMatch,
                matchConfidence = confidence,
                matchMethod = method,
            )
        }
    }

    private suspend fun fetchPlaylist(playlistId: String): SpotifyPlaylist = withContext(Dispatchers.IO) {
        val url = "https://api.spotify.com/v1/playlists/$playlistId?fields=id,name,images,owner,external_urls,tracks(total)"
        val connection = createConnection(url)
        try {
            val response = handleResponse(connection)
            if (connection.responseCode != 200) {
                throw Exception("Failed to fetch playlist: HTTP ${connection.responseCode} - $response")
            }
            json.decodeFromString(SpotifyPlaylist.serializer(), response)
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun fetchAllPlaylistTracks(playlistId: String): List<SpotifyTrack> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<SpotifyTrack>()
        var nextUrl: String? = "https://api.spotify.com/v1/playlists/$playlistId/tracks?limit=100&fields=items(track(id,name,artists,album,duration_ms,external_ids,explicit,is_local,uri)),next,total"

        while (nextUrl != null) {
            val connection = createConnection(nextUrl)
            try {
                val response = handleResponse(connection)
                if (connection.responseCode != 200) {
                    throw Exception("Failed to fetch tracks: HTTP ${connection.responseCode} - $response")
                }
                val result = json.decodeFromString(SpotifyPlaylistTracks.serializer(), response)
                result.items
                    .mapNotNull { it.track }
                    .filter { !it.is_local }
                    .forEach { tracks.add(it) }
                nextUrl = result.next
            } finally {
                connection.disconnect()
            }
        }
        return@withContext tracks
    }

    private suspend fun findTidalMatch(track: SpotifyTrack): TidalTrack? = withContext(Dispatchers.IO) {
        tidalClient?.let { client ->
            val primaryArtist = track.artists.firstOrNull()?.name ?: ""
            val baseTitle = stripTitleSuffixes(track.name)
            val isrc = track.external_ids?.isrc?.uppercase()

            // First try ISRC search if available
            isrc?.let {
                try {
                    val results = client.searchTracks("isrc:$it", 5)
                    val exactMatch = results.find { it.isrc?.uppercase() == isrc }
                    if (exactMatch != null) return@withContext exactMatch
                } catch (e: Exception) {
                    // Fall through to title/artist search
                }
            }

            // Fallback to title/artist search
            val queries = mutableListOf<String>()
            queries.add("$primaryArtist $baseTitle".trim())
            if (track.album?.name?.isNotBlank() == true) {
                queries.add("$primaryArtist ${track.album!!.name} $baseTitle".trim())
            }
            queries.add(baseTitle.trim())
            queries.add(track.name.trim())

            for (query in queries.distinct()) {
                try {
                    val results = client.searchTracks(query, 10)
                    val candidates = results.filter { candidate ->
                        // Filter out unwanted variants
                        !isVariantMismatch(track.name, candidate.title) &&
                                !isVariantMismatch(track.name, candidate.album?.title ?: "")
                    }

                    if (candidates.isNotEmpty()) {
                        val best = candidates.maxByOrNull { candidate ->
                            scoreCandidate(track, candidate)
                        }
                        if (best != null && scoreCandidate(track, best) > 0.5) {
                            return@withContext best
                        }
                    }
                } catch (e: Exception) {
                    // Try next query
                }
            }
        }
        null
    }

    private fun calculateMatchConfidence(spotifyTrack: SpotifyTrack, tidalTrack: TidalTrack): Double {
        val spotifyTitle = stripTitleSuffixes(spotifyTrack.name).lowercase()
        val tidalTitle = stripTitleSuffixes(tidalTrack.title).lowercase()
        val spotifyArtist = spotifyTrack.artists.joinToString(", ") { it.name }.lowercase()
        val tidalArtist = tidalTrack.artist.lowercase()

        var score = 0.0

        // Title similarity
        if (spotifyTitle == tidalTitle) score += 0.4
        else if (spotifyTitle.contains(tidalTitle) || tidalTitle.contains(spotifyTitle)) score += 0.25
        else score += jaccardSimilarity(spotifyTitle, tidalTitle) * 0.3

        // Artist similarity
        if (spotifyArtist == tidalArtist) score += 0.3
        else if (spotifyArtist.contains(tidalArtist) || tidalArtist.contains(spotifyArtist)) score += 0.2
        else score += jaccardSimilarity(spotifyArtist, tidalArtist) * 0.2

        // Duration similarity
        val durationDiff = kotlin.math.abs(spotifyTrack.duration_ms / 1000 - tidalTrack.duration)
        if (durationDiff <= 3) score += 0.2
        else if (durationDiff <= 8) score += 0.1
        else if (durationDiff > 20) score -= 0.2

        // Quality bonus
        when (tidalTrack.audioQuality) {
            "HI_RES_LOSSLESS" -> score += 0.08
            "LOSSLESS" -> score += 0.04
        }

        return score.coerceIn(0.0, 1.0)
    }

    private fun scoreCandidate(spotifyTrack: SpotifyTrack, tidalTrack: TidalTrack): Double {
        return calculateMatchConfidence(spotifyTrack, tidalTrack)
    }

    private fun stripTitleSuffixes(title: String): String {
        var cur = title.trim()
        val patterns = listOf(
            Regex("""\s*[\(\[]\s*((\d{4}\s+)?remaster(ed)?(\s+\d{4})?|deluxe(\s+edition)?|radio\s+edit|album\s+version|single\s+version|feat\.?[^\)\]]*|ft\.?[^\)\]]*|explicit|clean|bonus\s+track)\s*[\)\]]""", RegexOption.IGNORE_CASE),
            Regex("""\s*-\s*((\d{4}\s+)?remaster(ed)?(\s+\d{4})?|radio\s+edit|single\s+version|album\s+version|deluxe|mono|stereo)\s*$""", RegexOption.IGNORE_CASE),
        )
        for (i in 0..3) {
            var changed = false
            for (pattern in patterns) {
                val next = pattern.replace(cur, "").trim()
                if (next != cur) {
                    cur = next
                    changed = true
                }
            }
            if (!changed) break
        }
        return cur
    }

    private fun isVariantMismatch(origTitle: String, candTitle: String): Boolean {
        val rejectedVariants = setOf(
            "karaoke", "instrumental", "tribute", "8-bit", "lullaby",
            "sped up", "slowed", "nightcore", "ringtone", "cover", "remix", "live"
        )
        val ow = normalizeCompare(origTitle).split(" ").filter { it.isNotEmpty() }.toSet()
        val cw = normalizeCompare(candTitle).split(" ").filter { it.isNotEmpty() }
        return cw.any { w -> rejectedVariants.contains(w) && w !in ow }
    }

    private fun normalizeCompare(str: String): String {
        return str
            .normalize(java.text.Normalizer.Form.NFD)
            .replace(Regex("[\\u0300-\\u036f]"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun jaccardSimilarity(a: String, b: String): Double {
        val setA = normalizeCompare(a).split(" ").filter { it.isNotEmpty() }.toSet()
        val setB = normalizeCompare(b).split(" ").filter { it.isNotEmpty() }.toSet()
        if (setA.isEmpty() || setB.isEmpty()) return 0.0
        val intersection = setA.intersect(setB).size
        val union = setA.size + setB.size - intersection
        return if (union == 0) 0.0 else intersection.toDouble() / union
    }

    private fun extractPlaylistId(url: String): String? {
        val patterns = listOf(
            Regex("open\\.spotify\\.com/(?:intl-[a-z-]+/)?playlist/([A-Za-z0-9]+)"),
            Regex("spotify:playlist:([A-Za-z0-9]+)"),
        )
        for (pattern in patterns) {
            val match = pattern.find(url)
            if (match != null) return match.groupValues[1]
        }
        return null
    }
}