package com.radiofill.dl.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.radio.Metadata
import com.radiofill.dl.feature.recognize.RecognizeState
import com.radiofill.dl.feature.recognize.Recognizer
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.theme.LocalPalette
import com.radiofill.dl.ui.yt.Cover

/** Кнопка «Что это за песня?» — для нижнего ряда / шапки плеера. Во время распознавания подсвечена. */
@Composable
fun RecognizeButton(modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val ui by Graph.recognizer.ui.collectAsStateWithLifecycle()
    IconBtn(R.drawable.ic_recog, { Graph.recognizer.start() }, tint = if (ui.busy) p.text else p.text2, modifier = modifier.testTag("recognize"))
}

/**
 * Карточка «Что это за песня?»: слушаем → песня с обложкой и кнопками «☆ Сохранить», «На YouTube», 🎤 текст.
 * [onLyrics] — открыть вид «Текст» (null — кнопки нет).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecognizeSheet(a: AppActions, onLyrics: (() -> Unit)?) {
    val p = LocalPalette.current
    val ui by Graph.recognizer.ui.collectAsStateWithLifecycle()
    val starred by Graph.library.starredKeys.collectAsStateWithLifecycle()
    if (!ui.visible) return
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = { if (ui.busy) Graph.recognizer.stop() else Graph.recognizer.dismiss() }, sheetState = state, containerColor = p.sheet) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 22.dp).testTag("recognize-sheet")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Ic(R.drawable.ic_recog, size = 20.dp, tint = p.text)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.recognize_title), color = p.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(14.dp))
            when (ui.state) {
                RecognizeState.LISTENING -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = p.text2, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (ui.attempt <= 1) stringResource(R.string.recognize_listening)
                                else stringResource(R.string.recognize_retrying, ui.attempt, Recognizer.ATTEMPTS),
                                color = p.text, fontSize = 15.sp, modifier = Modifier.testTag("recognize-status"),
                            )
                            if (ui.sourceName.isNotBlank()) Text(ui.sourceName, color = p.text2, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    PillButton(stringResource(R.string.cancel), { Graph.recognizer.stop() }, primary = false)
                }
                RecognizeState.FOUND -> {
                    val m = ui.match!!
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Cover(m.cover, 86.dp, "rz:" + m.key + m.title, shape = RoundedCornerShape(10.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.title, color = p.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("recognize-title"))
                            Text(m.artist, color = p.text2, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val album = listOfNotNull(
                                m.album.takeIf { it.isNotBlank() }?.let { stringResource(R.string.recognize_album, it) },
                                m.year.takeIf { it.isNotBlank() },
                            ).joinToString(", ")
                            if (album.isNotBlank()) Text(album, color = p.text2, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(ui.sourceName, ui.at).filter { it.isNotBlank() }.joinToString(" · "), color = p.dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    val key = Metadata.songKey(m.artist, m.title)
                    val isStarred = key in starred
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillButton(
                            stringResource(if (isStarred) R.string.recognize_saved else R.string.recognize_save),
                            {
                                if (isStarred) Graph.library.unstar(key)
                                else Graph.library.star(m.artist, m.title, listOf(m.artist, m.title).joinToString(" - "), PlaybackState.now.value.station)
                            },
                            icon = if (isStarred) R.drawable.ic_starf else R.drawable.ic_star,
                            modifier = Modifier.testTag("recognize-save"),
                        )
                        PillButton(
                            stringResource(R.string.recognize_on_yt), { Graph.recognizer.dismiss(); a.playOnYt(m.artist, m.title) },
                            icon = R.drawable.ic_yt, primary = false, modifier = Modifier.testTag("recognize-yt"),
                        )
                        if (onLyrics != null) IconBtn(R.drawable.ic_mic, { Graph.recognizer.dismiss(); onLyrics() }, tint = p.text, modifier = Modifier.testTag("recognize-lyrics"))
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.recognize_note, ui.seconds.coerceAtLeast(5)), color = p.text2, fontSize = 12.sp, lineHeight = 16.sp)
                }
                RecognizeState.NOTFOUND, RecognizeState.ERROR -> {
                    Text(
                        if (ui.state == RecognizeState.NOTFOUND) stringResource(R.string.recognize_notfound) else ui.error,
                        color = p.text, fontSize = 14.5.sp, lineHeight = 20.sp, modifier = Modifier.testTag("recognize-status"),
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton(stringResource(R.string.recognize_again), { Graph.recognizer.start() }, icon = R.drawable.ic_recog)
                        PillButton(stringResource(R.string.close), { Graph.recognizer.dismiss() }, primary = false)
                    }
                }
                RecognizeState.IDLE -> {}
            }
        }
    }
}
