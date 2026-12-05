/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.flac

import java.io.ByteArrayOutputStream
import java.io.IOException

data class FlacTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val year: Int? = null,
    val genre: String? = null,
    val isrc: String? = null,
    val lyrics: String? = null,
)

object FlacMetadataTagger {
    private const val VENDOR_STRING = "Zero Music Hi-Fi v1.3"

    @Throws(IOException::class)
    fun embedFlacMetadata(
        flacBytes: ByteArray,
        tags: FlacTags,
        coverBytes: ByteArray? = null,
        coverMime: String = "image/jpeg",
    ): ByteArray {
        if (flacBytes.size < 42) return flacBytes
        // Verify 'fLaC' magic bytes
        if (flacBytes[0] != 0x66 || flacBytes[1] != 0x4C || flacBytes[2] != 0x61 || flacBytes[3] != 0x43) {
            return flacBytes
        }

        var offset = 4
        val keptBlocks = mutableListOf<Pair<Int, ByteArray>>()
        var isLast = false

        while (!isLast && offset + 4 <= flacBytes.size) {
            val hdrByte = flacBytes[offset].toInt()
            isLast = (hdrByte and 0x80) != 0
            val blockType = hdrByte and 0x7F
            val blockLen = ((flacBytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((flacBytes[offset + 2].toInt() and 0xFF) shl 8) or
                (flacBytes[offset + 3].toInt() and 0xFF)
            offset += 4
            if (offset + blockLen > flacBytes.size) return flacBytes

            val payload = flacBytes.copyOfRange(offset, offset + blockLen)
            offset += blockLen

            // Keep STREAMINFO (0), SEEKTABLE (3), CUESHEET (5), APPLICATION (2)
            // Replace VORBIS_COMMENT (4), PICTURE (6), PADDING (1)
            if (blockType !in setOf(4, 6, 1)) {
                keptBlocks.add(blockType to payload)
            }
        }

        if (keptBlocks.isEmpty() || keptBlocks[0].first != 0) {
            return flacBytes
        }

        val audioFrames = flacBytes.copyOfRange(offset, flacBytes.size)
        val finalBlocks = mutableListOf<Pair<Int, ByteArray>>()
        finalBlocks.addAll(keptBlocks)

        // Build Vorbis Comment block
        val vorbisPayload = buildVorbisCommentPayload(tags)
        if (vorbisPayload.size < 0xFFFFFF) {
            finalBlocks.add(4 to vorbisPayload)
        }

        // Build Picture block (cover art)
        if (coverBytes != null && coverBytes.size > 128 && coverBytes.size < 8 * 1024 * 1024) {
            finalBlocks.add(6 to buildPictureBlockPayload(coverBytes, coverMime))
        }

        // Add padding block
        finalBlocks.add(1 to ByteArray(4096))

        val output = ByteArrayOutputStream()
        output.write(ByteArray(flacBytes.copyOfRange(0, 4))) // fLaC magic

        finalBlocks.forEachIndexed { idx, (blockType, payload) ->
            val last = idx == finalBlocks.lastIndex
            val hdr = ByteArray(4)
            hdr[0] = ((if (last) 0x80 else 0x00) or (blockType and 0x7F)).toByte()
            hdr[1] = (payload.size.ushr(16) and 0xFF).toByte()
            hdr[2] = (payload.size.ushr(8) and 0xFF).toByte()
            hdr[3] = (payload.size and 0xFF).toByte()
            output.write(hdr)
            output.write(payload)
        }

        output.write(audioFrames)
        return output.toByteArray()
    }

    private fun buildVorbisCommentPayload(tags: FlacTags): ByteArray {
        val vendor = VENDOR_STRING.toByteArray(StandardCharsets.UTF_8)
        val comments = mutableListOf<ByteArray>()

        fun pushTag(key: String, value: Any?) {
            val str = value?.toString()?.trim()
            if (str.isNullOrEmpty()) return
            comments.add("${key}=$str".toByteArray(StandardCharsets.UTF_8))
        }

        pushTag("TITLE", tags.title)
        pushTag("ARTIST", tags.artist)
        pushTag("ALBUMARTIST", tags.artist)
        pushTag("ALBUM", tags.album)
        tags.year?.let { pushTag("DATE", it.toString()) }
        tags.genre?.let { pushTag("GENRE", it) }
        tags.isrc?.let { pushTag("ISRC", it) }
        tags.lyrics?.takeIf { it.length > 10 }?.let { pushTag("LYRICS", it) }

        val output = ByteArrayOutputStream()
        writeUint32LE(output, vendor.size)
        output.write(vendor)
        writeUint32LE(output, comments.size)
        for (comment in comments) {
            writeUint32LE(output, comment.size)
            output.write(comment)
        }
        return output.toByteArray()
    }

    private fun buildPictureBlockPayload(imageBytes: ByteArray, mimeType: String): ByteArray {
        val mime = mimeType.toByteArray(StandardCharsets.UTF_8)
        val output = ByteArrayOutputStream()

        writeUint32BE(output, 3) // Picture type 3 = Cover (front)
        writeUint32BE(output, mime.size)
        output.write(mime)
        writeUint32BE(output, 0) // Description length
        writeUint32BE(output, 0) // Width (0 = decoder reads from image)
        writeUint32BE(output, 0) // Height
        writeUint32BE(output, 24) // Color depth
        writeUint32BE(output, 0) // Indexed colors
        writeUint32BE(output, imageBytes.size)
        output.write(imageBytes)

        return output.toByteArray()
    }

    private fun writeUint32LE(output: ByteArrayOutputStream, value: Int) {
        output.write(value and 0xFF)
        output.write((value ushr 8) and 0xFF)
        output.write((value ushr 16) and 0xFF)
        output.write((value ushr 24) and 0xFF)
    }

    private fun writeUint32BE(output: ByteArrayOutputStream, value: Int) {
        output.write((value ushr 24) and 0xFF)
        output.write((value ushr 16) and 0xFF)
        output.write((value ushr 8) and 0xFF)
        output.write(value and 0xFF)
    }
}