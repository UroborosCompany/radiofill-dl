package com.radiofill.dl.feature.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.radiofill.dl.Graph
import com.radiofill.dl.MainActivity
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.NowPlaying
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import com.radiofill.dl.feature.youtube.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Виджеты рабочего стола (ТЗ §9.1, макет 15): 4×1 — обложка, песня, ⏯ ⏭; 4×2 — плюс ☆, ⏺ и 4 станции из «Моих станций».
 * Обновляются при смене песни/состояния; кнопки — широковещательные PendingIntent в [WidgetReceiver].
 */
object Widgets {
    private const val TAG = "Widgets"
    const val ACTION_TOGGLE = "com.radiofill.dl.W_TOGGLE"
    const val ACTION_NEXT = "com.radiofill.dl.W_NEXT"
    const val ACTION_STAR = "com.radiofill.dl.W_STAR"
    const val ACTION_REC = "com.radiofill.dl.W_REC"
    const val ACTION_STATION = "com.radiofill.dl.W_STATION"
    const val EXTRA_UUID = "uuid"
    private val TILES = listOf(
        Triple(R.id.w_t0, R.id.w_t0_img, R.id.w_t0_name), Triple(R.id.w_t1, R.id.w_t1_img, R.id.w_t1_name),
        Triple(R.id.w_t2, R.id.w_t2_img, R.id.w_t2_name), Triple(R.id.w_t3, R.id.w_t3_img, R.id.w_t3_name),
    )

    private lateinit var app: Context
    private val refresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val bitmaps = object : LinkedHashMap<String, Bitmap?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap?>?) = size > 12
    }
    private var player: PlayerConnection? = null

    @OptIn(FlowPreview::class)
    fun init(ctx: Context, scope: CoroutineScope) {
        app = ctx.applicationContext
        scope.launch {
            combine(
                PlaybackState.now, Graph.library.starredKeys, Graph.ytLibrary.likedIds,
                // виджету важно только, какие станции пишутся, — не секунды и байты (иначе обновление каждую секунду записи)
                Graph.recorder.active.map { l -> l.map { it.station.uuid to it.state } }.distinctUntilChanged(),
                Graph.library.favorites,
                refresh.onStart { emit(Unit) },
            ) { _ -> Unit }.debounce(250).collect { runCatching { updateAll() }.onFailure { Log.w(TAG, "update", it) } }
        }
    }

    fun requestUpdate() { refresh.tryEmit(Unit) }

    private fun ids(cls: Class<*>): IntArray = AppWidgetManager.getInstance(app).getAppWidgetIds(ComponentName(app, cls))

    private suspend fun updateAll() {
        val small = ids(SmallWidget::class.java)
        val large = ids(LargeWidget::class.java)
        if (small.isEmpty() && large.isEmpty()) return
        val now = PlaybackState.now.value
        val cover = coverUrl(now)?.let { bitmap(it, 144) }
        val mgr = AppWidgetManager.getInstance(app)
        if (small.isNotEmpty()) mgr.updateAppWidget(small, build(R.layout.widget_small, now, cover, large = false))
        if (large.isNotEmpty()) mgr.updateAppWidget(large, build(R.layout.widget_large, now, cover, large = true))
    }

    private fun coverUrl(n: NowPlaying): String? = when {
        n.recording != null -> n.recording.thumb.ifBlank { null }
        n.track != null -> n.track.thumbOrDefault.ifBlank { null }
        else -> n.station?.favicon?.ifBlank { null }
    }

    private suspend fun bitmap(url: String, px: Int): Bitmap? {
        synchronized(bitmaps) { if (bitmaps.containsKey(url)) return bitmaps[url] }
        val b = withContext(Dispatchers.IO) {
            runCatching {
                val req = ImageRequest.Builder(app).data(url).size(px).allowHardware(false).build()
                (SingletonImageLoader.get(app).execute(req) as? SuccessResult)?.image?.toBitmap(px, px)?.let { rounded(it, px * 0.2f) }
            }.getOrNull()
        }
        synchronized(bitmaps) { bitmaps[url] = b }
        return b
    }

    /** Скруглённые углы — clipToOutline у виджетов работает только с Android 12. */
    private fun rounded(src: Bitmap, r: Float): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        Canvas(out).drawRoundRect(RectF(0f, 0f, src.width.toFloat(), src.height.toFloat()), r, r, p)
        return out
    }

    private fun pi(action: String, code: Int, extra: Intent.() -> Unit = {}): PendingIntent = PendingIntent.getBroadcast(
        app, code, Intent(app, WidgetReceiver::class.java).setAction(action).apply(extra),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun dp(v: Int) = (v * app.resources.displayMetrics.density).toInt()

    /** Заголовок и подпись (чистая логика — проверяется тестами). */
    fun texts(ctx: Context, n: NowPlaying): Pair<String, String> = when {
        n.recording != null -> n.recording.title to listOf(n.recording.artist, n.recording.station).filter { it.isNotBlank() }.joinToString(" · ")
        n.track != null -> n.track.title to n.track.artist
        n.station != null -> if (n.hasSong) n.title to listOf(n.artist, n.station.name).filter { it.isNotBlank() }.joinToString(" · ")
            else n.station.name to (n.error ?: ctx.getString(if (n.playWhenReady) R.string.widget_on_air else R.string.widget_paused))
        else -> ctx.getString(R.string.app_name) to ctx.getString(R.string.widget_idle)
    }

    internal suspend fun build(layout: Int, n: NowPlaying, cover: Bitmap?, large: Boolean): RemoteViews {
        val v = RemoteViews(app.packageName, layout)
        val (title, sub) = texts(app, n)
        v.setTextViewText(R.id.w_title, title)
        v.setTextViewText(R.id.w_sub, sub)
        if (cover != null) { v.setImageViewBitmap(R.id.w_cover, cover); v.setViewPadding(R.id.w_cover, 0, 0, 0, 0) }
        else {
            v.setImageViewResource(R.id.w_cover, if (n.track != null) R.drawable.ic_note else if (n.recording != null) R.drawable.ic_recdisk else R.drawable.ic_radio)
            val p = dp(10); v.setViewPadding(R.id.w_cover, p, p, p, p)
        }
        val open = PendingIntent.getActivity(
            app, 60, Intent(app, MainActivity::class.java).setAction(if (n.active) MainActivity.ACTION_OPEN_PLAYER else Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        v.setOnClickPendingIntent(R.id.w_root, open)
        v.setImageViewResource(R.id.w_play, if (n.playWhenReady) R.drawable.ic_pause else R.drawable.ic_play)
        v.setContentDescription(R.id.w_play, app.getString(if (n.playWhenReady) R.string.pause else R.string.play))
        v.setOnClickPendingIntent(R.id.w_play, pi(ACTION_TOGGLE, 61))
        if (!large) {
            v.setOnClickPendingIntent(R.id.w_next, pi(ACTION_NEXT, 62))
            return v
        }
        // ☆ / ♡
        val yt = n.track != null
        val on = if (yt) n.track!!.videoId in Graph.ytLibrary.likedIds.value else n.songKey.isNotEmpty() && n.songKey in Graph.library.starredKeys.value
        v.setImageViewResource(R.id.w_star, if (yt) (if (on) R.drawable.ic_heartf else R.drawable.ic_heart) else (if (on) R.drawable.ic_starf else R.drawable.ic_star))
        v.setInt(R.id.w_star, "setColorFilter", if (on && !yt) 0xFFF5C451.toInt() else if (on) 0xFFE5484D.toInt() else 0xFFFFFFFF.toInt())
        v.setViewVisibility(R.id.w_star, if (n.hasSong || yt) View.VISIBLE else View.INVISIBLE)
        v.setOnClickPendingIntent(R.id.w_star, pi(ACTION_STAR, 63))
        // ⏺ — только для радио
        val recording = n.station != null && Graph.recorder.isRecording(n.station)
        v.setViewVisibility(R.id.w_rec, if (n.station != null) View.VISIBLE else View.GONE)
        v.setInt(R.id.w_rec, "setColorFilter", if (recording) 0xFFE5484D.toInt() else 0xFFFFFFFF.toInt())
        v.setOnClickPendingIntent(R.id.w_rec, pi(ACTION_REC, 64))
        // 4 станции
        val favs = Graph.library.favorites.value.mapNotNull { it.station }.filter { it.url.isNotBlank() }.take(4)
        TILES.forEachIndexed { i, (box, img, name) ->
            val st = favs.getOrNull(i)
            if (st == null) { v.setViewVisibility(box, View.INVISIBLE); return@forEachIndexed }
            v.setViewVisibility(box, View.VISIBLE)
            v.setTextViewText(name, st.name)
            val bmp = st.favicon.takeIf { it.isNotBlank() }?.let { bitmap(it, 128) }
            if (bmp != null) { v.setImageViewBitmap(img, bmp); v.setViewPadding(img, 0, 0, 0, 0) }
            else { v.setImageViewResource(img, R.drawable.ic_radio); val p = dp(14); v.setViewPadding(img, p, p, p, p) }
            val current = n.station?.uuid == st.uuid
            v.setInt(img, "setBackgroundResource", if (current) R.drawable.widget_tile_sel else R.drawable.widget_cover_bg)
            v.setOnClickPendingIntent(box, pi(ACTION_STATION, 70 + i) { putExtra(EXTRA_UUID, st.uuid) })
        }
        return v
    }

    // ---------------------------------------------------------------- действия

    private fun conn(): PlayerConnection = player ?: PlayerConnection(app).also { it.connect(); player = it }

    /** Что включить, если ничего не играет: последняя станция / трек, иначе первая из «Моих станций». */
    private fun resume(p: PlayerConnection) {
        val s = Graph.settings
        val lastTrack = (s.raw(Settings.LAST_TRACK) as? JSONObject)?.let { Track.fromJson(it) }
        if (s.string(Settings.LAST_KIND, "radio") == "yt" && lastTrack != null) { p.startMix(lastTrack); return }
        val st = (s.raw(Settings.LAST_STATION) as? JSONObject)?.let { Station.fromJson(it) }
            ?: Graph.library.favorites.value.firstNotNullOfOrNull { it.station }
        if (st != null) p.playStation(st) else openApp()
    }

    private fun openApp(action: String = Intent.ACTION_MAIN) {
        runCatching { app.startActivity(Intent(app, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun handle(action: String, intent: Intent) {
        val n = PlaybackState.now.value
        when (action) {
            ACTION_TOGGLE -> if (n.active) conn().toggle() else resume(conn())
            ACTION_NEXT -> when {
                n.track != null || n.recording != null -> conn().next()
                else -> {
                    // у радио «вперёд» — следующая станция из «Моих станций»
                    val favs = Graph.library.favorites.value.mapNotNull { it.station }.filter { it.url.isNotBlank() }
                    if (favs.isEmpty()) { if (!n.active) resume(conn()); return }
                    val i = favs.indexOfFirst { it.uuid == n.station?.uuid }
                    conn().playStation(favs[(i + 1).mod(favs.size)])
                }
            }
            ACTION_STAR -> {
                val t = n.track
                if (t != null) Graph.ytLibrary.toggleLike(t) else Graph.library.toggleStarCurrent()
            }
            ACTION_REC -> {
                val st = n.station ?: return
                // Android 9: без доступа к памяти записывать некуда — спрашиваем в приложении
                val needStorage = android.os.Build.VERSION.SDK_INT <= 28 && !Graph.recorder.storage.isSaf &&
                    androidx.core.content.ContextCompat.checkSelfPermission(app, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED
                if (needStorage && !Graph.recorder.isRecording(st)) openApp(MainActivity.ACTION_OPEN_PLAYER)
                else runCatching { Graph.recorder.toggle(st) }.onFailure { openApp(MainActivity.ACTION_OPEN_PLAYER) }
            }
            ACTION_STATION -> {
                val uuid = intent.getStringExtra(EXTRA_UUID) ?: return
                val st = Graph.library.favorites.value.firstOrNull { it.uuid == uuid }?.station ?: return
                if (n.station?.uuid == st.uuid && n.playWhenReady) return
                conn().playStation(st)
            }
        }
    }
}

class SmallWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.requestUpdate()
}

class LargeWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.requestUpdate()
}

class WidgetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        // подключение к плееру асинхронное — держим приёмник живым пару секунд
        val pending = goAsync()
        Widgets.handle(action, intent)
        Handler(Looper.getMainLooper()).postDelayed({ runCatching { pending.finish() } }, 2500)
    }
}
