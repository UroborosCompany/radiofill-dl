package com.radiofill.dl.core.player

import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.feature.youtube.YtStreams
import kotlinx.coroutines.runBlocking

/**
 * Треки YouTube в ExoPlayer. URI вида `rfyt://VIDEO_ID`: настоящая ссылка googlevideo получается в момент
 * загрузки ([ResolvingDataSource]) — ссылки YouTube живут несколько часов, поэтому заранее их не храним.
 * Звук кэшируется ([CacheDataSource], ключ `yt:VIDEO_ID`) — недавние треки играют без интернета.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object YtMedia {
    const val SCHEME = "rfyt"
    const val PREFIX = "yt:"
    const val EXTRA_TRACK = "rf.track"

    fun isYt(item: MediaItem?): Boolean = item?.mediaId?.startsWith(PREFIX) == true

    fun mediaItemFor(t: Track): MediaItem {
        val extras = Bundle().apply { putString(EXTRA_TRACK, t.toJson().toString()) }
        val uri = "$SCHEME://${t.videoId}".toUri()
        return MediaItem.Builder()
            .setMediaId(PREFIX + t.videoId)
            .setUri(uri)
            .setCustomCacheKey(PREFIX + t.videoId)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).setExtras(extras).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist)
                    .setAlbumTitle(t.album.ifBlank { null })
                    .setArtworkUri(t.coverOrDefault.toUri())
                    .setDurationMs(if (t.durationSec > 0) t.durationSec * 1000L else null)
                    .setMediaType(if (t.isVideo) MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    fun trackOf(item: MediaItem?): Track? {
        if (!isYt(item)) return null
        val json = item!!.mediaMetadata.extras?.getString(EXTRA_TRACK) ?: item.requestMetadata.extras?.getString(EXTRA_TRACK)
        return Track.fromJsonString(json) ?: Track(item.mediaId.removePrefix(PREFIX), item.mediaMetadata.title?.toString().orEmpty())
    }

    /** MediaItem от контроллера может прийти без localConfiguration — восстанавливаем URI и ключ кэша. */
    fun restore(item: MediaItem): MediaItem {
        if (!isYt(item) || item.localConfiguration != null) return item
        val id = item.mediaId.removePrefix(PREFIX)
        return item.buildUpon().setUri("$SCHEME://$id".toUri()).setCustomCacheKey(PREFIX + id).build()
    }

    fun videoIdOf(uri: Uri?): String? = if (uri?.scheme == SCHEME) uri.host ?: uri.schemeSpecificPart.trimStart('/') else null

    /** `rfyt://id` → ссылка googlevideo (в потоке загрузки ExoPlayer). */
    fun resolver(streams: YtStreams) = ResolvingDataSource.Resolver { spec ->
        val id = videoIdOf(spec.uri) ?: return@Resolver spec
        val s = runBlocking { streams.resolve(id) }
        spec.withUri(s.url.toUri())
    }

    /** Источник для YouTube: кэш → получение ссылки → HTTP. */
    fun dataSourceFactory(upstream: DataSource.Factory, streams: YtStreams, cache: Cache?): DataSource.Factory {
        val resolving = ResolvingDataSource.Factory(upstream, resolver(streams))
        if (cache == null) return resolving
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(resolving)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
}

/** Радио идёт напрямую, YouTube (`rfyt://`) — через кэш и получение ссылки. */
@androidx.annotation.OptIn(UnstableApi::class)
class RoutingDataSource(private val radio: DataSource, private val yt: DataSource) : DataSource {
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        radio.addTransferListener(transferListener)
        yt.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val ds = if (dataSpec.uri.scheme == YtMedia.SCHEME) yt else radio
        current = ds
        return ds.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current!!.read(buffer, offset, length)
    override fun getUri(): Uri? = current?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()
    override fun close() { try { current?.close() } finally { current = null } }

    class Factory(private val radio: DataSource.Factory, private val yt: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = RoutingDataSource(radio.createDataSource(), yt.createDataSource())
    }
}
