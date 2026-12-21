package com.radiofill.dl.feature.recognize

import android.content.Context
import com.radiofill.dl.R
import com.radiofill.dl.core.audio.AudioTap
import com.radiofill.dl.core.player.NowPlaying
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.radio.Metadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.text.DateFormat
import java.util.Date

enum class RecognizeState { IDLE, LISTENING, FOUND, NOTFOUND, ERROR }

data class RecognizeUi(
    val state: RecognizeState = RecognizeState.IDLE,
    val attempt: Int = 0,
    val error: String = "",
    val match: Shazam.Match? = null,
    /** Откуда звук: название станции / записи / трека. */
    val sourceName: String = "",
    val isRadio: Boolean = false,
    val at: String = "",
    /** Узнанная песня совпала с названием, которое передаёт станция. */
    val sameAsMeta: Boolean = false,
    /** Сколько секунд звука взяли. */
    val seconds: Int = 0,
) {
    val busy get() = state == RecognizeState.LISTENING
    val visible get() = state != RecognizeState.IDLE
}

/**
 * «Что это за песня?» (как на ПК, recognize_controller.py) — **только по кнопке**.
 * Берём последние ~12 с того, что играет (копия звука до обработки, [AudioTap]; микрофон не используется),
 * считаем отпечаток и спрашиваем сервис. Не узнали — слушаем ещё и пробуем снова (до трёх попыток, ~25 с:
 * мог говорить ведущий). На радио узнанная песня становится текущей (история, ☆, «Включить на YouTube»), а текст
 * идёт синхронно — известно, на какой секунде песни мы сейчас.
 */
class Recognizer(
    private val ctx: Context,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    private val country: () -> String,
) {
    private val _ui = MutableStateFlow(RecognizeUi())
    val ui: StateFlow<RecognizeUi> = _ui.asStateFlow()
    private var job: Job? = null
    private var sourceKey = ""

    /** Подменяется в тестах. */
    @Volatile var engine: (FloatArray) -> Shazam.Match? = { samples ->
        Shazam.recognize(http, samples, country = country().ifBlank { "US" }.uppercase(), cancelled = { job?.isActive != true })
    }
    /** Подменяется в тестах: ожидание между попытками и звуком. */
    @Volatile var retryGapMs = RETRY_GAP_MS
    @Volatile var pollMs = 500L

    fun bind() {
        // сменилась станция / трек — распознавание того, что было, больше не нужно
        scope.launch {
            PlaybackState.now.map { keyOf(it) }.distinctUntilChanged().collect { k ->
                if (k != sourceKey && _ui.value.state != RecognizeState.IDLE) {
                    if (_ui.value.busy || _ui.value.state != RecognizeState.FOUND) cancel()
                }
            }
        }
    }

    private fun keyOf(n: NowPlaying): String = when {
        n.track != null -> "yt:" + n.track.videoId
        n.recording != null -> "rec:" + n.recording.id
        n.station != null -> "st:" + n.station.uuid
        else -> ""
    }

    private fun nameOf(n: NowPlaying): String = n.station?.name ?: n.recording?.station ?: n.track?.let { listOf(it.artist, it.title).filter { s -> s.isNotBlank() }.joinToString(" — ") }.orEmpty()

    /** Кнопка «Что это за песня?». */
    fun start() {
        if (_ui.value.busy) return
        val n = PlaybackState.now.value
        if (!n.active) {
            _ui.value = RecognizeUi(RecognizeState.ERROR, error = ctx.getString(R.string.rec_nothing_playing))
            return
        }
        job?.cancel()
        sourceKey = keyOf(n)
        val base = RecognizeUi(RecognizeState.LISTENING, attempt = 1, sourceName = nameOf(n), isRadio = n.track == null && n.recording == null)
        _ui.value = base
        job = scope.launch {
            for (attempt in 1..ATTEMPTS) {
                _ui.value = base.copy(attempt = attempt)
                val clip = waitForAudio() ?: run {
                    _ui.value = base.copy(state = RecognizeState.ERROR, error = ctx.getString(R.string.rec_need_playing))
                    return@launch
                }
                val (samples, capturedAt) = clip
                val res = runCatching { withContext(Dispatchers.Default) { engine(samples) } }
                if (!isActive) return@launch
                res.exceptionOrNull()?.let { e ->
                    if (e is InterruptedException || e is kotlinx.coroutines.CancellationException) return@launch
                    _ui.value = base.copy(state = RecognizeState.ERROR, error = errorText(e))
                    return@launch
                }
                val m = res.getOrNull()
                if (m != null && m.title.isNotBlank()) {
                    found(base, m, samples.size.toDouble() / Shazam.SR, capturedAt)
                    return@launch
                }
                if (attempt < ATTEMPTS) {
                    _ui.value = base.copy(attempt = attempt + 1)
                    delay(retryGapMs)
                }
            }
            _ui.value = base.copy(state = RecognizeState.NOTFOUND)
        }
    }

    /**
     * Звук для попытки: последние ~12 с. Только что включили — ждём, пока наберётся (до ~12 с).
     * Не играет и почти пусто — null. → (отсчёты 16 кГц, момент конца фрагмента).
     */
    private suspend fun waitForAudio(): Pair<FloatArray, Long>? {
        val start = System.currentTimeMillis()
        while (true) {
            val have = AudioTap.seconds()
            val waited = System.currentTimeMillis() - start
            val wantsPlay = PlaybackState.now.value.playWhenReady
            val enough = have >= CLIP_SECONDS - 0.5 || (have >= MIN_SECONDS && (!wantsPlay || waited > WAIT_MS))
            if (enough) {
                val at = System.currentTimeMillis()
                val x = withContext(Dispatchers.Default) { AudioTap.snapshot(CLIP_SECONDS) } ?: return null
                return x to at
            }
            if (!wantsPlay || waited > WAIT_MS) return null
            delay(pollMs)
        }
    }

    private fun errorText(e: Throwable): String = when ((e as? Shazam.RecognizeException)?.kind) {
        Shazam.RecognizeException.Kind.BUSY -> ctx.getString(R.string.rec_busy)
        Shazam.RecognizeException.Kind.HTTP -> ctx.getString(R.string.rec_http, e.message.orEmpty())
        Shazam.RecognizeException.Kind.BAD_RESPONSE -> ctx.getString(R.string.rec_bad_response)
        else -> ctx.getString(R.string.rec_offline)
    }

    private fun found(base: RecognizeUi, m: Shazam.Match, clipSec: Double, capturedAt: Long) {
        val n = PlaybackState.now.value
        // на какой секунде песни мы были в конце фрагмента
        val songPos = m.offset + clipSec
        var same = false
        if (n.station != null && n.track == null && keyOf(n) == sourceKey) {
            same = n.hasSong && (Metadata.songKey(n.artist, n.title) == Metadata.songKey(m.artist, m.title) || looseSame(n.artist, n.title, m.artist, m.title))
            val startedAt = capturedAt - (songPos * 1000).toLong()
            if (same) {
                PlaybackState.update { it.copy(songStartedAt = startedAt, songStartKnown = true, songTimeExact = true) }
            } else {
                val raw = listOf(m.artist, m.title).filter { it.isNotBlank() }.joinToString(" - ")
                PlaybackState.update {
                    it.copy(
                        artist = m.artist, title = m.title, raw = raw, songKey = Metadata.songKey(m.artist, m.title),
                        songStartedAt = startedAt, songStartKnown = true, songTimeExact = true,
                    )
                }
                com.radiofill.dl.Graph.library.addSong(m.artist, m.title, raw, n.station)
            }
        }
        _ui.value = base.copy(
            state = RecognizeState.FOUND, match = m, sameAsMeta = same, seconds = clipSec.toInt(),
            at = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()),
        )
    }

    fun stop() = cancel()

    /** Закрыть карточку. */
    fun dismiss() {
        if (_ui.value.busy) return
        _ui.value = RecognizeUi()
    }

    private fun cancel() {
        job?.cancel()
        job = null
        _ui.value = RecognizeUi()
    }

    companion object {
        const val ATTEMPTS = 3
        const val RETRY_GAP_MS = 6000L
        const val CLIP_SECONDS = 12.0
        const val MIN_SECONDS = 5.0
        const val WAIT_MS = 13_000L

        private fun norm(s: String): String =
            Regex("""[^\p{L}\p{N}]+""").replace(Regex("""\(.*?\)|\[.*?]""").replace(s.lowercase(), " "), " ").trim()

        /** «Never Gonna Give You Up (2022 Remaster)» = «Never Gonna Give You Up»; исполнитель — хотя бы частично. */
        fun looseSame(a1: String, t1: String, a2: String, t2: String): Boolean {
            val n1 = norm(t1); val n2 = norm(t2)
            if (n1.isEmpty() || n2.isEmpty() || !(n1 == n2 || n1.startsWith(n2) || n2.startsWith(n1))) return false
            val x1 = norm(a1); val x2 = norm(a2)
            return x1.isEmpty() || x2.isEmpty() || x1 in x2 || x2 in x1 || x1.split(' ').toSet().intersect(x2.split(' ').toSet()).isNotEmpty()
        }
    }
}
