package com.radiofill.dl.feature.youtube

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse

/** Готовая ссылка на звук трека. [expiresAt] — когда ссылка YouTube перестанет работать (мс). */
data class AudioStreamUrl(
    val videoId: String,
    val url: String,
    val mime: String,
    val bitrate: Int,
    val contentLength: Long,
    val expiresAt: Long,
    val source: String,             // newpipe | ytdlp
    val durationSec: Long = 0,
)

/** Качество звука: высокое (Opus ~160), обычное (AAC 128), экономия (Opus ~50–70). */
enum class AudioQuality(val key: String) {
    HIGH("high"), NORMAL("normal"), LOW("low");
    companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: HIGH }
}

/** Способ получить ссылку на звук. */
interface AudioExtractor {
    val id: String
    suspend fun extract(videoId: String, quality: AudioQuality): AudioStreamUrl
}

/**
 * Получение ссылок на звук YouTube: основной способ + запасной (порядок — в настройках).
 * Ссылки живут несколько часов: кэшируем до `expire` минус запас; при ошибке воспроизведения — [invalidate].
 */
class YtStreams(
    private val extractors: () -> List<AudioExtractor>,
    private val quality: () -> AudioQuality,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val cache = ConcurrentHashMap<String, AudioStreamUrl>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Последняя ошибка (для понятного текста в плеере). */
    @Volatile var lastError: YtException? = null
        private set

    fun cached(videoId: String): AudioStreamUrl? =
        cache[videoId]?.takeIf { it.expiresAt - MARGIN_MS > now() }

    fun invalidate(videoId: String) { cache.remove(videoId) }
    fun clear() = cache.clear()

    suspend fun resolve(videoId: String): AudioStreamUrl {
        cached(videoId)?.let { return it }
        val lock = locks.getOrPut(videoId) { Mutex() }
        return lock.withLock {
            cached(videoId) ?: run {
                val q = quality()
                var first: Exception? = null
                for (ex in extractors()) {
                    try {
                        val r = ex.extract(videoId, q)
                        cache[videoId] = r
                        lastError = null
                        return@run r
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Log.w(TAG, "${ex.id} не смог получить $videoId: ${e.message}")
                        if (first == null) first = e
                    }
                }
                val err = (first as? YtException) ?: YtException(first?.message ?: "no extractor", YtException.Kind.EXTRACT, first)
                lastError = err
                throw err
            }
        }.also { locks.remove(videoId) }
    }

    companion object {
        private const val TAG = "YtStreams"
        const val MARGIN_MS = 10 * 60_000L

        /** `expire=` из ссылки googlevideo (секунды) → мс; если нет — через 5 часов. */
        fun expiryOf(url: String, now: Long = System.currentTimeMillis()): Long =
            Regex("""[?&]expire=(\d+)""").find(url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000) ?: (now + 5 * 3600_000L)
    }
}

// ---------------------------------------------------------------------------------------------- NewPipe

/** Загрузчик для NewPipeExtractor на нашем OkHttp. */
class NewPipeDownloader(private val http: OkHttpClient) : Downloader() {
    override fun execute(request: NpRequest): NpResponse {
        val b = okhttp3.Request.Builder().url(request.url())
        val body = request.dataToSend()?.toRequestBody()
        b.method(request.httpMethod(), body ?: if (request.httpMethod() == "POST") ByteArray(0).toRequestBody() else null)
        request.headers().forEach { (k, vs) -> b.removeHeader(k); vs.forEach { v -> b.addHeader(k, v) } }
        if (request.headers()["User-Agent"].isNullOrEmpty()) b.header("User-Agent", YtClient.BROWSER_UA)
        http.newCall(b.build()).execute().use { r ->
            if (r.code == 429) throw ReCaptchaException("reCaptcha", request.url())
            return NpResponse(r.code, r.message, r.headers.toMultimap(), r.body.string(), r.request.url.toString())
        }
    }
}

class NewPipeAudioExtractor(http: OkHttpClient, lang: () -> String, country: () -> String) : AudioExtractor {
    override val id = "newpipe"

    init {
        synchronized(NewPipeAudioExtractor::class.java) {
            if (!inited) {
                NewPipe.init(NewPipeDownloader(http), Localization(lang().ifBlank { "en" }), ContentCountry(country().ifBlank { "US" }))
                inited = true
            }
        }
    }

    override suspend fun extract(videoId: String, quality: AudioQuality): AudioStreamUrl = withContext(Dispatchers.IO) {
        val info = try {
            StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        } catch (e: AgeRestrictedContentException) {
            throw YtException(e.message ?: "age", YtException.Kind.UNAVAILABLE, e)
        } catch (e: GeographicRestrictionException) {
            throw YtException(e.message ?: "geo", YtException.Kind.UNAVAILABLE, e)
        } catch (e: ContentNotAvailableException) {
            throw YtException(e.message ?: "unavailable", YtException.Kind.UNAVAILABLE, e)
        } catch (e: IOException) {
            throw YtException(e.message ?: "network", YtException.Kind.NETWORK, e)
        } catch (e: Exception) {
            throw YtException(e.message ?: "extract", YtException.Kind.EXTRACT, e)
        }
        val streams = info.audioStreams.filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl && it.content.isNotBlank() }
        val best = pick(streams, quality) ?: throw YtException("no audio streams", YtException.Kind.EXTRACT)
        AudioStreamUrl(
            videoId, best.content, best.format?.mimeType ?: "audio/webm", best.averageBitrate,
            best.itagItem?.contentLength ?: -1, YtStreams.expiryOf(best.content), id, info.duration,
        )
    }

    companion object {
        @Volatile private var inited = false

        /** Без дублей «озвучки»: оригинальная дорожка, затем по качеству. */
        fun pick(all: List<AudioStream>, q: AudioQuality): AudioStream? {
            val list = all.filter { it.audioTrackType == null || it.audioTrackType == org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL }.ifEmpty { all }
            fun isOpus(s: AudioStream) = s.format?.mimeType?.contains("webm") == true
            return when (q) {
                AudioQuality.HIGH -> list.filter(::isOpus).maxByOrNull { it.averageBitrate } ?: list.maxByOrNull { it.averageBitrate }
                AudioQuality.NORMAL -> list.firstOrNull { it.itag == 140 } ?: list.filter { !isOpus(it) }.maxByOrNull { it.averageBitrate }
                    ?: list.maxByOrNull { it.averageBitrate }
                AudioQuality.LOW -> list.filter(::isOpus).minByOrNull { it.averageBitrate } ?: list.minByOrNull { it.averageBitrate }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------- yt-dlp

/** Запасной способ: yt-dlp (Python) с QuickJS для расшифровки подписей. */
class YtDlpAudioExtractor(private val context: Context) : AudioExtractor {
    override val id = "ytdlp"

    override suspend fun extract(videoId: String, quality: AudioQuality): AudioStreamUrl = withContext(Dispatchers.IO) {
        YtDlp.ensureInit(context)
        val format = when (quality) {
            AudioQuality.HIGH -> "251/140/bestaudio"
            AudioQuality.NORMAL -> "140/251/bestaudio"
            AudioQuality.LOW -> "249/250/139/worstaudio"
        }
        val req = com.yausername.youtubedl_android.YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
            .addOption("-f", format)
            .addOption("--no-playlist")
            .addOption("--no-warnings")
            .addOption("--no-cache-dir")
            .addOption("-O", "%(format_id)s|%(ext)s|%(abr)s|%(filesize)s|%(duration)s|%(url)s")
        val out = try {
            com.yausername.youtubedl_android.YoutubeDL.getInstance().execute(req, "rf-$videoId").out
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            val kind = when {
                msg.contains("Video unavailable", true) || msg.contains("Private video", true) ||
                    msg.contains("not available", true) || msg.contains("Sign in to confirm your age", true) -> YtException.Kind.UNAVAILABLE
                msg.contains("Unable to download", true) || msg.contains("Failed to resolve", true) ||
                    msg.contains("timed out", true) -> YtException.Kind.NETWORK
                else -> YtException.Kind.EXTRACT
            }
            throw YtException(msg.lineSequence().lastOrNull { it.isNotBlank() } ?: "yt-dlp", kind, e)
        }
        parseOutput(videoId, out) ?: throw YtException("yt-dlp: bad output", YtException.Kind.EXTRACT)
    }

    companion object {
        fun parseOutput(videoId: String, out: String): AudioStreamUrl? {
            val line = out.lineSequence().map { it.trim() }.lastOrNull { it.contains("|http") } ?: return null
            val p = line.split('|', limit = 6)
            if (p.size < 6) return null
            val ext = p[1]
            return AudioStreamUrl(
                videoId, p[5], if (ext == "webm") "audio/webm" else "audio/mp4",
                p[2].toDoubleOrNull()?.toInt() ?: 0, p[3].toLongOrNull() ?: -1, YtStreams.expiryOf(p[5]), "ytdlp",
                p[4].toDoubleOrNull()?.toLong() ?: 0,
            )
        }
    }
}

/** Управление yt-dlp: распаковка Python при первом запуске, обновление, версия. */
object YtDlp {
    @Volatile private var inited = false

    @Synchronized
    fun ensureInit(context: Context) {
        if (inited) return
        try {
            com.yausername.youtubedl_android.YoutubeDL.getInstance().init(context.applicationContext)
            inited = true
        } catch (e: Throwable) {
            android.util.Log.e("YtDlp", "init", e)
            throw YtException(context.getString(com.radiofill.dl.R.string.ytdlp_init_failed, describe(e)), YtException.Kind.EXTRACT, e)
        }
    }

    /** Понятная причина: самая глубокая ошибка в цепочке, с именем её типа (а не «a31» после сжатия кода). */
    internal fun describe(e: Throwable): String {
        var root = e
        while (root.cause != null && root.cause !== root) root = root.cause!!
        val msg = root.message?.takeIf { it.isNotBlank() }
        return listOfNotNull(root.javaClass.simpleName.takeIf { it.length > 3 }, msg).joinToString(": ").ifBlank { root.toString() }
    }

    /** true — скачана новая версия, false — уже последняя. */
    fun update(context: Context): Boolean {
        ensureInit(context)
        val st = com.yausername.youtubedl_android.YoutubeDL.getInstance()
            .updateYoutubeDL(context.applicationContext, com.yausername.youtubedl_android.YoutubeDL.UpdateChannel.STABLE)
        return st == com.yausername.youtubedl_android.YoutubeDL.UpdateStatus.DONE
    }

    fun version(context: Context): String = runCatching {
        com.yausername.youtubedl_android.YoutubeDL.getInstance().versionName(context.applicationContext)
            ?.takeIf { it.isNotBlank() } ?: BUNDLED
    }.getOrDefault(BUNDLED)

    /** Версия yt-dlp, положенная в APK (res/raw/ytdlp). */
    const val BUNDLED = "2026.11.23"
}
