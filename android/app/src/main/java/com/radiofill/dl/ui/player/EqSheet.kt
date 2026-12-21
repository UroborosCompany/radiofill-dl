package com.radiofill.dl.ui.player

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.audio.Eq
import com.radiofill.dl.core.audio.EqController
import com.radiofill.dl.core.audio.EqController.Companion.USER_PREFIX
import com.radiofill.dl.core.audio.EqUi
import com.radiofill.dl.ui.Chip
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.theme.LocalPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.log10
import kotlin.math.roundToInt

/** «−1,5 дБ» / «+3 дБ» / «0 дБ» — как на ПК (запятая в русской локали). */
fun dbLabel(v: Double, unit: String): String {
    val s = if (v == v.roundToInt().toDouble()) v.roundToInt().toString() else String.format(Locale.getDefault(), "%.1f", v)
    return (if (v > 0) "+" else if (v < 0) "−" else "") + s.removePrefix("-") + " " + unit
}

@Composable
fun presetTitle(id: String): String = when {
    id.isEmpty() -> stringResource(R.string.eq_custom)
    id.startsWith(USER_PREFIX) -> id.removePrefix(USER_PREFIX)
    else -> id
}

/** Шторка эквалайзера поверх полного плеера (макет, кадр 7). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqSheet(onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val eq = Graph.eq
    val u by eq.ui.collectAsStateWithLifecycle()
    val db = stringResource(R.string.db)
    var saveAs by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var stationMenu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // A/B не должен «залипнуть» после закрытия шторки
    DisposableEffect(Unit) { onDispose { eq.setBypass(false) } }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = eq.exportJson() ?: return@rememberLauncherForActivityResult
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray()) } }.isSuccess
            }
            Toast.makeText(ctx, if (ok) R.string.eq_exported else R.string.eq_export_failed, Toast.LENGTH_SHORT).show()
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val msg = try {
                val text = withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)!!.use { s -> s.readBytes().decodeToString().take(2_000_000) }
                }
                val n = eq.importJson(text, ctx.getString(R.string.eq_import_suffix))
                ctx.resources.getQuantityString(R.plurals.n_presets_imported, n, n)
            } catch (e: Eq.ImportError) {
                ctx.getString(if (e.kind == Eq.ImportError.Kind.NOT_PRESETS) R.string.eq_import_not_presets else R.string.eq_import_no_valid)
            } catch (e: Exception) {
                ctx.getString(R.string.eq_import_failed)
            }
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = p.sheet,
        modifier = Modifier.testTag("eq_sheet"),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
            // ---------- заголовок: значок, название, меню, переключатель ----------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Ic(R.drawable.ic_eq, size = 20.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.eq_title), color = p.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    val sub = buildString {
                        append(presetTitle(u.presetId))
                        if (u.modified && u.presetId.isNotEmpty()) append(" *")
                        if (u.autoFrom != null) append(" · ").append(stringResource(R.string.eq_auto_badge))
                    }
                    Text(sub, color = p.text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box {
                    IconBtn(R.drawable.ic_more, { menu = true })
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.eq_save_as)) }, onClick = { menu = false; saveAs = true })
                        if (u.isUserPreset) {
                            val name = u.presetId.removePrefix(USER_PREFIX)
                            if (u.modified) DropdownMenuItem({ Text(stringResource(R.string.eq_update, name)) }, onClick = { menu = false; eq.updatePreset() })
                            DropdownMenuItem({ Text(stringResource(R.string.eq_rename)) }, onClick = { menu = false; rename = name })
                            DropdownMenuItem({ Text(stringResource(R.string.eq_delete, name)) }, onClick = { menu = false; eq.deletePreset(name) })
                        }
                        if (u.presetValues(u.presetId) != null) {
                            DropdownMenuItem({ Text(stringResource(R.string.eq_duplicate)) }, onClick = {
                                menu = false; eq.duplicatePreset(u.presetId, ctx.getString(R.string.eq_copy_word))
                            })
                        }
                        DropdownMenuItem({ Text(stringResource(R.string.eq_reset_all)) }, onClick = { menu = false; eq.resetBands() })
                        HorizontalDivider()
                        DropdownMenuItem(
                            { Text(stringResource(R.string.eq_export)) }, enabled = u.userPresets.isNotEmpty(),
                            onClick = { menu = false; exportLauncher.launch("radiofill-eq-presets.json") },
                        )
                        DropdownMenuItem({ Text(stringResource(R.string.eq_import)) }, onClick = {
                            menu = false; importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                        })
                    }
                }
                Switch(
                    u.enabled, { eq.setEnabled(it) }, modifier = Modifier.testTag("eq_switch"),
                    colors = com.radiofill.dl.ui.rfSwitchColors(),
                )
            }

            // ---------- пресеты ----------
            val ids = Eq.BUILTIN.keys.toList() + u.userPresets.map { USER_PREFIX + it.name }
            val chipState = rememberLazyListState()
            LaunchedEffect(u.presetId) {
                val i = ids.indexOf(u.presetId)
                if (i >= 0) chipState.animateScrollToItem(maxOf(0, i - 1))
            }
            LazyRow(state = chipState, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("eq_presets"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ids, key = { it }) { id ->
                    Chip(presetTitle(id), selected = id == u.presetId, onClick = { eq.applyPreset(id) },
                        icon = if (id.startsWith(USER_PREFIX)) R.drawable.ic_save else null)
                }
            }

            // ---------- 10 полос + кривая АЧХ ----------
            val dim = !u.enabled || u.bypass
            EqBands(u, dim, onGain = eq::setGain)

            // ---------- предусиление ----------
            Spacer(Modifier.height(10.dp))
            LabeledSlider(
                stringResource(R.string.eq_preamp), u.preamp, Eq.PREAMP_MIN, Eq.PREAMP_MAX, dim,
                value = dbLabel(u.preamp, db), onChange = eq::setPreamp, tag = "eq_preamp",
            )
            Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.eq_auto_preamp) + if (u.autoPreamp && u.autoDb < 0) " (${dbLabel(u.autoDb, db)})" else "",
                    color = p.text2, fontSize = 12.5.sp, modifier = Modifier.weight(1f),
                )
                Switch(u.autoPreamp, { eq.setAutoPreamp(it) }, colors = com.radiofill.dl.ui.rfSwitchColors())
            }

            // ---------- текущая станция: поправка громкости ----------
            if (u.stationUuid != null) {
                LabeledSlider(
                    stringResource(R.string.eq_station_volume), u.stationOffset, Eq.OFFSET_MIN, Eq.OFFSET_MAX, false,
                    value = dbLabel(u.stationOffset, db), onChange = eq::setStationOffset, tag = "eq_offset",
                )
            }

            // ---------- A/B · для этой станции · сохранить ----------
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillButton(
                    stringResource(if (u.bypass) R.string.eq_ab_off else R.string.eq_ab), { eq.setBypass(!u.bypass) },
                    primary = u.bypass, modifier = Modifier.testTag("eq_ab"),
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (u.stationUuid != null) {
                        Text(
                            stringResource(R.string.eq_for_station) + " ▸ " +
                                if (u.stationPreset.isEmpty()) stringResource(R.string.eq_none) else presetTitle(u.stationPreset),
                            color = p.text2, fontSize = 12.5.sp, maxLines = 2, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { stationMenu = true }.padding(vertical = 10.dp, horizontal = 4.dp),
                        )
                        PresetPickerMenu(stationMenu, u, onDismiss = { stationMenu = false }) { eq.setStationPreset(it); stationMenu = false }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(p.btn.copy(alpha = 0.12f)).clickable {
                        if (u.isUserPreset && u.modified) eq.updatePreset() else saveAs = true
                    }.testTag("eq_save"),
                    contentAlignment = Alignment.Center,
                ) { Ic(R.drawable.ic_save, size = 20.dp) }
            }
        }
    }

    if (saveAs) {
        NameDialog(stringResource(R.string.eq_save_as), "", onDismiss = { saveAs = false }) { name, setError ->
            eq.savePresetAs(name) { err -> if (err == null) saveAs = false else setError(err) }
        }
    }
    rename?.let { old ->
        NameDialog(stringResource(R.string.eq_rename), old, onDismiss = { rename = null }) { name, setError ->
            eq.renamePreset(old, name) { err -> if (err == null) rename = null else setError(err) }
        }
    }
}

/** Список пресетов для привязки («Нет» + встроенные + свои). */
@Composable
fun PresetPickerMenu(open: Boolean, u: EqUi, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    DropdownMenu(open, onDismiss) {
        DropdownMenuItem({ Text(stringResource(R.string.eq_none)) }, onClick = { onPick("") })
        (Eq.BUILTIN.keys.toList() + u.userPresets.map { USER_PREFIX + it.name }).forEach { id ->
            DropdownMenuItem({ Text(presetTitle(id)) }, onClick = { onPick(id) })
        }
    }
}

@Composable
private fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String, (EqController.NameError) -> Unit) -> Unit) {
    val p = LocalPalette.current
    var v by remember { mutableStateOf(initial) }
    var err by remember { mutableStateOf<EqController.NameError?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.sheet,
        title = { Text(title, color = p.text) },
        text = {
            Column {
                OutlinedTextField(
                    v, { v = it.take(60); err = null }, singleLine = true, isError = err != null,
                    label = { Text(stringResource(R.string.eq_preset_name)) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = p.text, unfocusedTextColor = p.text, focusedBorderColor = p.text2,
                        unfocusedBorderColor = p.track, cursorColor = p.text, focusedLabelColor = p.text2, unfocusedLabelColor = p.text2,
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("eq_name"),
                )
                err?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(
                            when (it) {
                                EqController.NameError.EMPTY -> R.string.eq_name_empty
                                EqController.NameError.TOO_LONG -> R.string.eq_name_long
                                EqController.NameError.EXISTS -> R.string.eq_name_exists
                                EqController.NameError.BUILTIN -> R.string.eq_name_builtin
                            },
                        ),
                        color = p.red, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = { TextButton({ onOk(v) { err = it } }) { Text(stringResource(R.string.ok), color = p.text) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = p.text2) } },
    )
}

/** Кривая АЧХ под 10 вертикальными ползунками; двойной тап по полосе — сброс в 0. */
@Composable
private fun EqBands(u: EqUi, dim: Boolean, onGain: (Int, Double) -> Unit) {
    val p = LocalPalette.current
    val freqs = remember { Eq.curveFreqs(96) }
    val resp = remember(u.gains, u.preamp) { Eq.responseDb(u.gains, freqs, u.preamp) }
    val logLo = log10(20.0); val logHi = log10(20000.0)
    val lineColor = if (dim) p.text2 else p.fill2
    Box(Modifier.fillMaxWidth().height(230.dp)) {
        // та же высота и шкала, что у ползунков: кривая проходит через их ручки
        Canvas(Modifier.fillMaxSize().padding(vertical = 22.dp)) {
            val h = size.height; val w = size.width
            fun y(db: Double) = (h / 2 - (db.coerceIn(-12.0, 12.0) / 12.0) * h / 2).toFloat()
            for (g in listOf(-12.0, -6.0, 0.0, 6.0, 12.0)) {
                drawLine(p.line, Offset(0f, y(g)), Offset(w, y(g)), strokeWidth = if (g == 0.0) 1.5f else 1f)
            }
            val path = Path()
            freqs.forEachIndexed { i, f ->
                val x = ((log10(f) - logLo) / (logHi - logLo) * w).toFloat()
                if (i == 0) path.moveTo(x, y(resp[i])) else path.lineTo(x, y(resp[i]))
            }
            val fill = Path().apply { addPath(path); lineTo(w, h / 2); lineTo(0f, h / 2); close() }
            drawPath(fill, Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.22f), lineColor.copy(alpha = 0.02f))))
            drawPath(path, lineColor, style = Stroke(width = 2.5f))
        }
        Row(Modifier.fillMaxSize()) {
            Eq.BANDS.indices.forEach { i ->
                BandSlider(i, u.gains[i], dim, Modifier.weight(1f).fillMaxHeight()) { onGain(i, it) }
            }
        }
    }
}

@Composable
private fun BandSlider(i: Int, gain: Double, dim: Boolean, modifier: Modifier, onChange: (Double) -> Unit) {
    val p = LocalPalette.current
    val set by rememberUpdatedState(onChange)
    Column(modifier.testTag("eq_band_$i"), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            dbLabel(gain, "").trim(),
            color = if (gain == 0.0) p.text2 else p.text, fontSize = 10.sp, maxLines = 1, modifier = Modifier.height(22.dp),
        )
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { set(0.0) },
                        onTap = { o -> set(Eq.GAIN_MAX - (o.y / size.height) * (Eq.GAIN_MAX - Eq.GAIN_MIN)) },
                    )
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        set(Eq.GAIN_MAX - (change.position.y / size.height).coerceIn(0f, 1f) * (Eq.GAIN_MAX - Eq.GAIN_MIN))
                    }
                },
            contentAlignment = Alignment.TopCenter,
        ) {
            val frac = ((Eq.GAIN_MAX - gain) / (Eq.GAIN_MAX - Eq.GAIN_MIN)).toFloat()
            Box(Modifier.width(4.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(p.track.copy(alpha = 0.6f)))
            // заливка от нуля до значения
            val top = maxHeight * minOf(frac, 0.5f)
            val len = maxHeight * kotlin.math.abs(frac - 0.5f)
            Box(Modifier.offset(y = top).width(4.dp).height(len).clip(RoundedCornerShape(2.dp)).background(if (dim) p.text2 else p.fill2))
            Box(Modifier.offset(y = maxHeight * frac - 9.dp).size(18.dp).clip(CircleShape).background(if (dim) p.text2 else p.btn))
        }
        Text(Eq.BAND_LABELS[i], color = p.text2, fontSize = 10.sp, modifier = Modifier.height(22.dp).padding(top = 6.dp))
    }
}

/** Горизонтальный ползунок с подписью и значением (шаг 0,5 дБ, двойной тап — 0). */
@Composable
fun LabeledSlider(
    title: String, current: Double, lo: Double, hi: Double, dim: Boolean,
    value: String, onChange: (Double) -> Unit, tag: String = "", step: Double = 0.5, zero: Double = 0.0,
) {
    val p = LocalPalette.current
    val set by rememberUpdatedState(onChange)
    fun at(x: Float, w: Int) = lo + (x / w).coerceIn(0f, 1f) * (hi - lo)
    Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = p.text, fontSize = 13.sp, modifier = Modifier.width(110.dp), maxLines = 2)
        BoxWithConstraints(
            Modifier.weight(1f).height(40.dp).padding(horizontal = 8.dp).testTag(tag)
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { set(zero) }, onTap = { o -> set(snapTo(at(o.x, size.width), step)) })
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, _ -> change.consume(); set(snapTo(at(change.position.x, size.width), step)) }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            val frac = ((current - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f)
            val z = ((zero - lo) / (hi - lo)).toFloat()
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(p.track))
            Box(
                Modifier.offset(x = maxWidth * minOf(frac, z)).width(maxWidth * kotlin.math.abs(frac - z)).height(4.dp)
                    .clip(RoundedCornerShape(2.dp)).background(if (dim) p.text2 else p.fill2),
            )
            Box(Modifier.offset(x = maxWidth * frac - 8.dp).size(16.dp).clip(CircleShape).background(if (dim) p.text2 else p.btn))
        }
        Text(value, color = p.text2, fontSize = 12.5.sp, textAlign = TextAlign.End, modifier = Modifier.width(62.dp), maxLines = 1)
    }
}

private fun snapTo(v: Double, step: Double) = Math.round(v / step) * step
