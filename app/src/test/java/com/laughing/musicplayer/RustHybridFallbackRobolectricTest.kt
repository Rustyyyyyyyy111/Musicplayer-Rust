package com.laughing.musicplayer

import android.content.Context
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.audio.CarConnectionSafeContext
import com.laughing.musicplayer.audio.MusicLibraryService
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.GenreType
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.data.local.ListeningBehaviorSnapshot
import com.laughing.musicplayer.data.local.TimeOfDayBucket
import com.laughing.musicplayer.data.local.TrackListeningSignal
import com.laughing.musicplayer.integrations.AiSmartMixEngine
import com.laughing.musicplayer.nativebridge.RustBridgePayloads
import com.laughing.musicplayer.nativebridge.RustCoreBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RustHybridFallbackRobolectricTest {

    private lateinit var app: MusicPlayerApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Context>().applicationContext as MusicPlayerApplication
        RustCoreBridge.resetForTest()
    }

    @After
    fun tearDown() {
        RustCoreBridge.resetForTest()
    }

    @Test
    fun rustCoreBridgeLogsInitializationStatusOnceToActivityLogger() = runBlocking {
        app.container.activityLogger.clear()
        val first = RustCoreBridge.ensureInitialized(app.container.activityLogger)
        val second = RustCoreBridge.ensureInitialized(app.container.activityLogger)

        assertTrue(first.attempted)
        assertFalse(first.isAvailable)
        assertEquals(first, second)

        // Allow ActivityLogger's serialized IO coroutine to persist the entry
        var bridgeLogs = emptyList<com.laughing.musicplayer.core.model.ActivityLogItem>()
        repeat(20) {
            bridgeLogs = app.container.activityLogger.recentLogs.first().filter { it.category == "RUST_CORE" }
            if (bridgeLogs.isNotEmpty()) return@repeat
            delay(25)
        }
        assertEquals(1, bridgeLogs.size)
        assertTrue(bridgeLogs.first().message.contains("Kotlin fallback"))
    }

    @Test
    fun aiSmartMixEnginePreservesTimeBucketsDiversityAndEmptyLibraryHandlingInFallback() = runBlocking {
        val engine = AiSmartMixEngine(
            youTubeRepository = app.container.youTubeMusicRepository,
            logger = app.container.activityLogger
        )

        val emptyMix = engine.generatePersonalMix(
            allTracks = emptyList(),
            snapshot = ListeningBehaviorSnapshot(),
            hourOfDay = 8,
            allowOnlineDiscovery = false
        )
        assertEquals(TimeOfDayBucket.MORNING, emptyMix.timeBucket)
        assertTrue(emptyMix.tracks.isEmpty())

        val now = System.currentTimeMillis()
        val tracks = buildList {
            for (i in 1..16) {
                add(
                    Track(
                        id = "fam_$i",
                        title = "Bản Nhạc Quen $i",
                        artist = if (i <= 8) "Sơn Tùng M-TP" else "Hoàng Dũng",
                        album = "Hits",
                        source = MusicSource.OFFLINE,
                        durationMs = 220_000L,
                        format = AudioFormat.M4A,
                        genre = GenreType.BALLAD,
                        playCount = 4 + i,
                        isFavorite = i == 1,
                        lastPlayedEpochMs = now - (i * 86_400_000L)
                    )
                )
            }
            for (i in 1..8) {
                add(
                    Track(
                        id = "disc_$i",
                        title = "Lofi Chill Mới $i",
                        artist = "Indie $i",
                        album = "Chill",
                        source = MusicSource.OFFLINE,
                        durationMs = 190_000L,
                        format = AudioFormat.MP3,
                        genre = GenreType.ACOUSTIC,
                        playCount = 0
                    )
                )
            }
        }
        val snapshot = ListeningBehaviorSnapshot(
            artistAffinity = mapOf("sơn tùng m-tp" to 15f, "hoàng dũng" to 9f),
            keywordAffinity = mapOf("Ballad" to 10f, "Lofi" to 7f),
            timeBucketGenres = mapOf(TimeOfDayBucket.LATE_NIGHT.name to mapOf(GenreType.BALLAD.name to 5)),
            trackSignals = mapOf(
                "fam_1" to TrackListeningSignal(
                    playStarts = 8,
                    completions = 8,
                    earlySkips = 0,
                    lastUpdatedMs = now
                )
            )
        )

        val nightMix = engine.generatePersonalMix(
            allTracks = tracks,
            snapshot = snapshot,
            hourOfDay = 23,
            refreshSeed = 1,
            allowOnlineDiscovery = false,
            targetSize = 18
        )
        assertEquals(TimeOfDayBucket.LATE_NIGHT, nightMix.timeBucket)
        assertEquals(18, nightMix.tracks.size)
        assertTrue(nightMix.tracks.any { it.id == "fam_1" })
        assertTrue(nightMix.discoveryCount >= 4)
    }

    @Test
    fun measureAiSmartMixKotlinAndPayloadEncodeBaselines() = runBlocking {
        val engine = AiSmartMixEngine(
            youTubeRepository = app.container.youTubeMusicRepository,
            logger = app.container.activityLogger
        )
        val now = 1_750_000_000_000L
        val snapshot = ListeningBehaviorSnapshot(
            artistAffinity = mapOf("nghệ sĩ 1" to 12f, "nghệ sĩ 2" to 8f),
            keywordAffinity = mapOf("Ballad" to 10f, "Lofi" to 6f),
            timeBucketGenres = mapOf(TimeOfDayBucket.EVENING.name to mapOf(GenreType.BALLAD.name to 8)),
            trackSignals = (0 until 500 step 5).associate { i ->
                "t_$i" to TrackListeningSignal(
                    playStarts = (i % 4) + 2,
                    completions = (i % 4) + 1,
                    earlySkips = if (i % 11 == 0) 5 else 0,
                    lastUpdatedMs = now
                )
            }
        )

        for (count in listOf(500, 2500)) {
            val tracks = List(count) { i ->
                Track(
                    id = "t_$i",
                    title = "Bản Ballad Chill Lofi $i",
                    artist = "Nghệ Sĩ ${i % 60}",
                    album = "Album",
                    source = if (i % 2 == 0) MusicSource.OFFLINE else MusicSource.TELEGRAM,
                    durationMs = 200_000L,
                    format = AudioFormat.entries[i % AudioFormat.entries.size],
                    genre = GenreType.entries[i % 12],
                    playCount = i % 15,
                    isFavorite = i % 7 == 0,
                    lastPlayedEpochMs = if (i % 3 == 0) now - 86_400_000L else 0L
                )
            }
            repeat(2) {
                engine.generatePersonalMixKotlin(
                    allTracks = tracks,
                    snapshot = snapshot,
                    hourOfDay = 21,
                    refreshSeed = 1,
                    allowOnlineDiscovery = false,
                    targetSize = 18
                )
            }
            val iters = 5
            val mixNs = measureNanoTime {
                repeat(iters) {
                    engine.generatePersonalMixKotlin(
                        allTracks = tracks,
                        snapshot = snapshot,
                        hourOfDay = 21,
                        refreshSeed = 1,
                        allowOnlineDiscovery = false,
                        targetSize = 18
                    )
                }
            }
            val encodeNs = measureNanoTime {
                repeat(iters) {
                    RustBridgePayloads.encodeSmartMixRequest(
                        tracks = tracks,
                        snapshot = snapshot,
                        timeBucket = TimeOfDayBucket.EVENING,
                        hourOfDay = 21,
                        refreshSeed = 1,
                        allowOnlineDiscovery = false,
                        targetSize = 18,
                        nowEpochMs = now
                    )
                }
            }
            println("[JVM_BASELINE] kotlin_smart_mix_${count}_tracks=${"%.2f".format(mixNs / (iters * 1_000_000.0))} ms/call")
            println("[JVM_BASELINE] jni_encode_smart_mix_${count}_tracks=${"%.2f".format(encodeNs / (iters * 1_000_000.0))} ms/call")
            assertTrue(mixNs > 0L)
        }
    }

    @Test
    @OptIn(UnstableApi::class)
    fun carConnectionSafeContextShortCircuitsMissingProviderAndForwardsWhenPresent() {
        assertFalse(CarConnectionSafeContext.hasCarConnectionProvider(app))

        val wrapped = CarConnectionSafeContext.wrapIfNeeded(app)
        assertSame(wrapped, wrapped.applicationContext)
        assertNotNull(wrapped.contentResolver)

        val provider = CarConnectionSafeContext.createSafeProvider(app)
        val cursor = provider.query(
            Uri.parse("content://${CarConnectionSafeContext.CAR_CONNECTION_AUTHORITY}"),
            arrayOf(CarConnectionSafeContext.CAR_CONNECTION_STATE_COLUMN),
            null,
            null,
            null
        )
        assertNotNull(cursor)
        cursor!!.use { c ->
            assertTrue(c.moveToFirst())
            val col = c.getColumnIndex(CarConnectionSafeContext.CAR_CONNECTION_STATE_COLUMN)
            assertTrue(col >= 0)
            assertEquals(0, c.getInt(col))
        }

        // When Android Auto provider is installed, wrapIfNeeded leaves the context unwrapped
        val shadowPm = Shadows.shadowOf(app.packageManager)
        val providerInfo = ProviderInfo().apply {
            packageName = "com.google.android.projection.gearhead"
            name = "com.google.android.gearhead.CarConnectionProvider"
            authority = CarConnectionSafeContext.CAR_CONNECTION_AUTHORITY
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = "com.google.android.projection.gearhead"
            }
        }
        shadowPm.addOrUpdateProvider(providerInfo)
        assertTrue(CarConnectionSafeContext.hasCarConnectionProvider(app))
        assertSame(app, CarConnectionSafeContext.wrapIfNeeded(app))
    }

    @Test
    @OptIn(UnstableApi::class)
    fun musicLibraryServiceBuildsSessionCleanlyOnGoogleSdk36WithoutCarProvider() {
        val originalManufacturer = Build.MANUFACTURER
        ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", "Google")
        try {
            val controller = Robolectric.buildService(MusicLibraryService::class.java).create()
            val service = controller.get()
            assertNotNull(service.getSessionPlayerForTesting())
            controller.destroy()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        } finally {
            ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", originalManufacturer)
        }
    }
}
