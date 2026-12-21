package com.radiofill.dl.core.audio

import com.radiofill.dl.core.data.AppDatabase
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.data.StationPrefRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Всё, что показывает экран эквалайзера и вкладка «Звук». */
data class EqUi(
    val gains: List<Double> = Eq.FLAT,
    val preamp: Double = 0.0,
    val enabled: Boolean = true,
    val bypass: Boolean = false,
    val autoPreamp: Boolean = true,
    val presetId: String = "Flat",
    val userPresets: List<Eq.Preset> = emptyList(),
    // текущая станция
    val stationUuid: String? = null,
    val stationName: String = "",
    val stationOffset: Double = 0.0,
    val stationPreset: String = "",
    val autoFrom: String? = null,          // какой автопресет сейчас действует
    // вкладка «Звук»
    val balance: Double = 0.0,
    val mono: Boolean = false,
    val width: Double = 0.0,
    val normalizer: String = "off",
    val radioPreset: String = "",
) {
    val autoDb: Double get() = if (autoPreamp) Eq.autoPreamp(gains) else 0.0
    val isActive: Boolean get() = enabled && !bypass && (gains.any { it != 0.0 } || preamp != 0.0)
    val isUserPreset: Boolean get() = presetId.startsWith(EqController.USER_PREFIX)

    fun presetValues(id: String): Eq.Preset? = when {
        id in Eq.BUILTIN -> Eq.Preset(id, Eq.BUILTIN.getValue(id), 0.0)
        id.startsWith(EqController.USER_PREFIX) -> userPresets.firstOrNull { it.name == id.removePrefix(EqController.USER_PREFIX) }
        else -> null
    }

    /** Ползунки отличаются от выбранного пресета. */
    val modified: Boolean get() {
        val v = presetValues(presetId) ?: return true
        return Eq.cleanGains(v.gains) != gains || v.preamp != preamp
    }

    fun filterState(): FilterState = FilterState(
        gains = gains, preamp = preamp, eqEnabled = enabled, bypass = bypass, autoPreamp = autoPreamp,
        stationOffset = stationOffset, balance = balance, mono = mono, width = width, normalizer = normalizer,
    )
}

/**
 * Эквалайзер и звук (перенос `eq_controller.py` с ПК). Настройки хранятся под теми же ключами: `eq.state`, `audio.sound`;
 * свои пресеты — в таблице `eq_presets`, привязки к станциям и поправка громкости — в `station_prefs`.
 * Все изменения сразу уходят в [AudioFx] — аудиопоток применяет их на лету.
 */
class EqController(private val db: AppDatabase, private val settings: Settings, private val scope: CoroutineScope) {

    private val _ui = MutableStateFlow(EqUi())
    val ui: StateFlow<EqUi> = _ui.asStateFlow()

    val autoPresetCount: Flow<Int> get() = db.stations().autoPresetCount()

    /** Ручные настройки, которые временно заменил автопресет станции. */
    private var global: JSONObject? = null
    private var saveJob: Job? = null

    init {
        val saved = settings.raw(KEY_STATE) as? JSONObject ?: JSONObject()
        val snd = settings.raw(KEY_SOUND) as? JSONObject ?: JSONObject()
        val users = runBlocking { runCatching { loadUser() }.getOrDefault(emptyList()) }
        _ui.value = EqUi(
            gains = Eq.cleanGains(saved.optJSONArray("gains").toDoubles()),
            preamp = Eq.snap(saved.optDouble("preamp", 0.0), Eq.PREAMP_MIN, Eq.PREAMP_MAX),
            enabled = saved.optBoolean("enabled", true),
            autoPreamp = saved.optBoolean("autoPreamp", true),
            presetId = saved.optString("presetId", "Flat"),
            userPresets = users,
            balance = snd.optDouble("balance", 0.0).coerceIn(-1.0, 1.0),
            mono = snd.optBoolean("mono", false),
            width = snd.optDouble("width", 0.0).coerceIn(0.0, 1.0),
            normalizer = snd.optString("normalizer", "off").takeIf { it in Eq.NORMALIZERS } ?: "off",
            radioPreset = snd.optString("radioPreset", ""),
        )
        push()
    }

    private suspend fun loadUser(): List<Eq.Preset> = db.eq().list().map {
        Eq.Preset(it.name, Eq.cleanGains(runCatching { JSONArray(it.gains) }.getOrNull().toDoubles()), it.preamp)
    }

    private fun push() { AudioFx.state = _ui.value.filterState() }

    private fun change(block: (EqUi) -> EqUi) {
        _ui.update(block)
        push()
    }

    // ------------------------------------------------------------------ сохранение

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch { delay(600); save() }
    }

    private fun save() {
        val u = _ui.value
        val obj = if (u.autoFrom == null) {
            JSONObject().put("gains", JSONArray(u.gains)).put("preamp", u.preamp).put("enabled", u.enabled)
                .put("autoPreamp", u.autoPreamp).put("presetId", u.presetId)
        } else {
            // автопресет станции не должен затирать ручные настройки
            JSONObject((global ?: JSONObject()).toString()).put("enabled", u.enabled).put("autoPreamp", u.autoPreamp)
        }
        settings.set(KEY_STATE, obj)
    }

    private fun saveSound() {
        val u = _ui.value
        settings.set(
            KEY_SOUND,
            JSONObject().put("balance", u.balance).put("mono", u.mono).put("width", u.width)
                .put("normalizer", u.normalizer).put("radioPreset", u.radioPreset),
        )
    }

    /** Пользователь сам подвинул ползунок/Preamp: автопресет перестаёт действовать. */
    private fun touched(block: (EqUi) -> EqUi) {
        global = null
        change { block(it).copy(autoFrom = null) }
        scheduleSave()
    }

    // ------------------------------------------------------------------ полосы

    fun setGain(band: Int, value: Double) {
        if (band !in Eq.BANDS.indices) return
        val v = Eq.snap(value)
        if (v == _ui.value.gains[band]) return
        touched { u -> u.copy(gains = u.gains.toMutableList().also { it[band] = v }) }
    }

    fun setPreamp(value: Double) {
        val v = Eq.snap(value, Eq.PREAMP_MIN, Eq.PREAMP_MAX)
        if (v != _ui.value.preamp) touched { it.copy(preamp = v) }
    }

    fun setEnabled(on: Boolean) { change { it.copy(enabled = on, bypass = false) }; scheduleSave() }

    fun setBypass(on: Boolean) { if (_ui.value.bypass != on) change { it.copy(bypass = on) } }

    fun setAutoPreamp(on: Boolean) { change { it.copy(autoPreamp = on) }; scheduleSave() }

    fun resetBands() = touched { it.copy(gains = Eq.FLAT, preamp = 0.0, presetId = "Flat") }

    fun applyPreset(id: String) {
        val v = _ui.value.presetValues(id) ?: return
        touched { it.copy(gains = Eq.cleanGains(v.gains), preamp = v.preamp, presetId = id, enabled = true, bypass = false) }
    }

    // ------------------------------------------------------------------ свои пресеты

    enum class NameError { EMPTY, TOO_LONG, EXISTS, BUILTIN }

    fun nameError(raw: String, allow: String = ""): NameError? {
        val name = raw.trim()
        if (name.isEmpty()) return NameError.EMPTY
        if (name.length > 60) return NameError.TOO_LONG
        if (name != allow && _ui.value.userPresets.any { it.name.equals(name, true) }) return NameError.EXISTS
        if (Eq.BUILTIN.keys.any { it.equals(name, true) }) return NameError.BUILTIN
        return null
    }

    private suspend fun reloadUser() {
        val users = loadUser()
        withContext(Dispatchers.Main.immediate) { _ui.update { it.copy(userPresets = users) } }
    }

    fun savePresetAs(raw: String, done: (NameError?) -> Unit) {
        val name = raw.trim()
        nameError(name)?.let { done(it); return }
        val u = _ui.value
        scope.launch {
            db.eq().save(name, JSONArray(u.gains).toString(), u.preamp)
            reloadUser()
            withContext(Dispatchers.Main.immediate) {
                _ui.update { it.copy(presetId = USER_PREFIX + name, autoFrom = null) }
                global = null
                scheduleSave()
                done(null)
            }
        }
    }

    /** Перезаписать выбранный свой пресет текущими ползунками. */
    fun updatePreset() {
        val u = _ui.value
        if (!u.isUserPreset) return
        val name = u.presetId.removePrefix(USER_PREFIX)
        scope.launch { db.eq().save(name, JSONArray(u.gains).toString(), u.preamp); reloadUser() }
    }

    fun renamePreset(old: String, raw: String, done: (NameError?) -> Unit) {
        val new = raw.trim()
        if (new == old) { done(null); return }
        nameError(new, allow = old)?.let { done(it); return }
        scope.launch {
            db.eq().rename(old, new)
            reloadUser()
            withContext(Dispatchers.Main.immediate) {
                val o = USER_PREFIX + old; val n = USER_PREFIX + new
                change {
                    it.copy(
                        presetId = if (it.presetId == o) n else it.presetId,
                        radioPreset = if (it.radioPreset == o) n else it.radioPreset,
                        stationPreset = if (it.stationPreset == o) n else it.stationPreset,
                        autoFrom = if (it.autoFrom == o) n else it.autoFrom,
                    )
                }
                saveSound(); scheduleSave(); done(null)
            }
        }
    }

    fun deletePreset(name: String) {
        scope.launch {
            db.eq().delete(name)
            reloadUser()
            withContext(Dispatchers.Main.immediate) {
                val id = USER_PREFIX + name
                change {
                    it.copy(
                        presetId = if (it.presetId == id) "" else it.presetId,   // ползунки остаются — «свои настройки»
                        radioPreset = if (it.radioPreset == id) "" else it.radioPreset,
                        stationPreset = if (it.stationPreset == id) "" else it.stationPreset,
                    )
                }
                saveSound(); scheduleSave()
            }
        }
    }

    /** Копия пресета под свободным именем «X (копия)», «X (копия 2)»… */
    fun duplicatePreset(id: String, copyWord: String, done: (String) -> Unit = {}) {
        val v = _ui.value.presetValues(id) ?: return
        val base = (if (id.startsWith(USER_PREFIX)) id.removePrefix(USER_PREFIX) else id).substringBefore(" (")
        var name = "$base ($copyWord)"
        var n = 2
        while (nameError(name) != null) { name = "$base ($copyWord $n)"; n++ }
        scope.launch {
            db.eq().save(name, JSONArray(v.gains).toString(), v.preamp)
            reloadUser()
            withContext(Dispatchers.Main.immediate) { applyPreset(USER_PREFIX + name); done(name) }
        }
    }

    // ---------- экспорт / импорт (формат ПК) ----------

    fun exportJson(): String? = _ui.value.userPresets.takeIf { it.isNotEmpty() }?.let { Eq.exportPresets(it) }

    /** Импортировать пресеты; совпадающие с встроенными названия получают суффикс. Возвращает число пресетов. */
    suspend fun importJson(text: String, importSuffix: String): Int {
        val items = Eq.importPresets(text)
        for (it in items) {
            var name = it.name
            if (Eq.BUILTIN.keys.any { b -> b.equals(name, true) }) name += " ($importSuffix)"
            db.eq().save(name, JSONArray(it.gains).toString(), it.preamp)
        }
        reloadUser()
        return items.size
    }

    // ------------------------------------------------------------------ станция: автопресет и поправка громкости

    /** Следить за сменой станции (вызывается один раз при запуске). */
    fun bind(stations: Flow<Station?>) {
        scope.launch(Dispatchers.Main.immediate) {
            stations.distinctUntilChangedBy { it?.uuid }.collect { onStation(it) }
        }
    }

    suspend fun onStation(st: Station?) {
        val uuid = st?.uuid
        val pref = if (uuid != null) withContext(Dispatchers.IO) { db.stations().pref(uuid) } else null
        val u = _ui.value
        val offset = Eq.snap(pref?.volumeOffset ?: 0.0, Eq.OFFSET_MIN, Eq.OFFSET_MAX)
        var sp = pref?.eqPreset.orEmpty()
        if (sp.isNotEmpty() && u.presetValues(sp) == null) sp = ""
        var target = if (st != null) sp.ifEmpty { u.radioPreset } else ""
        if (target.isNotEmpty() && u.presetValues(target) == null) target = ""
        change { applyAuto(it.copy(stationUuid = uuid, stationName = st?.name.orEmpty(), stationOffset = offset, stationPreset = sp), target) }
    }

    private fun applyAuto(u: EqUi, target: String): EqUi {
        if (target.isNotEmpty()) {
            if (u.autoFrom == null) {
                global = JSONObject().put("gains", JSONArray(u.gains)).put("preamp", u.preamp).put("presetId", u.presetId)
                    .put("enabled", u.enabled).put("autoPreamp", u.autoPreamp)
            }
            val v = u.presetValues(target) ?: return u
            return u.copy(gains = Eq.cleanGains(v.gains), preamp = v.preamp, presetId = target, autoFrom = target, bypass = false)
        }
        if (u.autoFrom != null) {
            val g = global ?: JSONObject()
            global = null
            return u.copy(
                gains = Eq.cleanGains(g.optJSONArray("gains").toDoubles()),
                preamp = g.optDouble("preamp", 0.0),
                presetId = g.optString("presetId", "Flat"),
                autoFrom = null,
            )
        }
        return u
    }

    fun setStationOffset(value: Double) {
        val uuid = _ui.value.stationUuid ?: return
        val v = Eq.snap(value, Eq.OFFSET_MIN, Eq.OFFSET_MAX)
        if (v == _ui.value.stationOffset) return
        change { it.copy(stationOffset = v) }
        savePref(uuid)
    }

    /** Привязать пресет к текущей станции ("" — отвязать). */
    fun setStationPreset(id: String) {
        val uuid = _ui.value.stationUuid ?: return
        val pid = if (id.isNotEmpty() && _ui.value.presetValues(id) != null) id else ""
        change { applyAuto(it.copy(stationPreset = pid), pid.ifEmpty { it.radioPreset }) }
        savePref(uuid)
    }

    private fun savePref(uuid: String) {
        val u = _ui.value
        scope.launch(Dispatchers.IO) {
            if (u.stationOffset == 0.0 && u.stationPreset.isEmpty()) db.stations().deletePref(uuid)
            else db.stations().putPref(StationPrefRow(uuid, u.stationOffset, u.stationPreset.ifEmpty { null }))
        }
    }

    // ------------------------------------------------------------------ вкладка «Звук»

    private fun sound(block: (EqUi) -> EqUi) {
        val before = _ui.value
        change(block)
        if (_ui.value != before) saveSound()
    }

    fun setBalance(v: Double) {
        val r = Math.round(v.coerceIn(-1.0, 1.0) * 20) / 20.0   // шаг 5 %
        sound { it.copy(balance = if (kotlin.math.abs(r) < 1e-9) 0.0 else r) }
    }

    fun setMono(on: Boolean) = sound { it.copy(mono = on) }

    fun setWidth(v: Double) = sound { it.copy(width = Math.round(v.coerceIn(0.0, 1.0) * 20) / 20.0) }

    fun setNormalizer(mode: String) { if (mode in Eq.NORMALIZERS) sound { it.copy(normalizer = mode) } }

    fun setRadioPreset(id: String) {
        val pid = if (id.isNotEmpty() && _ui.value.presetValues(id) != null) id else ""
        if (pid == _ui.value.radioPreset) return
        sound { it.copy(radioPreset = pid) }
        val u = _ui.value
        if (u.stationUuid != null) change { applyAuto(it, it.stationPreset.ifEmpty { pid }) }
    }

    companion object {
        const val USER_PREFIX = "user:"
        const val KEY_STATE = "eq.state"
        const val KEY_SOUND = "audio.sound"

        private fun JSONArray?.toDoubles(): List<Double> = this?.let { a -> List(a.length()) { a.optDouble(it, 0.0) } } ?: Eq.FLAT
    }
}
