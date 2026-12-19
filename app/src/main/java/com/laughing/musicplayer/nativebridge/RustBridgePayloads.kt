package com.laughing.musicplayer.nativebridge

import com.laughing.musicplayer.core.model.DownloadStatus
import com.laughing.musicplayer.core.model.DuplicateGroup
import com.laughing.musicplayer.core.model.GenreType
import com.laughing.musicplayer.core.model.LyricLine
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.data.local.ListeningBehaviorSnapshot
import com.laughing.musicplayer.data.local.TimeOfDayBucket
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

internal data class RustSmartMixPlan(
    val timeBucket: TimeOfDayBucket,
    val desiredTotal: Int,
    val targetFamiliarCount: Int,
    val targetDiscoveryCount: Int,
    val favoriteArtists: Set<String>,
    val topKeywords: List<String>,
    val familiarSelectedIndices: List<Int>,
    val discoveryLocalIndices: List<Int>,
    val rankedAllLocalDiscoveryIndices: List<Int>,
    val rankedAllFamiliarIndices: List<Int>
)

internal data class RustEngineSnapshot(
    val engineState: Int = 0,
    val backendKind: Int = 0,
    val activeSlot: Int = 0,
    val isCrossfading: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val underruns: Long = 0L,
    val sampleRateHz: Int = 48_000,
    val gaplessAdvancedCount: Int = 0,
    val seekSupported: Boolean = false,
    val lastErrorCode: Int = 0,
    val seekSeqApplied: Long = 0L
) {
    val backendLabel: String
        get() = when (backendKind) {
            1 -> "AAudio"
            2 -> "OpenSL ES"
            3 -> "Host Mock"
            else -> "Pending"
        }

    companion object {
        const val STATE_IDLE = 0
        const val STATE_BUFFERING = 1
        const val STATE_READY = 2
        const val STATE_PLAYING = 3
        const val STATE_PAUSED = 4
        const val STATE_ENDED = 5
        const val STATE_ERROR = 6
        const val STATE_NEEDS_EXTERNAL_CODEC = 7

        const val ERROR_NONE = 0
        const val ERROR_FILE_OPEN = 1
        const val ERROR_PROBE_UNSUPPORTED = 2
        const val ERROR_SEEK_UNSUPPORTED = 4
        const val ERROR_SEEK_FAILED = 5
        const val ERROR_THREAD_SPAWN = 7

        const val WIRE_FIELD_COUNT = 13

        fun fromLongArray(raw: LongArray): RustEngineSnapshot {
            if (raw.size < 10) return RustEngineSnapshot()
            val hasExtended = raw.size >= WIRE_FIELD_COUNT
            return RustEngineSnapshot(
                engineState = raw[0].toInt(),
                backendKind = raw[1].toInt(),
                activeSlot = raw[2].toInt(),
                isCrossfading = raw[3] != 0L,
                positionMs = raw[4].coerceAtLeast(0L),
                durationMs = raw[5].coerceAtLeast(0L),
                bufferedMs = raw[6].coerceAtLeast(0L),
                underruns = raw[7].coerceAtLeast(0L),
                sampleRateHz = raw[8].toInt().coerceAtLeast(8000),
                gaplessAdvancedCount = raw[9].toInt().coerceAtLeast(0),
                seekSupported = if (hasExtended) raw[10] != 0L else false,
                lastErrorCode = if (hasExtended) raw[11].toInt() else 0,
                seekSeqApplied = if (hasExtended) raw[12].coerceAtLeast(0L) else 0L
            )
        }
    }
}

/**
 * Compact little-endian binary wire codecs for batched JNI calls to `rust-core`,
 * avoiding JSON parsing overhead and per-track JNI object allocations.
 */
internal object RustBridgePayloads {

    fun encodeDuplicateRequest(tracks: List<Track>): ByteArray {
        val out = ByteArrayOutputStream(tracks.size * 96 + 8)
        out.writeU32(tracks.size)
        tracks.forEachIndexed { idx, t ->
            out.writeU32(idx)
            out.writeStr(t.id)
            out.writeStr(t.title)
            out.writeStr(t.artist)
            out.writeStr(t.fileHash.orEmpty())
            out.writeI64(t.durationMs)
            out.writeI64(t.fileSizeBytes)
            out.writeI32(t.format.ordinal)
            out.writeI32(t.bitrateKbps)
            out.writeI32(t.sampleRateHz)
            out.writeI32(t.bitDepth ?: 16)
            val isOfflineOrCompleted =
                t.downloadStatus == DownloadStatus.COMPLETED || t.source == MusicSource.OFFLINE
            out.write(if (isOfflineOrCompleted) 1 else 0)
        }
        return out.toByteArray()
    }

    fun decodeDuplicateResponse(bytes: ByteArray, tracks: List<Track>): List<DuplicateGroup>? {
        return runCatching {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val groupCount = buf.int
            if (groupCount < 0 || groupCount > tracks.size) return null
            buildList(groupCount) {
                repeat(groupCount) {
                    val isHash = buf.get().toInt() != 0
                    val groupId = buf.readStr()
                    val keepIdx = buf.int
                    val memberCount = buf.int
                    if (keepIdx !in tracks.indices || memberCount <= 0 || memberCount > tracks.size) {
                        return null
                    }
                    val members = buildList(memberCount) {
                        repeat(memberCount) {
                            val memberIdx = buf.int
                            if (memberIdx !in tracks.indices) return null
                            add(tracks[memberIdx])
                        }
                    }
                    val reason = if (isHash) {
                        "Trùng mã băm SHA-256 tệp tin"
                    } else {
                        "Cùng bài hát, nghệ sĩ và thời lượng (${members.size} bản)"
                    }
                    add(
                        DuplicateGroup(
                            groupId = groupId,
                            reason = reason,
                            tracks = members,
                            recommendedKeepId = tracks[keepIdx].id
                        )
                    )
                }
            }
        }.getOrNull()
    }

    fun encodeSmartMixRequest(
        tracks: List<Track>,
        snapshot: ListeningBehaviorSnapshot,
        timeBucket: TimeOfDayBucket,
        hourOfDay: Int,
        refreshSeed: Int,
        allowOnlineDiscovery: Boolean,
        targetSize: Int,
        nowEpochMs: Long
    ): ByteArray {
        val out = ByteArrayOutputStream(tracks.size * 112 + 256)
        out.writeI32(hourOfDay)
        out.writeI32(refreshSeed)
        out.write(if (allowOnlineDiscovery) 1 else 0)
        out.writeI32(targetSize)
        out.writeI64(nowEpochMs)

        out.writeU32(snapshot.artistAffinity.size)
        snapshot.artistAffinity.forEach { (k, v) ->
            out.writeStr(k)
            out.writeF32(v)
        }

        out.writeU32(snapshot.keywordAffinity.size)
        snapshot.keywordAffinity.forEach { (k, v) ->
            out.writeStr(k)
            out.writeF32(v)
        }

        val tbCounts = snapshot.timeBucketGenres[timeBucket.name].orEmpty()
            .entries
            .mapNotNull { (gName, count) ->
                val ordinal = com.laughing.musicplayer.core.model.GenreType.entries
                    .firstOrNull { it.name == gName }?.ordinal ?: return@mapNotNull null
                ordinal to count
            }
        out.writeU32(tbCounts.size)
        tbCounts.forEach { (ord, cnt) ->
            out.writeI32(ord)
            out.writeI32(cnt)
        }

        out.writeU32(tracks.size)
        tracks.forEachIndexed { idx, t ->
            out.writeU32(idx)
            out.writeStr(t.id)
            out.writeStr(t.title)
            out.writeStr(t.artist)
            out.writeStr(t.album)
            out.writeI32(t.genre.ordinal)
            out.write(if (t.source == MusicSource.OFFLINE) 1 else 0)
            out.writeI32(t.playCount)
            out.write(if (t.isFavorite) 1 else 0)
            out.writeI64(t.lastPlayedEpochMs)
            val sig = snapshot.trackSignals[t.id]
            out.write(if (sig != null) 1 else 0)
            out.writeI32(sig?.completions ?: 0)
            out.writeI32(sig?.earlySkips ?: 0)
            out.writeF32(sig?.completionRate ?: 0.5f)
        }
        return out.toByteArray()
    }

    fun decodeSmartMixResponse(bytes: ByteArray, trackCount: Int): RustSmartMixPlan? {
        return runCatching {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val bucketOrd = buf.get().toInt() and 0xFF
            val timeBucket = TimeOfDayBucket.entries.getOrNull(bucketOrd) ?: TimeOfDayBucket.EVENING
            val desiredTotal = buf.int
            val targetFamiliarCount = buf.int
            val targetDiscoveryCount = buf.int

            val favCount = buf.int
            if (favCount < 0 || favCount > 64) return null
            val favArtists = LinkedHashSet<String>(favCount)
            repeat(favCount) { favArtists += buf.readStr() }

            val kwCount = buf.int
            if (kwCount < 0 || kwCount > 64) return null
            val topKeywords = ArrayList<String>(kwCount)
            repeat(kwCount) { topKeywords += buf.readStr() }

            fun readIndexList(): List<Int>? {
                val n = buf.int
                if (n < 0 || n > trackCount) return null
                return List(n) {
                    val idx = buf.int
                    if (idx !in 0 until trackCount) return null
                    idx
                }
            }

            val familiarSel = readIndexList() ?: return null
            val discoveryLocal = readIndexList() ?: return null
            val rankedLocalDisc = readIndexList() ?: return null
            val rankedAllFam = readIndexList() ?: return null

            RustSmartMixPlan(
                timeBucket = timeBucket,
                desiredTotal = desiredTotal,
                targetFamiliarCount = targetFamiliarCount,
                targetDiscoveryCount = targetDiscoveryCount,
                favoriteArtists = favArtists,
                topKeywords = topKeywords,
                familiarSelectedIndices = familiarSel,
                discoveryLocalIndices = discoveryLocal,
                rankedAllLocalDiscoveryIndices = rankedLocalDisc,
                rankedAllFamiliarIndices = rankedAllFam
            )
        }.getOrNull()
    }

    private fun ByteArrayOutputStream.writeU32(value: Int) = writeI32(value)

    private fun ByteArrayOutputStream.writeI32(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeI64(value: Long) {
        for (shift in 0..56 step 8) {
            write(((value ushr shift) and 0xFFL).toInt())
        }
    }

    private fun ByteArrayOutputStream.writeF32(value: Float) {
        writeI32(java.lang.Float.floatToRawIntBits(value))
    }

    private fun ByteArrayOutputStream.writeStr(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        writeU32(bytes.size)
        write(bytes)
    }

    private fun ByteBuffer.readStr(): String {
        val len = int
        require(len >= 0 && len <= remaining()) { "Invalid string length: $len" }
        val bytes = ByteArray(len)
        get(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    fun decodeLrcResponse(bytes: ByteArray): List<LyricLine>? {
        return runCatching {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = buf.int
            if (count < 0 || count > 20_000) return null
            buildList(count) {
                repeat(count) {
                    val ts = buf.long
                    val text = buf.readStr()
                    val hasRom = buf.get().toInt() != 0
                    val rom = if (hasRom) buf.readStr() else null
                    add(LyricLine(timestampMs = ts, text = text, romanization = rom))
                }
            }
        }.getOrNull()
    }

    fun encodeQueryRequest(
        tracks: List<Track>,
        filterSource: MusicSource? = null,
        filterGenre: GenreType? = null,
        query: String = ""
    ): ByteArray {
        val out = ByteArrayOutputStream(tracks.size * 96 + 32)
        out.writeI32(filterSource?.ordinal ?: -1)
        out.writeI32(filterGenre?.ordinal ?: -1)
        out.writeStr(query)
        out.writeU32(tracks.size)
        tracks.forEachIndexed { idx, t ->
            out.writeU32(idx)
            out.writeI32(t.source.ordinal)
            out.writeI32(t.genre.ordinal)
            out.writeStr("${t.title} ${t.artist} ${t.album} ${t.telegramTopicName.orEmpty()} ${t.fileName}")
        }
        return out.toByteArray()
    }

    fun decodeQueryResponse(bytes: ByteArray, tracks: List<Track>): List<Track>? {
        return runCatching {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = buf.int
            if (count < 0 || count > tracks.size) return null
            buildList(count) {
                repeat(count) {
                    val idx = buf.int
                    if (idx !in tracks.indices) return null
                    add(tracks[idx])
                }
            }
        }.getOrNull()
    }
}
