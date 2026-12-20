package com.laughing.musicplayer.audio

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.VietnameseTextNormalizer
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.local.TrackDao
import com.laughing.musicplayer.data.youtube.YouTubeMusicRepository
import com.laughing.musicplayer.data.youtube.YouTubeSearchTab
import kotlinx.coroutines.flow.first

data class VoicePlaybackRequest(
    val query: String,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val focus: String? = null
) {
    val effectiveQuery: String
        get() = query.trim().ifBlank {
            listOfNotNull(
                title?.trim()?.takeIf { it.isNotBlank() },
                artist?.trim()?.takeIf { it.isNotBlank() },
                album?.trim()?.takeIf { it.isNotBlank() }
            ).joinToString(" ")
        }
}

sealed interface VoiceResolutionResult {
    data class Matched(
        val tracks: List<Track>,
        val matchedSourceLabel: String
    ) : VoiceResolutionResult

    data class NotFound(val query: String) : VoiceResolutionResult
}

object VoicePlaybackResolver {

    internal fun extractFromIntent(intent: Intent?): VoicePlaybackRequest? {
        if (intent == null) return null
        val action = intent.action
        if (action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH &&
            action != "com.google.android.gms.actions.SEARCH_ACTION"
        ) {
            return null
        }
        return extractFromBundle(
            rawQuery = intent.getStringExtra(SearchManager.QUERY)
                ?: intent.getStringExtra(Intent.EXTRA_TEXT),
            extras = intent.extras
        )
    }

    internal fun extractFromMediaItem(item: MediaItem): VoicePlaybackRequest? {
        val rawQuery = item.requestMetadata.searchQuery
        val extras = item.requestMetadata.extras
        val parsed = extractFromBundle(rawQuery = rawQuery, extras = extras)
        val hasExplicitIntentSignals = !rawQuery.isNullOrBlank() ||
            extras?.containsKey(MediaStore.EXTRA_MEDIA_TITLE) == true ||
            extras?.containsKey(MediaStore.EXTRA_MEDIA_ARTIST) == true ||
            extras?.containsKey(MediaStore.EXTRA_MEDIA_ALBUM) == true ||
            extras?.containsKey(MediaStore.EXTRA_MEDIA_FOCUS) == true ||
            extras?.containsKey(SearchManager.QUERY) == true ||
            item.mediaId.isBlank()
        return if (hasExplicitIntentSignals) parsed else null
    }

    internal fun extractFromBundle(
        rawQuery: String?,
        extras: Bundle?
    ): VoicePlaybackRequest {
        val q = rawQuery?.trim().orEmpty().ifBlank {
            extras?.getString(SearchManager.QUERY)?.trim().orEmpty()
        }
        val title = extras?.getString(MediaStore.EXTRA_MEDIA_TITLE)?.trim()?.takeIf { it.isNotBlank() }
        val artist = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST)?.trim()?.takeIf { it.isNotBlank() }
        val album = extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM)?.trim()?.takeIf { it.isNotBlank() }
        val focus = extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS)?.trim()?.takeIf { it.isNotBlank() }
        return VoicePlaybackRequest(
            query = q,
            title = title,
            artist = artist,
            album = album,
            focus = focus
        )
    }

    /**
     * Ranks library tracks for a voice playback request.
     * Prioritizes local sources (Offline -> Telegram) over previously cached YouTube tracks,
     * and distinguishes exact title/artist matches from fuzzy token matches.
     */
    internal fun rankLibraryMatches(
        request: VoicePlaybackRequest,
        libraryTracks: List<Track>
    ): List<Track> {
        val query = request.effectiveQuery
        if (query.isBlank() || libraryTracks.isEmpty()) return emptyList()

        val normQuery = VietnameseTextNormalizer.normalize(query)
        val normTitleReq = request.title?.let { VietnameseTextNormalizer.normalize(it) }.orEmpty()
        val normArtistReq = request.artist?.let { VietnameseTextNormalizer.normalize(it) }.orEmpty()
        val normAlbumReq = request.album?.let { VietnameseTextNormalizer.normalize(it) }.orEmpty()

        val scored = libraryTracks.mapNotNull { track ->
            val normTitle = VietnameseTextNormalizer.normalize(track.title)
            val normArtist = VietnameseTextNormalizer.normalize(track.artist)
            val normAlbum = VietnameseTextNormalizer.normalize(track.album)
            val combinedBlob = "${track.title} ${track.artist} ${track.album} ${track.telegramTopicName.orEmpty()} ${track.fileName}"

            var score = 0
            val exactTitleMatch = (normTitleReq.isNotEmpty() && normTitle == normTitleReq) ||
                (normTitle == normQuery)
            val exactArtistMatch = (normArtistReq.isNotEmpty() && normArtist == normArtistReq) ||
                (normArtist == normQuery)
            val exactCombinedMatch = "$normTitle $normArtist".trim() == normQuery ||
                "$normArtist $normTitle".trim() == normQuery

            if (exactTitleMatch && (normArtistReq.isEmpty() || normArtist.contains(normArtistReq))) {
                score += 120
            } else if (exactCombinedMatch) {
                score += 110
            } else if (exactArtistMatch) {
                score += 90
            }

            if (normTitleReq.isNotEmpty() && normTitle.contains(normTitleReq)) score += 35
            if (normArtistReq.isNotEmpty() && normArtist.contains(normArtistReq)) score += 30
            if (normAlbumReq.isNotEmpty() && normAlbum.contains(normAlbumReq)) score += 20

            val generalMatch = VietnameseTextNormalizer.matches(combinedBlob, query)
            if (generalMatch) {
                score += 40
            }

            if (score <= 0) return@mapNotNull null

            val isExactLocal = track.source != MusicSource.YOUTUBE_MUSIC && (exactTitleMatch || exactCombinedMatch || exactArtistMatch)
            val sourcePriorityBonus = when (track.source) {
                MusicSource.OFFLINE -> if (isExactLocal) 50 else 25
                MusicSource.TELEGRAM -> if (isExactLocal) 40 else 18
                MusicSource.YOUTUBE_MUSIC -> 0
            }
            Triple(track, score + sourcePriorityBonus, isExactLocal)
        }

        return scored
            .sortedWith(
                compareByDescending<Triple<Track, Int, Boolean>> { it.third }
                    .thenByDescending { it.second }
                    .thenBy { it.first.title.length }
            )
            .map { it.first }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun resolveTracksForVoiceRequest(
        request: VoicePlaybackRequest,
        trackDao: TrackDao,
        playerController: DualPlayerCrossfadeController,
        settingsDataStore: SettingsDataStore,
        youTubeRepository: YouTubeMusicRepository
    ): VoiceResolutionResult {
        val libraryTracks = trackDao.getAllTracksOnce().map { it.toDomain() }
        val effectiveQuery = request.effectiveQuery

        if (effectiveQuery.isBlank()) {
            val resumeQueue = resolveResumeTracks(
                libraryTracks = libraryTracks,
                playerController = playerController,
                settingsDataStore = settingsDataStore
            )
            return if (resumeQueue.isNotEmpty()) {
                VoiceResolutionResult.Matched(
                    tracks = resumeQueue,
                    matchedSourceLabel = resumeQueue.first().source.labelVi
                )
            } else {
                VoiceResolutionResult.NotFound("")
            }
        }

        val rankedLibrary = rankLibraryMatches(request, libraryTracks)
        val localPreferred = rankedLibrary.filter { it.source != MusicSource.YOUTUBE_MUSIC }
        if (localPreferred.isNotEmpty()) {
            return VoiceResolutionResult.Matched(
                tracks = localPreferred.take(25),
                matchedSourceLabel = localPreferred.first().source.labelVi
            )
        }

        val ytResult = youTubeRepository.search(effectiveQuery, YouTubeSearchTab.VIDEOS)
            .getOrNull()
            ?.tracks
            .orEmpty()
        if (ytResult.isNotEmpty()) {
            return VoiceResolutionResult.Matched(
                tracks = ytResult.take(25),
                matchedSourceLabel = MusicSource.YOUTUBE_MUSIC.labelVi
            )
        }

        if (rankedLibrary.isNotEmpty()) {
            return VoiceResolutionResult.Matched(
                tracks = rankedLibrary.take(25),
                matchedSourceLabel = rankedLibrary.first().source.labelVi
            )
        }

        return VoiceResolutionResult.NotFound(effectiveQuery)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun resolveResumeTracks(
        libraryTracks: List<Track>,
        playerController: DualPlayerCrossfadeController,
        settingsDataStore: SettingsDataStore
    ): List<Track> {
        val state = playerController.playbackState.value
        val activeQueue = state.queue
        if (activeQueue.isNotEmpty()) {
            val startIdx = state.currentIndex.coerceIn(0, activeQueue.lastIndex)
            return if (startIdx == 0) {
                activeQueue
            } else {
                listOf(activeQueue[startIdx]) +
                    activeQueue.drop(startIdx + 1) +
                    activeQueue.take(startIdx)
            }
        }
        val currentTrack = state.currentTrack
        if (currentTrack != null) return listOf(currentTrack)

        val prefs = settingsDataStore.preferencesFlow.first()
        val checkpointTrack = prefs.lastTrackId?.let { id ->
            libraryTracks.firstOrNull { it.id == id }
        }
        if (checkpointTrack != null) {
            return listOf(checkpointTrack) + libraryTracks.filter { it.id != checkpointTrack.id }.take(20)
        }

        val mostRecent = libraryTracks
            .filter { it.lastPlayedEpochMs > 0L }
            .sortedByDescending { it.lastPlayedEpochMs }
        if (mostRecent.isNotEmpty()) return mostRecent.take(25)

        val offlineFirst = libraryTracks.filter { it.source == MusicSource.OFFLINE }
        if (offlineFirst.isNotEmpty()) return offlineFirst.take(25)

        return libraryTracks.take(25)
    }
}
