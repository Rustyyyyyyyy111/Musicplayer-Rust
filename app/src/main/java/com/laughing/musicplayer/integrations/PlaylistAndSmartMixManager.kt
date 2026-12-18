package com.laughing.musicplayer.integrations

import com.laughing.musicplayer.core.model.GenreType
import com.laughing.musicplayer.core.model.PlaylistItem
import com.laughing.musicplayer.core.model.SmartPlaylistType
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.data.local.PlaylistDao
import com.laughing.musicplayer.data.local.PlaylistEntity
import com.laughing.musicplayer.data.local.PlaylistTrackCrossRef
import com.laughing.musicplayer.data.local.TrackDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar
import java.util.UUID

class PlaylistAndSmartMixManager(
    private val playlistDao: PlaylistDao,
    private val trackDao: TrackDao,
    private val logger: ActivityLogger
) {
    private val playlistMutationMutex = Mutex()
    val playlists: Flow<List<PlaylistItem>> = combine(
        playlistDao.observePlaylists(),
        playlistDao.observePlaylistTrackCounts()
    ) { list, countRows ->
        val countsById = countRows.associate { it.playlistId to it.trackCount }
        list.map { entity ->
            entity.toDomain(countsById[entity.id] ?: 0)
        }
    }

    fun observeSmartPlaylist(type: SmartPlaylistType): Flow<List<Track>> {
        val now = System.currentTimeMillis()
        val flow = when (type) {
            SmartPlaylistType.NOT_PLAYED_30_DAYS -> {
                val thirtyDaysAgo = now - (30L * 24L * 60L * 60L * 1000L)
                trackDao.observeNotPlayedIn30Days(thirtyDaysAgo)
            }
            SmartPlaylistType.MOST_PLAYED_THIS_MONTH -> {
                val cal = Calendar.getInstance().apply {
                    set(Calendar.DAY_OF_MONTH, 1)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                trackDao.observeMostPlayedThisMonth(cal.timeInMillis)
            }
            SmartPlaylistType.HIGH_ENERGY_130_BPM -> {
                trackDao.observeHighEnergyOver130Bpm()
            }
        }
        return flow.map { list -> list.map { it.toDomain() } }
    }

    fun observeTracksInPlaylist(playlistId: String): Flow<List<Track>> {
        return playlistDao.observeTracksForPlaylist(playlistId).map { list ->
            list.map { it.toDomain() }
        }
    }

    suspend fun createPlaylist(name: String, description: String = ""): String {
        val id = "pl_${UUID.randomUUID()}"
        playlistDao.upsertPlaylist(
            PlaylistEntity(
                id = id,
                name = name.trim(),
                description = description.trim(),
                isSmartMix = false,
                artworkUri = null,
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
        logger.log("PLAYLIST", "INFO", "Đã tạo playlist '$name'")
        return id
    }

    suspend fun renamePlaylist(playlistId: String, name: String, description: String? = null) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        playlistMutationMutex.withLock {
            val existing = playlistDao.getPlaylistById(playlistId) ?: return
            val finalDesc = description?.trim() ?: existing.description
            playlistDao.renamePlaylist(playlistId, trimmed, finalDesc)
            logger.log("PLAYLIST", "INFO", "Đã đổi tên playlist '${existing.name}' -> '$trimmed'")
        }
    }

    suspend fun addTrackToPlaylist(playlistId: String, trackId: String): Boolean {
        return playlistMutationMutex.withLock {
            if (playlistDao.isTrackInPlaylist(playlistId, trackId)) {
                return@withLock false
            }
            val refs = playlistDao.getPlaylistRefs(playlistId)
            val nextPosition = (refs.maxOfOrNull { it.position } ?: -1) + 1
            playlistDao.addTrackRefs(listOf(PlaylistTrackCrossRef(playlistId, trackId, nextPosition)))
            true
        }
    }

    suspend fun addTracksToPlaylist(playlistId: String, trackIds: List<String>): Int {
        if (trackIds.isEmpty()) return 0
        return playlistMutationMutex.withLock {
            val existing = playlistDao.getPlaylistRefs(playlistId)
            val existingIds = existing.mapTo(HashSet()) { it.trackId }
            var nextPosition = (existing.maxOfOrNull { it.position } ?: -1) + 1
            val toAdd = trackIds.distinct().filter { it !in existingIds }.map { id ->
                PlaylistTrackCrossRef(playlistId, id, nextPosition++)
            }
            if (toAdd.isNotEmpty()) {
                playlistDao.addTrackRefs(toAdd)
            }
            toAdd.size
        }
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        playlistMutationMutex.withLock {
            val remaining = playlistDao.getPlaylistRefs(playlistId)
                .filterNot { it.trackId == trackId }
                .mapIndexed { index, ref -> ref.copy(position = index) }
            playlistDao.replacePlaylistTrackRefs(playlistId, remaining)
            logger.log("PLAYLIST", "INFO", "Đã xóa bài hát khỏi playlist $playlistId")
        }
    }

    suspend fun moveTrackInPlaylist(playlistId: String, trackId: String, delta: Int): Boolean {
        if (delta == 0) return false
        return playlistMutationMutex.withLock {
            val refs = playlistDao.getPlaylistRefs(playlistId).toMutableList()
            val currentIdx = refs.indexOfFirst { it.trackId == trackId }
            if (currentIdx < 0) return@withLock false
            val targetIdx = (currentIdx + delta).coerceIn(0, refs.lastIndex)
            if (targetIdx == currentIdx) return@withLock false
            val moved = refs.removeAt(currentIdx)
            refs.add(targetIdx, moved)
            val normalized = refs.mapIndexed { index, ref -> ref.copy(position = index) }
            playlistDao.replacePlaylistTrackRefs(playlistId, normalized)
            true
        }
    }

    suspend fun deletePlaylist(playlistId: String) {
        playlistMutationMutex.withLock {
            playlistDao.deletePlaylistAndRefs(playlistId)
            logger.log("PLAYLIST", "INFO", "Đã xóa playlist $playlistId")
        }
    }

    /**
     * AI Smart Mix: Builds a cohesive mix based on seed track / genre affinity / listening history,
     * ensuring zero duplicate tracks in continuous playback.
     */
    suspend fun generateSmartMix(seedTrack: Track? = null, maxTracks: Int = 25): Pair<String, List<Track>> {
        val allTracks = trackDao.getAllTracksOnce().map { it.toDomain() }
        if (allTracks.isEmpty()) return "Smart Mix" to emptyList()

        val targetGenre = seedTrack?.genre
            ?: allTracks.maxByOrNull { it.playCount }?.genre
            ?: GenreType.POP

        val scored = allTracks
            .distinctBy { "${it.title.lowercase()}|${it.artist.lowercase()}" }
            .sortedByDescending { candidate ->
                var score = 0
                if (candidate.id == seedTrack?.id) score += 500
                if (candidate.genre == targetGenre) score += 120
                if (seedTrack != null && candidate.artist.equals(seedTrack.artist, ignoreCase = true)) score += 90
                if (candidate.isFavorite) score += 60
                score += minOf(candidate.playCount * 5, 50)
                score
            }
            .take(maxTracks)

        val mixName = if (seedTrack != null) {
            "Smart Mix: ${seedTrack.title}"
        } else {
            "Smart Mix • ${targetGenre.displayNameVi}"
        }
        val mixId = "smart_${targetGenre.name}_${System.currentTimeMillis()}"
        playlistDao.upsertPlaylist(
            PlaylistEntity(
                id = mixId,
                name = mixName,
                description = "Phối nhạc thông minh dựa trên gu nghe & thể loại ${targetGenre.displayNameVi}",
                isSmartMix = true,
                artworkUri = scored.firstOrNull()?.artworkUri,
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
        playlistDao.addTrackRefs(
            scored.mapIndexed { idx, track ->
                PlaylistTrackCrossRef(mixId, track.id, idx)
            }
        )
        logger.log("SMART_MIX", "INFO", "Đã tạo $mixName (${scored.size} bài)")
        return mixId to scored
    }

    /**
     * Smart Auto-Queue: picks next tracks avoiding recent duplicates.
     */
    suspend fun suggestAutoQueue(currentTrack: Track, alreadyQueuedIds: Set<String>, limit: Int = 10): List<Track> {
        val all = trackDao.getAllTracksOnce().map { it.toDomain() }
        val seenSignatures = mutableSetOf("${currentTrack.title.lowercase()}|${currentTrack.artist.lowercase()}")
        return all.filter { candidate ->
            if (candidate.id in alreadyQueuedIds || candidate.id == currentTrack.id) return@filter false
            val sig = "${candidate.title.lowercase()}|${candidate.artist.lowercase()}"
            seenSignatures.add(sig)
        }.sortedByDescending { candidate ->
            var score = 0
            if (candidate.genre == currentTrack.genre) score += 100
            if (candidate.artist.equals(currentTrack.artist, ignoreCase = true)) score += 70
            if (candidate.isFavorite) score += 30
            score
        }.take(limit)
    }

    /**
     * Explicit library fallback for Up Next when YouTube recommendations are unavailable or exhausted:
     * prioritizes Local Offline library tracks first, then falls back to Telegram library tracks.
     */
    suspend fun suggestLocalThenTelegramFallback(
        currentTrack: Track,
        alreadyQueuedIds: Set<String>,
        alreadySeenSignatures: Set<String> = emptySet(),
        limit: Int = 10
    ): Pair<List<Track>, com.laughing.musicplayer.core.model.MusicSource?> {
        val all = trackDao.getAllTracksOnce().map { it.toDomain() }
        val seenSignatures = alreadySeenSignatures.toMutableSet().apply {
            add("${currentTrack.title.trim().lowercase()}|${currentTrack.artist.trim().lowercase()}")
        }
        fun rankForSeed(candidates: List<Track>): List<Track> {
            return candidates
                .sortedByDescending { candidate ->
                    var score = 0
                    if (candidate.genre == currentTrack.genre) score += 100
                    if (candidate.artist.equals(currentTrack.artist, ignoreCase = true)) score += 70
                    if (candidate.isFavorite) score += 30
                    score += minOf(candidate.playCount * 2, 20)
                    score
                }
                .filter { candidate ->
                    if (candidate.id in alreadyQueuedIds || candidate.id == currentTrack.id) return@filter false
                    val sig = "${candidate.title.trim().lowercase()}|${candidate.artist.trim().lowercase()}"
                    seenSignatures.add(sig)
                }
                .take(limit)
        }

        val offlineCandidates = all.filter { it.source == com.laughing.musicplayer.core.model.MusicSource.OFFLINE }
        val offlineBatch = rankForSeed(offlineCandidates)
        if (offlineBatch.isNotEmpty()) {
            return offlineBatch to com.laughing.musicplayer.core.model.MusicSource.OFFLINE
        }

        val telegramCandidates = all.filter { it.source == com.laughing.musicplayer.core.model.MusicSource.TELEGRAM }
        val telegramBatch = rankForSeed(telegramCandidates)
        if (telegramBatch.isNotEmpty()) {
            return telegramBatch to com.laughing.musicplayer.core.model.MusicSource.TELEGRAM
        }

        return emptyList<Track>() to null
    }

    fun exportToM3u(playlistName: String, tracks: List<Track>): String {
        return buildString {
            appendLine("#EXTM3U")
            appendLine("#PLAYLIST:$playlistName")
            tracks.forEach { t ->
                val sec = (t.durationMs / 1000L).coerceAtLeast(-1L)
                appendLine("#EXTINF:$sec,${t.artist} - ${t.title}")
                appendLine(t.localPath ?: t.streamUri ?: t.fileName)
            }
        }
    }

    suspend fun importFromM3u(playlistName: String, m3uContent: String): Int {
        val allTracks = trackDao.getAllTracksOnce().map { it.toDomain() }
        val lines = m3uContent.lines().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("#") }
        val matched = mutableListOf<Track>()
        for (entry in lines) {
            val fileNameOnly = entry.substringAfterLast('/').substringAfterLast('\\')
            val hit = allTracks.firstOrNull {
                it.localPath == entry || it.streamUri == entry || it.fileName.equals(fileNameOnly, ignoreCase = true)
            }
            if (hit != null && matched.none { it.id == hit.id }) {
                matched += hit
            }
        }
        val id = createPlaylist(playlistName, "Nhập từ M3U (${matched.size} bài)")
        playlistDao.addTrackRefs(matched.mapIndexed { i, t -> PlaylistTrackCrossRef(id, t.id, i) })
        logger.log("M3U", "INFO", "Đã nhập M3U '$playlistName': khớp ${matched.size}/${lines.size} bài")
        return matched.size
    }
}
