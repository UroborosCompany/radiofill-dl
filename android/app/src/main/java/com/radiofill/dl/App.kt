package com.radiofill.dl

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.radiofill.dl.core.CrashLog
import com.radiofill.dl.core.data.AppDatabase
import com.radiofill.dl.core.data.Library
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.player.AppVolume
import com.radiofill.dl.feature.radio.RadioBrowser
import com.radiofill.dl.feature.radio.StreamResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** Простейшее внедрение зависимостей: всё общее живёт здесь и создаётся при запуске процесса. */
object Graph {
    const val USER_AGENT = "RadioFillDL-Android/" + BuildConfig.VERSION_NAME

    lateinit var app: Application
        private set
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var db: AppDatabase
        private set
    lateinit var settings: Settings
        private set
    lateinit var library: Library
        private set
    lateinit var eq: com.radiofill.dl.core.audio.EqController
        private set

    /** Клиент для API и картинок (с дисковым кэшем). */
    lateinit var http: OkHttpClient
        private set

    /** Клиент для звуковых потоков: без кэша и без общего тайм-аута вызова (поток бесконечный). */
    lateinit var streamHttp: OkHttpClient
        private set

    lateinit var radio: RadioBrowser
        private set
    lateinit var resolver: StreamResolver
        private set

    // YouTube
    lateinit var yt: com.radiofill.dl.feature.youtube.YtClient
        private set
    lateinit var ytStreams: com.radiofill.dl.feature.youtube.YtStreams
        private set
    lateinit var ytLibrary: com.radiofill.dl.core.data.YtLibrary
        private set

    // Текст песни
    lateinit var lyrics: com.radiofill.dl.feature.lyrics.LyricsController
        private set
    /** «За голосом» (этап A6). */
    lateinit var vocals: com.radiofill.dl.feature.lyrics.VocalSync
        private set
    /** «Что это за песня?» (этап A6). */
    lateinit var recognizer: com.radiofill.dl.feature.recognize.Recognizer
        private set

    // Запись эфира, расписание, будильники (этап A5)
    lateinit var recorder: com.radiofill.dl.feature.recorder.Recorder
        private set
    lateinit var recSchedules: com.radiofill.dl.feature.recorder.RecSchedules
        private set
    lateinit var alarms: com.radiofill.dl.core.sched.Alarms
        private set

    /** Кэш звука YouTube (один на процесс: SimpleCache блокирует папку). */
    val audioCache: androidx.media3.datasource.cache.Cache? by lazy { createAudioCache() }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun createAudioCache(): androidx.media3.datasource.cache.Cache? = runCatching {
        // Robolectric: поток инициализации SimpleCache (SQLite) роняет нативную среду тестов
        if (isRobolectric()) return@runCatching null
        val mb = settings.ytCacheMb.coerceAtLeast(50)
        androidx.media3.datasource.cache.SimpleCache(
            File(app.cacheDir, "yt-audio"),
            androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(mb * 1024L * 1024L),
            androidx.media3.database.StandaloneDatabaseProvider(app),
        )
    }.getOrNull()

    /** Источник звука YouTube, как у плеера: кэш → получение ссылки → HTTP («За голосом» скачивает через него). */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun ytDataSourceFactory(): androidx.media3.datasource.DataSource.Factory =
        com.radiofill.dl.core.player.YtMedia.dataSourceFactory(
            androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(streamHttp), ytStreams, audioCache,
        )

    /** Качество звука YouTube: отдельно для Wi-Fi и мобильной сети (лимитной). */
    fun ytQuality(): com.radiofill.dl.feature.youtube.AudioQuality {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val metered = runCatching { cm?.isActiveNetworkMetered == true }.getOrDefault(false)
        return com.radiofill.dl.feature.youtube.AudioQuality.of(if (metered) settings.ytQualityMobile else settings.ytQualityWifi)
    }

    /** Способы получения звука в порядке из настроек: при ошибке первого пробуем второй. */
    private val ytExtractors by lazy {
        val np = com.radiofill.dl.feature.youtube.NewPipeAudioExtractor(http, { java.util.Locale.getDefault().language }, { settings.country })
        val dlp = com.radiofill.dl.feature.youtube.YtDlpAudioExtractor(app)
        np to dlp
    }

    fun ytExtractorOrder(): List<com.radiofill.dl.feature.youtube.AudioExtractor> {
        val (np, dlp) = ytExtractors
        return if (settings.ytExtractorFirst == "ytdlp") listOf(dlp, np) else listOf(np, dlp)
    }

    fun init(app: Application) {
        this.app = app
        val ua = Interceptor { chain ->
            val req = chain.request()
            chain.proceed(if (req.header("User-Agent") == null) req.newBuilder().header("User-Agent", USER_AGENT).build() else req)
        }
        http = OkHttpClient.Builder()
            .addInterceptor(ua)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .cache(Cache(File(app.cacheDir, "http"), 20L * 1024 * 1024))
            .build()
        streamHttp = OkHttpClient.Builder()
            .addInterceptor(ua)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
        db = AppDatabase.create(app)
        settings = Settings(db.settings(), scope)
        library = Library(db, scope)
        eq = com.radiofill.dl.core.audio.EqController(db, settings, scope)
        eq.bind(com.radiofill.dl.core.player.PlaybackState.now.map { it.station })
        radio = RadioBrowser(http, app.getString(R.string.untitled))
        resolver = StreamResolver(http)
        yt = com.radiofill.dl.feature.youtube.YtClient(http, { java.util.Locale.getDefault().language }, { settings.country })
        ytStreams = com.radiofill.dl.feature.youtube.YtStreams({ ytExtractorOrder() }, { ytQuality() })
        ytLibrary = com.radiofill.dl.core.data.YtLibrary(db, scope)
        val lrclib = com.radiofill.dl.feature.lyrics.Lrclib(http, "RadioFillDL-Android v${BuildConfig.VERSION_NAME} (personal Android player)")
        lyrics = com.radiofill.dl.feature.lyrics.LyricsController(
            com.radiofill.dl.feature.lyrics.LyricsService(db.lyrics(), lrclib, yt), settings, scope,
        )
        lyrics.bind(com.radiofill.dl.core.player.PlaybackState.now)
        vocals = com.radiofill.dl.feature.lyrics.VocalSync(lyrics, settings, scope, { app.cacheDir }, { ytDataSourceFactory() })
        vocals.bind()
        recognizer = com.radiofill.dl.feature.recognize.Recognizer(app, http, scope) { settings.country }
        recognizer.bind()

        recorder = com.radiofill.dl.feature.recorder.Recorder(app, db, settings, library, streamHttp, scope)
        recorder.onActive = { on -> if (on && !isRobolectric()) com.radiofill.dl.feature.recorder.RecorderService.start(app) }
        recSchedules = com.radiofill.dl.feature.recorder.RecSchedules(app, db.rec(), recorder, scope)
        alarms = com.radiofill.dl.core.sched.Alarms(app, db.rec(), settings, scope)
        alarms.onRing = { r -> com.radiofill.dl.core.sched.AlarmService.start(app, r) }
        com.radiofill.dl.feature.notify.SongNotifier.init(app, settings, scope)
        com.radiofill.dl.feature.widget.Widgets.init(app, scope)

        AppVolume.volume.value = settings.double(Settings.VOLUME, 50.0)
        AppVolume.muted.value = settings.bool(Settings.MUTED, false)
        AppVolume.curve.value = settings.volumeCurve
        AppVolume.fadeEnabled.value = settings.fadeEnabled

        scheduleComponentsUpdate()
        if (!isRobolectric()) com.radiofill.dl.feature.update.AppUpdater.scheduleAuto(app, settings, http, scope)
    }

    /** yt-dlp обновляется сам раз в сутки — в фоне, без участия пользователя. */
    private fun scheduleComponentsUpdate() {
        if (isRobolectric()) return
        scope.launch {
            kotlinx.coroutines.delay(30_000)
            val last = settings.double(Settings.YT_LAST_UPDATE, 0.0)
            if (!settings.ytAutoUpdate || com.radiofill.dl.core.data.nowSec() - last < 24 * 3600) return@launch
            runCatching { com.radiofill.dl.feature.youtube.YtDlp.update(app) }
                .onSuccess { settings.set(Settings.YT_LAST_UPDATE, com.radiofill.dl.core.data.nowSec()) }
                .onFailure { android.util.Log.w("Graph", "yt-dlp update failed: ${it.message}") }
        }
    }

    private fun isRobolectric() = android.os.Build.FINGERPRINT == "robolectric"
}

class App : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        com.radiofill.dl.feature.update.AppUpdater.install(this)
        Graph.init(this)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                // в Robolectric декодирование картинок в фоне роняет нативную графику — обложки из сети не грузим
                if (android.os.Build.FINGERPRINT != "robolectric") add(OkHttpNetworkFetcherFactory(callFactory = { Graph.http }))
            }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.15).build() }
            .diskCache {
                DiskCache.Builder().directory(context.cacheDir.resolve("images")).maxSizeBytes(80L * 1024 * 1024).build()
            }
            .crossfade(true)
            .build()
}

fun Context.appVersion(): String = BuildConfig.VERSION_NAME
