package com.radiofill.dl.core.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/*
 * YouTube: те же таблицы, что на ПК (app/core/db.py). data — JSON трека с ключами norm_track (videoId, title, artist…).
 */

@Entity(tableName = "liked_tracks")
data class LikedTrackRow(
    @PrimaryKey @ColumnInfo(name = "video_id") val videoId: String,
    val data: String,
    @ColumnInfo(name = "added_at") val addedAt: Double = nowSec(),
)

@Entity(tableName = "playlists")
data class PlaylistRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(defaultValue = "''") val source: String = "",
    @ColumnInfo(name = "created_at") val createdAt: Double = nowSec(),
    @ColumnInfo(name = "updated_at") val updatedAt: Double = nowSec(),
)

@Entity(
    tableName = "playlist_tracks",
    foreignKeys = [ForeignKey(entity = PlaylistRow::class, parentColumns = ["id"], childColumns = ["playlist_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["playlist_id", "position"], name = "ix_playlist_tracks")],
)
data class PlaylistTrackRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "playlist_id") val playlistId: Long,
    val position: Int,
    @ColumnInfo(name = "video_id") val videoId: String,
    val data: String,
    @ColumnInfo(name = "added_at") val addedAt: Double = nowSec(),
)

@Entity(tableName = "history_tracks", indices = [Index(value = ["played_at"], name = "ix_history_tracks_time")])
data class HistoryTrackRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "video_id") val videoId: String,
    val data: String,
    @ColumnInfo(name = "played_at") val playedAt: Double = nowSec(),
)

@Entity(tableName = "track_positions")
data class TrackPositionRow(
    @PrimaryKey @ColumnInfo(name = "video_id") val videoId: String,
    val position: Double,
    @ColumnInfo(name = "updated_at") val updatedAt: Double = nowSec(),
)

/** Плейлист со счётчиком и обложкой первого трека — для списков. */
data class PlaylistSummary(
    val id: Long,
    val name: String,
    val source: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Double,
    val count: Int,
    @ColumnInfo(name = "first_data") val firstData: String?,
)

@Dao
abstract class YtDao {
    // ---- ♡ любимые
    @Query("SELECT * FROM liked_tracks ORDER BY added_at DESC")
    abstract fun liked(): Flow<List<LikedTrackRow>>

    @Query("SELECT video_id FROM liked_tracks")
    abstract fun likedIds(): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM liked_tracks WHERE video_id = :id")
    abstract suspend fun isLiked(id: String): Int

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    abstract suspend fun like(row: LikedTrackRow)

    @Query("DELETE FROM liked_tracks WHERE video_id = :id")
    abstract suspend fun unlike(id: String)

    // ---- плейлисты
    @Query(
        """SELECT p.id, p.name, p.source, p.updated_at, 
           (SELECT COUNT(*) FROM playlist_tracks t WHERE t.playlist_id = p.id) AS count,
           (SELECT t.data FROM playlist_tracks t WHERE t.playlist_id = p.id ORDER BY t.position LIMIT 1) AS first_data
           FROM playlists p ORDER BY p.updated_at DESC""",
    )
    abstract fun playlists(): Flow<List<PlaylistSummary>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    abstract fun playlist(id: Long): Flow<PlaylistRow?>

    @Query("SELECT * FROM playlist_tracks WHERE playlist_id = :id ORDER BY position, id")
    abstract fun playlistTracks(id: Long): Flow<List<PlaylistTrackRow>>

    @Query("SELECT * FROM playlist_tracks WHERE playlist_id = :id ORDER BY position, id")
    abstract suspend fun playlistTracksNow(id: Long): List<PlaylistTrackRow>

    @Insert
    abstract suspend fun insertPlaylist(row: PlaylistRow): Long

    @Query("UPDATE playlists SET name = :name, updated_at = :t WHERE id = :id")
    abstract suspend fun renamePlaylist(id: Long, name: String, t: Double = nowSec())

    @Query("UPDATE playlists SET updated_at = :t WHERE id = :id")
    abstract suspend fun touchPlaylist(id: Long, t: Double = nowSec())

    @Query("DELETE FROM playlists WHERE id = :id")
    abstract suspend fun deletePlaylist(id: Long)

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_tracks WHERE playlist_id = :id")
    abstract suspend fun maxPosition(id: Long): Int

    @Insert
    abstract suspend fun insertTracks(rows: List<PlaylistTrackRow>)

    @Query("DELETE FROM playlist_tracks WHERE id = :rowId")
    abstract suspend fun deleteTrackRow(rowId: Long)

    @Query("UPDATE playlist_tracks SET position = :pos WHERE id = :rowId")
    abstract suspend fun setPosition(rowId: Long, pos: Int)

    @Transaction
    open suspend fun addTracks(playlistId: Long, tracks: List<Pair<String, String>>) {
        var pos = maxPosition(playlistId) + 1
        insertTracks(tracks.map { (vid, data) -> PlaylistTrackRow(playlistId = playlistId, position = pos++, videoId = vid, data = data) })
        touchPlaylist(playlistId)
    }

    @Transaction
    open suspend fun createWithTracks(name: String, source: String, tracks: List<Pair<String, String>>): Long {
        val id = insertPlaylist(PlaylistRow(name = name, source = source))
        if (tracks.isNotEmpty()) addTracks(id, tracks)
        return id
    }

    /** Новый порядок строк (id строк playlist_tracks). */
    @Transaction
    open suspend fun reorder(playlistId: Long, rowIds: List<Long>) {
        rowIds.forEachIndexed { i, id -> setPosition(id, i) }
        touchPlaylist(playlistId)
    }

    // ---- история
    @Query("SELECT * FROM history_tracks ORDER BY played_at DESC LIMIT :limit")
    abstract fun history(limit: Int = 500): Flow<List<HistoryTrackRow>>

    @Insert
    abstract suspend fun addHistory(row: HistoryTrackRow)

    @Query("SELECT * FROM history_tracks ORDER BY played_at DESC LIMIT 1")
    abstract suspend fun lastHistory(): HistoryTrackRow?

    @Query("DELETE FROM history_tracks WHERE id = :id")
    abstract suspend fun deleteHistory(id: Long)

    @Query("DELETE FROM history_tracks")
    abstract suspend fun clearHistory()

    @Query("DELETE FROM history_tracks WHERE id NOT IN (SELECT id FROM history_tracks ORDER BY played_at DESC LIMIT :keep)")
    abstract suspend fun trimHistory(keep: Int = 2000)

    // ---- позиции длинных треков
    @Query("SELECT position FROM track_positions WHERE video_id = :id")
    abstract suspend fun position(id: String): Double?

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    abstract suspend fun savePosition(row: TrackPositionRow)

    @Query("DELETE FROM track_positions WHERE video_id = :id")
    abstract suspend fun clearPosition(id: String)
}
