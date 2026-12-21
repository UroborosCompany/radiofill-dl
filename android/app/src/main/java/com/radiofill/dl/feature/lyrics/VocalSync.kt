package com.radiofill.dl.feature.lyrics

import android.util.Log
import androidx.media3.datasource.DataSource
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.youtube.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class VocalState { OFF, RADIO, WAIT, NOLINES, EXACT, NOSOURCE, IDLE, WORK, READY, WEAK, ERROR }

data class VocalUi(
    val state: VocalState = VocalState.OFF,
    /** WORK: 0 — загружаем звук, 1 — слушаем голос. */
    val stage: Int = 0,
    val progress: Double = 0.0,
    val aligned: Int = 0,
    val total: Int = 0,
    val error: String = "",
    /** Текст, подогнанный под голос (READY), и для какой песни/сдвига он посчитан. */
    val lyrics: Lyrics? = null,
    val key: String = "",
)

/**
 * «За голосом» (как на ПК, lyrics_controller + vocals_service): для трека YouTube с текстом по строкам —
 * скачать звук (или взять из кэша плеера), проанализировать голос в фоне за несколько секунд, сохранить результат
 * (≈ 10–40 КБ на трек) и подогнать слова. Подгонка быстрая — пересчитывается при смене текста или сдвига.
 * Радио не анализируется (нужна запись целиком) — там текст идёт «По словам».
 */
class VocalSync(
    private val lyrics: LyricsController,
    private val settings: Settings,
    private val scope: CoroutineScope,
    private val cacheRoot: () -> File,
    private val dataSource: () -> DataSource.Factory,
) {
    private val _ui = MutableStateFlow(VocalUi())
    val ui: StateFlow<VocalUi> = _ui.asStateFlow()

    private var analysis: Vocals.Analysis? = null
    private var analysisId = ""
    private var jobId = ""
    private var job: Job? = null
    private var alignJob: Job? = null
    private var alignedFor: Triple<Lyrics, Double, String>? = null
    private var gen = 0

    /** Подменяется в тестах: звук трека → спектр. */
    @Volatile var analyzer: (Track, (Int, Double) -> Unit, () -> Boolean) -> Vocals.Stft = ::downloadAndDecode

    @OptIn(FlowPreview::class)
    fun bind() {
        scope.launch {
            combine(
                lyrics.ui,
                settings.values.map { it[Settings.LYRICS_MODE] as? String ?: "words" }.distinctUntilChanged(),
                lyrics.activeFlow,
            ) { u, mode, active -> Triple(u, mode, active) }
                .debounce(150)
                .collect { (u, mode, active) -> update(u, mode, active, start = false) }
        }
    }

    fun retry() {
        analysis = null; analysisId = ""; jobId = ""
        update(lyrics.ui.value, settings.lyricsMode, lyrics.activeFlow.value, start = true)
    }

    private fun set(state: VocalState, error: String = "") {
        val cur = _ui.value
        if (cur.state == state && cur.error == error && cur.lyrics == null) return
        _ui.value = VocalUi(state, error = error)
    }

    private fun drop(state: VocalState, error: String = "") {
        gen++
        job?.cancel(); job = null; jobId = ""
        alignJob?.cancel(); alignedFor = null
        set(state, error)
    }

    private fun sourceFor(t: Track?): Track? {
        if (t == null || t.videoId.isBlank() || t.videoId.startsWith("rec:")) return null
        if (t.durationSec > Vocals.MAX_TRACK_SEC) return null
        return t
    }

    @Synchronized
    private fun update(u: LyricsUi, mode: String, active: Boolean, start: Boolean) {
        if (mode != "vocals") return drop(VocalState.OFF)
        if (u.isRadio && u.status != LyricsStatus.NOSONG) return drop(VocalState.RADIO)
        if (u.status == LyricsStatus.NOSONG || u.status == LyricsStatus.IDLE || u.status == LyricsStatus.LOADING) return drop(VocalState.WAIT)
        if (u.status != LyricsStatus.READY || !u.lyrics.synced) return drop(VocalState.NOLINES)
        if (u.lyrics.wordSync) return drop(VocalState.EXACT)
        val t = sourceFor(PlaybackState.now.value.track) ?: return drop(VocalState.NOSOURCE)
        if (t.videoId != u.req?.videoId) return drop(VocalState.WAIT)
        val id = "yt-" + t.videoId
        val an = analysis
        if (an != null && analysisId == id) { realign(u, an, id); return }
        if (jobId == id) return
        gen++
        alignJob?.cancel(); alignedFor = null
        val g = gen
        jobId = id
        job?.cancel()
        _ui.value = VocalUi(VocalState.WORK, stage = 0, progress = 0.0)
        job = scope.launch(Dispatchers.IO) {
            val cached = Vocals.loadCached(cacheRoot(), id)
            if (cached != null) {
                done(g, id, cached)
                return@launch
            }
            if (!(active || start)) {
                synchronized(this@VocalSync) { if (g == gen) { jobId = ""; set(VocalState.IDLE) } }
                return@launch
            }
            val res = runCatching {
                val stft = analyzer(t, { stage, frac -> if (g == gen) _ui.value = VocalUi(VocalState.WORK, stage = stage, progress = frac) }) { g != gen }
                if (g != gen) throw InterruptedException()
                _ui.value = VocalUi(VocalState.WORK, stage = 1, progress = 0.95)
                withContext(Dispatchers.Default) { Vocals.analyze(stft) { g != gen } }.quantized()
            }
            val err = res.exceptionOrNull()
            if (err != null) {
                if (err is InterruptedException || err is kotlinx.coroutines.CancellationException) return@launch
                Log.w(TAG, "«За голосом»: анализ не удался", err)
                synchronized(this@VocalSync) {
                    if (g == gen) {
                        jobId = ""
                        if (err is VocalDecoder.TooLongException) set(VocalState.NOSOURCE)
                        else set(VocalState.ERROR, err.message ?: err.javaClass.simpleName)
                    }
                }
                return@launch
            }
            val result = res.getOrThrow()
            Vocals.store(cacheRoot(), id, result)
            done(g, id, result)
        }
    }

    private fun done(g: Int, id: String, an: Vocals.Analysis) {
        synchronized(this) {
            if (g != gen) return
            analysis = an; analysisId = id; jobId = ""
            realign(lyrics.ui.value, an, id)
        }
    }

    /** Подогнать слова (0,1–0,5 с) — в фоне. */
    private fun realign(u: LyricsUi, an: Vocals.Analysis, id: String) {
        val key = Triple(u.lyrics, u.offset, id)
        if (alignedFor == key) return
        alignedFor = key
        alignJob?.cancel()
        val g = gen
        alignJob = scope.launch(Dispatchers.Default) {
            val res = runCatching { Vocals.rebuild(u.lyrics, an, u.offset, u.req?.duration ?: 0.0) }
            synchronized(this@VocalSync) {
                if (g != gen || alignedFor != key) return@launch
                val r = res.getOrElse {
                    Log.e(TAG, "«За голосом»: подгонка не удалась", it)
                    set(VocalState.ERROR, it.message ?: it.javaClass.simpleName)
                    return@launch
                }
                if (!an.reliable() || r.total == 0 || r.aligned < maxOf(1, (r.total * 0.3).toInt())) {
                    _ui.value = VocalUi(VocalState.WEAK, aligned = r.aligned, total = r.total)
                } else {
                    _ui.value = VocalUi(VocalState.READY, progress = 1.0, aligned = r.aligned, total = r.total, lyrics = r.lyrics, key = u.req?.key.orEmpty())
                }
            }
        }
    }

    private fun downloadAndDecode(t: Track, progress: (Int, Double) -> Unit, cancelled: () -> Boolean): Vocals.Stft {
        val tmp = File(Vocals.cacheDir(cacheRoot()), "tmp/${t.videoId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }}.audio")
        try {
            VocalDecoder.download(dataSource(), t.videoId, tmp, { progress(0, it) }, cancelled)
            progress(1, 0.0)
            return VocalDecoder.analyzeFile(tmp, Vocals.MAX_TRACK_SEC, { progress(1, it) }, cancelled)
        } finally {
            tmp.delete()
        }
    }

    companion object {
        private const val TAG = "VocalSync"
    }
}
