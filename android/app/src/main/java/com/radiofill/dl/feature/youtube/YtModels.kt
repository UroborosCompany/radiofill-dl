package com.radiofill.dl.feature.youtube

import org.json.JSONObject

/**
 * Трек YouTube / YouTube Music. JSON — с теми же ключами, что на ПК (`norm_track` в catalog.py),
 * поэтому строки таблиц liked_tracks / playlist_tracks / history_tracks совместимы между версиями.
 */
data class Track(
    val videoId: String,
    val title: String,
    val artist: String = "",
    val artistId: String = "",
    val album: String = "",
    val albumId: String = "",
    val durationSec: Int = 0,
    val thumb: String = "",
    val cover: String = "",
    val isVideo: Boolean = false,
    val explicit: Boolean = false,
) {
    val duration: String get() = fmtDuration(durationSec)
    val thumbOrDefault: String get() = thumb.ifBlank { "https://i.ytimg.com/vi/$videoId/mqdefault.jpg" }
    val coverOrDefault: String get() = cover.ifBlank { thumb.ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" } }
    val url: String get() = "https://music.youtube.com/watch?v=$videoId"

    fun toJson(): JSONObject = JSONObject()
        .put("kind", "track").put("videoId", videoId).put("title", title)
        .put("artist", artist).put("artistId", artistId).put("album", album).put("albumId", albumId)
        .put("duration", duration).put("durationSec", durationSec)
        .put("thumb", thumb).put("cover", cover).put("isVideo", isVideo).put("explicit", explicit)

    companion object {
        fun fromJson(o: JSONObject?): Track? {
            val vid = o?.optString("videoId").orEmpty()
            if (vid.isBlank()) return null
            val sec = o!!.optInt("durationSec", 0).takeIf { it > 0 } ?: parseDuration(o.optString("duration"))
            return Track(
                videoId = vid, title = o.optString("title"), artist = o.optString("artist"), artistId = o.optString("artistId"),
                album = o.optString("album"), albumId = o.optString("albumId"), durationSec = sec,
                thumb = o.optString("thumb"), cover = o.optString("cover"),
                isVideo = o.optBoolean("isVideo", false), explicit = o.optBoolean("explicit", false),
            )
        }

        fun fromJsonString(s: String?): Track? = s?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() }

        fun fmtDuration(sec: Int): String {
            if (sec <= 0) return ""
            val h = sec / 3600; val m = sec % 3600 / 60; val s = sec % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        }

        private val DUR = Regex("""^\d{1,3}(:\d{2}){1,2}$""")
        fun isDuration(s: String) = DUR.matches(s.trim())

        fun parseDuration(text: String?): Int {
            val t = text?.trim().orEmpty()
            if (!isDuration(t)) return 0
            return t.split(':').fold(0) { acc, p -> acc * 60 + (p.toIntOrNull() ?: 0) }
        }
    }
}

/** Элемент каталога: трек, альбом, исполнитель, плейлист или «настроение/жанр». */
sealed interface YtItem {
    val key: String
    val title: String
    val subtitle: String
    val thumb: String

    data class TrackItem(val track: Track) : YtItem {
        override val key get() = "t:" + track.videoId
        override val title get() = track.title
        override val subtitle get() = listOf(track.artist, track.duration).filter { it.isNotBlank() }.joinToString(" · ")
        override val thumb get() = track.thumbOrDefault
    }

    data class Album(
        val browseId: String, override val title: String, val artist: String = "", val artistId: String = "",
        val year: String = "", val type: String = "", override val thumb: String = "", val cover: String = "",
        val playlistId: String = "",
    ) : YtItem {
        override val key get() = "a:$browseId"
        override val subtitle get() = listOf(type, year, artist).filter { it.isNotBlank() }.joinToString(" · ")
    }

    data class Artist(
        val browseId: String, override val title: String, override val subtitle: String = "",
        override val thumb: String = "", val cover: String = "",
    ) : YtItem {
        override val key get() = "r:$browseId"
    }

    /** [id] — без префикса VL. */
    data class Playlist(
        val id: String, override val title: String, override val subtitle: String = "",
        override val thumb: String = "", val cover: String = "",
    ) : YtItem {
        override val key get() = "p:$id"
    }

    data class Mood(val params: String, override val title: String, val color: Long = 0, val browseId: String = MOODS_CATEGORY) : YtItem {
        override val key get() = "m:$params"
        override val subtitle get() = ""
        override val thumb get() = ""
    }

    companion object {
        const val MOODS_CATEGORY = "FEmusic_moods_and_genres_category"
    }
}

/** Полка: «Альбомы», «Чарты», «Праздники»… */
data class Shelf(val title: String, val items: List<YtItem>, val moreBrowseId: String = "", val moreParams: String = "")

/** Страница альбома / плейлиста / исполнителя / подборки. */
data class YtPage(
    val kind: Kind,
    val id: String,
    val title: String,
    val subtitle: String = "",
    val label: String = "",
    val thumb: String = "",
    val cover: String = "",
    val playlistId: String = "",         // плейлист для «Играть» (альбом: OLAK…, исполнитель: все песни)
    val radioVideoId: String = "",       // «Микс» исполнителя
    val radioPlaylistId: String = "",
    val description: String = "",
    val artist: String = "",
    val artistId: String = "",
    val tracks: List<Track> = emptyList(),
    val sections: List<Shelf> = emptyList(),
) {
    enum class Kind { ALBUM, PLAYLIST, ARTIST, MOOD }
}

data class SearchAll(
    val top: YtItem? = null,
    val tracks: List<Track> = emptyList(),
    val albums: List<YtItem.Album> = emptyList(),
    val artists: List<YtItem.Artist> = emptyList(),
    val playlists: List<YtItem.Playlist> = emptyList(),
) {
    val isEmpty get() = top == null && tracks.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty()
}

/** Распознанная ссылка YouTube. */
data class YtLink(val type: Type, val id: String, val playlistId: String = "") {
    enum class Type { VIDEO, PLAYLIST, ALBUM, ARTIST }
}

class YtException(message: String, val kind: Kind = Kind.NETWORK, cause: Throwable? = null) : java.io.IOException(message, cause) {
    enum class Kind { NETWORK, UNAVAILABLE, PARSE, EXTRACT }
}
