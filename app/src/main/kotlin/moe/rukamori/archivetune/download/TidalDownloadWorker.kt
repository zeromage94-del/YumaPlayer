/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.constants.DownloadLocationUriKey
import moe.rukamori.archivetune.constants.FlacQuality
import moe.rukamori.archivetune.constants.FlacDownloadQualityKey
import moe.rukamori.archivetune.db.entities.ArtistEntity
import moe.rukamori.archivetune.db.entities.Song
import moe.rukamori.archivetune.db.entities.SongEntity
import moe.rukamori.archivetune.extensions.toEnum
import moe.rukamori.archivetune.flac.FlacMetadataTagger
import moe.rukamori.archivetune.flac.FlacTags
import moe.rukamori.archivetune.tidal.TidalApiClient
import moe.rukamori.archivetune.tidal.TidalPlaybackInfo
import moe.rukamori.archivetune.tidal.TidalTrack
import moe.rukamori.archivetune.utils.dataStore
import moe.rukamori.archivetune.utils.getAsync
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime

class TidalDownloadWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    private val safDirectoryManager = SafDirectoryManager(context)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val tidalId = inputData.getString("tidalId") ?: return@withContext Result.failure()
        val title = inputData.getString("title") ?: return@withContext Result.failure()
        val artist = inputData.getString("artist") ?: return@withContext Result.failure()
        val album = inputData.getString("album") ?: return@withContext Result.failure()
        val qualityStr = inputData.getString("quality") ?: "LOSSLESS"
        val quality = FlacQuality.valueOf(qualityStr)
        val coverUrl = inputData.getString("coverUrl")
        val isrc = inputData.getString("isrc")
        val trackNumber = inputData.getInt("trackNumber", 0)
        val year = inputData.getInt("year", 0)

        createNotificationChannel()
        setForeground(createForegroundInfo(title))

        val treeUriString = context.dataStore.getAsync(DownloadLocationUriKey, "")

        val entryPoint =
            EntryPointAccessors.fromApplication(context.applicationContext, FlacDownloaderEntryPoint::class.java)

        val song = entryPoint.database().song(tidalId).first()
            ?: Song(
                song = SongEntity(id = tidalId, title = title, albumName = album),
                artists = listOf(ArtistEntity(id = artist, name = artist)),
            )

        val tidalToken = inputData.getString("tidalToken") ?: return@withContext Result.failure()
        val hiresToken = inputData.getString("hiresToken")
        val tidalClient = TidalApiClient(tidalToken, "BR")

        var playbackInfo: TidalPlaybackInfo
        try {
            playbackInfo = tidalClient.getPlaybackInfo(tidalId, quality.streamQuality)
        } catch (e: Exception) {
            showDownloadError(title, e.message ?: "Failed to get playback info")
            return@withContext Result.failure()
        }

        val decodedManifest = android.util.Base64.decode(playbackInfo.manifest, android.util.Base64.DEFAULT)
        val manifestString = String(decodedManifest)
        var audioBytes: ByteArray
        var ext = "flac"
        var mimeType = "audio/flac"

        if (playbackInfo.manifestMimeType == "application/vnd.tidal.bts") {
            val btsJson = JSONObject(manifestString)
            val streamUrl = btsJson.getJSONArray("urls").getString(0)
            if (btsJson.has("mimeType")) mimeType = btsJson.getString("mimeType")
            val codecs = btsJson.optString("codecs", "")
            ext = if (codecs.lowercase().contains("flac") || mimeType.contains("flac"))
                "flac" else "m4a"

            audioBytes = downloadBtsViaSafeRangeChunks(streamUrl)
        } else if (playbackInfo.manifestMimeType == "application/dash+xml") {
            val segmentUrls = parseDashMpdUrls(manifestString)
            if (segmentUrls.isEmpty()) {
                showDownloadError(title, "Manifesto DASH MPD sem segmentos de áudio.")
                return@withContext Result.failure()
            }
            ext = if ("codecs=\"flac\"".toRegex().matches(manifestString)) "flac" else "m4a"
            mimeType = "audio/mp4"

            val parts = mutableListOf<ByteArray>()
            var totalLen = 0
            for (i in segmentUrls.indices) {
                val bytes = tidalClient.downloadBinaryFull(segmentUrls[i])
                parts.add(bytes)
                totalLen += bytes.size
            }
            audioBytes = ByteArray(totalLen)
            var offset = 0
            for (part in parts) {
                System.arraycopy(part, 0, audioBytes, offset, part.size)
                offset += part.size
            }
        } else {
            showDownloadError(title, "Manifesto TIDAL não suportado: ${playbackInfo.manifestMimeType}")
            return@withContext Result.failure()
        }

        val fileName = "${sanitizeFileName(artist)} - ${sanitizeFileName(title)}.$ext"
        var outputStream: java.io.OutputStream? = null
        var deleteFile: () -> Unit = {}
        var savedPath = ""

        if (treeUriString.isNotEmpty()) {
            val treeUri = Uri.parse(treeUriString)
            val albumDir = safDirectoryManager.getOrCreateAlbumDirectory(treeUri, artist, album)
                ?: return@withContext Result.failure()

            val existingFile = albumDir.findFile(fileName)
            if (existingFile != null && existingFile.exists()) {
                entryPoint.database().update(song.song.copy(dateDownload = LocalDateTime.now()))
                return@withContext Result.success()
            }

            val file = albumDir.createFile("audio/flac", fileName) ?: return@withContext Result.failure()
            deleteFile = { file.delete() }
            outputStream = context.contentResolver.openOutputStream(file.uri)
            savedPath = file.uri.path ?: fileName
        } else {
            val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            val yumaDir = File(musicDir, "YumaPlayer")
            val artistDir = File(yumaDir, sanitizeFileName(artist))
            val albumDir = File(artistDir, sanitizeFileName(album))
            if (!albumDir.exists()) {
                albumDir.mkdirs()
            }
            val file = File(albumDir, fileName)
            if (file.exists()) {
                entryPoint.database().update(song.song.copy(dateDownload = LocalDateTime.now()))
                return@withContext Result.success()
            }
            file.createNewFile()
            deleteFile = { file.delete() }
            outputStream = FileOutputStream(file)
            savedPath = file.absolutePath
        }

        if (outputStream == null) {
            return@withContext Result.failure()
        }

        // Embed FLAC metadata if FLAC
        if (ext == "flac") {
            var coverBytes: ByteArray? = null
            if (coverUrl != null) {
                try {
                    coverBytes = downloadCoverImage(coverUrl)
                } catch (e: Exception) {
                    // Ignore cover download failure
                }
            }

            val tags = FlacTags(
                title = title,
                artist = artist,
                album = album,
                year = if (year > 0) year else java.time.Year.now().value,
                genre = "Lossless",
                isrc = isrc,
                lyrics = "",
            )
            audioBytes = FlacMetadataTagger.embedFlacMetadata(audioBytes, tags, coverBytes, "image/jpeg")
        }

        try {
            outputStream.use { out ->
                out.write(audioBytes)
            }
            entryPoint.database().update(song.song.copy(dateDownload = LocalDateTime.now()))
            withContext(Dispatchers.Main) {
                Toast.makeText(context, context.getString(R.string.flac_download_saved, savedPath), Toast.LENGTH_SHORT).show()
            }
            Result.success()
        } catch (e: Exception) {
            deleteFile()
            showDownloadError(title, e.message ?: "Download failed")
            Result.failure()
        }
    }

    private suspend fun downloadBtsViaSafeRangeChunks(streamUrl: String): ByteArray {
        val firstEnd = TidalApiClient.CHUNK_SIZE - 1
        val first = downloadRange(streamUrl, "bytes=0-$firstEnd")

        val contentLength = getContentLength(streamUrl)
        if (contentLength <= first.size) {
            return first
        }

        val ranges = mutableListOf<String>()
        for (start in first.size until contentLength step TidalApiClient.CHUNK_SIZE) {
            val end = kotlin.math.min(contentLength - 1, start + TidalApiClient.CHUNK_SIZE - 1)
            ranges.add("bytes=$start-$end")
        }

        val remainingParts = mutableListOf<ByteArray>()
        for (i in 0 until ranges.size step 3) {
            val slice = ranges.slice(i until kotlin.math.min(i + 3, ranges.size))
            val bufs = awaitAll(slice.map { r -> downloadRange(streamUrl, r) })
            remainingParts.addAll(bufs)
        }

        val total = first.size + remainingParts.sumOf { it.size }
        val merged = ByteArray(total)
        System.arraycopy(first, 0, merged, 0, first.size)
        var pos = first.size
        for (part in remainingParts) {
            System.arraycopy(part, 0, merged, pos, part.size)
            pos += part.size
        }
        return merged
    }

    private suspend fun downloadRange(url: String, range: String): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("Range", range)
        connection.connectTimeout = 10000
        connection.readTimeout = 30000
        connection.doInput = true

        try {
            if (connection.responseCode !in 200..299) {
                throw Exception("HTTP ${connection.responseCode}")
            }
            connection.inputStream?.readAllBytes() ?: ByteArray(0)
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun getContentLength(url: String): Long {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "HEAD"
        connection.connectTimeout = 5000
        connection.readTimeout = 10000
        try {
            return connection.getHeaderField("Content-Length")?.toLongOrNull() ?: 0
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun downloadCoverImage(coverUrl: String): ByteArray {
        val connection = URL(coverUrl).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 5000
        connection.readTimeout = 15000
        try {
            connection.inputStream?.readAllBytes() ?: ByteArray(0)
        } finally {
            connection.disconnect()
        }
    }

    private fun parseDashMpdUrls(xml: String): List<String> {
        val initMatch = "initialization=\"([^\"]+)\"".toRegex().find(xml)
        val mediaMatch = "media=\"([^\"]+)\"".toRegex().find(xml)
        val startMatch = "startNumber=\"(\\d+)\"".toRegex().find(xml)
        if (initMatch == null || mediaMatch == null) return emptyList()

        val initUrl = initMatch.groupValues[1].replace("&amp;", "&")
        val mediaTemplate = mediaMatch.groupValues[1].replace("&amp;", "&")
        val startNum = startMatch?.groupValues[1]?.toIntOrNull() ?: 1

        var segmentCount = 0
        val sRegex = """<S\b([^>]*)/?>""".toRegex()
        var sMatch: java.util.regex.MatchResult? = null
        while (sRegex.find(xml, (sMatch?.endIndex ?: 0)).also { sMatch = it }) {
            val rMatch = """\br="(\d+)"""".toRegex().find(sMatch!!.groupValues[1])
            segmentCount += 1 + (rMatch?.groupValues[1]?.toIntOrNull() ?: 0)
        }

        val urls = mutableListOf<String>()
        urls.add(initUrl)
        for (i in 0 until segmentCount) {
            urls.add(mediaTemplate.replace("\$Number\$", (startNum + i).toString()))
        }
        return urls
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(
                    "tidal_download",
                    context.getString(R.string.downloading),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
    }

    private fun showDownloadError(title: String, message: String) {
        createNotificationChannel()
        val notification =
            NotificationCompat.Builder(context, "tidal_download")
                .setContentTitle(context.getString(R.string.flac_download_failed))
                .setContentText("$title: $message")
                .setSmallIcon(R.drawable.error)
                .build()
        NotificationManagerCompat.from(context).notify(title.hashCode(), notification)
    }

    private fun createForegroundInfo(title: String): ForegroundInfo {
        val notification = NotificationCompat.Builder(context, "tidal_download")
            .setContentTitle(context.getString(R.string.downloading))
            .setContentText(title)
            .setSmallIcon(R.drawable.download)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= 34) {
            ForegroundInfo(
                title.hashCode(),
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                title.hashCode(),
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(title.hashCode(), notification)
        }
    }
}