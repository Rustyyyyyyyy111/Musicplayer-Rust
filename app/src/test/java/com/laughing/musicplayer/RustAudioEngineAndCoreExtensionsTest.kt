package com.laughing.musicplayer

import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.GenreType
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.ReplayGainExtractor
import com.laughing.musicplayer.nativebridge.RustBridgePayloads
import com.laughing.musicplayer.nativebridge.RustCoreBridge
import com.laughing.musicplayer.nativebridge.RustEngineSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class RustAudioEngineAndCoreExtensionsTest {

    @Before
    fun setUp() {
        RustCoreBridge.resetForTest()
    }

    @After
    fun tearDown() {
        RustCoreBridge.resetForTest()
    }

    @Test
    fun rustEngineSnapshotParsesValidClampsNegativesAndHandlesShortArray() {
        val valid = RustEngineSnapshot.fromLongArray(
            longArrayOf(
                RustEngineSnapshot.STATE_PLAYING.toLong(),
                1L, // AAudio
                1L, // slot 1
                1L, // isCrossfading = true
                12_345L,
                210_000L,
                8_500L,
                2L,
                96_000L,
                3L
            )
        )
        assertEquals(RustEngineSnapshot.STATE_PLAYING, valid.engineState)
        assertEquals("AAudio", valid.backendLabel)
        assertEquals(1, valid.activeSlot)
        assertTrue(valid.isCrossfading)
        assertEquals(12_345L, valid.positionMs)
        assertEquals(210_000L, valid.durationMs)
        assertEquals(8_500L, valid.bufferedMs)
        assertEquals(2L, valid.underruns)
        assertEquals(96_000, valid.sampleRateHz)
        assertEquals(3, valid.gaplessAdvancedCount)

        assertEquals("OpenSL ES", RustEngineSnapshot(backendKind = 2).backendLabel)
        assertEquals("Host Mock", RustEngineSnapshot(backendKind = 3).backendLabel)
        assertEquals("Pending", RustEngineSnapshot(backendKind = 99).backendLabel)

        val clamped = RustEngineSnapshot.fromLongArray(
            longArrayOf(2L, 2L, 0L, 0L, -50L, -10L, -5L, -3L, 100L, -1L)
        )
        assertEquals(0L, clamped.positionMs)
        assertEquals(0L, clamped.durationMs)
        assertEquals(0L, clamped.bufferedMs)
        assertEquals(0L, clamped.underruns)
        assertEquals(8_000, clamped.sampleRateHz)
        assertEquals(0, clamped.gaplessAdvancedCount)

        val short = RustEngineSnapshot.fromLongArray(longArrayOf(1L, 2L))
        assertEquals(RustEngineSnapshot(), short)
    }

    @Test
    fun decodeLrcResponseHandlesValidRomanizationAndRejectsCorruptPayloads() {
        val validBytes = ByteArrayOutputStream().apply {
            writeIntLe(2)
            writeLongLe(12_500L)
            writeStrLe("사랑해요")
            write(1)
            writeStrLe("saranghaeyo")
            writeLongLe(16_000L)
            writeStrLe("Đêm trăng bình yên")
            write(0)
        }.toByteArray()

        val lines = RustBridgePayloads.decodeLrcResponse(validBytes)
        assertEquals(2, lines?.size)
        assertEquals(12_500L, lines?.get(0)?.timestampMs)
        assertEquals("사랑해요", lines?.get(0)?.text)
        assertEquals("saranghaeyo", lines?.get(0)?.romanization)
        assertEquals(16_000L, lines?.get(1)?.timestampMs)
        assertEquals("Đêm trăng bình yên", lines?.get(1)?.text)
        assertNull(lines?.get(1)?.romanization)

        // Truncated, negative count, excessive count, invalid string length
        assertNull(RustBridgePayloads.decodeLrcResponse(byteArrayOf(1, 2)))
        assertNull(RustBridgePayloads.decodeLrcResponse(ByteArrayOutputStream().apply { writeIntLe(-1) }.toByteArray()))
        assertNull(RustBridgePayloads.decodeLrcResponse(ByteArrayOutputStream().apply { writeIntLe(25_000) }.toByteArray()))
        val badLen = ByteArrayOutputStream().apply {
            writeIntLe(1)
            writeLongLe(1000L)
            writeIntLe(9999)
        }.toByteArray()
        assertNull(RustBridgePayloads.decodeLrcResponse(badLen))
    }

    @Test
    fun queryWireCodecEncodesVietnameseUtf8AndDecodesValidAndOutOfBoundsSafely() {
        val tracks = listOf(
            Track(
                id = "q1",
                title = "Nơi Này Có Anh",
                artist = "Sơn Tùng M-TP",
                album = "Single",
                source = MusicSource.TELEGRAM,
                durationMs = 260_000L,
                format = AudioFormat.FLAC,
                genre = GenreType.POP,
                telegramTopicName = "Nhạc Việt Lossless",
                fileName = "noi_nay_co_anh.flac"
            ),
            Track(
                id = "q2",
                title = "Acoustic Evening",
                artist = "Indie Band",
                album = "Sessions",
                source = MusicSource.OFFLINE,
                durationMs = 205_000L,
                format = AudioFormat.MP3,
                genre = GenreType.ACOUSTIC,
                fileName = "evening.mp3"
            )
        )

        val encoded = RustBridgePayloads.encodeQueryRequest(
            tracks = tracks,
            filterSource = MusicSource.TELEGRAM,
            filterGenre = GenreType.POP,
            query = "Sơn Tùng"
        )
        val buf = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(MusicSource.TELEGRAM.ordinal, buf.int)
        assertEquals(GenreType.POP.ordinal, buf.int)
        val queryLen = buf.int
        val queryBytes = ByteArray(queryLen).also { buf.get(it) }
        assertEquals("Sơn Tùng", String(queryBytes, StandardCharsets.UTF_8))
        assertEquals(2, buf.int)

        val validResp = ByteArrayOutputStream().apply {
            writeIntLe(1)
            writeIntLe(0)
        }.toByteArray()
        val decoded = RustBridgePayloads.decodeQueryResponse(validResp, tracks)
        assertEquals(listOf("q1"), decoded?.map { it.id })

        val badIdxResp = ByteArrayOutputStream().apply {
            writeIntLe(1)
            writeIntLe(5)
        }.toByteArray()
        assertNull(RustBridgePayloads.decodeQueryResponse(badIdxResp, tracks))

        val negativeCountResp = ByteArrayOutputStream().apply {
            writeIntLe(-2)
        }.toByteArray()
        assertNull(RustBridgePayloads.decodeQueryResponse(negativeCountResp, tracks))

        val tooManyResp = ByteArrayOutputStream().apply {
            writeIntLe(3)
            writeIntLe(0); writeIntLe(1); writeIntLe(0)
        }.toByteArray()
        assertNull(RustBridgePayloads.decodeQueryResponse(tooManyResp, tracks))
        assertNull(RustBridgePayloads.decodeQueryResponse(byteArrayOf(0, 1), tracks))
    }

    @Test
    fun replayGainExtractorFallsBackToKotlinAndExtractsFlacAndTextBpm() {
        assertFalse(RustCoreBridge.isNativeAvailable())
        assertNull(RustCoreBridge.parseLrcNative("[00:01.00]test"))
        assertNull(RustCoreBridge.queryTracksNative(byteArrayOf(0, 0, 0, 0)))
        assertNull(RustCoreBridge.analyzeAudioHeadersNative("/nonexistent/song.flac"))

        assertEquals(128, ReplayGainExtractor.extractBpmFromText("Club Remix 128 BPM", "mix.mp3"))
        assertEquals(0, ReplayGainExtractor.extractBpmFromText("Calm Ballad", "song_999bpm.mp3"))

        // Build a minimal FLAC header with a VORBIS_COMMENT metadata block containing ReplayGain + BPM
        val flacBytes = buildMinimalFlacWithVorbisComments(
            listOf(
                "REPLAYGAIN_TRACK_GAIN=-4.25 dB",
                "REPLAYGAIN_TRACK_PEAK=0.95",
                "BPM=132"
            )
        )
        val tmp = File.createTempFile("mp_rg_test_", ".flac")
        try {
            tmp.writeBytes(flacBytes)
            val analysis = ReplayGainExtractor.analyzeFile(tmp, titleHint = "Fallback Title", fileNameHint = "track.flac")
            assertEquals(-4.25f, analysis.replayGainDb ?: 0f, 0.01f)
            assertEquals(0.95f, analysis.replayGainPeak ?: 0f, 0.01f)
            assertEquals(132, analysis.bpm)
        } finally {
            tmp.delete()
        }

        // Missing file falls back cleanly to title/filename BPM hint
        val missing = ReplayGainExtractor.analyzeFile(File("/nonexistent/audio.mp3"), titleHint = "Run 140bpm")
        assertNull(missing.replayGainDb)
        assertEquals(140, missing.bpm)
    }

    private fun buildMinimalFlacWithVorbisComments(comments: List<String>): ByteArray {
        val commentPayload = ByteArrayOutputStream().apply {
            val vendor = "test".toByteArray(StandardCharsets.UTF_8)
            writeIntLe(vendor.size)
            write(vendor)
            writeIntLe(comments.size)
            comments.forEach { entry ->
                val bytes = entry.toByteArray(StandardCharsets.UTF_8)
                writeIntLe(bytes.size)
                write(bytes)
            }
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(StandardCharsets.US_ASCII))
            // isLast=1 (0x80) | VORBIS_COMMENT (4) = 0x84
            write(0x84)
            write((commentPayload.size ushr 16) and 0xFF)
            write((commentPayload.size ushr 8) and 0xFF)
            write(commentPayload.size and 0xFF)
            write(commentPayload)
        }.toByteArray()
    }

    private fun ByteArrayOutputStream.writeIntLe(v: Int) {
        write(v and 0xFF)
        write((v ushr 8) and 0xFF)
        write((v ushr 16) and 0xFF)
        write((v ushr 24) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeLongLe(v: Long) {
        for (shift in 0..56 step 8) {
            write(((v ushr shift) and 0xFFL).toInt())
        }
    }

    private fun ByteArrayOutputStream.writeStrLe(s: String) {
        val bytes = s.toByteArray(StandardCharsets.UTF_8)
        writeIntLe(bytes.size)
        write(bytes)
    }
}
