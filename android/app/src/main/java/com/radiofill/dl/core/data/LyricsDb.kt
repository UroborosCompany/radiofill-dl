package com.radiofill.dl.core.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * Кэш текстов песен — как на ПК (lyrics_cache): key = yt:<videoId> или s:<исполнитель>|<название>;
 * source = lrclib / ytmusic / file / manual / none; data — исходник JSON {"kind": "lrc|lyricsfile|plain|timed", …};
 * offset — сдвиг, заданный пользователем; vocals — разметка «За голосом» (этап A6).
 */
@Entity(tableName = "lyrics_cache")
data class LyricsCacheRow(
    @PrimaryKey val key: String,
    val source: String? = null,
    val data: String? = null,
    @ColumnInfo(defaultValue = "0") val offset: Double = 0.0,
    val vocals: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Double = nowSec(),
)

@Dao
interface LyricsDao {
    @Query("SELECT * FROM lyrics_cache WHERE `key` = :key")
    suspend fun get(key: String): LyricsCacheRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: LyricsCacheRow)

    @Query("UPDATE lyrics_cache SET `offset` = :offset WHERE `key` = :key")
    suspend fun setOffset(key: String, offset: Double): Int

    /** Очистить кэш: найденные тексты забываются, сдвиги, заданные пользователем, остаются. */
    @Query("DELETE FROM lyrics_cache WHERE `offset` = 0 AND vocals IS NULL")
    suspend fun clearPlain()

    @Query("UPDATE lyrics_cache SET source = NULL, data = NULL")
    suspend fun clearData()

    @Query("DELETE FROM lyrics_cache WHERE `key` NOT IN (SELECT `key` FROM lyrics_cache ORDER BY updated_at DESC LIMIT 3000)")
    suspend fun trim()
}
