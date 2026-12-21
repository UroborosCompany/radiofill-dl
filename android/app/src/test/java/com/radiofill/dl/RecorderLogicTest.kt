package com.radiofill.dl

import com.radiofill.dl.core.sched.Timing
import com.radiofill.dl.feature.recorder.Converter
import com.radiofill.dl.feature.recorder.Frames
import com.radiofill.dl.feature.recorder.Id3
import com.radiofill.dl.feature.recorder.Meta
import com.radiofill.dl.feature.recorder.Part
import com.radiofill.dl.feature.recorder.PartSink
import com.radiofill.dl.feature.recorder.RecNames
import com.radiofill.dl.feature.recorder.Recorder
import com.radiofill.dl.feature.recorder.Splitter
import com.radiofill.dl.feature.recorder.TimelineEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime

/** Запись (ТЗ §5.1) и расписание — чистая логика без Android. */
class RecorderLogicTest {
    // MPEG-1 Layer III, 128 кбит/с, 44,1 кГц: кадр 417 байт
    private val header = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
    private fun frames(n: Int): ByteArray {
        val f = ByteArray(417); System.arraycopy(header, 0, f, 0, 4)
        return ByteArray(417 * n).also { out -> repeat(n) { System.arraycopy(f, 0, out, it * 417, 417) } }
    }

    @Test fun mp3FrameAndBitrate() {
        val f = Frames.mp3Frame(frames(1), 0)!!
        assertEquals(417, f.length); assertEquals(44100, f.rate); assertEquals(1152, f.samples)
        assertEquals(16000, Frames.estimateBps(frames(50), "mp3").toDouble().let { Math.round(it / 100) * 100 }.toInt())
        // мусор перед первым кадром пропускается
        val junk = byteArrayOf(1, 2, 0xFF.toByte(), 3) + frames(3)
        assertEquals(4, Frames.findSync(junk, 0, "mp3"))
    }

    @Test fun adtsFrame() {
        // ADTS: 44,1 кГц (индекс 4), длина 200
        val len = 200
        val h = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), (0x40 or (4 shl 2)).toByte(), ((len shr 11) and 3).toByte(), ((len shr 3) and 0xFF).toByte(), ((len and 7) shl 5).toByte(), 0xFC.toByte())
        val f = Frames.adtsFrame(h, 0)!!
        assertEquals(200, f.length); assertEquals(44100, f.rate)
    }

    @Test fun sniffFormat() {
        assertEquals("ogg", Frames.sniffFormat(null, "OggS....".toByteArray()))
        assertEquals("aac", Frames.sniffFormat("audio/aacp", ByteArray(16)))
        assertEquals("mp3", Frames.sniffFormat("audio/mpeg", ByteArray(16)))
        assertEquals("mp3", Frames.sniffFormat(null, Id3.build(mapOf("title" to "x")) + frames(5)))
    }

    private class Sink(val dir: File) : PartSink {
        val closed = mutableListOf<Part>()
        val data = HashMap<Int, ByteArrayOutputStream>()
        var n = 0
        override fun openPart(meta: Meta?, startComplete: Boolean, streamPos: Long): Part {
            n++
            return Part(n, File(dir, "$n.mp3"), "mp3", 16000, streamPos, 0L, startComplete, meta).also { p ->
                p.out = ByteArrayOutputStream().also { data[n] = it }
            }
        }
        override fun closePart(part: Part) { closed += part }
    }

    @Test fun splitterCutsBySongsOnFrameBoundary() {
        val sink = Sink(File(System.getProperty("java.io.tmpdir")))
        val sp = Splitter("mp3", 16000, 0.0, perSong = true, sink = sink)
        sp.feed(frames(100))
        sp.title(Meta("A", "Song A", "A - Song A"))
        sp.feed(frames(100))
        sp.title(Meta("B", "Song B", "B - Song B"))
        sp.feed(frames(100))
        sp.finish()
        assertEquals(3, sink.closed.size)
        val (pre, a, b) = sink.closed
        assertNull(pre.meta)
        assertEquals("Song A", a.title); assertFalse("подключились посреди песни", a.startComplete); assertTrue(a.endComplete)
        assertEquals("Song B", b.title); assertTrue(b.startComplete); assertFalse("запись остановлена посреди песни", b.endComplete)
        assertEquals(41700L, a.bytes); assertEquals(41700L, b.bytes)
        assertFalse(a.complete); assertFalse(b.complete)
        // песня начинается с заголовка кадра
        val bytes = sink.data[b.n]!!.toByteArray()
        assertEquals(0xFF.toByte(), bytes[0]); assertEquals(0xFB.toByte(), bytes[1])
    }

    @Test fun splitterOffsetShiftsCut() {
        val sink = Sink(File(System.getProperty("java.io.tmpdir")))
        // −1 с: резать на 16000 байт раньше (≈ 38 кадров)
        val sp = Splitter("mp3", 16000, -1.0, perSong = true, sink = sink)
        sp.feed(frames(100)); sp.title(Meta("A", "a", "A - a"))
        sp.feed(frames(100)); sp.title(Meta("B", "b", "B - b"))
        sp.feed(frames(100)); sp.finish()
        val a = sink.closed[1]
        assertEquals(0L, a.bytes % 417)
        assertTrue("начало сдвинуто раньше: ${a.streamPos}", a.streamPos in (41700L - 16000 - 417)..(41700L - 16000 + 417))
    }

    @Test fun splitterFullModeTimeline() {
        val sink = Sink(File(System.getProperty("java.io.tmpdir")))
        val sp = Splitter("mp3", 16000, 0.0, perSong = false, sink = sink)
        sp.feed(frames(100)); sp.title(Meta("A", "a", "A - a"))
        sp.feed(frames(100)); sp.title(null)
        sp.feed(frames(100)); sp.finish()
        assertEquals(1, sink.closed.size)
        assertEquals(listOf(TimelineEntry(2.6, "A", "a"), TimelineEntry(5.2, "", "")), sp.timeline)
        // JSON таймлайна: туда и обратно
        assertEquals(sp.timeline, Recorder.parseTimeline(Recorder.timelineJson(sp.timeline)))
        assertEquals("1:02:03", Recorder.fmtDur(3723)); assertEquals("02:05", Recorder.fmtDur(125))
    }

    @Test fun id3RoundTrip() {
        val tags = Id3.songTags("Кино", "Группа крови", "Rock FM", 1_764_500_000_000, "http://x", true, "Записано с «%1\$s» %2\$s · RadioFill DL", " · неполная")
        val t = Id3.readText(Id3.build(tags, cover = ByteArray(100) { 1 }))
        assertEquals("Кино", t["TPE1"]); assertEquals("Группа крови", t["TIT2"]); assertEquals("Rock FM", t["TALB"]); assertEquals("Rock FM", t["TRSN"])
        assertNotNull(t["APIC"])
        assertTrue(tags.getValue("comment").startsWith("Записано с «Rock FM» "))
        assertTrue(tags.getValue("comment").endsWith(" · неполная"))
    }

    @Test fun fileNames() {
        assertEquals("AC DC - Back in Black", RecNames.sanitize("AC/DC - Back in Black?", "x"))
        assertEquals("_CON", RecNames.sanitize("CON", "x"))
        assertEquals("Без названия", RecNames.sanitize(" ...", "Без названия"))
        val v = RecNames.values("Rock FM", 0, "", "Song", "Неизвестный", "Без названия")
        assertEquals("Неизвестный - Song", RecNames.render("{artist} - {title}", v))
        assertEquals("Song", RecNames.render("{title} - ", v))
    }

    @Test fun converterArgs() {
        val a = Converter.args(File("/a/in.aac"), File("/a/out.mp3"), "mp3", mapOf("title" to "T", "artist" to "A"), File("/a/c.jpg"))
        assertTrue(a.containsAll(listOf("libmp3lame", "320k", "attached_pic", "title=T", "artist=A")))
        assertEquals("/a/out.mp3", a.last())
        val o = Converter.args(File("/a/in.aac"), File("/a/out.opus"), "opus", emptyMap(), File("/a/c.jpg"))
        assertTrue(o.containsAll(listOf("libopus", "160k"))); assertFalse("в Opus обложка не встраивается", "attached_pic" in o)
        assertTrue(Converter.args(File("i"), File("o.flac"), "flac", emptyMap(), null).containsAll(listOf("flac", "-compression_level", "5")))
    }

    // ---------- расписание и будильники ----------
    private val mon0700 = LocalDateTime.of(2026, 11, 30, 7, 0)   // понедельник

    @Test fun nextRingAndDue() {
        assertEquals(LocalDateTime.of(2026, 11, 30, 8, 0), Timing.nextRing(8 * 60, Timing.WEEKDAYS, null, true, mon0700))
        // в субботу будильник «по будням» — в понедельник
        val sat = LocalDateTime.of(2026, 12, 5, 9, 0)
        assertEquals(LocalDateTime.of(2026, 12, 7, 7, 0), Timing.nextRing(7 * 60, Timing.WEEKDAYS, null, true, sat))
        assertNull(Timing.nextRing(7 * 60, Timing.ALL_DAYS, null, false, sat))
        // однократный
        assertEquals(LocalDateTime.of(2026, 12, 1, 6, 30), Timing.nextRing(390, 0, "2026-12-01", true, mon0700))
        assertNull(Timing.nextRing(390, 0, "2026-11-29", true, mon0700))
        assertEquals("2026-11-30", Timing.defaultOnceDate(8 * 60, mon0700))
        assertEquals("2026-12-01", Timing.defaultOnceDate(6 * 60, mon0700))
        // пропущенный звонок звонит в течение 15 минут, но один раз
        val w = Timing.due(6 * 60 + 50, Timing.ALL_DAYS, null, true, null, mon0700)!!
        assertEquals("2026-11-30 06:50", Timing.runKey(w))
        assertNull(Timing.due(6 * 60 + 50, Timing.ALL_DAYS, null, true, "2026-11-30 06:50", mon0700))
        assertNull(Timing.due(6 * 60 + 30, Timing.ALL_DAYS, null, true, null, mon0700))
    }

    @Test fun recordingWindowsCrossMidnight() {
        // 23:00–01:00 по понедельникам; сейчас вторник 00:30 — окно понедельника идёт
        val tue0030 = LocalDateTime.of(2026, 12, 1, 0, 30)
        val occ = Timing.occurrence(23 * 60, 60, 1, null, true, null, tue0030)!!
        assertEquals("2026-11-30", occ.first); assertEquals(LocalDateTime.of(2026, 12, 1, 1, 0), occ.second)
        assertNull("уже запускалось", Timing.occurrence(23 * 60, 60, 1, null, true, "2026-11-30", tue0030))
        assertNull(Timing.occurrence(23 * 60, 60, 2, null, true, null, tue0030))
        assertEquals(LocalDateTime.of(2026, 11, 30, 20, 0), Timing.nextStart(20 * 60, 22 * 60, Timing.ALL_DAYS, null, true, null, mon0700))
        assertEquals(mon0700, Timing.nextStart(6 * 60, 8 * 60, Timing.ALL_DAYS, null, true, null, mon0700))
    }

    @Test fun alarmFadeAndUntil() {
        assertEquals(0.08, Timing.alarmFactor(0.0, 180.0), 1e-9)
        assertEquals(1.0, Timing.alarmFactor(200.0, 180.0), 1e-9)
        assertEquals(0.08 + 0.92 * 0.25, Timing.alarmFactor(90.0, 180.0), 1e-9)
        assertEquals(Triple(0L, 7L, 15L), Timing.until(LocalDateTime.of(2026, 11, 30, 14, 15), mon0700))
        assertEquals(Triple(1L, 0L, 0L), Timing.until(mon0700.plusDays(1), mon0700))
        assertEquals(Triple(0L, 1L, 0L), Timing.until(mon0700.plusMinutes(59).plusSeconds(30), mon0700))
        assertEquals(390, Timing.parseHhmm("6:30")); assertNull(Timing.parseHhmm("25:00")); assertEquals("06:30", Timing.hhmm(390))
    }
}
