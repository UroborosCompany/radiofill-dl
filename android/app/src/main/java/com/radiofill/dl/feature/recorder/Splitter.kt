package com.radiofill.dl.feature.recorder

import java.io.File
import java.io.OutputStream

/** Название из эфира: артист, песня, исходная строка. null вместо Meta — «не песня» (реклама, новости). */
data class Meta(val artist: String, val title: String, val raw: String)

/** Часть записи (песня или весь эфир). */
class Part(
    val n: Int,
    val file: File,
    val fmt: String,
    val bps: Int,
    val streamPos: Long,
    /** Время начала (мс, по часам — с учётом позиции в потоке). */
    val startedAt: Long,
    val startComplete: Boolean,
    val meta: Meta?,
) {
    var endComplete = false
    var gap = false
    var bytes = 0L
    var out: OutputStream? = null

    val isSong get() = meta != null
    val artist get() = meta?.artist.orEmpty()
    val title get() = meta?.title.orEmpty()
    val durationSec: Double get() = bytes.toDouble() / maxOf(1, bps)
    val complete get() = startComplete && endComplete && !gap
}

interface PartSink {
    fun openPart(meta: Meta?, startComplete: Boolean, streamPos: Long): Part
    fun closePart(part: Part)
}

/** Отметка «Весь эфир»: что звучало с секунды [t]. Пустое название — реклама / не песня. */
data class TimelineEntry(val t: Double, val artist: String, val title: String)

/**
 * Режет поток на части (порт Splitter из app/recorder/session.py ПК-версии): принимает байты и смены названия,
 * режет по границе кадра со сдвигом точки разреза. Отрицательный сдвиг (резать раньше) работает за счёт
 * задержки записи на диск.
 */
class Splitter(val fmt: String, bps: Int, offsetSec: Double, val perSong: Boolean, private val sink: PartSink) {
    val bps = maxOf(1000, bps)
    private val offset: Long = (offsetSec * this.bps).toLong()
    private val delay: Long = if (perSong) maxOf(0L, -offset) + SYNC_MARGIN else 0L

    /** Сколько байт принято с начала сеанса. */
    var pos = 0L
        private set
    private var buf = ByteArray(64 * 1024)
    private var bufSize = 0
    private var bufStart = 0L
    private val cuts = ArrayDeque<Triple<Long, Meta?, Boolean>>()
    var cur: Part? = null
        private set
    private var hadTitle = false
    private var lastCut = 0L
    private var resync = true
    val timeline = mutableListOf<TimelineEntry>()
    var meta: Meta? = null
        private set

    // ---- вход ----
    fun feed(data: ByteArray, len: Int = data.size) {
        if (len <= 0) return
        ensure(bufSize + len)
        System.arraycopy(data, 0, buf, bufSize, len)
        bufSize += len
        pos += len
        flush(final = false)
    }

    fun title(m: Meta?) {
        val isChange = hadTitle
        hadTitle = true
        meta = m
        val cut = maxOf(pos + offset, bufStart, lastCut)
        lastCut = cut
        if (perSong) {
            cuts.addLast(Triple(cut, m, isChange))
            flush(final = false)
        } else {
            val t = Math.round(maxOf(0L, pos + offset).toDouble() / bps * 10) / 10.0
            if (m != null) {
                if (timeline.isNotEmpty() && timeline.last().t == t) timeline.removeAt(timeline.lastIndex)
                timeline += TimelineEntry(t, m.artist, m.title)
            } else if (timeline.isNotEmpty() && timeline.last().title.isNotEmpty()) {
                timeline += TimelineEntry(t, "", "")      // реклама / не песня
            }
        }
    }

    /** Обрыв связи: дописать накопленное, следующий кусок начать с границы кадра. */
    fun gap() {
        flush(final = true, keepFutureCuts = true)
        cur?.gap = true
        resync = true
    }

    fun finish(): Part? {
        flush(final = true)
        val part = cur
        if (part != null) {
            part.endComplete = false
            sink.closePart(part)
        }
        cur = null
        return part
    }

    // ---- запись ----
    private fun ensure(n: Int) {
        if (n > buf.size) buf = buf.copyOf(maxOf(n, buf.size * 2))
    }

    private fun write(from: Int, len0: Int) {
        var start = from
        var len = len0
        if (len <= 0) return
        val c = cur ?: sink.openPart(null, false, bufStart).also { cur = it }
        if (resync && (fmt == "mp3" || fmt == "aac")) {
            val i = Frames.findSync(buf, start, fmt, limit = len, size = start + len)
            if (i < 0) return
            len -= i - start
            start = i
            resync = false
        }
        c.out?.write(buf, start, len)
        c.bytes += len
    }

    private fun drop(n: Int) {
        if (n <= 0) return
        System.arraycopy(buf, n, buf, 0, bufSize - n)
        bufSize -= n
        bufStart += n
    }

    private fun flush(final: Boolean, keepFutureCuts: Boolean = false) {
        val limit = if (final) pos else pos - delay
        while (true) {
            val first = cuts.firstOrNull()
            if (first != null && first.first <= limit) {
                val (cp, m, isChange) = first
                val idx = maxOf(0L, cp - bufStart).toInt().coerceAtMost(bufSize)
                var sync = Frames.findSync(buf, idx, fmt, limit = SYNC_MARGIN, size = bufSize)
                if (sync < 0) {
                    if (!final && bufSize - idx < SYNC_MARGIN) break      // ждём ещё данных, чтобы найти кадр
                    sync = idx
                }
                write(0, sync)
                drop(sync)
                cuts.removeFirst()
                cur?.let { it.endComplete = isChange; sink.closePart(it) }
                cur = sink.openPart(m, isChange, bufStart)
                resync = (fmt == "mp3" || fmt == "aac") && (bufSize == 0 || buf[0] != 0xFF.toByte())
                continue
            }
            val n = maxOf(0L, limit - bufStart).coerceAtMost(bufSize.toLong()).toInt()
            if (n > 0) {
                write(0, n)
                drop(n)
            }
            if (final && !keepFutureCuts) cuts.clear()
            break
        }
    }

    companion object {
        const val SYNC_MARGIN = 8192
    }
}
