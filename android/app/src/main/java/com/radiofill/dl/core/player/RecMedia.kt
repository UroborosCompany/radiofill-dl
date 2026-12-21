package com.radiofill.dl.core.player

import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONObject

/** Записи эфира в плеере: обычный файл с перемоткой, mediaId `rec:<id>`. */
object RecMedia {
    const val PREFIX = "rec:"
    private const val EXTRA = "rf.rec"

    data class Ref(val id: Long, val title: String, val artist: String, val station: String, val thumb: String, val durationSec: Double) {
        fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("artist", artist).put("station", station).put("thumb", thumb).put("dur", durationSec)

        companion object {
            fun fromJson(s: String?): Ref? = runCatching {
                val o = JSONObject(s!!)
                Ref(o.getLong("id"), o.optString("title"), o.optString("artist"), o.optString("station"), o.optString("thumb"), o.optDouble("dur", 0.0))
            }.getOrNull()
        }
    }

    fun isRec(item: MediaItem?): Boolean = item?.mediaId?.startsWith(PREFIX) == true

    fun mediaItemFor(r: Ref, uri: Uri): MediaItem {
        val extras = Bundle().apply { putString(EXTRA, r.toJson().toString()) }
        return MediaItem.Builder()
            .setMediaId(PREFIX + r.id)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).setExtras(extras).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(r.title)
                    .setArtist(listOf(r.artist, r.station).filter { it.isNotBlank() }.joinToString(" · "))
                    .setAlbumTitle(r.station)
                    .setArtworkUri(r.thumb.takeIf { it.isNotBlank() }?.toUri())
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    fun refOf(item: MediaItem?): Ref? {
        if (!isRec(item)) return null
        return Ref.fromJson(item!!.mediaMetadata.extras?.getString(EXTRA) ?: item.requestMetadata.extras?.getString(EXTRA))
    }
}
