package com.radiofill.dl.core.player

import com.radiofill.dl.core.data.Station
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/** Что сейчас играет — общий источник правды для интерфейса, уведомления и виджетов (один процесс). */
data class NowPlaying(
    val station: Station? = null,
    val artist: String = "",
    val title: String = "",
    val raw: String = "",
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val isBuffering: Boolean = false,
    val error: String? = null,
    val reconnectAttempt: Int = 0,
    val songKey: String = "",
    /** Трек YouTube (если играет он, а не радио). */
    val track: com.radiofill.dl.feature.youtube.Track? = null,
    /** Радио: когда сменилось название (System.currentTimeMillis) — от этого момента считается время в тексте песни. */
    val songStartedAt: Long = 0L,
    /** Радио: начало песни известно (название сменилось, пока мы слушали, а не при подключении посреди песни). */
    val songStartKnown: Boolean = false,
    /** Радио: время в песне известно точно — песню узнали по звуку («Что это за песня?»). */
    val songTimeExact: Boolean = false,
    /** Трек включён из эфира («Включить на YouTube»): станция, на которую можно вернуться. */
    val returnStation: Station? = null,
    /** Очередь доиграла до конца (STATE_ENDED). */
    val ended: Boolean = false,
    /** Запись эфира из «Записей» (локальный файл с перемоткой). */
    val recording: RecMedia.Ref? = null,
) {
    val hasSong get() = title.isNotBlank()
    val active get() = station != null || track != null || recording != null
    val isYt get() = track != null
}

/** Очередь YouTube: треки, текущий, перемешивание и повтор (Player.REPEAT_MODE_*). */
data class QueueState(
    val items: List<com.radiofill.dl.feature.youtube.Track> = emptyList(),
    val index: Int = -1,
    val shuffle: Boolean = false,
    val repeat: Int = 0,
    val loadingMore: Boolean = false,
) {
    val current get() = items.getOrNull(index)
}

object PlaybackState {
    private val _now = MutableStateFlow(NowPlaying())
    val now: StateFlow<NowPlaying> = _now.asStateFlow()

    fun update(block: (NowPlaying) -> NowPlaying) = _now.update(block)

    private val _queue = MutableStateFlow(QueueState())
    val queue: StateFlow<QueueState> = _queue.asStateFlow()
    fun updateQueue(block: (QueueState) -> QueueState) = _queue.update(block)

    /** Станции, запущенные из интерфейса: служба находит станцию по mediaId. */
    private val stations = ConcurrentHashMap<String, Station>()
    fun remember(st: Station) { stations[st.uuid] = st }
    fun station(uuid: String?): Station? = uuid?.let { stations[it] }
}

/** Громкость приложения (точная, 0–100 %), независимая от системной. */
object AppVolume {
    val volume = MutableStateFlow(50.0)
    val muted = MutableStateFlow(false)
    val curve = MutableStateFlow("natural")
    val fadeEnabled = MutableStateFlow(true)
    /** Будильник: нарастание громкости (0,08 → 1) поверх громкости приложения. */
    val alarmFactor = MutableStateFlow(1f)

    const val STEP = 1.0
    const val FINE_STEP = 0.5

    fun round(v: Double): Double = (Math.round(v.coerceIn(0.0, 100.0) / FINE_STEP) * FINE_STEP)

    /** Громкость интерфейса → множитель амплитуды для ExoPlayer. «Естественная» — кубическая, как у mpv на ПК. */
    fun gain(ui: Double, curve: String): Float {
        val x = (ui / 100.0).coerceIn(0.0, 1.0)
        return (if (curve == "linear") x else x * x * x).toFloat()
    }

    fun label(v: Double): String {
        val r = round(v)
        return if (r % 1.0 == 0.0) "${r.toInt()} %" else String.format(java.util.Locale.getDefault(), "%.1f %%", r)
    }
}
