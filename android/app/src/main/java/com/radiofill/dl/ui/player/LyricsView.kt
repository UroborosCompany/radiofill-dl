package com.radiofill.dl.ui.player

import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.lyrics.LyricLine
import com.radiofill.dl.feature.lyrics.LyricsCandidate
import com.radiofill.dl.feature.lyrics.LyricsStatus
import com.radiofill.dl.feature.lyrics.LyricsUi
import com.radiofill.dl.feature.lyrics.VocalState
import com.radiofill.dl.feature.lyrics.VocalUi
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.Chip
import com.radiofill.dl.ui.EmptyState
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.theme.LocalPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** «+0,5 с» / «0,0 с». */
@Composable
fun fmtOffset(v: Double): String {
    val r = (v * 10).roundToInt() / 10.0
    val s = if (abs(r) < 0.05) "0" + decimalSep() + "0" else String.format(Locale.getDefault(), "%.1f", r)
    return stringResource(R.string.sec_short, (if (r > 0.04) "+" else "") + s)
}

private fun decimalSep() = java.text.DecimalFormatSymbols.getInstance().decimalSeparator

/**
 * Время в тексте песни (с). YouTube — позиция плеера с плавной интерполяцией между опросами (раз в 200 мс);
 * радио — секунды со смены названия. Плюс сдвиг.
 */
private class LyricClock(private val a: AppActions) {
    private var basePos = 0L
    private var baseAt = 0L
    private var lastPoll = 0L

    fun sample(ui: LyricsUi): Double {
        if (ui.isRadio) return (System.currentTimeMillis() - ui.songStartedAt) / 1000.0 + ui.offset
        val now = SystemClock.elapsedRealtime()
        if (now - lastPoll >= 200 || baseAt == 0L) {
            lastPoll = now
            a.player.progress()?.let { (p, _) -> if (p != basePos || baseAt == 0L) { basePos = p; baseAt = now } }
            if (baseAt == 0L) baseAt = now
        }
        val playing = PlaybackState.now.value.isPlaying
        val extra = if (playing && basePos > 0) minOf(800L, now - baseAt) else 0L
        return (basePos + extra) / 1000.0 + ui.offset
    }
}

/** Текст песни во весь вид «Текст» полного плеера: радио и YouTube. */
@Composable
fun LyricsPane(a: AppActions, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val ui by Graph.lyrics.ui.collectAsStateWithLifecycle()
    val values by Graph.settings.values.collectAsStateWithLifecycle()
    val mode = values[Settings.LYRICS_MODE] as? String ?: "words"
    val font = ((values[Settings.LYRICS_FONT] as? Number)?.toInt() ?: 24).coerceIn(16, 40)
    val blur = values[Settings.LYRICS_BLUR] as? Boolean ?: true
    var menu by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Graph.lyrics.loadUri(ctx, uri) { ok -> if (!ok) Toast.makeText(ctx, R.string.ly_file_bad, Toast.LENGTH_SHORT).show() }
    }
    DisposableEffect(Unit) {
        Graph.lyrics.active = true
        onDispose { Graph.lyrics.active = false }
    }

    val vui by Graph.vocals.ui.collectAsStateWithLifecycle()
    // «За голосом»: слова, подогнанные под голос, когда анализ готов; до того — оценка «По словам»
    val shown = if (mode == "vocals" && vui.state == VocalState.READY && vui.lyrics != null && vui.key == ui.req?.key) ui.copy(lyrics = vui.lyrics!!) else ui
    Column(modifier.fillMaxSize().testTag("lyrics")) {
        if (mode == "vocals" && ui.hasLyrics) VocalStatus(vui)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                ui.status == LyricsStatus.NOSONG -> EmptyState(
                    R.drawable.ic_mic,
                    stringResource(if (PlaybackState.now.value.station != null) R.string.ly_no_title else R.string.ly_nosong),
                    modifier = Modifier.align(Alignment.Center),
                )
                ui.status == LyricsStatus.IDLE || ui.status == LyricsStatus.LOADING -> Column(
                    Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = p.text2, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.ly_loading), color = p.text2, fontSize = 14.sp)
                }
                ui.status == LyricsStatus.NOTFOUND || ui.status == LyricsStatus.ERROR -> Column(
                    Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    EmptyState(
                        R.drawable.ic_mic,
                        stringResource(if (ui.status == LyricsStatus.ERROR) R.string.ly_error else R.string.ly_notfound),
                        if (ui.status == LyricsStatus.ERROR) ui.error else stringResource(R.string.ly_notfound_hint),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(stringResource(R.string.ly_find), { searchOpen = true }, icon = R.drawable.ic_search)
                        if (ui.status == LyricsStatus.ERROR) PillButton(stringResource(R.string.retry), { Graph.lyrics.retry() }, icon = R.drawable.ic_rep, primary = false)
                        else PillButton(".lrc", { fileLauncher.launch(arrayOf("*/*")) }, primary = false)
                    }
                }
                ui.lyrics.instrumental -> EmptyState(R.drawable.ic_note, stringResource(R.string.ly_instrumental), modifier = Modifier.align(Alignment.Center))
                ui.synced -> SyncedLyrics(a, shown, mode, font)
                else -> PlainLyrics(ui.lyrics.plain, font)
            }
        }

        // ---------- панель: режим, сдвиг, ещё ----------
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                Chip(
                    stringResource(modeLabel(mode)) + " ▾", false, { modeMenu = true },
                    modifier = Modifier.testTag("ly-mode"),
                )
                DropdownMenu(modeMenu, { modeMenu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.ly_mode_words)) }, onClick = { modeMenu = false; Graph.settings.set(Settings.LYRICS_MODE, "words") })
                    DropdownMenuItem({ Text(stringResource(R.string.ly_mode_lines)) }, onClick = { modeMenu = false; Graph.settings.set(Settings.LYRICS_MODE, "lines") })
                    DropdownMenuItem(
                        { Text(stringResource(R.string.ly_mode_vocals)) }, onClick = { modeMenu = false; Graph.settings.set(Settings.LYRICS_MODE, "vocals") },
                        modifier = Modifier.testTag("ly-mode-vocals"),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (ui.synced) {
                Text(
                    stringResource(R.string.ly_offset).lowercase() + " ", color = p.text2, fontSize = 12.sp,
                )
                Text(
                    fmtOffset(ui.offset), color = if (abs(ui.offset) >= 0.05) p.text else p.text2, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(52.dp).testTag("ly-offset"),
                )
                Chip("−0" + decimalSep() + "5", false, { Graph.lyrics.nudgeOffset(-0.5) }, modifier = Modifier.testTag("ly-minus"))
                Spacer(Modifier.width(6.dp))
                Chip("+0" + decimalSep() + "5", false, { Graph.lyrics.nudgeOffset(0.5) }, modifier = Modifier.testTag("ly-plus"))
            }
            Box {
                IconBtn(R.drawable.ic_more, { menu = true }, tint = p.text2, modifier = Modifier.testTag("ly-more"))
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.ly_search_manual)) }, onClick = { menu = false; searchOpen = true }, enabled = ui.req != null)
                    DropdownMenuItem({ Text(stringResource(R.string.ly_open_file)) }, onClick = { menu = false; fileLauncher.launch(arrayOf("*/*")) }, enabled = ui.req != null)
                    DropdownMenuItem({ Text(stringResource(R.string.ly_search_again)) }, onClick = { menu = false; Graph.lyrics.forget() }, enabled = ui.req != null)
                    if (ui.synced && abs(ui.offset) >= 0.05) {
                        DropdownMenuItem({ Text(stringResource(R.string.ly_reset_offset)) }, onClick = { menu = false; Graph.lyrics.resetOffset() })
                    }
                    DropdownMenuItem({ Text(stringResource(R.string.ly_font_bigger)) }, onClick = { Graph.settings.set(Settings.LYRICS_FONT, (font + 2).coerceAtMost(40)) })
                    DropdownMenuItem({ Text(stringResource(R.string.ly_font_smaller)) }, onClick = { Graph.settings.set(Settings.LYRICS_FONT, (font - 2).coerceAtLeast(16)) })
                    DropdownMenuItem({ Text(stringResource(if (blur) R.string.ly_blur_off else R.string.ly_blur_on)) }, onClick = { menu = false; Graph.settings.set(Settings.LYRICS_BLUR, !blur) })
                }
            }
        }
        sourceLine(ui)?.let { Text(it, color = p.text2.copy(alpha = 0.7f), fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 20.dp)) }
    }
    if (searchOpen) LyricsSearchDialog(onDismiss = { searchOpen = false })
}

private fun modeLabel(mode: String) = when (mode) {
    "lines" -> R.string.ly_mode_lines
    "vocals" -> R.string.ly_mode_vocals
    else -> R.string.ly_mode_words
}

/** Строка состояния «За голосом»: анализ, готово (строк по голосу), не вышло — с кнопкой «Повторить». */
@Composable
private fun VocalStatus(v: VocalUi) {
    val p = LocalPalette.current
    val text = when (v.state) {
        VocalState.OFF, VocalState.WAIT -> return
        VocalState.RADIO -> stringResource(R.string.ly_v_radio)
        VocalState.NOLINES -> stringResource(R.string.ly_v_nolines)
        VocalState.EXACT -> stringResource(R.string.ly_v_exact)
        VocalState.NOSOURCE -> stringResource(R.string.ly_v_nosource)
        VocalState.IDLE -> stringResource(R.string.ly_v_idle)
        VocalState.WORK -> stringResource(if (v.stage == 0) R.string.ly_v_loading else R.string.ly_v_listening, (v.progress * 100).toInt())
        VocalState.READY -> stringResource(R.string.ly_v_ready, v.aligned, v.total)
        VocalState.WEAK -> stringResource(R.string.ly_v_weak)
        VocalState.ERROR -> stringResource(R.string.ly_v_error, v.error)
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp).testTag("ly-vocal"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (v.state == VocalState.WORK) {
            CircularProgressIndicator(color = p.text2, strokeWidth = 1.5.dp, modifier = Modifier.size(12.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text, color = if (v.state == VocalState.READY) p.text else p.text2, fontSize = 11.5.sp, lineHeight = 15.sp,
            maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        if (v.state == VocalState.ERROR || v.state == VocalState.WEAK) {
            Spacer(Modifier.width(6.dp))
            Chip(stringResource(R.string.retry), false, { Graph.vocals.retry() })
        }
    }
}

@Composable
private fun sourceLine(ui: LyricsUi): String? {
    if (!ui.hasLyrics) return null
    val name = when (ui.source) {
        "lrclib" -> stringResource(R.string.ly_src_lrclib)
        "manual" -> stringResource(R.string.ly_src_manual)
        "ytmusic" -> stringResource(R.string.ly_src_yt) + if (ui.provider.isNotBlank()) " · " + ui.provider else ""
        "file" -> stringResource(R.string.ly_src_file) + if (ui.fileName.isNotBlank()) " · " + ui.fileName else ""
        else -> return null
    }
    return stringResource(R.string.ly_source, name)
}

@Composable
private fun PlainLyrics(text: String, font: Int) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.ly_plain_hint), color = p.text2, fontSize = 12.sp)
        Spacer(Modifier.height(12.dp))
        Text(text, color = p.text, fontSize = (font * 0.8f).sp, lineHeight = (font * 0.8f * 1.4f).sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(24.dp))
    }
}

/** Синхронный текст: текущая строка крупнее и по центру, слова заливаются, ручная прокрутка — пауза слежения на 4 с. */
@Composable
private fun SyncedLyrics(a: AppActions, ui: LyricsUi, mode: String, font: Int) = Column(Modifier.fillMaxSize()) {
    val p = LocalPalette.current
    val density = LocalDensity.current
    val lines = ui.lyrics.lines
    val known = ui.timeKnown
    val time = remember { mutableDoubleStateOf(0.0) }
    val clock = remember { LyricClock(a) }
    val uiNow by rememberUpdatedState(ui)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var pausedUntil by remember { mutableLongStateOf(0L) }
    var cur by remember(lines) { mutableIntStateOf(-1) }
    val words = mode != "lines"

    // текущая строка (пересчёт каждый кадр — дёшево, бинарный поиск; рекомпозиция только при смене строки)
    LaunchedEffect(lines, known) {
        if (!known) { cur = -1; return@LaunchedEffect }
        while (true) {
            time.doubleValue = clock.sample(uiNow)
            val i = uiNow.lyrics.lineAt(time.doubleValue)
            if (i != cur) cur = i
            if (pausedUntil in 1..SystemClock.elapsedRealtime()) pausedUntil = 0
            // на паузе время стоит — проверяем 5 раз в секунду, а не каждый кадр (экономия батареи)
            if (!uiNow.isRadio && !PlaybackState.now.value.isPlaying) { kotlinx.coroutines.delay(200); continue }
            // в тестах бесконечные анимации отключены — тогда время берётся один раз
            androidx.compose.animation.core.withInfiniteAnimationFrameMillis { }
        }
    }
    // ручная прокрутка приостанавливает слежение
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { ia ->
            when (ia) {
                is DragInteraction.Start -> pausedUntil = Long.MAX_VALUE
                is DragInteraction.Stop, is DragInteraction.Cancel -> pausedUntil = SystemClock.elapsedRealtime() + 4000
            }
        }
    }

    if (ui.isRadio) {
        Text(
            stringResource(
                when {
                    !known -> R.string.ly_radio_unknown
                    ui.songTimeExact -> R.string.ly_radio_exact
                    !ui.songStartKnown -> R.string.ly_radio_manual
                    else -> R.string.ly_radio_known
                },
            ),
            color = p.text2, fontSize = 11.5.sp, lineHeight = 15.sp, maxLines = 4, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 2.dp).testTag("ly-hint"),
        )
    }
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
        val viewH = constraints.maxHeight
        val topPad = with(density) { (viewH * 0.42f).toDp() }
        // слежение: текущая строка по центру (42 % высоты)
        LaunchedEffect(cur, pausedUntil == 0L, known) {
            if (!known || pausedUntil != 0L || cur < 0) {
                if (!known && cur < 0) list.scrollToItem(0)
                return@LaunchedEffect
            }
            val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == cur }
            val half = info?.size?.div(2) ?: with(density) { (font * 0.75f).sp.roundToPx() }
            list.animateScrollToItem(cur, half)
        }
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(top = if (known) topPad else 12.dp, bottom = with(density) { (viewH * 0.5f).toDp() }),
            modifier = Modifier.fillMaxSize().testTag("ly-list")
                // мягкое исчезание строк к верхнему и нижнему краю, как в макете
                .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to Color.Transparent, 0.10f to Color.Black, 0.82f to Color.Black, 1f to Color.Transparent,
                        ),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                    )
                },
        ) {
            itemsIndexed(lines, key = { i, _ -> i }) { i, ln ->
                val state = when {
                    !known -> 0
                    i < cur -> -1
                    i == cur -> 1
                    else -> 0
                }
                LyricLineItem(ln, state, font, words, time, known) {
                    if (ui.isRadio) {
                        Graph.lyrics.syncLine(i, (System.currentTimeMillis() - ui.songStartedAt) / 1000.0)
                    } else {
                        a.player.seekTo(((ln.t - ui.offset + 0.02).coerceAtLeast(0.0) * 1000).toLong())
                    }
                    pausedUntil = 0
                    cur = i
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            known && pausedUntil != 0L, enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 10.dp),
        ) {
            Text(
                stringResource(R.string.ly_to_current), color = p.btnIcon, fontSize = 12.sp,
                modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(p.btn)
                    .clickable { pausedUntil = 0; scope.launch { if (cur >= 0) list.animateScrollToItem(cur) } }
                    .padding(horizontal = 12.dp, vertical = 7.dp).testTag("ly-to-current"),
            )
        }
    }
}

/**
 * Строка текста. state: −1 спета, 0 впереди, 1 текущая. В режиме «По словам» спетая часть текущей строки рисуется
 * поверх тусклой ярким цветом с обрезкой по позиции пения — перерисовка без рекомпозиции.
 */
@Composable
private fun LyricLineItem(ln: LyricLine, state: Int, font: Int, words: Boolean, time: State<Double>, known: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val isCur = state == 1
    val scale = if (isCur) 1.04f else 1f
    val baseColor = when {
        !known -> p.text2
        state < 0 -> p.text2.copy(alpha = 0.55f)
        isCur && !words -> p.text
        else -> p.dim
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val fs = if (ln.gap) (font * 0.8f) else font.toFloat()
    Box(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 8.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0.5f) }
            .testTag(if (isCur) "ly-cur" else "ly-line"),
    ) {
        Text(
            ln.text, color = baseColor, fontSize = fs.sp, lineHeight = (fs * 1.3f).sp, fontWeight = FontWeight.Bold,
            onTextLayout = { layout = it },
        )
        if (isCur && words && known) {
            Text(
                ln.text, color = p.text, fontSize = fs.sp, lineHeight = (fs * 1.3f).sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.drawWithContent {
                    val lay = layout ?: return@drawWithContent
                    val chars = sungChars(ln, time.value)
                    if (chars <= 0.0) return@drawWithContent
                    val path = fillPath(lay, chars, size.width)
                    clipPath(path) { this@drawWithContent.drawContent() }
                },
            )
        }
    }
}

/** Сколько символов строки уже спето (дробное — внутри слова), по времени слов. «• • •» заливается равномерно. */
internal fun sungChars(ln: LyricLine, t: Double): Double {
    if (ln.gap || ln.words.isEmpty()) {
        val d = (ln.end - ln.t).coerceAtLeast(0.1)
        return ((t - ln.t) / d).coerceIn(0.0, 1.0) * ln.text.length
    }
    var pos = 0
    for (w in ln.words) {
        val idx = ln.text.indexOf(w.text.trim(), pos).let { if (it < 0) pos else it }
        val len = w.text.trim().length
        if (t < w.t) return idx.toDouble()
        if (t < w.end) return idx + len * ((t - w.t) / (w.end - w.t).coerceAtLeast(0.01))
        pos = idx + len
    }
    return ln.text.length.toDouble()
}

private fun fillPath(lay: TextLayoutResult, chars: Double, width: Float): Path {
    val path = Path()
    val n = lay.layoutInput.text.length
    if (chars >= n) { path.addRect(Rect(0f, 0f, width + 50f, lay.size.height.toFloat() + 50f)); return path }
    val i = chars.toInt().coerceIn(0, n)
    val frac = (chars - i).toFloat()
    val line = lay.getLineForOffset(i)
    val x0 = lay.getHorizontalPosition(i, true)
    val x1 = if (i + 1 <= n && lay.getLineForOffset((i + 1).coerceAtMost(n - 1)) == line) lay.getHorizontalPosition(i + 1, true) else lay.getLineRight(line)
    val x = x0 + (x1 - x0) * frac
    for (l in 0 until line) path.addRect(Rect(-50f, lay.getLineTop(l), width + 50f, lay.getLineBottom(l)))
    path.addRect(Rect(-50f, lay.getLineTop(line), x, lay.getLineBottom(line)))
    return path
}

/** Фон вида «Текст»: размытая обложка (маленькая картинка, растянутая с билинейной фильтрацией; на Android 12+ — ещё и blur). */
@Composable
fun BlurredCover(url: String, modifier: Modifier = Modifier) {
    if (url.isBlank()) return
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val small = remember(url) {
        if (Regex("(googleusercontent|ggpht)\\.com").containsMatchIn(url)) url.replace(Regex("=[^=/]*$"), "") + "=w60-h60-l90-rj" else url
    }
    AsyncImage(
        model = remember(small) { ImageRequest.Builder(ctx).data(small).size(12).build() },
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.fillMaxSize().alpha(if (p.dark) 0.42f else 0.30f)
            .then(if (Build.VERSION.SDK_INT >= 31) Modifier.blur(24.dp) else Modifier),
    )
}

// ------------------------------------------------------------------ ручной поиск

@Composable
fun LyricsSearchDialog(onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val st by Graph.lyrics.search.collectAsStateWithLifecycle()
    var q by remember { mutableStateOf(st.query.ifBlank { Graph.lyrics.defaultQuery() }) }
    LaunchedEffect(Unit) { if (!st.done && !st.searching && q.isNotBlank()) Graph.lyrics.searchManual(q) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.sheet,
        title = { Text(stringResource(R.string.ly_search_title), color = p.text) },
        text = {
            Column {
                OutlinedTextField(
                    q, { q = it }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.ly_search_hint)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { Graph.lyrics.searchManual(q) }),
                    trailingIcon = { IconBtn(R.drawable.ic_search, { Graph.lyrics.searchManual(q) }, tint = p.text) },
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = p.text, unfocusedTextColor = p.text, focusedBorderColor = p.text2, cursorColor = p.text),
                    modifier = Modifier.fillMaxWidth().testTag("ly-search-field"),
                )
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 380.dp)) {
                    when {
                        st.searching -> CircularProgressIndicator(color = p.text2, strokeWidth = 2.dp, modifier = Modifier.size(26.dp).align(Alignment.Center))
                        st.error.isNotBlank() -> Text(st.error, color = p.red, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center))
                        st.done && st.candidates.isEmpty() -> Text(stringResource(R.string.ly_search_empty), color = p.text2, modifier = Modifier.align(Alignment.Center))
                        else -> LazyColumn {
                            itemsIndexed(st.candidates, key = { _, c -> c.id }) { _, c -> CandidateRow(c) { Graph.lyrics.choose(c.id); onDismiss() } }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = p.text) } },
    )
}

@Composable
private fun CandidateRow(c: LyricsCandidate, onClick: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp).testTag("ly-cand")) {
        Text(listOf(c.artist, c.title).filter { it.isNotBlank() }.joinToString(" — "), color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val tags = buildList {
            if (c.album.isNotBlank()) add(c.album)
            if (c.duration > 0) add("%d:%02d".format(c.duration.toInt() / 60, c.duration.toInt() % 60))
            add(stringResource(if (c.wordSync) R.string.ly_wordsync else if (c.synced) R.string.ly_synced else R.string.ly_plain_only))
            if (c.durationMatch) add(stringResource(R.string.ly_dur_match))
        }
        Text(tags.joinToString(" · "), color = if (c.synced) p.text2 else p.text2.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (c.preview.isNotBlank()) Text(c.preview, color = p.text2.copy(alpha = 0.8f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
