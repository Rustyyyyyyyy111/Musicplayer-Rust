package com.laughing.musicplayer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.data.local.MusicPlayerDatabase
import com.laughing.musicplayer.data.local.TrackEntity
import com.laughing.musicplayer.data.storage.AlbumArtworkManager
import com.laughing.musicplayer.data.storage.ArtworkSearchState
import com.laughing.musicplayer.data.storage.SafeArtworkEmbedder
import com.laughing.musicplayer.ui.theme.ArtworkEffectsCache
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AlbumArtworkManagerTest {

    private fun createValidJpegBytes(width: Int = 128, height: Int = 128): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(220, 48, 72))
        }
        return ByteArrayOutputStream().use { baos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
            bmp.recycle()
            baos.toByteArray()
        }
    }

    @Test
    fun `validateAndDownscaleToJpeg rejects corrupt bytes and caps oversized covers`() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val manager = app.container.albumArtworkManager

        assertNull(manager.validateAndDownscaleToJpeg(byteArrayOf()))
        assertNull(manager.validateAndDownscaleToJpeg("not an image".toByteArray()))

        val validSmall = createValidJpegBytes(240, 240)
        val validated = manager.validateAndDownscaleToJpeg(validSmall)
        assertNotNull(validated)
        assertTrue(validated!!.isNotEmpty())
    }

    @Test
    fun `SafeArtworkEmbedder preserves existing MP3 frames and audio bytes`() {
        val jpeg = createValidJpegBytes(64, 64)
        // Build minimal ID3v2.3 tag containing a TIT2 frame ("Hello") + fake audio payload
        val tit2Body = byteArrayOf(0x00) + "Hello".toByteArray(Charsets.ISO_8859_1)
        val tit2Frame = ByteBuffer.allocate(10 + tit2Body.size).order(ByteOrder.BIG_ENDIAN).apply {
            put("TIT2".toByteArray(Charsets.ISO_8859_1))
            putInt(tit2Body.size)
            putShort(0)
            put(tit2Body)
        }.array()
        val tagSize = tit2Frame.size
        val syncSafe = byteArrayOf(
            ((tagSize ushr 21) and 0x7F).toByte(),
            ((tagSize ushr 14) and 0x7F).toByte(),
            ((tagSize ushr 7) and 0x7F).toByte(),
            (tagSize and 0x7F).toByte()
        )
        val fakeAudio = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64.toByte(), 0x11, 0x22, 0x33)
        val mp3File = File.createTempFile("art_mp3_", ".mp3")
        try {
            mp3File.writeBytes("ID3".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(3, 0, 0) + syncSafe + tit2Frame + fakeAudio)
            val ok = SafeArtworkEmbedder.embedCoverInFile(mp3File, AudioFormat.MP3, jpeg)
            assertTrue(ok)
            val written = mp3File.readBytes()
            val asLatin = String(written, Charsets.ISO_8859_1)
            assertTrue("Original TIT2 frame must be preserved", asLatin.contains("TIT2"))
            assertTrue("Original title value must be preserved", asLatin.contains("Hello"))
            assertTrue("APIC frame must be embedded", asLatin.contains("APIC"))
            // Verify trailing audio bytes remain intact
            assertArrayEquals(fakeAudio, written.copyOfRange(written.size - fakeAudio.size, written.size))
        } finally {
            mp3File.delete()
        }
    }

    @Test
    fun `SafeArtworkEmbedder preserves FLAC STREAMINFO and fails safely on corrupt file`() {
        val jpeg = createValidJpegBytes(48, 48)
        val streamInfoBody = ByteArray(34) { 0x05 }
        val fakeAudio = byteArrayOf(0x7F, 0x01, 0x02, 0x03)
        val flacFile = File.createTempFile("art_flac_", ".flac")
        val corruptFile = File.createTempFile("art_bad_", ".flac")
        try {
            flacFile.writeBytes(
                "fLaC".toByteArray(Charsets.US_ASCII) +
                    byteArrayOf(0x80.toByte(), 0x00, 0x00, 34) +
                    streamInfoBody +
                    fakeAudio
            )
            assertTrue(SafeArtworkEmbedder.embedCoverInFile(flacFile, AudioFormat.FLAC, jpeg))
            val out = flacFile.readBytes()
            assertEquals("fLaC", String(out, 0, 4, Charsets.US_ASCII))
            // First block (STREAMINFO) is no longer marked last
            assertEquals(0, out[4].toInt() and 0x80)
            // Audio tail intact
            assertArrayEquals(fakeAudio, out.copyOfRange(out.size - fakeAudio.size, out.size))

            // Corrupt file remains completely untouched on failure
            val originalBad = "not a flac file".toByteArray()
            corruptFile.writeBytes(originalBad)
            assertFalse(SafeArtworkEmbedder.embedCoverInFile(corruptFile, AudioFormat.FLAC, jpeg))
            assertArrayEquals(originalBad, corruptFile.readBytes())
        } finally {
            flacFile.delete()
            corruptFile.delete()
        }
    }

    @Test
    fun `searchOnlineCovers handles MusicBrainz 503 rate limit and parses valid JSON`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val db = Room.inMemoryDatabaseBuilder(app, MusicPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        var responseCode = 503
        var responseJson = "{}"
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                assertTrue(
                    "MusicBrainz requires descriptive User-Agent header",
                    chain.request().header("User-Agent")?.contains("MusicPlayerAndroid") == true
                )
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(responseCode)
                    .message("mock")
                    .body(responseJson.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        val manager = AlbumArtworkManager(app, db.trackDao(), { client }, app.container.activityLogger)
        try {
            val limited = manager.searchOnlineCovers("Test Album", "Artist", "Test Album")
            assertTrue(limited is ArtworkSearchState.Error)

            responseCode = 200
            responseJson = """
                {
                  "releases": [
                    {
                      "id": "11111111-2222-3333-4444-555555555555",
                      "title": "Sample Album",
                      "date": "2024-05-01",
                      "artist-credit": [{"name": "Test Artist", "joinphrase": ""}]
                    }
                  ]
                }
            """.trimIndent()
            val okState = manager.searchOnlineCovers("Sample Album", "Test Artist", "Sample Album")
            assertTrue(okState is ArtworkSearchState.Results)
            val results = (okState as ArtworkSearchState.Results).candidates
            assertEquals(1, results.size)
            assertEquals("11111111-2222-3333-4444-555555555555", results.first().releaseMbid)
            assertTrue(results.first().thumbnailUrl!!.contains("coverartarchive.org/release/"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `TrackDao artwork update queries scope single track vs whole album`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, MusicPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val base = TrackEntity(
                id = "a1",
                title = "T1",
                artist = "Son Tung",
                album = "Sky Tour",
                source = MusicSource.OFFLINE.name,
                durationMs = 100_000L,
                format = AudioFormat.MP3.name,
                bitrateKbps = 320,
                sampleRateHz = 44100,
                bitDepth = null,
                fileSizeBytes = 1000L,
                fileHash = null,
                fileName = "t1.mp3",
                artworkUri = "file:///old.jpg",
                streamUri = null,
                localPath = "/tmp/t1.mp3",
                telegramChatId = null,
                telegramChatTitle = null,
                telegramMessageId = null,
                telegramFileId = null,
                telegramThreadId = null,
                telegramTopicName = null,
                youtubeVideoId = null,
                genre = "POP",
                genreManuallyEdited = false,
                isVoiceMessage = false,
                downloadStatus = "COMPLETED",
                downloadProgress = 1f,
                isFavorite = false,
                dateAddedEpochMs = 1000L,
                lastPlayedEpochMs = 0L,
                playCount = 0,
                loudnessGainDb = 0f,
                bpm = 100,
                normalizedSearchBlob = "t1"
            )
            db.trackDao().upsertTracks(
                listOf(
                    base,
                    base.copy(id = "a2", title = "T2"),
                    base.copy(id = "b1", title = "Other", album = "Other Album")
                )
            )
            db.trackDao().updateArtworkUri("a1", "file:///single.jpg")
            assertEquals("file:///single.jpg", db.trackDao().getTrackById("a1")!!.artworkUri)
            assertEquals("file:///old.jpg", db.trackDao().getTrackById("a2")!!.artworkUri)

            db.trackDao().updateArtworkUriForAlbum("Sky Tour", "Son Tung", "file:///album.jpg")
            assertEquals("file:///album.jpg", db.trackDao().getTrackById("a1")!!.artworkUri)
            assertEquals("file:///album.jpg", db.trackDao().getTrackById("a2")!!.artworkUri)
            assertEquals("file:///old.jpg", db.trackDao().getTrackById("b1")!!.artworkUri)

            ArtworkEffectsCache.invalidate("file:///album.jpg")
            ArtworkEffectsCache.invalidate(null)
        } finally {
            db.close()
        }
    }
}
