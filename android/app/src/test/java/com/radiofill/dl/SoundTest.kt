package com.radiofill.dl

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.radiofill.dl.core.audio.Eq
import com.radiofill.dl.core.audio.EqController
import com.radiofill.dl.core.audio.FilterState
import com.radiofill.dl.core.audio.SoundProcessor
import com.radiofill.dl.core.data.AppDatabase
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.data.StationPrefRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Этап A2: математика EQ (значения сверены с ПК-версией), обработка звука, пресеты, автопресеты, миграция БД. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SoundTest {

    // ------------------------------------------------------------------ Eq: то же, что eq.py на ПК

    @Test fun snapLikePython() {
        assertEquals(0.0, Eq.snap(0.25), 0.0)      // банковское округление, как round() в Python
        assertEquals(1.0, Eq.snap(0.75), 0.0)
        assertEquals(0.0, Eq.snap(-0.25), 0.0)
        assertEquals(12.0, Eq.snap(13.0), 0.0)
        assertEquals(3.5, Eq.snap(3.3), 0.0)
    }

    @Test fun autoPreampMatchesDesktop() {
        val expected = mapOf(
            "Flat" to 0.0, "Bass Boost" to -7.5, "Bass Reduce" to 0.0, "Treble Boost" to -8.0, "Treble Reduce" to 0.0,
            "Rock" to -6.5, "Pop" to -5.5, "Jazz" to -3.5, "Classical" to -5.0, "Electronic" to -7.5, "Hip-Hop" to -7.5,
            "Acoustic" to -4.0, "Vocal" to -5.5, "Loudness" to -6.0, "Late Night" to -3.0, "Small Speakers" to -4.5, "Headphones" to -4.5,
        )
        assertEquals(expected.keys.toList(), Eq.BUILTIN.keys.toList())
        expected.forEach { (name, v) -> assertEquals(name, v, Eq.autoPreamp(Eq.BUILTIN.getValue(name)), 1e-9) }
    }

    @Test fun responseMatchesDesktop() {
        val r = Eq.responseDb(Eq.BUILTIN.getValue("Bass Boost"), doubleArrayOf(31.0, 100.0, 1000.0, 10000.0), preamp = -2.0)
        val desktop = doubleArrayOf(5.090052, 3.097698, -1.884658, -1.999209)
        desktop.forEachIndexed { i, v -> assertEquals(v, r[i], 1e-5) }
    }

    @Test fun effectivePreampAndWidth() {
        val s = FilterState(gains = Eq.BUILTIN.getValue("Rock"), preamp = -1.0, stationOffset = 2.0)
        assertEquals(2.0 - 1.0 - 6.5, s.effectivePreampDb(), 1e-9)
        assertEquals(2.0, s.copy(bypass = true).effectivePreampDb(), 1e-9)     // A/B: только поправка станции
        assertEquals(Eq.FLAT, s.copy(eqEnabled = false).effectiveGains())
        assertEquals(1.75, FilterState(width = 0.5).slev(), 1e-9)
    }

    @Test fun exportImportRoundTrip() {
        val json = Eq.exportPresets(listOf(Eq.Preset("A", listOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 0.5), -1.5)))
        val o = JSONObject(json)
        assertEquals("radiofill-eq-presets", o.getString("format"))
        assertEquals(1, o.getInt("version"))
        assertEquals(10, o.getJSONArray("bands").length())
        val back = Eq.importPresets(json)
        assertEquals(1, back.size)
        assertEquals("A", back[0].name)
        assertEquals(0.5, back[0].gains[9], 0.0)
        assertEquals(-1.5, back[0].preamp, 0.0)
        // файл с ПК: числа с плавающей точкой, одиночный пресет
        val desktop = """{"name":"Desk","gains":[1.0,2.0,3.0,4.0,5.0,6.0,7.0,8.0,9.0,0.5],"preamp":-1.5}"""
        assertEquals("Desk", Eq.importPresets(desktop).single().name)
        try { Eq.importPresets("""{"hello":1}"""); fail() } catch (e: Eq.ImportError) { }
        try { Eq.importPresets("""[{"name":"x","gains":[1,2,3]}]"""); fail() } catch (e: Eq.ImportError) { assertEquals(Eq.ImportError.Kind.NO_VALID, e.kind) }
    }

    // ------------------------------------------------------------------ SoundProcessor на синусе

    private fun sine(freq: Double, frames: Int, sr: Int = 48000, amp: Double = 0.25): ByteBuffer {
        val b = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val v = (sin(2 * PI * freq * i / sr) * amp * 32767).toInt().toShort()
            b.putShort(v); b.putShort(v)
        }
        b.flip(); return b
    }

    /** Прогнать сигнал через обработку и вернуть левый/правый каналы последних [tail] кадров. */
    private fun run(p: SoundProcessor, input: ByteBuffer, tail: Int = 9600): Pair<DoubleArray, DoubleArray> {
        val l = ArrayList<Double>(); val r = ArrayList<Double>()
        val chunk = 4096
        while (input.hasRemaining()) {
            val n = minOf(chunk, input.remaining())
            val part = input.slice().order(ByteOrder.nativeOrder()); part.limit(n)
            input.position(input.position() + n)
            p.queueInput(part)
            val out = p.output.order(ByteOrder.nativeOrder())
            while (out.remaining() >= 4) { l += out.getShort() / 32768.0; r += out.getShort() / 32768.0 }
        }
        return l.takeLast(tail).toDoubleArray() to r.takeLast(tail).toDoubleArray()
    }

    private fun processor(state: () -> FilterState): SoundProcessor {
        val p = SoundProcessor(state)
        p.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        p.flush(AudioProcessor.StreamMetadata.DEFAULT)
        return p
    }

    @Test fun neutralIsTransparent() {
        val src = sine(1000.0, 48000)
        val ref = sine(1000.0, 48000)
        val (l, _) = run(processor { FilterState() }, src, tail = 48000)
        var maxErr = 0.0
        for (i in l.indices) { val x = ref.getShort(i * 4) / 32768.0; maxErr = maxOf(maxErr, abs(x - l[i])) }
        assertTrue("err=$maxErr", maxErr <= 1.0 / 32768 + 1e-12)
    }

    @Test fun bandBoostsItsFrequencyOnly() {
        val gains = Eq.FLAT.toMutableList().also { it[5] = 6.0 }           // +6 дБ на 1 кГц
        val st = FilterState(gains = gains, autoPreamp = false)
        val boosted = SoundProcessor.rmsDb(run(processor { st }, sine(1000.0, 48000)).first)
        val ref = SoundProcessor.rmsDb(run(processor { FilterState() }, sine(1000.0, 48000)).first)
        assertEquals(6.0, boosted - ref, 0.3)
        val far = SoundProcessor.rmsDb(run(processor { st }, sine(62.0, 48000)).first)
        val farRef = SoundProcessor.rmsDb(run(processor { FilterState() }, sine(62.0, 48000)).first)
        assertEquals(0.0, far - farRef, 0.3)
    }

    @Test fun preampOffsetBalanceMono() {
        val ref = SoundProcessor.rmsDb(run(processor { FilterState() }, sine(440.0, 48000)).first)
        val off = SoundProcessor.rmsDb(run(processor { FilterState(stationOffset = -6.0) }, sine(440.0, 48000)).first)
        assertEquals(-6.0, off - ref, 0.1)
        val (l, r) = run(processor { FilterState(balance = 1.0) }, sine(440.0, 48000))
        assertTrue(SoundProcessor.rmsDb(l) < -80)
        assertEquals(ref, SoundProcessor.rmsDb(r), 0.1)
        // моно: одинаковые каналы
        val (ml, mr) = run(processor { FilterState(mono = true) }, sine(440.0, 48000))
        for (i in ml.indices) assertEquals(ml[i], mr[i], 1e-9)
    }

    @Test fun liveChangeIsSmoothAndApplied() {
        var st = FilterState()
        val p = processor { st }
        val first = run(p, sine(1000.0, 24000), tail = 24000).first
        st = FilterState(stationOffset = -12.0)
        val (l, _) = run(p, sine(1000.0, 24000, amp = 0.25).also { it.position(0) }, tail = 24000)
        // нет скачков: соседние сэмплы отличаются не больше, чем у самого синуса (+запас)
        var maxJump = 0.0
        for (i in 1 until l.size) maxJump = maxOf(maxJump, abs(l[i] - l[i - 1]))
        assertTrue("jump=$maxJump", maxJump < 0.05)
        assertEquals(-12.0, SoundProcessor.rmsDb(l.takeLast(9600).toDoubleArray()) - SoundProcessor.rmsDb(first.takeLast(9600).toDoubleArray()), 0.2)
    }

    @Test fun limiterPreventsClipping() {
        val gains = List(10) { 12.0 }
        val (l, _) = run(processor { FilterState(gains = gains, autoPreamp = false, preamp = 12.0) }, sine(1000.0, 48000, amp = 0.9))
        assertTrue(l.maxOf { abs(it) } <= 0.97)
    }

    @Test fun normalizerRaisesQuietSignal() {
        val quiet = SoundProcessor.rmsDb(run(processor { FilterState() }, sine(440.0, 96000, amp = 0.02)).first)
        val dyn = SoundProcessor.rmsDb(run(processor { FilterState(normalizer = "dynaudnorm") }, sine(440.0, 96000, amp = 0.02)).first)
        val loud = SoundProcessor.rmsDb(run(processor { FilterState(normalizer = "loudnorm") }, sine(440.0, 96000, amp = 0.02)).first)
        assertTrue("dyn $dyn vs $quiet", dyn > quiet + 6)
        assertTrue("loud $loud vs $quiet", loud > quiet + 6)
    }

    // ------------------------------------------------------------------ контроллер: пресеты и автопресеты

    private fun controller(): Pair<EqController, AppDatabase> {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        return EqController(db, Settings(db.settings(), scope), scope) to db
    }

    private fun idle() { repeat(5) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) } }

    @Test fun presetsCrud() {
        val (eq, db) = controller()
        eq.applyPreset("Rock")
        assertEquals(Eq.BUILTIN.getValue("Rock").map { it.toDouble() }, eq.ui.value.gains)
        assertEquals(EqController.NameError.BUILTIN, eq.nameError("rock"))
        assertEquals(EqController.NameError.EMPTY, eq.nameError("  "))
        eq.setGain(0, 3.0)
        assertTrue(eq.ui.value.modified)
        var err: EqController.NameError? = EqController.NameError.EMPTY
        eq.savePresetAs("Мой") { err = it }
        idle()
        assertNull(err)
        assertEquals("user:Мой", eq.ui.value.presetId)
        assertEquals(listOf("Мой"), eq.ui.value.userPresets.map { it.name })
        assertEquals(EqController.NameError.EXISTS, eq.nameError("мой"))
        eq.duplicatePreset("user:Мой", "копия"); idle()
        assertEquals(listOf("Мой", "Мой (копия)"), eq.ui.value.userPresets.map { it.name })
        eq.renamePreset("Мой", "Новый") { }; idle()
        assertTrue(eq.ui.value.userPresets.any { it.name == "Новый" })
        eq.deletePreset("Новый"); idle()
        assertEquals(listOf("Мой (копия)"), runBlocking { db.eq().list() }.map { it.name })
        // экспорт → импорт
        val json = eq.exportJson()!!
        val n = runBlocking { eq.importJson(json.replace("Мой (копия)", "Flat"), "импорт") }
        assertEquals(1, n)
        assertTrue(eq.ui.value.userPresets.any { it.name == "Flat (импорт)" })
    }

    @Test fun stationAutoPresetAndOffset() {
        val (eq, db) = controller()
        eq.applyPreset("Jazz")
        val st = Station(uuid = "u1", name = "Jazz FM", url = "http://x")
        runBlocking { db.stations().putPref(StationPrefRow("u1", -3.0, "Rock")) }
        runBlocking { eq.onStation(st) }
        assertEquals("Rock", eq.ui.value.presetId)
        assertEquals("Rock", eq.ui.value.autoFrom)
        assertEquals(-3.0, eq.ui.value.stationOffset, 0.0)
        assertEquals(-3.0 - 6.5, eq.ui.value.filterState().effectivePreampDb(), 1e-9)
        // ушли со станции — вернулись ручные настройки
        runBlocking { eq.onStation(null) }
        assertEquals("Jazz", eq.ui.value.presetId)
        assertEquals(0.0, eq.ui.value.stationOffset, 0.0)
        // пресет для радио включается на станциях без своего
        eq.setRadioPreset("Vocal")
        runBlocking { eq.onStation(Station(uuid = "u2", name = "Talk", url = "http://y")) }
        assertEquals("Vocal", eq.ui.value.presetId)
        // ручное движение ползунка отменяет автопресет
        eq.setGain(3, 7.0)
        assertNull(eq.ui.value.autoFrom)
        // поправка 0 и без пресета — строка удаляется
        eq.setStationOffset(2.0); idle()
        assertEquals(2.0, runBlocking { db.stations().pref("u2") }!!.volumeOffset, 0.0)
        eq.setStationOffset(0.0); idle()
        assertNull(runBlocking { db.stations().pref("u2") })
    }

    @Test fun settingsPersist() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val eq = EqController(db, Settings(db.settings(), scope), scope)
        eq.applyPreset("Pop"); eq.setBalance(-0.33); eq.setMono(true); eq.setNormalizer("loudnorm")
        Thread.sleep(900); idle()
        val again = EqController(db, Settings(db.settings(), scope), scope)
        assertEquals("Pop", again.ui.value.presetId)
        assertEquals(-0.35, again.ui.value.balance, 1e-9)
        assertTrue(again.ui.value.mono)
        assertEquals("loudnorm", again.ui.value.normalizer)
        assertFalse(again.ui.value.bypass)
    }

    // ------------------------------------------------------------------ миграция 1 → 2

    @Test fun migrationFrom1KeepsData() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val name = "mig-test.db"
        ctx.deleteDatabase(name)
        val schema = JSONObject(File("schemas/com.radiofill.dl.core.data.AppDatabase/1.json").readText()).getJSONObject("database")
        val file = ctx.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { d ->
            val ents = schema.getJSONArray("entities")
            for (i in 0 until ents.length()) {
                val e = ents.getJSONObject(i)
                d.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", e.getString("tableName")))
                e.optJSONArray("indices")?.let { ix -> for (k in 0 until ix.length()) d.execSQL(ix.getJSONObject(k).getString("createSql").replace("\${TABLE_NAME}", e.getString("tableName"))) }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) d.execSQL(setup.getString(i))
            d.execSQL("INSERT INTO station_prefs(uuid, volume_offset, eq_preset) VALUES('s1', -2.5, 'Rock')")
            d.version = 1
        }
        val db = Room.databaseBuilder(ctx, AppDatabase::class.java, name).allowMainThreadQueries().build()
        runBlocking {
            assertEquals("Rock", db.stations().pref("s1")!!.eqPreset)
            db.eq().save("X", "[0,0,0,0,0,0,0,0,0,1]", 0.0)
            assertEquals(1, db.eq().list().size)
        }
        db.close()
    }
}
