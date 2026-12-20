package com.laughing.musicplayer

import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.DownloadStatus
import com.laughing.musicplayer.core.model.GenreType
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.data.local.ListeningBehaviorSnapshot
import com.laughing.musicplayer.data.local.TimeOfDayBucket
import com.laughing.musicplayer.data.local.TrackListeningSignal
import com.laughing.musicplayer.nativebridge.RustBridgePayloads
import com.laughing.musicplayer.nativebridge.RustCoreBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * JVM contract and wire-codec parity suite covering all 14 JNI declarations
 * and Kotlin wrappers on [RustCoreBridge] plus every binary payload codec in
 * [RustBridgePayloads] matching `rust-core/src/`.
 *
 * NOTE: Because `libmusicplayer_core.so` is an arm64-v8a Android ELF library
 * and cannot be loaded on x86_64 JVM hosts (nor compiled when Rust/NDK is
 * absent), these tests verify contract signatures, fallback safety,
 * concurrency, and exact wire-format parity without faking native execution.
 */
class RustJniContractAndCodecParityTest {

    @Before
    fun setUp() {
        RustCoreBridge.resetForTest()
    }

    @After
    fun tearDown() {
        RustCoreBridge.resetForTest()
    }

    @Test
    fun reflectionConfirmsAll14StaticNativeJniDeclarationsMatchRustExports() {
        val expectedSignatures = mapOf(
            "nativeGetBridgeVersion" to (emptyList<Class<*>>() to Int::class.javaPrimitiveType),
            "nativeInitialize" to (emptyList<Class<*>>() to Boolean::class.javaPrimitiveType),
            "nativeCreateEqProcessor" to (emptyList<Class<*>>() to Long::class.javaPrimitiveType),
            "nativeConfigureEqProcessor" to (listOf(
                Long::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!
            ) to Boolean::class.javaPrimitiveType),
            "nativeFlushEqProcessor" to (listOf(
                Long::class.javaPrimitiveType!!
            ) to Boolean::class.javaPrimitiveType),
            "nativeUpdateEqSettings" to (listOf(
                Long::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                FloatArray::class.java,
                Float::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Float::class.javaPrimitiveType!!
            ) to Boolean::class.javaPrimitiveType),
            "nativeProcessPcm16Direct" to (listOf(
                Long::class.javaPrimitiveType!!,
                ByteBuffer::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!
            ) to Int::class.javaPrimitiveType),
            "nativeReleaseEqProcessor" to (listOf(
                Long::class.javaPrimitiveType!!
            ) to Boolean::class.javaPrimitiveType),
            "nativeComputeSha256File" to (listOf(String::class.java) to String::class.java),
            "nativeFindDuplicates" to (listOf(ByteArray::class.java) to ByteArray::class.java),
            "nativePlanSmartMix" to (listOf(ByteArray::class.java) to ByteArray::class.java),
            "nativeParseLrc" to (listOf(String::class.java) to ByteArray::class.java),
            "nativeQueryTracks" to (listOf(ByteArray::class.java) to ByteArray::class.java),
            "nativeAnalyzeAudioHeaders" to (listOf(String::class.java) to FloatArray::class.java)
        )

        val actualNativeMethods = RustCoreBridge::class.java.declaredMethods
            .filter { Modifier.isNative(it.modifiers) }
            .associateBy { it.name }

        assertEquals(
            "RustCoreBridge must declare exactly 14 native JNI functions",
            14,
            actualNativeMethods.size
        )
        assertEquals(expectedSignatures.keys, actualNativeMethods.keys)

        expectedSignatures.forEach { (name, sig) ->
            val method = actualNativeMethods[name]
            assertNotNull("Missing native method: $name", method)
            method!!
            assertTrue("$name must be static (@JvmStatic)", Modifier.isStatic(method.modifiers))
            assertTrue("$name should remain private behind Kotlin wrapper", Modifier.isPrivate(method.modifiers))
            assertEquals("Parameter mismatch for $name", sig.first, method.parameterTypes.toList())
            assertEquals("Return type mismatch for $name", sig.second, method.returnType)
        }
    }

    @Test
    fun all14KotlinWrappersDegradeSafelyWhenNativeLibraryUnavailable() {
        val status1 = RustCoreBridge.ensureInitialized()
        val status2 = RustCoreBridge.ensureInitialized()
        assertTrue(status1.attempted)
        assertFalse(status1.isAvailable)
        assertEquals(0, status1.bridgeVersion)
        assertEquals("Kotlin Fallback", status1.backendLabel)
        assertNotNull(status1.failureReason)
        assertEquals("Repeated ensureInitialized must return identical snapshot", status1, status2)
        assertFalse(RustCoreBridge.isNativeAvailable())
        assertEquals(status1, RustCoreBridge.status)

        // EQ lifecycle wrappers (covering invalid & positive handles, direct & heap ByteBuffers)
        assertNull(RustCoreBridge.createEqProcessor())
        assertFalse(RustCoreBridge.configureEqProcessor(0L, 48_000, 2))
        assertFalse(RustCoreBridge.configureEqProcessor(-5L, 48_000, 2))
        assertFalse(RustCoreBridge.configureEqProcessor(1L, 48_000, 2))
        assertFalse(RustCoreBridge.configureEqProcessor(1L, 0, 0))
        assertFalse(RustCoreBridge.flushEqProcessor(0L))
        assertFalse(RustCoreBridge.flushEqProcessor(-1L))
        assertFalse(RustCoreBridge.flushEqProcessor(1L))
        assertFalse(
            RustCoreBridge.updateEqSettings(
                handle = 0L,
                enabled = true,
                bandGainsDb = FloatArray(10),
                preampDb = 0f,
                clippingProtection = true,
                loudnessNormalization = true,
                trackLoudnessGainDb = 0f
            )
        )
        assertFalse(
            RustCoreBridge.updateEqSettings(
                handle = 7L,
                enabled = false,
                bandGainsDb = FloatArray(0),
                preampDb = 24f,
                clippingProtection = false,
                loudnessNormalization = false,
                trackLoudnessGainDb = -12f
            )
        )

        val directBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.LITTLE_ENDIAN)
        val heapBuf = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(-1, RustCoreBridge.processPcm16Direct(0L, directBuf, 0, 64))
        assertEquals(-1, RustCoreBridge.processPcm16Direct(1L, heapBuf, 0, 64))
        assertEquals(-1, RustCoreBridge.processPcm16Direct(1L, directBuf, -4, 16))
        assertEquals(-1, RustCoreBridge.processPcm16Direct(1L, directBuf, 0, 0))
        assertEquals(-1, RustCoreBridge.processPcm16Direct(1L, directBuf, 0, 64))

        assertFalse(RustCoreBridge.releaseEqProcessor(0L))
        assertFalse(RustCoreBridge.releaseEqProcessor(-1L))
        assertFalse(RustCoreBridge.releaseEqProcessor(1L))

        // Stateless library / lyrics / metadata wrappers
        assertNull(RustCoreBridge.computeSha256File(""))
        assertNull(RustCoreBridge.computeSha256File("/does/not/exist.flac"))
        assertNull(RustCoreBridge.findDuplicatesNative(ByteArray(0)))
        assertNull(RustCoreBridge.findDuplicatesNative(byteArrayOf(0, 0, 0, 0)))
        assertNull(RustCoreBridge.planSmartMixNative(ByteArray(0)))
        assertNull(RustCoreBridge.planSmartMixNative(byteArrayOf(0, 0, 0, 0)))
        assertNull(RustCoreBridge.parseLrcNative(""))
        assertNull(RustCoreBridge.parseLrcNative("   \n\t "))
        assertNull(RustCoreBridge.parseLrcNative("[00:01.00]Xin chào"))
        assertNull(RustCoreBridge.queryTracksNative(ByteArray(0)))
        assertNull(RustCoreBridge.queryTracksNative(byteArrayOf(0, 0, 0, 0)))
        assertNull(RustCoreBridge.analyzeAudioHeadersNative(""))
        assertNull(RustCoreBridge.analyzeAudioHeadersNative("   "))
        assertNull(RustCoreBridge.analyzeAudioHeadersNative("/does/not/exist.mp3"))
    }

    @Test
    fun forceFallbackModeOverridesStatusAndGuardsAllWrappers() {
        RustCoreBridge.setForceFallbackForTest(true)
        val forced = RustCoreBridge.status
        assertTrue(forced.attempted)
        assertFalse(forced.isAvailable)
        assertEquals("Forced fallback for test", forced.failureReason)
        assertEquals(forced, RustCoreBridge.ensureInitialized())
        assertFalse(RustCoreBridge.isNativeAvailable())
        assertNull(RustCoreBridge.createEqProcessor())
        assertNull(RustCoreBridge.parseLrcNative("[00:00.50]Test"))
        assertNull(RustCoreBridge.analyzeAudioHeadersNative("/tmp/a.flac"))

        RustCoreBridge.resetForTest()
        assertFalse(RustCoreBridge.status.attempted)
        assertFalse(RustCoreBridge.status.isAvailable)
    }

    @Test
    fun concurrentInitializationAndWrapperCallsAreThreadSafe() {
        val threadCount = 8
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount)
        val errorRef = AtomicReference<Throwable?>(null)
        val statuses = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        val executor = Executors.newFixedThreadPool(threadCount)
        try {
            repeat(threadCount) { idx ->
                executor.execute {
                    try {
                        startLatch.await(5, TimeUnit.SECONDS)
                        val st = RustCoreBridge.ensureInitialized()
                        statuses += st.isAvailable
                        val buf = ByteBuffer.allocateDirect(32).order(ByteOrder.LITTLE_ENDIAN)
                        assertNull(RustCoreBridge.createEqProcessor())
                        assertFalse(RustCoreBridge.configureEqProcessor(idx + 1L, 44_100, 2))
                        assertFalse(RustCoreBridge.flushEqProcessor(idx + 1L))
                        assertFalse(
                            RustCoreBridge.updateEqSettings(
                                idx + 1L, true, FloatArray(10), 0f, true, true, 0f
                            )
                        )
                        assertEquals(-1, RustCoreBridge.processPcm16Direct(idx + 1L, buf, 0, 32))
                        assertFalse(RustCoreBridge.releaseEqProcessor(idx + 1L))
                        assertNull(RustCoreBridge.computeSha256File("/tmp/missing_$idx.mp3"))
                        assertNull(RustCoreBridge.findDuplicatesNative(byteArrayOf(0, 0, 0, 0)))
                        assertNull(RustCoreBridge.planSmartMixNative(byteArrayOf(0, 0, 0, 0)))
                        assertNull(RustCoreBridge.parseLrcNative("[00:0$idx.00]Line $idx"))
                        assertNull(RustCoreBridge.queryTracksNative(byteArrayOf(0, 0, 0, 0)))
                        assertNull(RustCoreBridge.analyzeAudioHeadersNative("/tmp/missing_$idx.flac"))
                    } catch (t: Throwable) {
                        errorRef.compareAndSet(null, t)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            startLatch.countDown()
            assertTrue("Concurrent bridge test timed out", doneLatch.await(10, TimeUnit.SECONDS))
            assertNull("Unexpected concurrent error: ${errorRef.get()}", errorRef.get())
            assertEquals(threadCount, statuses.size)
            assertTrue(statuses.all { !it })
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun enumOrdinalsMatchRustCoreContractConstants() {
        // Matches rust-core/src/library/duplicate.rs:48
        assertEquals(
            listOf(
                AudioFormat.MP3, AudioFormat.FLAC, AudioFormat.WAV, AudioFormat.M4A,
                AudioFormat.AAC, AudioFormat.ALAC, AudioFormat.OGG, AudioFormat.OPUS,
                AudioFormat.APE, AudioFormat.OTHER
            ),
            AudioFormat.entries
        )

        // Matches rust-core/src/smart_mix/scoring.rs:9-11
        assertEquals(
            listOf(
                GenreType.BALLAD, GenreType.TRU_TINH, GenreType.BOLERO, GenreType.EDM,
                GenreType.REMIX, GenreType.HOUSE, GenreType.POP, GenreType.ROCK,
                GenreType.RAP_HIPHOP, GenreType.ACOUSTIC, GenreType.CLASSICAL,
                GenreType.JAZZ, GenreType.OTHER
            ),
            GenreType.entries
        )

        // Matches rust-core/src/smart_mix/scoring.rs:30-31
        assertEquals(
            listOf(
                TimeOfDayBucket.MORNING, TimeOfDayBucket.AFTERNOON,
                TimeOfDayBucket.EVENING, TimeOfDayBucket.LATE_NIGHT
            ),
            TimeOfDayBucket.entries
        )
        assertEquals(TimeOfDayBucket.MORNING, TimeOfDayBucket.fromHour(5))
        assertEquals(TimeOfDayBucket.MORNING, TimeOfDayBucket.fromHour(11))
        assertEquals(TimeOfDayBucket.AFTERNOON, TimeOfDayBucket.fromHour(12))
        assertEquals(TimeOfDayBucket.AFTERNOON, TimeOfDayBucket.fromHour(17))
        assertEquals(TimeOfDayBucket.EVENING, TimeOfDayBucket.fromHour(18))
        assertEquals(TimeOfDayBucket.EVENING, TimeOfDayBucket.fromHour(21))
        assertEquals(TimeOfDayBucket.LATE_NIGHT, TimeOfDayBucket.fromHour(22))
        assertEquals(TimeOfDayBucket.LATE_NIGHT, TimeOfDayBucket.fromHour(4))
    }

    @Test
    fun duplicateRequestWireFormatMatchesRustDecoderFieldByField() {
        val tracks = listOf(
            Track(
                id = "dup_1",
                title = "Chúng Ta Của Hiện Tại",
                artist = "Sơn Tùng M-TP",
                album = "Single",
                source = MusicSource.TELEGRAM,
                durationMs = 301_234L,
                format = AudioFormat.MP3,
                bitrateKbps = 320,
                sampleRateHz = 44_100,
                bitDepth = null, // must serialize as default 16
                fileSizeBytes = 12_048_123L,
                fileHash = null, // must serialize as empty string
                downloadStatus = DownloadStatus.NONE
            ),
            Track(
                id = "dup_2",
                title = "Đêm Trăng Tình Yêu",
                artist = "Lệ Quyên",
                album = "Bolero",
                source = MusicSource.OFFLINE,
                durationMs = 245_000L,
                format = AudioFormat.FLAC,
                bitrateKbps = 1411,
                sampleRateHz = 96_000,
                bitDepth = 24,
                fileSizeBytes = 44_000_000L,
                fileHash = "abcdef0123456789",
                downloadStatus = DownloadStatus.COMPLETED
            )
        )

        val bytes = RustBridgePayloads.encodeDuplicateRequest(tracks)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(2, buf.int)
        // Track 0
        assertEquals(0, buf.int)
        assertEquals("dup_1", buf.readUtf8Str())
        assertEquals("Chúng Ta Của Hiện Tại", buf.readUtf8Str())
        assertEquals("Sơn Tùng M-TP", buf.readUtf8Str())
        assertEquals("", buf.readUtf8Str())
        assertEquals(301_234L, buf.long)
        assertEquals(12_048_123L, buf.long)
        assertEquals(AudioFormat.MP3.ordinal, buf.int)
        assertEquals(320, buf.int)
        assertEquals(44_100, buf.int)
        assertEquals(16, buf.int)
        assertEquals(0, buf.get().toInt())
        // Track 1
        assertEquals(1, buf.int)
        assertEquals("dup_2", buf.readUtf8Str())
        assertEquals("Đêm Trăng Tình Yêu", buf.readUtf8Str())
        assertEquals("Lệ Quyên", buf.readUtf8Str())
        assertEquals("abcdef0123456789", buf.readUtf8Str())
        assertEquals(245_000L, buf.long)
        assertEquals(44_000_000L, buf.long)
        assertEquals(AudioFormat.FLAC.ordinal, buf.int)
        assertEquals(1411, buf.int)
        assertEquals(96_000, buf.int)
        assertEquals(24, buf.int)
        assertEquals(1, buf.get().toInt())
        assertEquals("No trailing unread bytes allowed", 0, buf.remaining())

        // Verify valid hash group decoding + corrupt rejection
        val hashResp = ByteArrayOutputStream().apply {
            writeIntLe(1)
            write(1)
            writeStrLe("hash_abcdef0123456789")
            writeIntLe(1)
            writeIntLe(2)
            writeIntLe(1)
            writeIntLe(0)
        }.toByteArray()
        val decoded = RustBridgePayloads.decodeDuplicateResponse(hashResp, tracks)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.size)
        assertEquals("Trùng mã băm SHA-256 tệp tin", decoded[0].reason)
        assertEquals("dup_2", decoded[0].recommendedKeepId)

        assertNull(RustBridgePayloads.decodeDuplicateResponse(ByteArray(0), tracks))
        val badGroupCount = ByteArrayOutputStream().apply { writeIntLe(5) }.toByteArray()
        assertNull(RustBridgePayloads.decodeDuplicateResponse(badGroupCount, tracks))
        val zeroMembers = ByteArrayOutputStream().apply {
            writeIntLe(1)
            write(0)
            writeStrLe("g")
            writeIntLe(0)
            writeIntLe(0)
        }.toByteArray()
        assertNull(RustBridgePayloads.decodeDuplicateResponse(zeroMembers, tracks))
    }

    @Test
    fun smartMixRequestWireFormatMatchesRustDecoderFieldByField() {
        val tracks = listOf(
            Track(
                id = "sm_1",
                title = "Chờ Em Trong Đêm",
                artist = "Hoàng Dũng",
                album = "Acoustic Session",
                source = MusicSource.OFFLINE,
                durationMs = 215_000L,
                format = AudioFormat.FLAC,
                genre = GenreType.ACOUSTIC,
                playCount = 7,
                isFavorite = true,
                lastPlayedEpochMs = 1_750_000_123_000L
            ),
            Track(
                id = "sm_2",
                title = "Đêm Khuya Lofi",
                artist = "Indie VN",
                album = "Chill Tape",
                source = MusicSource.YOUTUBE_MUSIC,
                durationMs = 180_000L,
                format = AudioFormat.OPUS,
                genre = GenreType.BALLAD,
                playCount = 0,
                isFavorite = false,
                lastPlayedEpochMs = 0L
            )
        )
        val snapshot = ListeningBehaviorSnapshot(
            artistAffinity = mapOf("hoàng dũng" to 11.25f),
            keywordAffinity = mapOf("Acoustic" to 6.5f),
            timeBucketGenres = mapOf(
                TimeOfDayBucket.LATE_NIGHT.name to mapOf(
                    GenreType.BALLAD.name to 4,
                    "UNKNOWN_GENRE_IGNORED" to 9
                )
            ),
            trackSignals = mapOf(
                "sm_1" to TrackListeningSignal(
                    playStarts = 6,
                    completions = 5,
                    earlySkips = 1,
                    lastUpdatedMs = 1_750_000_200_000L
                )
            )
        )

        val bytes = RustBridgePayloads.encodeSmartMixRequest(
            tracks = tracks,
            snapshot = snapshot,
            timeBucket = TimeOfDayBucket.LATE_NIGHT,
            hourOfDay = 23,
            refreshSeed = 42,
            allowOnlineDiscovery = true,
            targetSize = 18,
            nowEpochMs = 1_750_000_500_000L
        )
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(23, buf.int)
        assertEquals(42, buf.int)
        assertEquals(1, buf.get().toInt())
        assertEquals(18, buf.int)
        assertEquals(1_750_000_500_000L, buf.long)

        assertEquals(1, buf.int)
        assertEquals("hoàng dũng", buf.readUtf8Str())
        assertEquals(11.25f, buf.float, 0.0001f)

        assertEquals(1, buf.int)
        assertEquals("Acoustic", buf.readUtf8Str())
        assertEquals(6.5f, buf.float, 0.0001f)

        // Unknown genre string filtered out cleanly
        assertEquals(1, buf.int)
        assertEquals(GenreType.BALLAD.ordinal, buf.int)
        assertEquals(4, buf.int)

        assertEquals(2, buf.int)
        // Track 0 (hasSignal = 1)
        assertEquals(0, buf.int)
        assertEquals("sm_1", buf.readUtf8Str())
        assertEquals("Chờ Em Trong Đêm", buf.readUtf8Str())
        assertEquals("Hoàng Dũng", buf.readUtf8Str())
        assertEquals("Acoustic Session", buf.readUtf8Str())
        assertEquals(GenreType.ACOUSTIC.ordinal, buf.int)
        assertEquals(1, buf.get().toInt())
        assertEquals(7, buf.int)
        assertEquals(1, buf.get().toInt())
        assertEquals(1_750_000_123_000L, buf.long)
        assertEquals(1, buf.get().toInt())
        assertEquals(5, buf.int)
        assertEquals(1, buf.int)
        assertEquals(5f / 6f, buf.float, 0.001f)

        // Track 1 (hasSignal = 0)
        assertEquals(1, buf.int)
        assertEquals("sm_2", buf.readUtf8Str())
        assertEquals("Đêm Khuya Lofi", buf.readUtf8Str())
        assertEquals("Indie VN", buf.readUtf8Str())
        assertEquals("Chill Tape", buf.readUtf8Str())
        assertEquals(GenreType.BALLAD.ordinal, buf.int)
        assertEquals(0, buf.get().toInt())
        assertEquals(0, buf.int)
        assertEquals(0, buf.get().toInt())
        assertEquals(0L, buf.long)
        assertEquals(0, buf.get().toInt())
        assertEquals(0, buf.int)
        assertEquals(0, buf.int)
        assertEquals(0.5f, buf.float, 0.0001f)
        assertEquals("No trailing unread bytes allowed", 0, buf.remaining())

        // Verify valid response + corrupt/overflow guards
        val validResp = ByteArrayOutputStream().apply {
            write(TimeOfDayBucket.LATE_NIGHT.ordinal)
            writeIntLe(2)
            writeIntLe(1)
            writeIntLe(1)
            writeIntLe(1); writeStrLe("hoàng dũng")
            writeIntLe(1); writeStrLe("Acoustic")
            writeIntLe(1); writeIntLe(0)
            writeIntLe(1); writeIntLe(1)
            writeIntLe(1); writeIntLe(1)
            writeIntLe(2); writeIntLe(0); writeIntLe(1)
        }.toByteArray()
        val plan = RustBridgePayloads.decodeSmartMixResponse(validResp, tracks.size)
        assertNotNull(plan)
        assertEquals(TimeOfDayBucket.LATE_NIGHT, plan!!.timeBucket)
        assertEquals(setOf("hoàng dũng"), plan.favoriteArtists)
        assertEquals(listOf(0), plan.familiarSelectedIndices)
        assertEquals(listOf(1), plan.discoveryLocalIndices)

        val unknownBucketResp = validResp.copyOf().apply { this[0] = 0x7F.toByte() }
        assertEquals(
            TimeOfDayBucket.EVENING,
            RustBridgePayloads.decodeSmartMixResponse(unknownBucketResp, tracks.size)?.timeBucket
        )

        val hugeFavCount = ByteArrayOutputStream().apply {
            write(0); writeIntLe(1); writeIntLe(1); writeIntLe(0); writeIntLe(65)
        }.toByteArray()
        assertNull(RustBridgePayloads.decodeSmartMixResponse(hugeFavCount, tracks.size))
        assertNull(RustBridgePayloads.decodeSmartMixResponse(ByteArray(0), tracks.size))
    }

    @Test
    fun lrcAndQueryWireCodecsMatchRustContractsAndRejectMalformedPayloads() {
        // LRC response matching rust-core/src/lyrics/mod.rs encode_lrc_lines
        val lrcResp = ByteArrayOutputStream().apply {
            writeIntLe(2)
            writeLongLe(5_000L)
            writeStrLe("Lời bài hát tiếng Việt")
            write(0)
            writeLongLe(12_500L)
            writeStrLe("사랑해")
            write(1)
            writeStrLe("saranghae")
        }.toByteArray()
        val parsed = RustBridgePayloads.decodeLrcResponse(lrcResp)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.size)
        assertEquals(5_000L, parsed[0].timestampMs)
        assertEquals("Lời bài hát tiếng Việt", parsed[0].text)
        assertNull(parsed[0].romanization)
        assertEquals(12_500L, parsed[1].timestampMs)
        assertEquals("사랑해", parsed[1].text)
        assertEquals("saranghae", parsed[1].romanization)

        val badLrcCount = ByteArrayOutputStream().apply { writeIntLe(20_001) }.toByteArray()
        assertNull(RustBridgePayloads.decodeLrcResponse(badLrcCount))
        val badLrcStrLen = ByteArrayOutputStream().apply {
            writeIntLe(1); writeLongLe(0L); writeIntLe(999)
        }.toByteArray()
        assertNull(RustBridgePayloads.decodeLrcResponse(badLrcStrLen))
        assertNull(RustBridgePayloads.decodeLrcResponse(ByteArray(0)))

        // Query request/response matching rust-core/src/library/query.rs
        val tracks = listOf(
            Track(
                id = "q0",
                title = "Chờ Em",
                artist = "Sơn Tùng",
                album = "Album Đẹp",
                source = MusicSource.TELEGRAM,
                durationMs = 200_000L,
                format = AudioFormat.FLAC,
                genre = GenreType.BALLAD,
                telegramTopicName = "Nhạc Việt",
                fileName = "cho_em.flac"
            )
        )
        val reqBytes = RustBridgePayloads.encodeQueryRequest(
            tracks = tracks,
            filterSource = null,
            filterGenre = GenreType.BALLAD,
            query = "cho em"
        )
        val qBuf = ByteBuffer.wrap(reqBytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(-1, qBuf.int)
        assertEquals(GenreType.BALLAD.ordinal, qBuf.int)
        assertEquals("cho em", qBuf.readUtf8Str())
        assertEquals(1, qBuf.int)
        assertEquals(0, qBuf.int)
        assertEquals(MusicSource.TELEGRAM.ordinal, qBuf.int)
        assertEquals(GenreType.BALLAD.ordinal, qBuf.int)
        assertEquals("Chờ Em Sơn Tùng Album Đẹp Nhạc Việt cho_em.flac", qBuf.readUtf8Str())
        assertEquals(0, qBuf.remaining())

        val qResp = ByteArrayOutputStream().apply {
            writeIntLe(1)
            writeIntLe(0)
        }.toByteArray()
        assertEquals(listOf("q0"), RustBridgePayloads.decodeQueryResponse(qResp, tracks)?.map { it.id })
        val badQIdx = ByteArrayOutputStream().apply {
            writeIntLe(1)
            writeIntLe(5)
        }.toByteArray()
        assertNull(RustBridgePayloads.decodeQueryResponse(badQIdx, tracks))
        assertNull(RustBridgePayloads.decodeQueryResponse(ByteArray(0), tracks))
    }

    private fun ByteBuffer.readUtf8Str(): String {
        val len = int
        assertTrue("Invalid negative or oversized UTF-8 string length: $len", len >= 0 && len <= remaining())
        val bytes = ByteArray(len)
        get(bytes)
        return String(bytes, StandardCharsets.UTF_8)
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
        val b = s.toByteArray(StandardCharsets.UTF_8)
        writeIntLe(b.size)
        write(b)
    }
}
