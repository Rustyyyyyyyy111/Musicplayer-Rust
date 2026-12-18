package com.laughing.musicplayer

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.laughing.musicplayer.audio.BiquadEqAudioProcessor
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.DownloadStatus
import com.laughing.musicplayer.core.model.EqPreset
import com.laughing.musicplayer.core.model.EqState
import com.laughing.musicplayer.core.model.GenreType
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.DuplicateDetector
import com.laughing.musicplayer.data.local.ListeningBehaviorSnapshot
import com.laughing.musicplayer.data.local.TimeOfDayBucket
import com.laughing.musicplayer.data.local.TrackListeningSignal
import com.laughing.musicplayer.nativebridge.RustBridgePayloads
import com.laughing.musicplayer.nativebridge.RustCoreBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.system.measureNanoTime

class RustHybridBridgeAndCodecTest {

    @Before
    fun setUp() {
        RustCoreBridge.resetForTest()
    }

    @After
    fun tearDown() {
        RustCoreBridge.resetForTest()
    }

    @Test
    fun bridgeStatusDefaultsSafelyToKotlinFallbackOnJvm() {
        val status = RustCoreBridge.ensureInitialized()
        assertTrue(status.attempted)
        assertFalse(status.isAvailable)
        assertEquals("Kotlin Fallback", status.backendLabel)
        assertNull(RustCoreBridge.createEqProcessor())
        assertNull(RustCoreBridge.computeSha256File("/nonexistent/file.flac"))
        assertNull(RustCoreBridge.findDuplicatesNative(byteArrayOf(0, 0, 0, 0)))
        assertNull(RustCoreBridge.planSmartMixNative(byteArrayOf(0, 0, 0, 0)))
    }

    @Test
    fun duplicateWireCodecEncodesVietnameseUtf8AndDecodesValidAndCorruptPayloadsSafely() {
        val tracks = listOf(
            Track(
                id = "id_mp3",
                title = "Đêm Trăng Tình Yêu",
                artist = "Lệ Quyên",
                album = "Bolero",
                source = MusicSource.TELEGRAM,
                durationMs = 240_000L,
                format = AudioFormat.MP3,
                bitrateKbps = 320,
                sampleRateHz = 44100,
                bitDepth = null,
                fileSizeBytes = 9_600_000L,
                fileHash = null,
                downloadStatus = DownloadStatus.NONE
            ),
            Track(
                id = "id_flac",
                title = "Đêm Trăng Tình Yêu",
                artist = "Lệ Quyên",
                album = "Bolero",
                source = MusicSource.OFFLINE,
                durationMs = 240_500L,
                format = AudioFormat.FLAC,
                bitrateKbps = 1411,
                sampleRateHz = 96000,
                bitDepth = 24,
                fileSizeBytes = 42_000_000L,
                fileHash = "deadbeef",
                downloadStatus = DownloadStatus.COMPLETED
            )
        )

        val encoded = RustBridgePayloads.encodeDuplicateRequest(tracks)
        val reqBuf = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, reqBuf.int)
        assertEquals(0, reqBuf.int) // first track index

        // Synthesize valid wire response from Rust
        val resp = ByteArrayOutputStream().apply {
            writeIntLe(1) // groupCount = 1
            write(0) // is_hash = false
            writeStrLe("meta_dem trang tinh yeu|_0")
            writeIntLe(1) // keepIdx = 1 (flac)
            writeIntLe(2) // memberCount = 2
            writeIntLe(1)
            writeIntLe(0)
        }.toByteArray()

        val decoded = RustBridgePayloads.decodeDuplicateResponse(resp, tracks)
        assertEquals(1, decoded?.size)
        assertEquals("id_flac", decoded?.first()?.recommendedKeepId)
        assertEquals(listOf("id_flac", "id_mp3"), decoded?.first()?.tracks?.map { it.id })

        // Corrupted / out-of-bounds responses must return null instead of throwing
        assertNull(RustBridgePayloads.decodeDuplicateResponse(byteArrayOf(1, 2), tracks))
        val badIndexResp = ByteArrayOutputStream().apply {
            writeIntLe(1)
            write(1)
            writeStrLe("hash_bad")
            writeIntLe(99) // out of bounds
            writeIntLe(1)
            writeIntLe(0)
        }.toByteArray()
        assertNull(RustBridgePayloads.decodeDuplicateResponse(badIndexResp, tracks))
    }

    @Test
    fun smartMixWireCodecRoundTripsRequestAndDecodesPlanSafely() {
        val tracks = listOf(
            Track(
                id = "t1",
                title = "Bài Ca Sáng",
                artist = "Hà Anh Tuấn",
                album = "Live Concert",
                source = MusicSource.OFFLINE,
                durationMs = 210_000L,
                format = AudioFormat.M4A,
                genre = GenreType.ACOUSTIC,
                playCount = 5,
                isFavorite = true
            ),
            Track(
                id = "t2",
                title = "Lofi Đêm",
                artist = "Indie VN",
                album = "Chill",
                source = MusicSource.TELEGRAM,
                durationMs = 195_000L,
                format = AudioFormat.MP3,
                genre = GenreType.POP,
                playCount = 0
            )
        )
        val snapshot = ListeningBehaviorSnapshot(
            artistAffinity = mapOf("hà anh tuấn" to 12.5f),
            keywordAffinity = mapOf("Acoustic" to 8.0f),
            timeBucketGenres = mapOf(TimeOfDayBucket.MORNING.name to mapOf(GenreType.ACOUSTIC.name to 6)),
            trackSignals = mapOf("t1" to TrackListeningSignal(playStarts = 4, completions = 4, earlySkips = 0, lastUpdatedMs = 800_000L))
        )

        val encoded = RustBridgePayloads.encodeSmartMixRequest(
            tracks = tracks,
            snapshot = snapshot,
            timeBucket = TimeOfDayBucket.MORNING,
            hourOfDay = 8,
            refreshSeed = 3,
            allowOnlineDiscovery = false,
            targetSize = 18,
            nowEpochMs = 1_750_000_000_000L
        )
        val buf = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(8, buf.int) // hourOfDay
        assertEquals(3, buf.int) // refreshSeed
        assertEquals(0, buf.get().toInt()) // allowOnlineDiscovery = false
        assertEquals(18, buf.int) // targetSize

        val resp = ByteArrayOutputStream().apply {
            write(0) // MORNING
            writeIntLe(2) // desiredTotal
            writeIntLe(1) // targetFamiliar
            writeIntLe(1) // targetDiscovery
            writeIntLe(1) // favArtists
            writeStrLe("hà anh tuấn")
            writeIntLe(1) // topKeywords
            writeStrLe("Acoustic")
            writeIntLe(1); writeIntLe(0) // familiarSelected
            writeIntLe(1); writeIntLe(1) // discoveryLocal
            writeIntLe(1); writeIntLe(1) // rankedLocalDisc
            writeIntLe(2); writeIntLe(0); writeIntLe(1) // rankedAllFam
        }.toByteArray()

        val plan = RustBridgePayloads.decodeSmartMixResponse(resp, tracks.size)
        assertEquals(TimeOfDayBucket.MORNING, plan?.timeBucket)
        assertEquals(listOf(0), plan?.familiarSelectedIndices)
        assertEquals(listOf(1), plan?.discoveryLocalIndices)

        // Truncated or out-of-bounds plan must safely return null
        assertNull(RustBridgePayloads.decodeSmartMixResponse(byteArrayOf(0, 1, 2), tracks.size))
    }

    @Test
    fun duplicateDetectorSha256AndEmptyInputsWorkInFallback() {
        assertTrue(DuplicateDetector.findDuplicates(emptyList()).isEmpty())

        val tmp = File.createTempFile("mp_sha256_test_", ".bin")
        try {
            tmp.writeBytes("abc".toByteArray(StandardCharsets.US_ASCII))
            assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                DuplicateDetector.computeSha256(tmp)
            )
            val a = Track(
                id = "a",
                title = "Track One",
                artist = "Artist",
                album = "Album",
                source = MusicSource.OFFLINE,
                durationMs = 180_000L,
                format = AudioFormat.MP3,
                bitrateKbps = 192,
                fileHash = "same_hash"
            )
            val b = a.copy(id = "b", format = AudioFormat.WAV, bitrateKbps = 1411, bitDepth = 24)
            val groups = DuplicateDetector.findDuplicates(listOf(a, b))
            assertEquals(1, groups.size)
            assertEquals("b", groups.first().recommendedKeepId)
        } finally {
            tmp.delete()
        }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun biquadEqFallbackHandlesMonoStereoMultiSampleRatesAndReset() {
        val processor = BiquadEqAudioProcessor()
        assertFalse(processor.isUsingNativeDsp())

        for (sampleRate in listOf(44100, 48000, 96000)) {
            for (channels in listOf(1, 2)) {
                processor.updateSettings(
                    EqState(
                        enabled = true,
                        preset = EqPreset.VOCAL,
                        bandGainsDb = EqPreset.VOCAL.gainsDb,
                        preampDb = 3.0f,
                        clippingProtection = true,
                        loudnessNormalization = true
                    ),
                    loudnessGainDb = -2.0f
                )
                val fmt = AudioProcessor.AudioFormat(sampleRate, channels, C.ENCODING_PCM_16BIT)
                assertEquals(fmt, processor.configure(fmt))
                processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
                assertTrue(processor.isActive)

                val frameBytes = channels * 2
                val frames = 128
                val input = ByteBuffer.allocateDirect(frames * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until frames * channels) {
                    input.putShort((((i % 19) - 9) * 1800).toShort())
                }
                input.flip()

                processor.queueInput(input)
                val out = processor.output
                assertEquals(frames * frameBytes, out.remaining())
                var nonZero = false
                while (out.remaining() >= 2) {
                    val s = out.short
                    assertTrue(s in Short.MIN_VALUE..Short.MAX_VALUE)
                    if (s != 0.toShort()) nonZero = true
                }
                assertTrue(nonZero)
            }
        }

        // Loudness normalization alone keeps processor active even if EQ toggle is off
        processor.updateSettings(EqState(enabled = false, loudnessNormalization = true), loudnessGainDb = -3.0f)
        assertTrue(processor.isActive)
        processor.reset()
        assertFalse(processor.isUsingNativeDsp())
    }

    @Test
    @OptIn(UnstableApi::class)
    fun forcedFallbackProducesIdenticalPcmOutputWhenEnabled() {
        RustCoreBridge.setForceFallbackForTest(true)
        val p1 = BiquadEqAudioProcessor()
        val p2 = BiquadEqAudioProcessor()
        val state = EqState(
            enabled = true,
            preset = EqPreset.BASS_BOOST,
            bandGainsDb = EqPreset.BASS_BOOST.gainsDb,
            preampDb = 2.0f,
            clippingProtection = true
        )
        listOf(p1, p2).forEach {
            it.updateSettings(state, -1.5f)
            it.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
            it.flush(AudioProcessor.StreamMetadata.DEFAULT)
        }
        val in1 = ByteBuffer.allocateDirect(1024).order(ByteOrder.LITTLE_ENDIAN)
        val in2 = ByteBuffer.allocateDirect(1024).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 512) {
            val s = (((i % 23) - 11) * 1500).toShort()
            in1.putShort(s)
            in2.putShort(s)
        }
        in1.flip(); in2.flip()
        p1.queueInput(in1)
        p2.queueInput(in2)
        val o1 = p1.output
        val o2 = p2.output
        val out1 = ByteArray(o1.remaining()).also { o1.get(it) }
        val out2 = ByteArray(o2.remaining()).also { o2.get(it) }
        assertTrue(out1.contentEquals(out2))
        assertNotEquals(0, out1.size)
    }

    @Test
    @OptIn(UnstableApi::class)
    fun measureJvmKotlinBaselinesForHybridModules() {
        // 1. Biquad EQ Kotlin DSP (1024 & 4096 stereo frames @ 48kHz)
        for (frames in listOf(1024, 4096)) {
            val proc = BiquadEqAudioProcessor().apply {
                updateSettings(
                    EqState(
                        enabled = true,
                        preset = EqPreset.BASS_BOOST,
                        bandGainsDb = listOf(4.5f, 4.0f, 2.5f, 0.5f, -1.0f, 0.0f, 1.5f, 3.0f, 4.0f, 3.5f),
                        preampDb = 2.0f,
                        clippingProtection = true,
                        loudnessNormalization = true
                    ),
                    loudnessGainDb = -2.5f
                )
                configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
                flush(AudioProcessor.StreamMetadata.DEFAULT)
            }
            val pcmTemplate = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames * 2) {
                pcmTemplate.putShort((((i % 64) - 32) * 512).toShort())
            }
            val buf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(50) {
                pcmTemplate.clear(); buf.clear(); buf.put(pcmTemplate); buf.flip()
                proc.queueInput(buf)
                proc.output
            }
            val iters = 200
            val elapsedNs = measureNanoTime {
                repeat(iters) {
                    pcmTemplate.clear(); buf.clear(); buf.put(pcmTemplate); buf.flip()
                    proc.queueInput(buf)
                    proc.output
                }
            }
            val avgUs = (elapsedNs.toDouble() / iters) / 1_000.0
            println("[JVM_BASELINE] kotlin_biquad_eq_stereo_${frames}_frames=${"%.2f".format(avgUs)} us/buffer")
            assertTrue(avgUs >= 0.0)
        }

        // 2. DuplicateDetector Kotlin (500 & 2500 tracks) + JNI binary request encoding
        for (count in listOf(500, 2500)) {
            val tracks = List(count) { i ->
                Track(
                    id = "t_$i",
                    title = "Bài Hát Tình Yêu Số ${i % 400}",
                    artist = "Nghệ Sĩ ${i % 80}",
                    album = "Album",
                    source = MusicSource.OFFLINE,
                    durationMs = 210_000L + ((i % 3) * 400L),
                    format = AudioFormat.entries[i % 5],
                    bitrateKbps = 320,
                    sampleRateHz = 44100,
                    bitDepth = 16,
                    fileSizeBytes = 8_000_000L + (i * 1024L),
                    downloadStatus = DownloadStatus.COMPLETED
                )
            }
            repeat(2) { DuplicateDetector.findDuplicatesKotlin(tracks) }
            val iters = 5
            val elapsedNs = measureNanoTime {
                repeat(iters) { DuplicateDetector.findDuplicatesKotlin(tracks) }
            }
            val encodeNs = measureNanoTime {
                repeat(iters) { RustBridgePayloads.encodeDuplicateRequest(tracks) }
            }
            println("[JVM_BASELINE] kotlin_duplicate_detector_${count}_tracks=${"%.2f".format(elapsedNs / (iters * 1_000_000.0))} ms/call")
            println("[JVM_BASELINE] jni_encode_duplicate_request_${count}_tracks=${"%.2f".format(encodeNs / (iters * 1_000_000.0))} ms/call")
            assertTrue(elapsedNs > 0L)
        }
    }

    private fun ByteArrayOutputStream.writeIntLe(v: Int) {
        write(v and 0xFF)
        write((v ushr 8) and 0xFF)
        write((v ushr 16) and 0xFF)
        write((v ushr 24) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeStrLe(s: String) {
        val bytes = s.toByteArray(StandardCharsets.UTF_8)
        writeIntLe(bytes.size)
        write(bytes)
    }
}
