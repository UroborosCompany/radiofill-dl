package com.radiofill.dl.feature.recorder

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.radiofill.dl.R
import com.radiofill.dl.core.data.AppDatabase
import com.radiofill.dl.core.data.Library
import com.radiofill.dl.core.data.RecordingRow
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.feature.radio.Metadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Идущая запись — для экрана «Записи», плеера и уведомления. */
data class RecInfo(
    val sid: Int,
    val station: Station,
    val mode: String,
    val state: String,
    val error: String,
    val elapsedSec: Long,
    val bytes: Long,
    val saved: Int,
    val artist: String,
    val title: String,
    val stopAtMs: Long,
    val scheduled: Boolean,
    val fmt: String,
)

/** Песня из записи сохранена (для уведомления). */
data class SavedSong(val id: Long, val artist: String, val title: String, val station: String, val incomplete: Boolean)

/**
 * Запись эфира (ТЗ §5.1, правила как в ПК-версии): несколько станций одновременно, каждая — своим подключением.
 * Порт RecorderController ПК без интерфейса; экран/уведомление/служба подписываются на [active].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Recorder(
    private val ctx: Context,
    private val db: AppDatabase,
    private val settings: Settings,
    private val library: Library,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    val storage: RecStorage = RecStorage(ctx) { settings.recordDir },
) {
    private val dao = db.rec()
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val main = Handler(Looper.getMainLooper())

    private class Info(val station: Station, var mode: String, val whenMs: Long, val scheduled: Boolean, var stopAtMs: Long) {
        var saved = 0
        var row = 0L
    }

    private val sessions = LinkedHashMap<Int, RecordSession>()
    private val info = HashMap<Int, Info>()
    private val pendingStar = HashMap<Int, MutableList<Part>>()
    private val events = Channel<RecEvent>(Channel.UNLIMITED)
    private var nextId = 1
    private var diskWarned = false
    private var ticker: Job? = null

    private val _active = MutableStateFlow<List<RecInfo>>(emptyList())
    val active: StateFlow<List<RecInfo>> = _active.asStateFlow()
    private val _saved = MutableSharedFlow<SavedSong>(extraBufferCapacity = 8)
    val savedSongs: SharedFlow<SavedSong> = _saved

    val recordings: StateFlow<List<RecordingRow>> = dao.recordings().stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Служба записи: запустить при первой записи (задаётся в App — чтобы логика не зависела от Android-службы). */
    var onActive: (Boolean) -> Unit = {}

    init {
        scope.launch(io) { for (ev in events) runCatching { handle(ev) }.onFailure { Log.e(TAG, "event $ev", it) } }
        scope.launch(io) { recover() }
        scope.launch { library.starredKeys.collect { checkPendingStar(it) } }
    }

    private fun toast(text: String) = main.post { Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show() }
    private fun str(id: Int, vararg a: Any) = ctx.getString(id, *a)

    private fun keyOf(st: Station) = st.uuid.ifEmpty { st.url }

    // ================================================================ запуск / остановка
    @Synchronized
    fun start(st: Station, mode0: String = "", stopAtMs: Long = 0, scheduled: Boolean = false): Boolean {
        if (st.url.isBlank()) { toast(str(R.string.rec_no_url)); return false }
        if (sessions.values.any { keyOf(it.station) == keyOf(st) && !it.isStopped }) {
            toast(str(R.string.rec_already, st.name)); return false
        }
        val limit = settings.recordMaxSessions
        if (sessions.values.count { !it.isStopped } >= limit) { toast(str(R.string.rec_limit, limit)); return false }
        val free = storage.freeMb()
        if (free < STOP_DISK_MB) { toast(str(R.string.rec_no_space, free.toInt())); return false }
        val mode = mode0.takeIf { it in MODES } ?: settings.recordMode.takeIf { it in MODES } ?: RecMode.SONGS
        val sid = nextId++
        val whenMs = System.currentTimeMillis()
        val name = st.name.ifBlank { str(R.string.radio_word) }
        val opts = RecOpts(
            offsetSec = settings.recordOffset,
            maxSec = settings.recordMaxMinutes * 60L,
            maxBytes = settings.recordMaxMb * 1024L * 1024L,
            stopAtMs = stopAtMs,
            header = { fmt -> if (fmt in Id3.TAGGABLE && settings.recordFormat == "original") Id3.build(fullTags(name, whenMs, st.url)) else ByteArray(0) },
        )
        val s = RecordSession(sid, st, mode, opts, storage.tmpDir(), http, { events.trySend(it) })
        sessions[sid] = s
        info[sid] = Info(st, mode, whenMs, scheduled, stopAtMs)
        s.start()
        toast(if (scheduled) str(R.string.rec_started_sched, name) else str(R.string.rec_started, name, modeText(mode).lowercase()))
        startTicker()
        refresh()
        onActive(true)
        return true
    }

    fun modeText(mode: String) = str(
        when (mode) { RecMode.FULL -> R.string.rec_mode_full; RecMode.STARRED -> R.string.rec_mode_starred; else -> R.string.rec_mode_songs },
    )

    @Synchronized fun sessionFor(st: Station?): RecInfo? = st?.let { s -> _active.value.firstOrNull { keyOf(it.station) == keyOf(s) } }

    fun isRecording(st: Station?) = sessionFor(st) != null

    /** ⏺ в плеере: начать или остановить запись станции. */
    fun toggle(st: Station) {
        val cur = sessionFor(st)
        if (cur != null) stop(cur.sid) else start(st)
    }

    @Synchronized
    fun stop(sid: Int) {
        sessions[sid]?.let { if (!it.isStopped) it.stopRec("user") }
        refresh()
    }

    @Synchronized
    fun stopAll(reason: String = "user") { sessions.values.forEach { it.stopRec(reason) }; refresh() }

    /** Изменить время окончания идущей записи («Таймер записи»): 0 — без ограничения. */
    @Synchronized
    fun setStopAt(sid: Int, stopAtMs: Long) {
        sessions[sid]?.opts?.stopAtMs = stopAtMs
        info[sid]?.stopAtMs = stopAtMs
        refresh()
    }

    // ================================================================ тики
    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            var n = 0
            while (true) {
                delay(1000)
                n++
                refresh()
                val empty = synchronized(this@Recorder) { sessions.isEmpty() }
                if (empty) break
                if (n % 30 == 0) withContext(io) { checkDisk(); saveFullProgress() }
            }
        }
    }

    @Synchronized
    private fun refresh() {
        _active.value = sessions.values.filter { it.state != "stopped" }.map { s ->
            val inf = info[s.sid]
            RecInfo(
                s.sid, s.station, s.mode, s.state, s.error, s.elapsedSec.toLong(), s.bytes, inf?.saved ?: 0, s.artist, s.title,
                inf?.stopAtMs ?: 0, inf?.scheduled == true, s.fmt,
            )
        }
        val any = _active.value.isNotEmpty()
        if (!any) onActive(false)
    }

    // ================================================================ события сеансов
    private suspend fun handle(ev: RecEvent) {
        when (ev) {
            is RecEvent.PartDone -> onPart(ev.sid, ev.part)
            is RecEvent.FullDone -> onFull(ev.sid, ev.part, ev.timeline)
            is RecEvent.FallbackToFull -> {
                synchronized(this) { info[ev.sid]?.mode = RecMode.FULL }
                toast(str(if (ev.reason == "no_titles") R.string.rec_fallback_titles else R.string.rec_fallback_format))
            }
            is RecEvent.Ended -> onEnded(ev.sid, ev.reason)
        }
    }

    private fun onEnded(sid: Int, reason: String) {
        val s: RecordSession?
        val inf: Info?
        synchronized(this) {
            s = sessions.remove(sid)
            inf = info[sid]
        }
        val name = s?.station?.name.orEmpty()
        when (reason) {
            "time", "size", "disk", "error", "schedule" -> toast(str(R.string.rec_stopped_why, name, str(endText(reason))))
            "user" -> if (s != null) {
                val extra = if (inf?.mode != RecMode.FULL) str(R.string.rec_saved_suffix, inf?.saved ?: 0) else ""
                toast(str(R.string.rec_stopped, name) + extra)
            }
        }
        if (pendingStar.containsKey(sid)) scope.launch(io) { delay(90_000); purgePending(sid) }
        refresh()
    }

    private fun endText(r: String) = when (r) {
        "time" -> R.string.rec_end_time
        "size" -> R.string.rec_end_size
        "disk" -> R.string.rec_end_disk
        "schedule" -> R.string.rec_end_schedule
        else -> R.string.rec_end_error
    }

    private suspend fun onPart(sid: Int, part: Part) {
        val inf = synchronized(this) { info[sid] } ?: return
        val minLen = settings.recordMinSong
        if (!part.isSong || part.bytes == 0L || part.durationSec < minLen) {   // реклама, джинглы, новости, обрывки
            part.file.delete(); return
        }
        if (inf.mode == RecMode.STARRED) {
            if (Metadata.songKey(part.artist, part.title) in library.starredKeys.value) saveSong(sid, part)
            else {
                val pend = pendingStar.getOrPut(sid) { mutableListOf() }
                pend += part
                while (pend.size > 2) pend.removeAt(0).file.delete()   // ☆ можно нажать до конца следующей песни
            }
            return
        }
        saveSong(sid, part)
    }

    private fun checkPendingStar(keys: Set<String>) = scope.launch(io) {
        for ((sid, parts) in pendingStar.toList()) {
            for (p in parts.toList()) {
                if (Metadata.songKey(p.artist, p.title) in keys) {
                    parts.remove(p)
                    toast(str(R.string.rec_saving_starred, p.title))
                    saveSong(sid, p)
                }
            }
        }
    }

    private fun purgePending(sid: Int) {
        pendingStar.remove(sid)?.forEach { it.file.delete() }
    }

    /** Песня из записи «По песням» → итоговый файл с тегами и обложкой; строка в базе (порт save_song ПК). */
    private suspend fun saveSong(sid: Int, part: Part) {
        val inf = synchronized(this) { info[sid] } ?: return
        try {
            val complete = part.complete
            val incompleteMode = settings.recordIncomplete
            if (!complete && incompleteMode == "delete") { part.file.delete(); return }
            val key = Metadata.songKey(part.artist, part.title)
            val existing = dao.songRecordings(key).filter { it.path.isNotEmpty() && storage.exists(it.path) }
            if (existing.isNotEmpty() && settings.recordDuplicates == "skip") {
                if (complete && existing.all { it.incomplete }) {
                    existing.forEach { storage.delete(it.path); dao.deleteRecording(it.id) }   // была только неполная — заменяем полной
                } else {
                    part.file.delete(); return
                }
            }
            val st = inf.station
            val station = st.name.ifBlank { str(R.string.radio_word) }
            val (cover, thumb) = fetchCover(part.artist, part.title)
            val whenMs = part.startedAt
            var name = RecNames.sanitize(
                RecNames.render(settings.recordSongTemplate.ifBlank { RecNames.DEFAULT_SONG_TEMPLATE }, values(station, whenMs, part.artist, part.title)),
                str(R.string.untitled),
            )
            if (!complete && incompleteMode == "mark") name += str(R.string.rec_incomplete_suffix)
            val tags = Id3.songTags(part.artist, part.title, station, whenMs, st.url, !complete, str(R.string.rec_comment), str(R.string.rec_comment_incomplete))
            val (file, fmt, header) = convertOrTag(part.file, part.fmt, tags, cover)
            val saved = storage.save(file, station, RecNames.day(whenMs), name, Converter.FORMATS[fmt]?.first ?: Frames.EXT[fmt] ?: fmt, mimeOf(fmt), header)
            val id = dao.addRecording(
                RecordingRow(
                    kind = "song", path = saved.path, stationUuid = st.uuid, stationName = station, station = st.toJson().toString(),
                    artist = part.artist, title = part.title, key = key, startedAt = whenMs / 1000.0, duration = part.durationSec,
                    size = saved.size, fmt = fmt, incomplete = !complete, thumb = thumb, state = "done",
                ),
            )
            synchronized(this) { inf.saved++ }
            refresh()
            _saved.tryEmit(SavedSong(id, part.artist, part.title, station, !complete))
        } catch (e: Exception) {
            Log.w(TAG, "save song", e)
            part.file.delete()
            toast(str(R.string.rec_save_failed, e.message ?: e.javaClass.simpleName))
        }
    }

    /** Перекодировать (если выбрано и доступно) или подготовить ID3 для исходного MP3/AAC. */
    private fun convertOrTag(src: File, fmt: String, tags: Map<String, String>, cover: ByteArray?): Triple<File, String, ByteArray> {
        val target = settings.recordFormat
        if (target != "original" && Converter.available && target in Converter.FORMATS) {
            try {
                return Triple(Converter.convert(src, target, tags, cover), target, ByteArray(0))
            } catch (e: Exception) {
                Log.w(TAG, "convert", e)
            }
        }
        return Triple(src, fmt, if (fmt in Id3.TAGGABLE) Id3.build(tags, cover) else ByteArray(0))
    }

    private fun mimeOf(fmt: String) = Converter.MIME[fmt] ?: Frames.mime(fmt)

    private fun values(station: String, whenMs: Long, artist: String = "", title: String = "") =
        RecNames.values(station, whenMs, artist, title, str(R.string.unknown_artist), str(R.string.untitled))

    private fun fullTags(station: String, whenMs: Long, url: String) =
        Id3.fullTags(station, whenMs, url, str(R.string.rec_album_full), str(R.string.rec_comment_full))

    /** Обложка и миниатюра с YouTube Music (лучшее совпадение песни). Ошибки не важны. */
    private suspend fun fetchCover(artist: String, title: String): Pair<ByteArray?, String> {
        if (title.isBlank()) return null to ""
        val t = runCatching { com.radiofill.dl.feature.youtube.RadioToYt.find(artist, title) }.getOrNull() ?: return null to ""
        val url = t.coverOrDefault.replace(Regex("=w\\d+-h\\d+[^/]*$"), "=w600-h600-l90-rj")
        if (url.isBlank()) return null to t.thumb
        val data = runCatching {
            http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { if (it.isSuccessful) it.body.bytes() else null }
        }.getOrNull()
        val ok = data != null && data.size > 8 && ((data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte()) || (data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte()))
        return (if (ok) data else null) to t.thumb.ifBlank { url }
    }

    private suspend fun onFull(sid: Int, part: Part, timeline: List<TimelineEntry>) {
        val inf = synchronized(this) { info[sid] } ?: return
        val st = inf.station
        val station = st.name.ifBlank { str(R.string.radio_word) }
        if (part.bytes < 16 * 1024) {    // почти ничего не записалось
            part.file.delete()
            if (inf.row > 0) dao.deleteRecording(inf.row)
            return
        }
        try {
            val name = RecNames.sanitize(
                RecNames.render(settings.recordFullTemplate.ifBlank { RecNames.DEFAULT_FULL_TEMPLATE }, values(station, inf.whenMs)), str(R.string.untitled),
            )
            var file = part.file
            var fmt = part.fmt
            val target = settings.recordFormat
            if (target != "original" && Converter.available && target in Converter.FORMATS) {
                runCatching { file = Converter.convert(file, target, fullTags(station, inf.whenMs, st.url), null); fmt = target }
                    .onFailure { Log.w(TAG, "convert full", it) }
            }
            val saved = storage.save(file, station, RecNames.day(inf.whenMs), name, Converter.FORMATS[fmt]?.first ?: Frames.EXT[fmt] ?: fmt, mimeOf(fmt))
            val row = RecordingRow(
                id = inf.row, kind = "full", path = saved.path, stationUuid = st.uuid, stationName = station, station = st.toJson().toString(),
                startedAt = inf.whenMs / 1000.0, duration = part.durationSec, size = saved.size, fmt = fmt, songs = timelineJson(timeline), state = "done",
            )
            if (inf.row > 0) dao.updateRecording(row) else inf.row = dao.addRecording(row)
        } catch (e: Exception) {
            Log.w(TAG, "save full", e)
            toast(str(R.string.rec_save_failed, e.message ?: e.javaClass.simpleName))
        }
    }

    /** «Весь эфир»: строка в базе появляется сразу (на случай сбоя), длительность обновляется раз в 30 с. */
    private suspend fun saveFullProgress() {
        val list = synchronized(this) { sessions.values.filter { it.mode == RecMode.FULL && it.fullFile != null && it.splitter != null }.map { it to info[it.sid]!! } }
        for ((s, inf) in list) {
            val sp = s.splitter ?: continue
            val st = inf.station
            val row = RecordingRow(
                id = inf.row, kind = "full", path = s.fullFile!!.absolutePath, stationUuid = st.uuid, stationName = st.name, station = st.toJson().toString(),
                startedAt = inf.whenMs / 1000.0, duration = sp.pos.toDouble() / sp.bps, size = s.bytes, fmt = s.fmt,
                songs = timelineJson(s.timelineSnapshot()), state = "recording",
            )
            if (inf.row == 0L) inf.row = dao.addRecording(row) else dao.updateRecording(row)
        }
    }

    private fun checkDisk() {
        val free = storage.freeMb()
        when {
            free < STOP_DISK_MB -> stopAll("disk")
            free < LOW_DISK_MB && !diskWarned -> { diskWarned = true; toast(str(R.string.rec_low_space, free.toInt())) }
            free > LOW_DISK_MB * 2 -> diskWarned = false
        }
    }

    /** После сбоя / убитого процесса: недописанный «Весь эфир» сохранить как есть. */
    private suspend fun recover() {
        for (r in dao.unfinished()) {
            val f = File(r.path)
            if (r.path.startsWith("/") && f.exists() && f.length() >= 16 * 1024 && f.absolutePath.startsWith(storage.tmpDir().absolutePath)) {
                runCatching {
                    val name = RecNames.sanitize(
                        RecNames.render(settings.recordFullTemplate.ifBlank { RecNames.DEFAULT_FULL_TEMPLATE }, values(r.stationName, (r.startedAt * 1000).toLong())),
                        str(R.string.untitled),
                    )
                    val saved = storage.save(f, r.stationName, RecNames.day((r.startedAt * 1000).toLong()), name, f.extension, mimeOf(r.fmt))
                    dao.updateRecording(r.copy(path = saved.path, size = saved.size, state = "done", incomplete = true))
                }.onFailure { dao.updateRecording(r.copy(state = "done", incomplete = true)) }
            } else if (!storage.exists(r.path)) {
                dao.deleteRecording(r.id)
            } else {
                dao.updateRecording(r.copy(state = "done", incomplete = true))
            }
        }
        // временные части старше суток
        storage.tmpDir().listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.delete() }
    }

    // ================================================================ сохранённые записи
    suspend fun delete(id: Long) = withContext(io) {
        val r = dao.recording(id) ?: return@withContext
        storage.delete(r.path)
        dao.deleteRecording(id)
    }

    /** Новое имя файла (без расширения). Ошибка — null. */
    suspend fun rename(id: Long, newName: String): Boolean = withContext(io) {
        val r = dao.recording(id) ?: return@withContext false
        val p = storage.rename(r.path, newName) ?: return@withContext false
        dao.updateRecording(r.copy(path = p))
        true
    }

    suspend fun clearMissing(): Int = withContext(io) {
        var n = 0
        for (r in dao.recordingsNow()) if (r.state == "done" && !storage.exists(r.path)) { dao.deleteRecording(r.id); n++ }
        n
    }

    fun fileName(r: RecordingRow) = storage.displayName(r.path)

    companion object {
        private const val TAG = "Recorder"
        const val LOW_DISK_MB = 500.0
        const val STOP_DISK_MB = 150.0
        val MODES = setOf(RecMode.FULL, RecMode.SONGS, RecMode.STARRED)

        fun timelineJson(t: List<TimelineEntry>): String =
            JSONArray().apply { t.forEach { put(JSONObject().put("t", it.t).put("artist", it.artist).put("title", it.title)) } }.toString()

        fun parseTimeline(s: String): List<TimelineEntry> = runCatching {
            val a = JSONArray(s)
            (0 until a.length()).map { i -> a.getJSONObject(i).let { TimelineEntry(it.optDouble("t"), it.optString("artist"), it.optString("title")) } }
        }.getOrDefault(emptyList())

        fun fmtDur(sec: Long): String = if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec % 3600 / 60, sec % 60) else "%02d:%02d".format(sec / 60, sec % 60)
    }
}
