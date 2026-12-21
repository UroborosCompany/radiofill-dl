package com.radiofill.dl.feature.lyrics

import android.content.Context
import android.net.Uri
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.player.NowPlaying
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToLong

enum class LyricsStatus { NOSONG, IDLE, LOADING, READY, NOTFOUND, ERROR }

/** Состояние текста для интерфейса. */
data class LyricsUi(
    val status: LyricsStatus = LyricsStatus.NOSONG,
    val error: String = "",
    val lyrics: Lyrics = Lyrics(),
    val source: String = "",
    val provider: String = "",
    val fileName: String = "",
    val req: LyricsRequest? = null,
    val isRadio: Boolean = false,
    /** Сдвиг, который действует сейчас (с): время в тексте = позиция + сдвиг. */
    val offset: Double = 0.0,
    val songStartedAt: Long = 0L,
    val songStartKnown: Boolean = false,
    /** Радио: песню узнали по звуку — время в песне точное, задержка радио не нужна. */
    val songTimeExact: Boolean = false,
    /** Радио: пользователь привязал текст тапом по строке (когда начало песни неизвестно). */
    val manualSynced: Boolean = false,
) {
    val hasLyrics get() = status == LyricsStatus.READY && (lyrics.plain.isNotBlank() || lyrics.lines.isNotEmpty() || lyrics.instrumental)
    val synced get() = hasLyrics && lyrics.synced
    /** Известно, на какой секунде песня: у YouTube всегда, у радио — если начало песни застали или привязали вручную. */
    val timeKnown get() = synced && (!isRadio || songStartKnown || manualSynced)
}

data class LyricsSearchUi(
    val query: String = "",
    val searching: Boolean = false,
    val error: String = "",
    val candidates: List<LyricsCandidate> = emptyList(),
    val done: Boolean = false,
)

/**
 * Текст текущей песни (как LyricsController на ПК): следит за тем, что играет, берёт текст из кэша сразу,
 * а в сети ищет, когда открыт плеер. Сдвиг: у трека YouTube — свой для трека, у радио — для станции
 * (по умолчанию «задержка радио» из настроек со знаком минус).
 */
class LyricsController(
    private val svc: LyricsService,
    private val settings: Settings,
    private val scope: CoroutineScope,
) {
    private val _ui = MutableStateFlow(LyricsUi())
    val ui: StateFlow<LyricsUi> = _ui.asStateFlow()
    private val _search = MutableStateFlow(LyricsSearchUi())
    val search: StateFlow<LyricsSearchUi> = _search.asStateFlow()

    private var stationOffset = 0.0     // радио: сдвиг станции (или сдвиг трека YouTube)
    private var sessionOffset = 0.0     // радио: ручная привязка, когда начало песни неизвестно
    private var fetchJob: Job? = null
    private var searchJob: Job? = null
    private var gen = 0

    /** Открыт полноэкранный плеер — можно искать текст заранее. */
    @Volatile var playerOpen = false
        set(v) { field = v; if (v) ensureLoaded(delayMs = 1500) }

    /** Открыт вид «Текст» — искать сразу. */
    @Volatile var active = false
        set(v) { field = v; activeFlow.value = v; if (v) ensureLoaded() }
    val activeFlow = MutableStateFlow(false)

    fun bind(now: Flow<NowPlaying>) {
        scope.launch { now.collect { onNow(it) } }
    }

    // ------------------------------------------------------------------ смена песни

    private fun requestOf(n: NowPlaying): LyricsRequest? {
        n.track?.let { t ->
            if (t.videoId.isBlank()) return null
            return LyricsRequest(t.title, t.artist, t.videoId, t.album, t.durationSec.toDouble(), t.isVideo)
        }
        val st = n.station ?: return null
        if (!n.hasSong) return null
        return LyricsRequest(n.title, n.artist, station = st.uuid)
    }

    private suspend fun onNow(n: NowPlaying) {
        val req = requestOf(n)
        val isRadio = n.track == null
        val cur = _ui.value
        if (req?.key == cur.req?.key && req?.videoId == cur.req?.videoId && (req == null) == (cur.req == null) &&
            req?.station == cur.req?.station
        ) {
            // та же песня; у радио могли смениться только «известно ли начало» и момент смены названия
            if (cur.songStartKnown != n.songStartKnown || cur.songStartedAt != n.songStartedAt || cur.isRadio != isRadio || cur.songTimeExact != n.songTimeExact) {
                if (n.songTimeExact && !cur.songTimeExact) sessionOffset = 0.0
                _ui.update {
                    val nu = it.copy(songStartKnown = n.songStartKnown, songStartedAt = n.songStartedAt, isRadio = isRadio, songTimeExact = n.songTimeExact)
                    nu.copy(offset = effective(nu))
                }
            }
            return
        }
        gen++
        fetchJob?.cancel()
        searchJob?.cancel()
        _search.value = LyricsSearchUi()
        sessionOffset = 0.0
        if (req == null) {
            stationOffset = 0.0
            _ui.value = LyricsUi(status = LyricsStatus.NOSONG, isRadio = isRadio, songStartedAt = n.songStartedAt, songStartKnown = n.songStartKnown)
            return
        }
        stationOffset = loadOffset(req, isRadio)
        val base = LyricsUi(status = LyricsStatus.IDLE, req = req, isRadio = isRadio, songStartedAt = n.songStartedAt, songStartKnown = n.songStartKnown, songTimeExact = n.songTimeExact)
        val row = svc.cached(req.key)
        val raw = row?.data?.let { LyricsService.parseRaw(it) }
        _ui.value = if (raw != null) applyRaw(base, raw, row.source.orEmpty()) else base
        _ui.update { it.copy(offset = effective(it)) }
        if (raw == null) {
            if (active || row?.source == "none") ensureLoaded()
            else if (playerOpen) ensureLoaded(delayMs = 1500)
        }
    }

    private suspend fun loadOffset(req: LyricsRequest, isRadio: Boolean): Double {
        if (isRadio) {
            val def = -settings.double(Settings.LYRICS_RADIO_DELAY, 0.0)
            if (req.station.isEmpty()) return def
            return settings.double(Settings.LYRICS_STATION_DELAY + req.station, def)
        }
        return svc.offset(req.key)
    }

    private fun effective(u: LyricsUi): Double = if (u.isRadio && (!u.songStartKnown || u.songTimeExact)) sessionOffset else stationOffset

    private fun applyRaw(base: LyricsUi, raw: JSONObject, source: String): LyricsUi {
        val model = try {
            LyricsService.buildModel(raw, base.req?.duration ?: 0.0)
        } catch (e: Exception) {
            return base.copy(status = LyricsStatus.ERROR, error = "parse: ${e.message}", lyrics = Lyrics())
        }
        return base.copy(
            status = if (model.isEmpty) LyricsStatus.NOTFOUND else LyricsStatus.READY, error = "", lyrics = model, source = source,
            provider = raw.optString("provider"), fileName = raw.optString("file"),
        )
    }

    // ------------------------------------------------------------------ загрузка

    fun ensureLoaded(delayMs: Long = 0) {
        val u = _ui.value
        if (u.status == LyricsStatus.IDLE && u.req != null && fetchJob?.isActive != true) fetch(force = false, delayMs = delayMs)
    }

    fun retry() = fetch(force = true)

    /** «Искать заново»: забыть найденное и найти снова. */
    fun forget() {
        val req = _ui.value.req ?: return
        scope.launch { svc.forget(req.key); fetch(force = true) }
    }

    private fun fetch(force: Boolean, delayMs: Long = 0) {
        val req = _ui.value.req ?: return
        val g = gen
        fetchJob?.cancel()
        fetchJob = scope.launch {
            if (delayMs > 0) { delay(delayMs); if (g != gen || _ui.value.status != LyricsStatus.IDLE) return@launch }
            _ui.update { it.copy(status = LyricsStatus.LOADING, error = "") }
            val res = runCatching { svc.lookup(req, force) }.getOrElse { LyricsService.Result.Error(it.message ?: it.javaClass.simpleName) }
            if (g != gen) return@launch
            _ui.update { u ->
                when (res) {
                    is LyricsService.Result.Ready -> applyRaw(u, res.raw, res.source)
                    LyricsService.Result.NotFound -> u.copy(status = LyricsStatus.NOTFOUND, lyrics = Lyrics())
                    is LyricsService.Result.Error -> u.copy(status = LyricsStatus.ERROR, error = res.message)
                }
            }
        }
    }

    // ------------------------------------------------------------------ сдвиг

    private fun storeOffset(value0: Double) {
        val value = ((value0.coerceIn(-120.0, 120.0)) * 100).roundToLong() / 100.0
        val u = _ui.value
        val req = u.req ?: return
        if (u.isRadio) {
            if (u.songStartKnown && !u.songTimeExact) {
                stationOffset = value
                if (req.station.isNotEmpty()) settings.set(Settings.LYRICS_STATION_DELAY + req.station, value)
            } else {
                sessionOffset = value
            }
            _ui.update { it.copy(offset = value, manualSynced = it.manualSynced || !it.songStartKnown) }
        } else {
            stationOffset = value
            _ui.update { it.copy(offset = value) }
            scope.launch { runCatching { svc.setOffset(req.key, value) } }
        }
    }

    fun nudgeOffset(delta: Double) = storeOffset(_ui.value.offset + delta)

    fun resetOffset() {
        val u = _ui.value
        storeOffset(if (u.isRadio && u.songStartKnown && !u.songTimeExact) -settings.double(Settings.LYRICS_RADIO_DELAY, 0.0) else 0.0)
    }

    /** Радио: эту строку поют сейчас. [elapsed] — секунды с момента смены названия. */
    fun syncLine(index: Int, elapsed: Double) {
        val ln = _ui.value.lyrics.lines.getOrNull(index) ?: return
        storeOffset(ln.t - elapsed + 0.15)
    }

    /** Изменилась «задержка радио» по умолчанию — перечитать сдвиг станции. */
    fun onRadioDelayChanged() {
        val u = _ui.value
        val req = u.req ?: return
        if (!u.isRadio) return
        scope.launch {
            stationOffset = loadOffset(req, true)
            _ui.update { it.copy(offset = effective(it)) }
        }
    }

    fun clearCache(onDone: () -> Unit = {}) {
        scope.launch {
            runCatching { svc.clearCache() }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { onDone() }
        }
    }

    // ------------------------------------------------------------------ ручной выбор

    fun defaultQuery(): String {
        val r = _ui.value.req ?: return ""
        return listOf(r.artist, Lrclib.cleanTrack(r.title)).filter { it.isNotBlank() }.joinToString(" ")
    }

    fun searchManual(query: String) {
        searchJob?.cancel()
        val dur = _ui.value.req?.duration ?: 0.0
        _search.value = LyricsSearchUi(query = query, searching = true)
        searchJob = scope.launch {
            val res = runCatching { svc.search(query, dur) }
            _search.value = res.fold(
                { LyricsSearchUi(query = query, candidates = it, done = true) },
                { LyricsSearchUi(query = query, error = it.message ?: "error", done = true) },
            )
        }
    }

    fun choose(id: Long) {
        val req = _ui.value.req ?: return
        val g = gen
        _ui.update { it.copy(status = LyricsStatus.LOADING) }
        scope.launch {
            val raw = runCatching { svc.choose(req.key, id) }.getOrNull()
            if (g != gen) return@launch
            _ui.update { u -> if (raw != null) applyRaw(u, raw, "manual") else u.copy(status = LyricsStatus.ERROR, error = "LRCLIB") }
        }
    }

    /** Свой файл .lrc / .txt. → false, если файл пустой или не читается. */
    fun loadUri(ctx: Context, uri: Uri, onDone: (Boolean) -> Unit = {}) {
        val req = _ui.value.req ?: return onDone(false)
        val g = gen
        scope.launch {
            val ok = runCatching {
                val bytes = ctx.contentResolver.openInputStream(uri)!!.use { s -> s.readNBytesCompat(MAX_FILE) }
                val text = LyricsService.decodeText(bytes)
                val name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
                val raw = svc.loadText(req.key, text, name)
                if (g == gen) _ui.update { applyRaw(it, raw, "file") }
            }.isSuccess
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { onDone(ok) }
        }
    }

    companion object {
        private const val MAX_FILE = 1 shl 20

        private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() < max) {
                val n = read(buf, 0, minOf(buf.size, max - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}
