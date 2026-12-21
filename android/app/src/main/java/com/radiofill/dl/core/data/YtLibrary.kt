package com.radiofill.dl.core.data

import com.radiofill.dl.feature.youtube.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Плейлист в списке «Библиотеки». */
data class LocalPlaylist(val id: Long, val name: String, val source: String, val count: Int, val cover: String)

/** Строка плейлиста: [rowId] — id в playlist_tracks (для удаления и перестановки). */
data class PlaylistEntry(val rowId: Long, val track: Track)

data class HistoryEntry(val id: Long, val track: Track, val playedAt: Double)

/** Моя музыка YouTube: ♡ «Любимые треки», свои плейлисты, история, позиции длинных треков. */
class YtLibrary(db: AppDatabase, private val scope: CoroutineScope) {
    private val dao = db.yt()

    // ------------------------------------------------------------------ ♡
    val liked: StateFlow<List<Track>> = dao.liked().map { rows -> rows.mapNotNull { Track.fromJsonString(it.data) } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    val likedIds: StateFlow<Set<String>> = dao.likedIds().map { it.toSet() }.stateIn(scope, SharingStarted.Eagerly, emptySet())

    fun isLiked(videoId: String) = videoId in likedIds.value

    fun setLiked(t: Track, liked: Boolean) = scope.launch {
        if (liked) dao.like(LikedTrackRow(t.videoId, t.toJson().toString())) else dao.unlike(t.videoId)
    }

    fun toggleLike(t: Track): Boolean {
        val now = !isLiked(t.videoId)
        setLiked(t, now)
        return now
    }

    // ------------------------------------------------------------------ плейлисты
    val playlists: StateFlow<List<LocalPlaylist>> = dao.playlists().map { rows ->
        rows.map { LocalPlaylist(it.id, it.name, it.source, it.count, Track.fromJsonString(it.firstData)?.thumbOrDefault.orEmpty()) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun playlistName(id: Long): Flow<String?> = dao.playlist(id).map { it?.name }

    fun playlistTracks(id: Long): Flow<List<PlaylistEntry>> = dao.playlistTracks(id).map { rows ->
        rows.mapNotNull { r -> Track.fromJsonString(r.data)?.let { PlaylistEntry(r.id, it) } }
    }

    suspend fun createPlaylist(name: String, tracks: List<Track> = emptyList(), source: String = ""): Long =
        dao.createWithTracks(name.trim().ifBlank { "Playlist" }, source, tracks.map { it.videoId to it.toJson().toString() })

    fun addToPlaylist(id: Long, tracks: List<Track>) = scope.launch {
        dao.addTracks(id, tracks.map { it.videoId to it.toJson().toString() })
    }

    fun renamePlaylist(id: Long, name: String) = scope.launch { dao.renamePlaylist(id, name.trim()) }
    fun deletePlaylist(id: Long) = scope.launch { dao.deletePlaylist(id) }
    fun removeFromPlaylist(rowId: Long) = scope.launch { dao.deleteTrackRow(rowId) }
    fun reorderPlaylist(id: Long, rowIds: List<Long>) = scope.launch { dao.reorder(id, rowIds) }

    // ------------------------------------------------------------------ история
    val history: Flow<List<HistoryEntry>> = dao.history().map { rows ->
        rows.mapNotNull { r -> Track.fromJsonString(r.data)?.let { HistoryEntry(r.id, it, r.playedAt) } }
    }

    /** Запись в историю (тот же трек подряд не дублируем). */
    fun addHistory(t: Track) = scope.launch {
        val last = dao.lastHistory()
        if (last != null && last.videoId == t.videoId && nowSec() - last.playedAt < 15 * 60) return@launch
        dao.addHistory(HistoryTrackRow(videoId = t.videoId, data = t.toJson().toString()))
        dao.trimHistory()
    }

    fun deleteHistory(id: Long) = scope.launch { dao.deleteHistory(id) }
    fun clearHistory() = scope.launch { dao.clearHistory() }

    // ------------------------------------------------------------------ позиции
    suspend fun position(videoId: String): Double? = dao.position(videoId)

    fun savePosition(videoId: String, sec: Double) = scope.launch { dao.savePosition(TrackPositionRow(videoId, sec)) }
    fun clearPosition(videoId: String) = scope.launch { dao.clearPosition(videoId) }

    companion object {
        /** «Запоминать место» — только в треках длиннее 10 минут (подкасты, миксы, концерты). */
        const val LONG_TRACK_SEC = 600
    }
}
