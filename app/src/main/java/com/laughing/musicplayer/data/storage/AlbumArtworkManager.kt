package com.laughing.musicplayer.data.storage

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import coil.Coil
import coil.annotation.ExperimentalCoilApi
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.data.local.TrackDao
import com.laughing.musicplayer.ui.theme.ArtworkEffectsCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

data class ArtworkCandidate(
    val id: String,
    val title: String,
    val subtitle: String,
    val sourceLabel: String,
    val thumbnailUrl: String? = null,
    val fullUrl: String? = null,
    val localUri: String? = null,
    val embeddedBytes: ByteArray? = null,
    val releaseMbid: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ArtworkCandidate) return false
        return id == other.id && thumbnailUrl == other.thumbnailUrl && fullUrl == other.fullUrl && localUri == other.localUri
    }

    override fun hashCode(): Int = id.hashCode()
}

sealed interface ArtworkSearchState {
    data object Idle : ArtworkSearchState
    data object Searching : ArtworkSearchState
    data class Results(val candidates: List<ArtworkCandidate>, val queryUsed: String) : ArtworkSearchState
    data class Error(val messageVi: String) : ArtworkSearchState
}

sealed interface ArtworkApplyResult {
    data class Success(
        val artworkUri: String?,
        val updatedCount: Int,
        val embeddedInFile: Boolean,
        val messageVi: String
    ) : ArtworkApplyResult

    data class RequiresPermission(
        val intentSender: IntentSender,
        val messageVi: String
    ) : ArtworkApplyResult

    data class Error(val messageVi: String) : ArtworkApplyResult
}

/**
 * Pure-Kotlin helper for validating/downscaling cover art and embedding pictures safely into
 * writable local MP3 (ID3v2 APIC), FLAC (METADATA_BLOCK_PICTURE), and M4A (covr atom) files.
 * Always writes via a temporary file and atomically swaps only after verification.
 */
object SafeArtworkEmbedder {

    fun isSupportedFormat(format: AudioFormat): Boolean {
        return format == AudioFormat.MP3 || format == AudioFormat.FLAC || format == AudioFormat.M4A || format == AudioFormat.AAC
    }

    fun embedCoverInFile(file: File, format: AudioFormat, jpegBytes: ByteArray): Boolean {
        if (!file.exists() || !file.isFile || !file.canWrite() || jpegBytes.isEmpty()) return false
        val tempFile = File(file.parentFile ?: return false, ".${file.name}.art_tmp_${System.nanoTime()}")
        return try {
            val wrote = when (format) {
                AudioFormat.MP3 -> writeMp3Apic(file, tempFile, jpegBytes)
                AudioFormat.FLAC -> writeFlacPicture(file, tempFile, jpegBytes)
                AudioFormat.M4A, AudioFormat.AAC -> writeMp4CoverAtom(file, tempFile, jpegBytes)
                else -> false
            }
            if (!wrote || !tempFile.exists() || tempFile.length() == 0L) {
                tempFile.delete()
                return false
            }
            if (tempFile.renameTo(file)) {
                true
            } else {
                tempFile.copyTo(file, overwrite = true)
                tempFile.delete()
                true
            }
        } catch (_: Throwable) {
            runCatching { tempFile.delete() }
            false
        }
    }

    internal fun buildId3v23ApicFrame(jpegBytes: ByteArray): ByteArray {
        val mimeBytes = "image/jpeg".toByteArray(Charsets.ISO_8859_1)
        val payload = ByteArrayOutputStream()
        payload.write(0x00) // ISO-8859-1 text encoding
        payload.write(mimeBytes)
        payload.write(0x00) // null terminator for MIME
        payload.write(0x03) // picture type 3 = Front Cover
        payload.write(0x00) // empty description null terminator
        payload.write(jpegBytes)
        val body = payload.toByteArray()

        val header = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN)
        header.put("APIC".toByteArray(Charsets.ISO_8859_1))
        header.putInt(body.size)
        header.putShort(0)
        return header.array() + body
    }

    internal fun writeMp3Apic(source: File, dest: File, jpegBytes: ByteArray): Boolean {
        val all = source.readBytes()
        val apicFrame = buildId3v23ApicFrame(jpegBytes)
        val out = ByteArrayOutputStream()

        if (all.size >= 10 && all[0] == 'I'.code.toByte() && all[1] == 'D'.code.toByte() && all[2] == '3'.code.toByte()) {
            val major = all[3].toInt() and 0xFF
            val minor = all[4].toInt() and 0xFF
            val flags = all[5].toInt() and 0xFF
            val tagSize = decodeSyncSafe(all, 6)
            val tagEnd = (10 + tagSize).coerceAtMost(all.size)
            val audioStart = tagEnd
            val framesOut = ByteArrayOutputStream()

            // Parse existing frames, keeping everything except APIC/PIC
            var pos = 10
            if ((flags and 0x40) != 0 && pos + 4 <= tagEnd) {
                val extSize = if (major == 4) decodeSyncSafe(all, pos) else ByteBuffer.wrap(all, pos, 4).int
                pos = (pos + extSize.coerceAtLeast(4)).coerceAtMost(tagEnd)
            }
            if (major in 3..4) {
                while (pos + 10 <= tagEnd) {
                    val frameId = String(all, pos, 4, Charsets.ISO_8859_1)
                    if (frameId.all { it == '\u0000' }) break
                    val frameSize = if (major == 4) {
                        decodeSyncSafe(all, pos + 4)
                    } else {
                        ByteBuffer.wrap(all, pos + 4, 4).order(ByteOrder.BIG_ENDIAN).int
                    }
                    if (frameSize <= 0 || pos + 10 + frameSize > tagEnd) break
                    if (frameId != "APIC") {
                        framesOut.write(all, pos, 10 + frameSize)
                    }
                    pos += 10 + frameSize
                }
            }
            framesOut.write(apicFrame)
            val newFrames = framesOut.toByteArray()
            out.write("ID3".toByteArray(Charsets.ISO_8859_1))
            out.write(if (major == 4) 4 else 3)
            out.write(minor)
            out.write(0)
            out.write(encodeSyncSafe(newFrames.size))
            out.write(newFrames)
            out.write(all, audioStart, all.size - audioStart)
        } else {
            out.write("ID3".toByteArray(Charsets.ISO_8859_1))
            out.write(3)
            out.write(0)
            out.write(0)
            out.write(encodeSyncSafe(apicFrame.size))
            out.write(apicFrame)
            out.write(all)
        }
        dest.writeBytes(out.toByteArray())
        return true
    }

    internal fun buildFlacPictureBlockBody(jpegBytes: ByteArray, width: Int = 0, height: Int = 0): ByteArray {
        val mime = "image/jpeg".toByteArray(Charsets.US_ASCII)
        val bb = ByteBuffer.allocate(32 + mime.size + jpegBytes.size).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(3) // Front Cover
        bb.putInt(mime.size)
        bb.put(mime)
        bb.putInt(0) // description length
        bb.putInt(width)
        bb.putInt(height)
        bb.putInt(24) // color depth
        bb.putInt(0) // indexed colors
        bb.putInt(jpegBytes.size)
        bb.put(jpegBytes)
        return bb.array()
    }

    internal fun writeFlacPicture(source: File, dest: File, jpegBytes: ByteArray): Boolean {
        val all = source.readBytes()
        if (all.size < 8 || String(all, 0, 4, Charsets.US_ASCII) != "fLaC") return false

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
        val picBody = buildFlacPictureBlockBody(jpegBytes, bounds.outWidth.coerceAtLeast(0), bounds.outHeight.coerceAtLeast(0))

        val keptBlocks = mutableListOf<Pair<Int, ByteArray>>()
        var pos = 4
        var reachedLast = false
        while (!reachedLast && pos + 4 <= all.size) {
            val headerByte = all[pos].toInt() and 0xFF
            reachedLast = (headerByte and 0x80) != 0
            val blockType = headerByte and 0x7F
            val blockLen = ((all[pos + 1].toInt() and 0xFF) shl 16) or
                ((all[pos + 2].toInt() and 0xFF) shl 8) or
                (all[pos + 3].toInt() and 0xFF)
            pos += 4
            if (pos + blockLen > all.size) return false
            if (blockType != 6) {
                keptBlocks.add(blockType to all.copyOfRange(pos, pos + blockLen))
            }
            pos += blockLen
        }
        keptBlocks.add(6 to picBody)

        FileOutputStream(dest).use { fos ->
            fos.write("fLaC".toByteArray(Charsets.US_ASCII))
            keptBlocks.forEachIndexed { idx, (type, body) ->
                val isLast = idx == keptBlocks.lastIndex
                val first = (if (isLast) 0x80 else 0x00) or (type and 0x7F)
                val len = body.size
                fos.write(byteArrayOf(
                    first.toByte(),
                    ((len ushr 16) and 0xFF).toByte(),
                    ((len ushr 8) and 0xFF).toByte(),
                    (len and 0xFF).toByte()
                ))
                fos.write(body)
            }
            fos.write(all, pos, all.size - pos)
        }
        return true
    }

    /**
     * Safely writes or replaces `covr` atom inside `moov.udta.meta.ilst` for MP4/M4A files.
     * Rewrites `stco` / `co64` chunk offsets when `moov` appears before `mdat`.
     * Returns false without modifying the source file if box layout is unsupported.
     */
    internal fun writeMp4CoverAtom(source: File, dest: File, jpegBytes: ByteArray): Boolean {
        val data = source.readBytes()
        val topBoxes = parseMp4Boxes(data, 0, data.size) ?: return false
        val moovBox = topBoxes.firstOrNull { it.type == "moov" } ?: return false
        val mdatBox = topBoxes.firstOrNull { it.type == "mdat" }

        val newCovrBox = buildMp4Box("covr", buildMp4DataAtom(13, jpegBytes))
        val oldMoovPayload = data.copyOfRange(moovBox.payloadStart, moovBox.end)
        val updatedMoovPayload = upsertCovrInMoov(oldMoovPayload, newCovrBox) ?: return false
        val delta = updatedMoovPayload.size - oldMoovPayload.size

        val finalMoovPayload = if (mdatBox != null && moovBox.start < mdatBox.start && delta != 0) {
            shiftChunkOffsets(updatedMoovPayload, delta)
        } else {
            updatedMoovPayload
        }

        FileOutputStream(dest).use { fos ->
            for (box in topBoxes) {
                if (box.type == "moov") {
                    fos.write(buildMp4Box("moov", finalMoovPayload))
                } else {
                    fos.write(data, box.start, box.end - box.start)
                }
            }
        }
        return true
    }

    private data class Mp4Box(val type: String, val start: Int, val payloadStart: Int, val end: Int)

    private fun parseMp4Boxes(data: ByteArray, start: Int, end: Int): List<Mp4Box>? {
        val boxes = mutableListOf<Mp4Box>()
        var pos = start
        while (pos + 8 <= end) {
            val size32 = ByteBuffer.wrap(data, pos, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
            val type = String(data, pos + 4, 4, Charsets.ISO_8859_1)
            val headerSize: Int
            val boxSize: Long
            if (size32 == 1L) {
                if (pos + 16 > end) return null
                boxSize = ByteBuffer.wrap(data, pos + 8, 8).order(ByteOrder.BIG_ENDIAN).long
                headerSize = 16
            } else if (size32 == 0L) {
                boxSize = (end - pos).toLong()
                headerSize = 8
            } else {
                boxSize = size32
                headerSize = 8
            }
            if (boxSize < headerSize || pos + boxSize > end) return null
            boxes.add(Mp4Box(type, pos, pos + headerSize, (pos + boxSize).toInt()))
            pos = (pos + boxSize).toInt()
        }
        return if (pos == end) boxes else null
    }

    private fun upsertCovrInMoov(moovPayload: ByteArray, covrBox: ByteArray): ByteArray? {
        val children = parseMp4Boxes(moovPayload, 0, moovPayload.size) ?: return null
        val udta = children.firstOrNull { it.type == "udta" }
        val newUdtaPayload: ByteArray = if (udta != null) {
            val udtaPayload = moovPayload.copyOfRange(udta.payloadStart, udta.end)
            val udtaChildren = parseMp4Boxes(udtaPayload, 0, udtaPayload.size) ?: return null
            val meta = udtaChildren.firstOrNull { it.type == "meta" }
            val newMetaBox = if (meta != null && meta.end - meta.payloadStart >= 4) {
                val metaVersionFlags = udtaPayload.copyOfRange(meta.payloadStart, meta.payloadStart + 4)
                val metaChildren = parseMp4Boxes(udtaPayload, meta.payloadStart + 4, meta.end) ?: return null
                val ilst = metaChildren.firstOrNull { it.type == "ilst" }
                val newIlstBox = if (ilst != null) {
                    val ilstChildren = parseMp4Boxes(udtaPayload, ilst.payloadStart, ilst.end) ?: return null
                    val out = ByteArrayOutputStream()
                    for (item in ilstChildren) {
                        if (item.type != "covr") out.write(udtaPayload, item.start, item.end - item.start)
                    }
                    out.write(covrBox)
                    buildMp4Box("ilst", out.toByteArray())
                } else {
                    buildMp4Box("ilst", covrBox)
                }
                val metaOut = ByteArrayOutputStream()
                metaOut.write(metaVersionFlags)
                for (mc in metaChildren) {
                    if (mc.type != "ilst") metaOut.write(udtaPayload, mc.start, mc.end - mc.start)
                }
                metaOut.write(newIlstBox)
                buildMp4Box("meta", metaOut.toByteArray())
            } else {
                buildFreshMetaBox(covrBox)
            }
            val udtaOut = ByteArrayOutputStream()
            for (uc in udtaChildren) {
                if (uc.type != "meta") udtaOut.write(udtaPayload, uc.start, uc.end - uc.start)
            }
            udtaOut.write(newMetaBox)
            udtaOut.toByteArray()
        } else {
            buildFreshMetaBox(covrBox)
        }

        val moovOut = ByteArrayOutputStream()
        for (mc in children) {
            if (mc.type != "udta") moovOut.write(moovPayload, mc.start, mc.end - mc.start)
        }
        moovOut.write(buildMp4Box("udta", newUdtaPayload))
        return moovOut.toByteArray()
    }

    private fun buildFreshMetaBox(covrBox: ByteArray): ByteArray {
        val hdlrBody = ByteArray(25)
        System.arraycopy("mdir".toByteArray(Charsets.ISO_8859_1), 0, hdlrBody, 8, 4)
        System.arraycopy("appl".toByteArray(Charsets.ISO_8859_1), 0, hdlrBody, 12, 4)
        val metaBody = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 0, 0)) // version/flags
            write(buildMp4Box("hdlr", hdlrBody))
            write(buildMp4Box("ilst", covrBox))
        }.toByteArray()
        return buildMp4Box("meta", metaBody)
    }

    private fun shiftChunkOffsets(payload: ByteArray, delta: Int): ByteArray {
        val copy = payload.copyOf()
        val containerTypes = setOf("trak", "mdia", "minf", "stbl")
        fun walk(start: Int, end: Int) {
            val boxes = parseMp4Boxes(copy, start, end) ?: return
            for (box in boxes) {
                when (box.type) {
                    in containerTypes -> walk(box.payloadStart, box.end)
                    "stco" -> if (box.end - box.payloadStart >= 8) {
                        val bb = ByteBuffer.wrap(copy, box.payloadStart, box.end - box.payloadStart).order(ByteOrder.BIG_ENDIAN)
                        val count = bb.getInt(4)
                        for (i in 0 until count) {
                            val offPos = 8 + i * 4
                            if (offPos + 4 <= bb.capacity()) {
                                val updated = bb.getInt(offPos) + delta
                                bb.putInt(offPos, updated)
                            }
                        }
                    }
                    "co64" -> if (box.end - box.payloadStart >= 8) {
                        val bb = ByteBuffer.wrap(copy, box.payloadStart, box.end - box.payloadStart).order(ByteOrder.BIG_ENDIAN)
                        val count = bb.getInt(4)
                        for (i in 0 until count) {
                            val offPos = 8 + i * 8
                            if (offPos + 8 <= bb.capacity()) {
                                val updated = bb.getLong(offPos) + delta.toLong()
                                bb.putLong(offPos, updated)
                            }
                        }
                    }
                }
            }
        }
        walk(0, copy.size)
        return copy
    }

    private fun buildMp4DataAtom(dataType: Int, bytes: ByteArray): ByteArray {
        val body = ByteBuffer.allocate(8 + bytes.size).order(ByteOrder.BIG_ENDIAN)
        body.putInt(dataType) // 13 = JPEG
        body.putInt(0) // locale
        body.put(bytes)
        return buildMp4Box("data", body.array())
    }

    private fun buildMp4Box(type: String, payload: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
        out.putInt(8 + payload.size)
        out.put(type.toByteArray(Charsets.ISO_8859_1))
        out.put(payload)
        return out.array()
    }

    private fun decodeSyncSafe(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
    }

    private fun encodeSyncSafe(value: Int): ByteArray {
        return byteArrayOf(
            ((value ushr 21) and 0x7F).toByte(),
            ((value ushr 14) and 0x7F).toByte(),
            ((value ushr 7) and 0x7F).toByte(),
            (value and 0x7F).toByte()
        )
    }
}

class AlbumArtworkManager(
    private val context: Context,
    private val trackDao: TrackDao,
    private val httpClientProvider: () -> OkHttpClient,
    private val logger: ActivityLogger
) {
    private val coversDir: File by lazy {
        File(context.filesDir, "artwork_covers").apply { mkdirs() }
    }
    private val rateLimitMutex = Mutex()
    private var lastNetworkRequestMs = 0L
    private val searchCache = LinkedHashMap<String, List<ArtworkCandidate>>(20, 0.75f, true)

    suspend fun searchOnlineCovers(
        query: String,
        artistHint: String = "",
        albumHint: String = ""
    ): ArtworkSearchState = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim().ifBlank { "$artistHint $albumHint".trim() }
        if (cleanQuery.isBlank()) {
            return@withContext ArtworkSearchState.Error("Vui lòng nhập tên album hoặc nghệ sĩ để tìm ảnh bìa.")
        }
        val cacheKey = cleanQuery.lowercase(Locale.ROOT)
        synchronized(searchCache) {
            searchCache[cacheKey]?.let { cached ->
                return@withContext ArtworkSearchState.Results(cached, cleanQuery)
            }
        }

        val mbQuery = buildString {
            if (albumHint.isNotBlank() && artistHint.isNotBlank() && query.trim() == albumHint.trim()) {
                append("release:\"").append(albumHint.trim()).append("\" AND artist:\"").append(artistHint.trim()).append("\"")
            } else {
                append(cleanQuery)
            }
        }
        val encoded = URLEncoder.encode(mbQuery, "UTF-8")
        val url = "https://musicbrainz.org/ws/2/release/?query=$encoded&fmt=json&limit=8"
        val mbResponse = executeRateLimitedGet(url)
            ?: return@withContext ArtworkSearchState.Error("Không thể kết nối MusicBrainz. Kiểm tra mạng và thử lại.")
        if (mbResponse.first == 503 || mbResponse.first == 429) {
            return@withContext ArtworkSearchState.Error("Máy chủ MusicBrainz đang giới hạn tốc độ. Vui lòng thử lại sau vài giây.")
        }
        if (mbResponse.first !in 200..299 || mbResponse.second.isNullOrBlank()) {
            return@withContext ArtworkSearchState.Error("Tìm kiếm ảnh bìa thất bại (HTTP ${mbResponse.first}).")
        }

        val candidates = runCatching {
            val root = JSONObject(mbResponse.second!!)
            val releases = root.optJSONArray("releases") ?: return@runCatching emptyList()
            buildList {
                val seenMbids = HashSet<String>()
                for (i in 0 until releases.length().coerceAtMost(8)) {
                    val rel = releases.optJSONObject(i) ?: continue
                    val mbid = rel.optString("id").trim()
                    if (mbid.isEmpty() || !seenMbids.add(mbid)) continue
                    val title = rel.optString("title").ifBlank { cleanQuery }
                    val artistCredits = rel.optJSONArray("artist-credit")
                    val artistName = buildString {
                        if (artistCredits != null) {
                            for (a in 0 until artistCredits.length()) {
                                val ac = artistCredits.optJSONObject(a) ?: continue
                                append(ac.optString("name"))
                                append(ac.optString("joinphrase"))
                            }
                        }
                    }.trim().ifBlank { artistHint.ifBlank { "Không rõ nghệ sĩ" } }
                    val date = rel.optString("date").take(4)
                    val subtitle = if (date.isNotBlank()) "$artistName • $date" else artistName

                    // Direct Cover Art Archive front URLs (thumbnails avoid wasting bandwidth)
                    add(
                        ArtworkCandidate(
                            id = "caa_$mbid",
                            title = title,
                            subtitle = subtitle,
                            sourceLabel = "Cover Art Archive",
                            thumbnailUrl = "https://coverartarchive.org/release/$mbid/front-500",
                            fullUrl = "https://coverartarchive.org/release/$mbid/front-1200",
                            releaseMbid = mbid
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())

        if (candidates.isEmpty()) {
            return@withContext ArtworkSearchState.Error("Không tìm thấy ảnh bìa phù hợp trên MusicBrainz.")
        }
        synchronized(searchCache) {
            searchCache[cacheKey] = candidates
            while (searchCache.size > 20) {
                val firstKey = searchCache.keys.firstOrNull() ?: break
                searchCache.remove(firstKey)
            }
        }
        ArtworkSearchState.Results(candidates, cleanQuery)
    }

    suspend fun discoverLocalCandidates(track: Track): List<ArtworkCandidate> = withContext(Dispatchers.IO) {
        val results = mutableListOf<ArtworkCandidate>()
        extractEmbeddedArtworkBytes(track)?.let { bytes ->
            results.add(
                ArtworkCandidate(
                    id = "embedded_${track.id}",
                    title = "Ảnh bìa gốc trong tệp",
                    subtitle = "${bytes.size / 1024} KB",
                    sourceLabel = "Nhúng sẵn",
                    embeddedBytes = bytes
                )
            )
        }
        val currentUri = track.artworkUri
        if (!currentUri.isNullOrBlank()) {
            results.add(
                ArtworkCandidate(
                    id = "current_${track.id}",
                    title = "Ảnh bìa hiện tại",
                    subtitle = track.album.ifBlank { track.title },
                    sourceLabel = "Đang dùng",
                    localUri = currentUri,
                    thumbnailUrl = currentUri.takeIf { it.startsWith("http") },
                    fullUrl = currentUri.takeIf { it.startsWith("http") }
                )
            )
        }
        if (track.album.isNotBlank()) {
            val siblings = trackDao.getAllTracksOnce()
                .filter {
                    it.id != track.id &&
                        it.album.equals(track.album, ignoreCase = true) &&
                        !it.artworkUri.isNullOrBlank()
                }
                .mapNotNull { it.artworkUri }
                .distinct()
                .take(4)
            siblings.forEachIndexed { idx, uri ->
                results.add(
                    ArtworkCandidate(
                        id = "sibling_${idx}_${uri.hashCode()}",
                        title = "Từ cùng album",
                        subtitle = track.album,
                        sourceLabel = "Thư viện",
                        localUri = uri,
                        thumbnailUrl = uri.takeIf { it.startsWith("http") },
                        fullUrl = uri.takeIf { it.startsWith("http") }
                    )
                )
            }
        }
        results
    }

    suspend fun applyCandidate(
        track: Track,
        candidate: ArtworkCandidate,
        applyToAlbum: Boolean,
        embedIntoAudioFile: Boolean
    ): ArtworkApplyResult = withContext(Dispatchers.IO) {
        val rawBytes = when {
            candidate.embeddedBytes != null -> candidate.embeddedBytes
            !candidate.localUri.isNullOrBlank() && !candidate.localUri.startsWith("http") ->
                readBytesFromUri(Uri.parse(candidate.localUri))
            !candidate.fullUrl.isNullOrBlank() -> downloadImageBytes(candidate.fullUrl)
            !candidate.thumbnailUrl.isNullOrBlank() -> downloadImageBytes(candidate.thumbnailUrl)
            else -> null
        } ?: return@withContext ArtworkApplyResult.Error("Không thể tải hoặc đọc dữ liệu ảnh bìa đã chọn.")

        applyRawImageBytes(track, rawBytes, applyToAlbum, embedIntoAudioFile)
    }

    suspend fun applyLocalPickerUri(
        track: Track,
        uri: Uri,
        applyToAlbum: Boolean,
        embedIntoAudioFile: Boolean
    ): ArtworkApplyResult = withContext(Dispatchers.IO) {
        val bytes = readBytesFromUri(uri)
            ?: return@withContext ArtworkApplyResult.Error("Không thể đọc tệp ảnh vừa chọn.")
        applyRawImageBytes(track, bytes, applyToAlbum, embedIntoAudioFile)
    }

    suspend fun restoreOriginalEmbeddedArtwork(track: Track): ArtworkApplyResult = withContext(Dispatchers.IO) {
        val embedded = extractEmbeddedArtworkBytes(track)
            ?: return@withContext ArtworkApplyResult.Error("Tệp nhạc này không chứa ảnh bìa gốc được nhúng sẵn.")
        applyRawImageBytes(track, embedded, applyToAlbum = false, embedIntoAudioFile = false)
    }

    suspend fun removeArtwork(track: Track, applyToAlbum: Boolean): ArtworkApplyResult = withContext(Dispatchers.IO) {
        val oldUri = track.artworkUri
        val updatedCount = if (applyToAlbum && track.album.isNotBlank()) {
            trackDao.updateArtworkUriForAlbum(track.album, track.artist, null)
            trackDao.getAllTracksOnce().count { it.album == track.album && it.artist == track.artist }
        } else {
            trackDao.updateArtworkUri(track.id, null)
            1
        }
        invalidateCaches(oldUri)
        logger.log("ARTWORK", "INFO", "Đã xóa ảnh bìa cho ${track.title} ($updatedCount bài)")
        ArtworkApplyResult.Success(
            artworkUri = null,
            updatedCount = updatedCount,
            embeddedInFile = false,
            messageVi = if (updatedCount > 1) "Đã xóa ảnh bìa của $updatedCount bài trong album" else "Đã xóa ảnh bìa"
        )
    }

    @OptIn(ExperimentalCoilApi::class)
    suspend fun refreshArtworkCache(uri: String?) = withContext(Dispatchers.IO) {
        invalidateCaches(uri)
    }

    internal fun validateAndDownscaleToJpeg(rawBytes: ByteArray, maxEdgePx: Int = MAX_COVER_EDGE_PX): ByteArray? {
        if (rawBytes.isEmpty() || !hasSupportedImageMagicBytes(rawBytes)) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
        val decoded = BitmapFactory.decodeByteArray(
            rawBytes,
            0,
            rawBytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null

        val longest = max(decoded.width, decoded.height)
        val finalBitmap = if (longest > maxEdgePx) {
            val scale = maxEdgePx.toFloat() / longest.toFloat()
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).roundToInt().coerceAtLeast(1),
                (decoded.height * scale).roundToInt().coerceAtLeast(1),
                true
            ).also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }

        return try {
            ByteArrayOutputStream().use { baos ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 90, baos)
                baos.toByteArray()
            }
        } finally {
            finalBitmap.recycle()
        }
    }

    private suspend fun applyRawImageBytes(
        track: Track,
        rawBytes: ByteArray,
        applyToAlbum: Boolean,
        embedIntoAudioFile: Boolean
    ): ArtworkApplyResult {
        val jpegBytes = validateAndDownscaleToJpeg(rawBytes)
            ?: return ArtworkApplyResult.Error("Tệp ảnh bị lỗi hoặc không được hỗ trợ.")

        // Optional explicit-confirmation embedded tag writing
        var embeddedOk = false
        if (embedIntoAudioFile && SafeArtworkEmbedder.isSupportedFormat(track.format)) {
            val localFile = track.localPath
                ?.takeIf { !it.startsWith("content://") && !it.startsWith("tg://") }
                ?.let { File(it) }
                ?.takeIf { it.exists() && it.isFile }
            if (localFile != null && localFile.canWrite()) {
                embeddedOk = SafeArtworkEmbedder.embedCoverInFile(localFile, track.format, jpegBytes)
                if (!embeddedOk) {
                    return ArtworkApplyResult.Error("Không thể nhúng ảnh bìa vào tệp nhạc. Tệp gốc được giữ nguyên an toàn.")
                }
            } else {
                val contentUri = track.localPath
                    ?.takeIf { it.startsWith("content://") }
                    ?.let { runCatching { Uri.parse(it) }.getOrNull() }
                if (contentUri != null) {
                    try {
                        val tempSrc = File.createTempFile("art_src_", ".${track.format.extension}", context.cacheDir)
                        val tempDst = File.createTempFile("art_dst_", ".${track.format.extension}", context.cacheDir)
                        try {
                            context.contentResolver.openInputStream(contentUri)?.use { input ->
                                FileOutputStream(tempSrc).use { output -> input.copyTo(output) }
                            }
                            if (SafeArtworkEmbedder.embedCoverInFile(tempSrc, track.format, jpegBytes)) {
                                tempSrc.copyTo(tempDst, overwrite = true)
                                context.contentResolver.openOutputStream(contentUri, "rwt")?.use { out ->
                                    tempDst.inputStream().use { it.copyTo(out) }
                                }
                                embeddedOk = true
                            }
                        } finally {
                            tempSrc.delete()
                            tempDst.delete()
                        }
                    } catch (sec: SecurityException) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException) {
                            return ArtworkApplyResult.RequiresPermission(
                                intentSender = sec.userAction.actionIntent.intentSender,
                                messageVi = "Cần cấp quyền để nhúng ảnh bìa vào tệp nhạc này."
                            )
                        }
                        return ArtworkApplyResult.Error("Không có quyền ghi vào tệp nhạc này. Tệp gốc được giữ nguyên.")
                    } catch (err: Exception) {
                        if (err is CancellationException) throw err
                        return ArtworkApplyResult.Error("Không thể nhúng ảnh bìa vào tệp nhạc. Tệp gốc được giữ nguyên.")
                    }
                }
            }
        }

        // Write validated cover to app-managed cache via atomic temp file swap
        val keySeed = if (applyToAlbum && track.album.isNotBlank()) {
            "album_${track.artist}_${track.album}"
        } else {
            "track_${track.id}"
        }
        val hash = sha256Short(keySeed)
        val targetFile = File(coversDir, "cover_${hash}_${System.currentTimeMillis()}.jpg")
        val tmpFile = File(coversDir, ".cover_${hash}.tmp")
        return try {
            tmpFile.writeBytes(jpegBytes)
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            val newUri = Uri.fromFile(targetFile).toString()
            val oldUri = track.artworkUri
            val updatedCount = if (applyToAlbum && track.album.isNotBlank()) {
                trackDao.updateArtworkUriForAlbum(track.album, track.artist, newUri)
                trackDao.getAllTracksOnce().count { it.album == track.album && it.artist == track.artist }
            } else {
                trackDao.updateArtworkUri(track.id, newUri)
                1
            }
            invalidateCaches(oldUri)
            logger.log("ARTWORK", "INFO", "Đã áp dụng ảnh bìa mới cho ${track.title} (album=$applyToAlbum, embed=$embeddedOk)")
            ArtworkApplyResult.Success(
                artworkUri = newUri,
                updatedCount = updatedCount,
                embeddedInFile = embeddedOk,
                messageVi = when {
                    embeddedOk && updatedCount > 1 -> "Đã lưu & nhúng ảnh bìa cho $updatedCount bài trong album"
                    embeddedOk -> "Đã lưu & nhúng ảnh bìa vào tệp nhạc"
                    updatedCount > 1 -> "Đã áp dụng ảnh bìa cho $updatedCount bài trong album"
                    else -> "Đã áp dụng ảnh bìa mới"
                }
            )
        } catch (_: Throwable) {
            runCatching { tmpFile.delete() }
            runCatching { targetFile.delete() }
            ArtworkApplyResult.Error("Không thể lưu ảnh bìa vào bộ nhớ ứng dụng.")
        }
    }

    private suspend fun executeRateLimitedGet(url: String): Pair<Int, String?>? {
        rateLimitMutex.withLock {
            val elapsed = System.currentTimeMillis() - lastNetworkRequestMs
            if (elapsed < MUSICBRAINZ_MIN_INTERVAL_MS) {
                delay(MUSICBRAINZ_MIN_INTERVAL_MS - elapsed)
            }
            lastNetworkRequestMs = System.currentTimeMillis()
        }
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", MUSICBRAINZ_USER_AGENT)
                .header("Accept", "application/json")
                .build()
            httpClientProvider().newCall(req).execute().use { resp ->
                resp.code to resp.body?.string()
            }
        }.getOrNull()
    }

    internal fun readStreamBounded(input: InputStream, maxBytes: Long = MAX_IMAGE_INPUT_BYTES): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun downloadImageBytes(url: String): ByteArray? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", MUSICBRAINZ_USER_AGENT)
                .build()
            httpClientProvider().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                if (body.contentLength() > MAX_IMAGE_INPUT_BYTES) return@use null
                body.byteStream().use { readStreamBounded(it, MAX_IMAGE_INPUT_BYTES) }
            }
        }.getOrNull()
    }

    private fun readBytesFromUri(uri: Uri): ByteArray? {
        return runCatching {
            if (uri.scheme == "file" && uri.path != null) {
                val file = File(uri.path!!)
                if (file.length() > MAX_IMAGE_INPUT_BYTES) return@runCatching null
                file.inputStream().use { readStreamBounded(it, MAX_IMAGE_INPUT_BYTES) }
            } else {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    readStreamBounded(stream, MAX_IMAGE_INPUT_BYTES)
                }
            }
        }.getOrNull()
    }

    private fun extractEmbeddedArtworkBytes(track: Track): ByteArray? {
        val path = track.localPath?.takeIf { it.isNotBlank() } ?: return null
        val mmr = MediaMetadataRetriever()
        return try {
            if (path.startsWith("content://")) {
                mmr.setDataSource(context, Uri.parse(path))
            } else if (!path.startsWith("tg://") && File(path).exists()) {
                mmr.setDataSource(path)
            } else {
                return null
            }
            mmr.embeddedPicture
        } catch (_: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    private fun invalidateCaches(oldUri: String?) {
        ArtworkEffectsCache.invalidate(oldUri)
        runCatching {
            val loader = Coil.imageLoader(context)
            loader.memoryCache?.clear()
            if (!oldUri.isNullOrBlank()) {
                loader.diskCache?.remove(oldUri)
            }
        }
    }

    private fun hasSupportedImageMagicBytes(bytes: ByteArray): Boolean {
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
        ) {
            return true // JPEG
        }
        if (bytes.size >= 8 &&
            (bytes[0].toInt() and 0xFF) == 0x89 &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() &&
            bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0x0A.toByte()
        ) {
            return true // PNG
        }
        if (bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
        ) {
            return true // GIF
        }
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return true // WEBP
        }
        if (bytes.size >= 2 &&
            bytes[0] == 'B'.code.toByte() &&
            bytes[1] == 'M'.code.toByte()
        ) {
            return true // BMP
        }
        return false
    }

    private fun computeInSampleSize(width: Int, height: Int, maxEdgePx: Int): Int {
        var sample = 1
        var w = width
        var h = height
        while (max(w, h) / 2 >= maxEdgePx) {
            sample *= 2
            w /= 2
            h /= 2
        }
        return sample
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MAX_COVER_EDGE_PX = 1024
        const val MAX_IMAGE_INPUT_BYTES = 20L * 1024 * 1024
        const val MUSICBRAINZ_MIN_INTERVAL_MS = 1_100L
        const val MUSICBRAINZ_USER_AGENT = "MusicPlayerAndroid/1.0.0 ( https://github.com/Rustyyyyyyyy111/Musicplayer )"
    }
}
