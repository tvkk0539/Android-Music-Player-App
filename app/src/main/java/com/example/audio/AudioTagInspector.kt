package com.example.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.example.data.local.DownloadStatus
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.Locale

/**
 * Rich, audiophile-grade metadata tag snapshot extracted from both Android's
 * [MediaMetadataRetriever] and PureBit's pure-Kotlin binary tag parser
 * (FLAC Vorbis Comments, ID3v2.3/2.4, and MP4/M4A/ALAC atoms).
 */
data class ExtendedAudioTags(
    val composer: String = "",
    val discNumber: Int = 0,
    val discTotal: Int = 0,
    val trackNumber: Int = 0,
    val trackTotal: Int = 0,
    val year: Int = 0,
    val releaseDate: String = "",
    val albumArtist: String = "",
    val genre: String = "",
    val label: String = "",
    val replayGainTrackGainDb: Double? = null,
    val replayGainTrackPeak: Double? = null,
    val replayGainAlbumGainDb: Double? = null,
    val replayGainAlbumPeak: Double? = null
) {
    val hasExplicitDisc: Boolean
        get() = discNumber > 0

    val hasReplayGain: Boolean
        get() = replayGainTrackGainDb != null ||
            replayGainTrackPeak != null ||
            replayGainAlbumGainDb != null ||
            replayGainAlbumPeak != null

    fun needsBinaryFallback(): Boolean {
        return composer.isBlank() || discNumber <= 0 || year <= 0 || !hasReplayGain
    }
}

/**
 * Pure-Kotlin + MediaMetadataRetriever audio metadata tag inspector.
 *
 * Android's [MediaMetadataRetriever] often returns null for `COMPOSER`, `DISC_NUMBER`,
 * `DATE`, or `LABEL` on FLAC, ALAC/M4A, and ID3v2.4 files. This inspector combines
 * retriever tags with bounds-checked binary tag parsing so classical, soundtrack, and
 * multi-disc lossless collections always surface complete credits.
 */
object AudioTagInspector {

    private const val MAX_VORBIS_BLOCK_BYTES = 8 * 1024 * 1024
    private const val MAX_TAG_VALUE_BYTES = 256 * 1024
    private const val MAX_ID3_TAG_BYTES = 32 * 1024 * 1024
    private const val MAX_MP4_SCAN_BYTES = 2L * 1024L * 1024L * 1024L

    private val YEAR_REGEX = Regex("""\b(1[5-9]\d{2}|20\d{2}|21\d{2})\b""")
    private val ID3V1_GENRE_PREFIX = Regex("""^\(\d+\)\s*""")

    fun extractFromRetriever(retriever: MediaMetadataRetriever): ExtendedAudioTags {
        val composer = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER)
            ?.trim().orEmpty()
        val albumArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            ?.trim().orEmpty()
        val genre = cleanGenre(
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.trim().orEmpty()
        )
        val (discNumber, discTotal) = parseNumberAndTotal(
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)
        )
        val (trackNumber, trackTotal) = parseNumberAndTotal(
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
        )
        val rawYear = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.trim().orEmpty()
        val rawDate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.trim().orEmpty()
        val (year, releaseDate) = parseYearAndDate(rawYear, rawDate)

        return ExtendedAudioTags(
            composer = composer,
            discNumber = discNumber,
            discTotal = discTotal,
            trackNumber = trackNumber,
            trackTotal = trackTotal,
            year = year,
            releaseDate = releaseDate,
            albumArtist = albumArtist,
            genre = genre
        )
    }

    fun merge(primary: ExtendedAudioTags, fallback: ExtendedAudioTags): ExtendedAudioTags {
        val mergedReleaseDate = when {
            primary.releaseDate.length >= fallback.releaseDate.length && primary.releaseDate.isNotBlank() -> primary.releaseDate
            fallback.releaseDate.isNotBlank() -> fallback.releaseDate
            else -> primary.releaseDate
        }
        return ExtendedAudioTags(
            composer = primary.composer.ifBlank { fallback.composer },
            discNumber = if (primary.discNumber > 0) primary.discNumber else fallback.discNumber,
            discTotal = if (primary.discTotal > 0) primary.discTotal else fallback.discTotal,
            trackNumber = if (primary.trackNumber > 0) primary.trackNumber else fallback.trackNumber,
            trackTotal = if (primary.trackTotal > 0) primary.trackTotal else fallback.trackTotal,
            year = if (primary.year > 0) primary.year else fallback.year,
            releaseDate = mergedReleaseDate,
            albumArtist = primary.albumArtist.ifBlank { fallback.albumArtist },
            genre = primary.genre.ifBlank { fallback.genre },
            label = primary.label.ifBlank { fallback.label },
            replayGainTrackGainDb = primary.replayGainTrackGainDb ?: fallback.replayGainTrackGainDb,
            replayGainTrackPeak = primary.replayGainTrackPeak ?: fallback.replayGainTrackPeak,
            replayGainAlbumGainDb = primary.replayGainAlbumGainDb ?: fallback.replayGainAlbumGainDb,
            replayGainAlbumPeak = primary.replayGainAlbumPeak ?: fallback.replayGainAlbumPeak
        )
    }

    /**
     * Fast on-demand single-track live tag inspection for Track Details UI.
     * Supports local library SAF URIs, external ACTION_VIEW URIs, and downloaded offline cloud files.
     */
    suspend fun inspectTrack(
        context: Context,
        item: TrackWithDownload
    ): ExtendedAudioTags = withContext(Dispatchers.IO) {
        val offlineFile = item.download
            ?.takeIf { it.status == DownloadStatus.COMPLETED && !it.localFilePath.isNullOrBlank() }
            ?.localFilePath
            ?.let { File(it) }
            ?.takeIf { it.exists() && it.length() > 0L }

        val uri = when {
            offlineFile != null -> Uri.fromFile(offlineFile)
            item.track.sourceType == TrackOrigin.LOCAL -> Uri.parse(item.track.streamUri)
            else -> return@withContext ExtendedAudioTags()
        }

        val retrieverTags = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                if (offlineFile != null) {
                    retriever.setDataSource(offlineFile.absolutePath)
                } else {
                    retriever.setDataSource(context, uri)
                }
                extractFromRetriever(retriever)
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrDefault(ExtendedAudioTags())

        val binaryTags = runCatching {
            openStream(context, uri, offlineFile)?.use { stream ->
                parseStreamTags(stream)
            }
        }.getOrNull() ?: ExtendedAudioTags()

        merge(retrieverTags, binaryTags)
    }

    private fun openStream(context: Context, uri: Uri, offlineFile: File?): InputStream? {
        if (offlineFile != null) return FileInputStream(offlineFile)
        return when (uri.scheme?.lowercase(Locale.US)) {
            "content" -> context.contentResolver.openInputStream(uri)
            "file" -> uri.path?.let { p ->
                val f = File(p)
                if (f.exists() && f.isFile) FileInputStream(f) else null
            }
            else -> null
        }
    }

    /**
     * Bounds-checked pure-Kotlin binary tag parser supporting:
     * - FLAC (Vorbis Comment Block Type 4)
     * - ID3v2.3 / ID3v2.4 (MP3, AIFF, or ID3-wrapped FLAC)
     * - MP4 / M4A / ALAC (`moov -> udta -> meta -> ilst`)
     */
    fun parseStreamTags(inputStream: InputStream): ExtendedAudioTags {
        return runCatching {
            val probe = ByteArray(12)
            val read = readFully(inputStream, probe, 0, probe.size)
            if (read < 8) return ExtendedAudioTags()

            when {
                isFlacMagic(probe, 0) -> {
                    parseFlacTags(PrefixedInputStream(probe, 4, read - 4, inputStream))
                }
                probe[0] == 'I'.code.toByte() &&
                    probe[1] == 'D'.code.toByte() &&
                    probe[2] == '3'.code.toByte() &&
                    read >= 10 -> {
                    parseId3v2OrWrappedFlacTags(probe, read, inputStream)
                }
                probe[4] == 'f'.code.toByte() &&
                    probe[5] == 't'.code.toByte() &&
                    probe[6] == 'y'.code.toByte() &&
                    probe[7] == 'p'.code.toByte() -> {
                    parseMp4Tags(PrefixedInputStream(probe, 0, read, inputStream))
                }
                else -> ExtendedAudioTags()
            }
        }.getOrDefault(ExtendedAudioTags())
    }

    // -------------------------------------------------------------------------
    // FLAC (Vorbis Comment — Metadata Block Type 4)
    // -------------------------------------------------------------------------

    private fun parseFlacTags(stream: InputStream): ExtendedAudioTags {
        val header = ByteArray(4)
        var result = ExtendedAudioTags()

        while (readFully(stream, header, 0, 4) == 4) {
            val isLast = (header[0].toInt() and 0x80) != 0
            val blockType = header[0].toInt() and 0x7F
            val blockSize = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)

            if (blockSize < 0) break

            if (blockType == 4 && blockSize in 8..MAX_VORBIS_BLOCK_BYTES) {
                val payload = ByteArray(blockSize)
                if (readFully(stream, payload, 0, blockSize) != blockSize) break
                result = merge(result, parseVorbisCommentPayload(payload))
            } else {
                if (!skipExact(stream, blockSize.toLong())) break
            }

            if (isLast) break
        }
        return result
    }

    private fun parseVorbisCommentPayload(data: ByteArray): ExtendedAudioTags {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.remaining() < 8) return ExtendedAudioTags()

        val vendorLen = bb.int
        if (vendorLen < 0 || vendorLen > bb.remaining()) return ExtendedAudioTags()
        bb.position(bb.position() + vendorLen)

        if (bb.remaining() < 4) return ExtendedAudioTags()
        val commentCount = bb.int
        if (commentCount <= 0 || commentCount > 65_536) return ExtendedAudioTags()

        val composers = LinkedHashSet<String>()
        val genres = LinkedHashSet<String>()
        var discNumber = 0
        var discTotal = 0
        var trackNumber = 0
        var trackTotal = 0
        var rawYear = ""
        var rawDate = ""
        var albumArtist = ""
        var label = ""
        var rgTrackGain: Double? = null
        var rgTrackPeak: Double? = null
        var rgAlbumGain: Double? = null
        var rgAlbumPeak: Double? = null

        for (i in 0 until commentCount) {
            if (bb.remaining() < 4) break
            val len = bb.int
            if (len < 0 || len > bb.remaining()) break
            if (len > MAX_TAG_VALUE_BYTES) {
                bb.position(bb.position() + len)
                continue
            }
            val bytes = ByteArray(len)
            bb.get(bytes)

            val eqIdx = bytes.indexOf('='.code.toByte())
            if (eqIdx <= 0) continue

            val key = String(bytes, 0, eqIdx, Charsets.US_ASCII).trim().uppercase(Locale.US)
            val value = String(bytes, eqIdx + 1, bytes.size - eqIdx - 1, Charsets.UTF_8)
                .removePrefix("\uFEFF")
                .trim()
            if (value.isBlank()) continue

            when (key) {
                "COMPOSER" -> composers.add(value)
                "DISCNUMBER", "DISC", "PART_OF_SET" -> {
                    val (d, dt) = parseNumberAndTotal(value)
                    if (d > 0 && discNumber == 0) discNumber = d
                    if (dt > 0 && discTotal == 0) discTotal = dt
                }
                "DISCTOTAL", "TOTALDISCS" -> {
                    val dt = value.trim().toIntOrNull() ?: 0
                    if (dt > 0 && discTotal == 0) discTotal = dt
                }
                "TRACKNUMBER" -> {
                    val (t, tt) = parseNumberAndTotal(value)
                    if (t > 0 && trackNumber == 0) trackNumber = t
                    if (tt > 0 && trackTotal == 0) trackTotal = tt
                }
                "TRACKTOTAL", "TOTALTRACKS" -> {
                    val tt = value.trim().toIntOrNull() ?: 0
                    if (tt > 0 && trackTotal == 0) trackTotal = tt
                }
                "DATE", "RELEASEDATE" -> if (rawDate.isBlank()) rawDate = value
                "YEAR", "ORIGINALDATE", "ORIGINALYEAR" -> if (rawYear.isBlank()) rawYear = value
                "ALBUMARTIST", "ALBUM ARTIST" -> if (albumArtist.isBlank()) albumArtist = value
                "GENRE" -> genres.add(cleanGenre(value))
                "LABEL", "ORGANIZATION", "PUBLISHER" -> if (label.isBlank()) label = value
                "REPLAYGAIN_TRACK_GAIN" -> if (rgTrackGain == null) rgTrackGain = parseReplayGainDb(value)
                "REPLAYGAIN_TRACK_PEAK" -> if (rgTrackPeak == null) rgTrackPeak = parseReplayGainPeak(value)
                "REPLAYGAIN_ALBUM_GAIN" -> if (rgAlbumGain == null) rgAlbumGain = parseReplayGainDb(value)
                "REPLAYGAIN_ALBUM_PEAK" -> if (rgAlbumPeak == null) rgAlbumPeak = parseReplayGainPeak(value)
            }
        }

        val (year, releaseDate) = parseYearAndDate(rawYear, rawDate)
        return ExtendedAudioTags(
            composer = composers.joinToString(", "),
            discNumber = discNumber,
            discTotal = discTotal,
            trackNumber = trackNumber,
            trackTotal = trackTotal,
            year = year,
            releaseDate = releaseDate,
            albumArtist = albumArtist,
            genre = genres.filter { it.isNotBlank() }.joinToString(", "),
            label = label,
            replayGainTrackGainDb = rgTrackGain,
            replayGainTrackPeak = rgTrackPeak,
            replayGainAlbumGainDb = rgAlbumGain,
            replayGainAlbumPeak = rgAlbumPeak
        )
    }

    // -------------------------------------------------------------------------
    // ID3v2.3 / ID3v2.4 (MP3 / AIFF / ID3-wrapped FLAC)
    // -------------------------------------------------------------------------

    private fun parseId3v2OrWrappedFlacTags(
        probe: ByteArray,
        probeLen: Int,
        stream: InputStream
    ): ExtendedAudioTags {
        val majorVersion = probe[3].toInt() and 0xFF
        val flags = probe[5].toInt() and 0xFF
        val tagSize = syncSafeInt(probe[6], probe[7], probe[8], probe[9])
        if (majorVersion !in 3..4 || tagSize <= 0 || tagSize > MAX_ID3_TAG_BYTES) {
            return ExtendedAudioTags()
        }

        val buffered = PrefixedInputStream(probe, 10, probeLen - 10, stream)
        var remaining = tagSize

        if ((flags and 0x40) != 0 && remaining >= 4) {
            val extHeader = ByteArray(4)
            if (readFully(buffered, extHeader, 0, 4) != 4) return ExtendedAudioTags()
            remaining -= 4
            val extSize = if (majorVersion == 4) {
                (syncSafeInt(extHeader[0], extHeader[1], extHeader[2], extHeader[3]) - 4).coerceAtLeast(0)
            } else {
                ByteBuffer.wrap(extHeader).order(ByteOrder.BIG_ENDIAN).int.coerceAtLeast(0)
            }
            if (extSize > remaining || !skipExact(buffered, extSize.toLong())) return ExtendedAudioTags()
            remaining -= extSize
        }

        var composer = ""
        var discNumber = 0
        var discTotal = 0
        var trackNumber = 0
        var trackTotal = 0
        var rawYear = ""
        var rawDate = ""
        var albumArtist = ""
        var genre = ""
        var label = ""
        var rgTrackGain: Double? = null
        var rgTrackPeak: Double? = null
        var rgAlbumGain: Double? = null
        var rgAlbumPeak: Double? = null

        val frameHeader = ByteArray(10)
        while (remaining >= 10) {
            if (readFully(buffered, frameHeader, 0, 10) != 10) {
                remaining = 0
                break
            }
            remaining -= 10
            if (frameHeader[0].toInt() == 0 && frameHeader[1].toInt() == 0) break

            val frameId = String(frameHeader, 0, 4, Charsets.US_ASCII)
            val rawFrameSize = if (majorVersion == 4) {
                syncSafeInt(frameHeader[4], frameHeader[5], frameHeader[6], frameHeader[7])
            } else {
                ByteBuffer.wrap(frameHeader, 4, 4).order(ByteOrder.BIG_ENDIAN).int
            }
            val frameFlagsLow = frameHeader[9].toInt() and 0xFF
            if (rawFrameSize <= 0 || rawFrameSize > remaining) break

            val isTarget = frameId in setOf(
                "TCOM", "TPOS", "TRCK", "TDRC", "TYER", "TDOR", "TPE2", "TCON", "TPUB", "TXXX"
            )
            if (isTarget && rawFrameSize <= MAX_TAG_VALUE_BYTES) {
                val frameData = ByteArray(rawFrameSize)
                if (readFully(buffered, frameData, 0, rawFrameSize) != rawFrameSize) {
                    remaining = 0
                    break
                }
                val payload = stripId3v24FrameFormatBytes(frameData, majorVersion, frameFlagsLow)
                if (frameId == "TXXX") {
                    decodeId3TxxxFrame(payload)?.let { (desc, value) ->
                        when (desc.lowercase(Locale.US)) {
                            "replaygain_track_gain" -> if (rgTrackGain == null) rgTrackGain = parseReplayGainDb(value)
                            "replaygain_track_peak" -> if (rgTrackPeak == null) rgTrackPeak = parseReplayGainPeak(value)
                            "replaygain_album_gain" -> if (rgAlbumGain == null) rgAlbumGain = parseReplayGainDb(value)
                            "replaygain_album_peak" -> if (rgAlbumPeak == null) rgAlbumPeak = parseReplayGainPeak(value)
                        }
                    }
                } else {
                    val decoded = decodeId3TextFrame(payload)
                    if (decoded.isNotBlank()) {
                        when (frameId) {
                            "TCOM" -> if (composer.isBlank()) composer = decoded
                            "TPOS" -> {
                                val (d, dt) = parseNumberAndTotal(decoded)
                                if (d > 0 && discNumber == 0) discNumber = d
                                if (dt > 0 && discTotal == 0) discTotal = dt
                            }
                            "TRCK" -> {
                                val (t, tt) = parseNumberAndTotal(decoded)
                                if (t > 0 && trackNumber == 0) trackNumber = t
                                if (tt > 0 && trackTotal == 0) trackTotal = tt
                            }
                            "TDRC" -> if (rawDate.isBlank()) rawDate = decoded
                            "TYER", "TDOR" -> if (rawYear.isBlank()) rawYear = decoded
                            "TPE2" -> if (albumArtist.isBlank()) albumArtist = decoded
                            "TCON" -> if (genre.isBlank()) genre = cleanGenre(decoded)
                            "TPUB" -> if (label.isBlank()) label = decoded
                        }
                    }
                }
            } else {
                if (!skipExact(buffered, rawFrameSize.toLong())) {
                    remaining = 0
                    break
                }
            }
            remaining -= rawFrameSize
        }

        val (year, releaseDate) = parseYearAndDate(rawYear, rawDate)
        val id3Tags = ExtendedAudioTags(
            composer = composer,
            discNumber = discNumber,
            discTotal = discTotal,
            trackNumber = trackNumber,
            trackTotal = trackTotal,
            year = year,
            releaseDate = releaseDate,
            albumArtist = albumArtist,
            genre = genre,
            label = label,
            replayGainTrackGainDb = rgTrackGain,
            replayGainTrackPeak = rgTrackPeak,
            replayGainAlbumGainDb = rgAlbumGain,
            replayGainAlbumPeak = rgAlbumPeak
        )

        // Check for ID3-wrapped FLAC stream after padding
        if (remaining > 0 && !skipExact(buffered, remaining.toLong())) return id3Tags
        val postId3 = ByteArray(4)
        if (readFully(buffered, postId3, 0, 4) == 4 && isFlacMagic(postId3, 0)) {
            return merge(id3Tags, parseFlacTags(buffered))
        }
        return id3Tags
    }

    private fun decodeId3TxxxFrame(payload: ByteArray): Pair<String, String>? {
        if (payload.size <= 2) return null
        val encoding = payload[0].toInt() and 0xFF
        val (descBytesEnd, valueStart) = if (encoding == 1 || encoding == 2) {
            var sep = -1
            var i = 1
            while (i + 1 < payload.size) {
                if (payload[i] == 0.toByte() && payload[i + 1] == 0.toByte()) {
                    sep = i
                    break
                }
                i += 2
            }
            if (sep <= 1) return null
            sep to (sep + 2)
        } else {
            var sep = -1
            for (i in 1 until payload.size) {
                if (payload[i] == 0.toByte()) {
                    sep = i
                    break
                }
            }
            if (sep <= 1) return null
            sep to (sep + 1)
        }
        if (valueStart >= payload.size) return null

        val desc = decodeEncodedSlice(payload, encoding, 1, descBytesEnd - 1)
            .trim('\u0000', ' ', '\t')
        val value = decodeEncodedSlice(payload, encoding, valueStart, payload.size - valueStart)
            .trim('\u0000', ' ', '\t')
        if (desc.isBlank() || value.isBlank()) return null
        return desc to value
    }

    private fun decodeEncodedSlice(
        bytes: ByteArray,
        encoding: Int,
        offset: Int,
        length: Int
    ): String {
        if (length <= 0) return ""
        return when (encoding) {
            0 -> String(bytes, offset, length, Charsets.ISO_8859_1)
            1 -> decodeUtf16WithBom(bytes, offset, length)
            2 -> String(bytes, offset, length, Charsets.UTF_16BE)
            3 -> String(bytes, offset, length, Charsets.UTF_8)
            else -> String(bytes, offset, length, Charsets.UTF_8)
        }
    }

    private fun decodeId3TextFrame(payload: ByteArray): String {
        if (payload.size <= 1) return ""
        val encoding = payload[0].toInt() and 0xFF
        val raw = decodeEncodedSlice(payload, encoding, 1, payload.size - 1)
        // ID3v2.4 supports null-separated multi-values (e.g., multiple composers)
        return raw.split('\u0000')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(", ")
    }

    private fun decodeUtf16WithBom(bytes: ByteArray, offset: Int, length: Int): String {
        if (length <= 0) return ""
        return if (length >= 2 && bytes[offset] == 0xFF.toByte() && bytes[offset + 1] == 0xFE.toByte()) {
            String(bytes, offset + 2, length - 2, Charsets.UTF_16LE)
        } else if (length >= 2 && bytes[offset] == 0xFE.toByte() && bytes[offset + 1] == 0xFF.toByte()) {
            String(bytes, offset + 2, length - 2, Charsets.UTF_16BE)
        } else {
            String(bytes, offset, length, Charset.forName("UTF-16"))
        }
    }

    private fun stripId3v24FrameFormatBytes(
        frameData: ByteArray,
        majorVersion: Int,
        frameFlagsLow: Int
    ): ByteArray {
        var data = frameData
        if (majorVersion == 4) {
            if ((frameFlagsLow and 0x02) != 0) {
                data = deunsynchronise(data)
            }
            if ((frameFlagsLow and 0x01) != 0 && data.size > 4) {
                data = data.copyOfRange(4, data.size)
            }
        }
        return data
    }

    private fun deunsynchronise(input: ByteArray): ByteArray {
        val out = ByteArray(input.size)
        var outIdx = 0
        var i = 0
        while (i < input.size) {
            val b = input[i]
            out[outIdx++] = b
            if (b == 0xFF.toByte() && i + 1 < input.size && input[i + 1] == 0x00.toByte()) {
                i += 2
            } else {
                i += 1
            }
        }
        return out.copyOf(outIdx)
    }

    // -------------------------------------------------------------------------
    // MP4 / M4A / ALAC (`moov -> udta -> meta -> ilst`)
    // -------------------------------------------------------------------------

    private fun parseMp4Tags(stream: InputStream): ExtendedAudioTags {
        return walkMp4Container(stream, MAX_MP4_SCAN_BYTES)
    }

    private fun walkMp4Container(stream: InputStream, limitBytes: Long): ExtendedAudioTags {
        var consumed = 0L
        val header = ByteArray(8)
        var acc = ExtendedAudioTags()

        while (consumed + 8 <= limitBytes) {
            val read = readFully(stream, header, 0, 8)
            if (read < 8) break

            val size32 = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
            val type = String(header, 4, 4, Charsets.ISO_8859_1)

            var headerSize = 8L
            var boxSize = size32
            if (size32 == 1L) {
                val ext = ByteArray(8)
                if (readFully(stream, ext, 0, 8) < 8) break
                boxSize = ByteBuffer.wrap(ext).order(ByteOrder.BIG_ENDIAN).long
                headerSize = 16L
            } else if (size32 == 0L) {
                boxSize = limitBytes - consumed
            }

            if (boxSize < headerSize) break
            val payloadSize = (boxSize - headerSize).coerceAtMost(limitBytes - consumed - headerSize)
            consumed += headerSize

            when (type) {
                "moov", "udta" -> {
                    acc = merge(acc, walkMp4Container(stream, payloadSize))
                }
                "meta" -> {
                    if (payloadSize >= 4) {
                        val versionFlags = ByteArray(4)
                        if (readFully(stream, versionFlags, 0, 4) == 4) {
                            acc = merge(acc, walkMp4Container(stream, payloadSize - 4))
                        }
                    } else {
                        skipExact(stream, payloadSize)
                    }
                }
                "ilst" -> {
                    if (payloadSize in 8..MAX_VORBIS_BLOCK_BYTES) {
                        val ilstData = ByteArray(payloadSize.toInt())
                        if (readFully(stream, ilstData, 0, ilstData.size) == ilstData.size) {
                            acc = merge(acc, parseMp4Ilst(ilstData))
                        }
                    } else {
                        skipExact(stream, payloadSize)
                    }
                }
                else -> {
                    if (!skipExact(stream, payloadSize)) break
                }
            }
            consumed += payloadSize
        }
        return acc
    }

    private fun parseMp4Ilst(ilst: ByteArray): ExtendedAudioTags {
        var pos = 0
        var composer = ""
        var discNumber = 0
        var discTotal = 0
        var trackNumber = 0
        var trackTotal = 0
        var rawDate = ""
        var albumArtist = ""
        var genre = ""
        var rgTrackGain: Double? = null
        var rgTrackPeak: Double? = null
        var rgAlbumGain: Double? = null
        var rgAlbumPeak: Double? = null

        while (pos + 8 <= ilst.size) {
            val atomSize = ByteBuffer.wrap(ilst, pos, 4).order(ByteOrder.BIG_ENDIAN).int
            if (atomSize < 8 || pos + atomSize > ilst.size) break
            val b0 = ilst[pos + 4].toInt() and 0xFF
            val atomType = String(ilst, pos + 4, 4, Charsets.ISO_8859_1)

            if (atomType == "----") {
                val freeform = parseMp4FreeformAtom(ilst, pos + 8, pos + atomSize)
                if (freeform != null) {
                    val (name, value) = freeform
                    when (name.lowercase(Locale.US)) {
                        "replaygain_track_gain" -> if (rgTrackGain == null) rgTrackGain = parseReplayGainDb(value)
                        "replaygain_track_peak" -> if (rgTrackPeak == null) rgTrackPeak = parseReplayGainPeak(value)
                        "replaygain_album_gain" -> if (rgAlbumGain == null) rgAlbumGain = parseReplayGainDb(value)
                        "replaygain_album_peak" -> if (rgAlbumPeak == null) rgAlbumPeak = parseReplayGainPeak(value)
                    }
                }
            } else {
                val dataPayload = findMp4DataAtomPayload(ilst, pos + 8, pos + atomSize)
                if (dataPayload != null) {
                    when {
                        // ©wrt (Composer)
                        b0 == 0xA9 && ilst[pos + 5] == 'w'.code.toByte() &&
                            ilst[pos + 6] == 'r'.code.toByte() && ilst[pos + 7] == 't'.code.toByte() -> {
                            val text = String(dataPayload, Charsets.UTF_8).trim()
                            if (text.isNotBlank() && composer.isBlank()) composer = text
                        }
                        // ©day (Release Date / Year)
                        b0 == 0xA9 && ilst[pos + 5] == 'd'.code.toByte() &&
                            ilst[pos + 6] == 'a'.code.toByte() && ilst[pos + 7] == 'y'.code.toByte() -> {
                            val text = String(dataPayload, Charsets.UTF_8).trim()
                            if (text.isNotBlank() && rawDate.isBlank()) rawDate = text
                        }
                        // ©gen (Genre)
                        b0 == 0xA9 && ilst[pos + 5] == 'g'.code.toByte() &&
                            ilst[pos + 6] == 'e'.code.toByte() && ilst[pos + 7] == 'n'.code.toByte() -> {
                            val text = cleanGenre(String(dataPayload, Charsets.UTF_8).trim())
                            if (text.isNotBlank() && genre.isBlank()) genre = text
                        }
                        // aART (Album Artist)
                        atomType == "aART" -> {
                            val text = String(dataPayload, Charsets.UTF_8).trim()
                            if (text.isNotBlank() && albumArtist.isBlank()) albumArtist = text
                        }
                        // disk (bytes 2..3 = discNumber, bytes 4..5 = discTotal)
                        atomType == "disk" && dataPayload.size >= 4 -> {
                            val bb = ByteBuffer.wrap(dataPayload).order(ByteOrder.BIG_ENDIAN)
                            bb.short // padding
                            val d = bb.short.toInt() and 0xFFFF
                            val dt = if (dataPayload.size >= 6) bb.short.toInt() and 0xFFFF else 0
                            if (d > 0 && discNumber == 0) discNumber = d
                            if (dt > 0 && discTotal == 0) discTotal = dt
                        }
                        // trkn (bytes 2..3 = trackNumber, bytes 4..5 = trackTotal)
                        atomType == "trkn" && dataPayload.size >= 4 -> {
                            val bb = ByteBuffer.wrap(dataPayload).order(ByteOrder.BIG_ENDIAN)
                            bb.short // padding
                            val t = bb.short.toInt() and 0xFFFF
                            val tt = if (dataPayload.size >= 6) bb.short.toInt() and 0xFFFF else 0
                            if (t > 0 && trackNumber == 0) trackNumber = t
                            if (tt > 0 && trackTotal == 0) trackTotal = tt
                        }
                    }
                }
            }
            pos += atomSize
        }

        val (year, releaseDate) = parseYearAndDate("", rawDate)
        return ExtendedAudioTags(
            composer = composer,
            discNumber = discNumber,
            discTotal = discTotal,
            trackNumber = trackNumber,
            trackTotal = trackTotal,
            year = year,
            releaseDate = releaseDate,
            albumArtist = albumArtist,
            genre = genre,
            replayGainTrackGainDb = rgTrackGain,
            replayGainTrackPeak = rgTrackPeak,
            replayGainAlbumGainDb = rgAlbumGain,
            replayGainAlbumPeak = rgAlbumPeak
        )
    }

    private fun parseMp4FreeformAtom(buf: ByteArray, start: Int, end: Int): Pair<String, String>? {
        var pos = start
        var name = ""
        var value = ""
        while (pos + 8 <= end) {
            val size = ByteBuffer.wrap(buf, pos, 4).order(ByteOrder.BIG_ENDIAN).int
            if (size < 8 || pos + size > end) break
            val type = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
            when (type) {
                "name" -> if (size > 12) {
                    name = String(buf, pos + 12, size - 12, Charsets.UTF_8).trim()
                }
                "data" -> if (size > 16) {
                    value = String(buf, pos + 16, size - 16, Charsets.UTF_8).trim()
                }
            }
            pos += size
        }
        return if (name.isNotBlank() && value.isNotBlank()) name to value else null
    }

    private fun findMp4DataAtomPayload(buf: ByteArray, start: Int, end: Int): ByteArray? {
        var pos = start
        while (pos + 8 <= end) {
            val size = ByteBuffer.wrap(buf, pos, 4).order(ByteOrder.BIG_ENDIAN).int
            if (size < 8 || pos + size > end) break
            val type = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
            if (type == "data" && size > 16) {
                return buf.copyOfRange(pos + 16, pos + size)
            }
            pos += size
        }
        return null
    }

    // -------------------------------------------------------------------------
    // Shared Normalization Helpers
    // -------------------------------------------------------------------------

    internal fun parseReplayGainDb(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .replace(',', '.')
            .replace(Regex("""(?i)\s*dB\s*$"""), "")
            .trim()
        val parsed = cleaned.toDoubleOrNull() ?: return null
        if (!parsed.isFinite() || parsed < -60.0 || parsed > 60.0) return null
        return parsed
    }

    internal fun parseReplayGainPeak(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().replace(',', '.').trim()
        val parsed = cleaned.toDoubleOrNull() ?: return null
        if (!parsed.isFinite() || parsed <= 0.0 || parsed > 16.0) return null
        return parsed
    }

    internal fun parseNumberAndTotal(raw: String?): Pair<Int, Int> {
        if (raw.isNullOrBlank()) return 0 to 0
        val cleaned = raw.trim()
        val parts = cleaned.split('/')
        val number = parts.getOrNull(0)?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val total = parts.getOrNull(1)?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        return number to total
    }

    internal fun parseYearAndDate(rawYear: String, rawDate: String): Pair<Int, String> {
        val dateCandidate = rawDate.trim()
        val yearCandidate = rawYear.trim()

        val parsedYear = extractFourDigitYear(yearCandidate)
            .takeIf { it > 0 }
            ?: extractFourDigitYear(dateCandidate)

        val formattedDate = normalizeDisplayDate(dateCandidate, parsedYear)
        return parsedYear to formattedDate
    }

    private fun extractFourDigitYear(raw: String): Int {
        if (raw.isBlank()) return 0
        YEAR_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        if (raw.length >= 4) {
            raw.substring(0, 4).toIntOrNull()?.takeIf { it in 1500..2199 }?.let { return it }
        }
        return 0
    }

    private fun normalizeDisplayDate(rawDate: String, fallbackYear: Int): String {
        val trimmed = rawDate.trim()
        if (trimmed.isBlank()) return if (fallbackYear > 0) fallbackYear.toString() else ""
        // Clean ISO timestamps like "2023-10-14T00:00:00Z" -> "2023-10-14"
        val isoDate = trimmed.substringBefore('T').substringBefore(' ').trim()
        // Format compact YYYYMMDD ("20231014") -> "2023-10-14"
        if (isoDate.length == 8 && isoDate.all { it.isDigit() }) {
            return "${isoDate.substring(0, 4)}-${isoDate.substring(4, 6)}-${isoDate.substring(6, 8)}"
        }
        if (isoDate.matches(Regex("""\d{4}-\d{2}-\d{2}""")) || isoDate.matches(Regex("""\d{4}-\d{2}"""))) {
            return isoDate
        }
        return if (fallbackYear > 0) fallbackYear.toString() else trimmed
    }

    private fun cleanGenre(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val stripped = ID3V1_GENRE_PREFIX.replace(trimmed, "").trim()
        return stripped.ifBlank { trimmed }
    }

    private fun isFlacMagic(buf: ByteArray, offset: Int): Boolean {
        return buf.size >= offset + 4 &&
            buf[offset] == 'f'.code.toByte() &&
            buf[offset + 1] == 'L'.code.toByte() &&
            buf[offset + 2] == 'a'.code.toByte() &&
            buf[offset + 3] == 'C'.code.toByte()
    }

    private fun syncSafeInt(b0: Byte, b1: Byte, b2: Byte, b3: Byte): Int {
        return ((b0.toInt() and 0x7F) shl 21) or
            ((b1.toInt() and 0x7F) shl 14) or
            ((b2.toInt() and 0x7F) shl 7) or
            (b3.toInt() and 0x7F)
    }

    private fun readFully(stream: InputStream, dest: ByteArray, offset: Int, length: Int): Int {
        var total = 0
        while (total < length) {
            val r = stream.read(dest, offset + total, length - total)
            if (r <= 0) break
            total += r
        }
        return total
    }

    private fun skipExact(stream: InputStream, bytes: Long): Boolean {
        var remaining = bytes
        val discard = ByteArray(4096)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val toRead = minOf(remaining, discard.size.toLong()).toInt()
                val r = stream.read(discard, 0, toRead)
                if (r <= 0) return false
                remaining -= r
            }
        }
        return true
    }

    private class PrefixedInputStream(
        private val prefix: ByteArray,
        private var pos: Int,
        remaining: Int,
        private val delegate: InputStream
    ) : InputStream() {
        private val end = pos + remaining

        override fun read(): Int {
            return if (pos < end) prefix[pos++].toInt() and 0xFF else delegate.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            if (pos < end) {
                val count = minOf(len, end - pos)
                System.arraycopy(prefix, pos, b, off, count)
                pos += count
                return count
            }
            return delegate.read(b, off, len)
        }

        override fun skip(n: Long): Long {
            if (n <= 0L) return 0L
            if (pos < end) {
                val count = minOf(n, (end - pos).toLong()).toInt()
                pos += count
                return count.toLong()
            }
            return delegate.skip(n)
        }
    }
}
