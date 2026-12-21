package com.radiofill.dl.ui.yt

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.radiofill.dl.R
import com.radiofill.dl.feature.youtube.Shelf
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.feature.youtube.YtItem
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.SectionTitle
import com.radiofill.dl.ui.theme.LocalPalette
import com.radiofill.dl.ui.theme.tintFor

/** Обложка с заглушкой (нота на цветном фоне), пока картинка грузится или если её нет. */
@Composable
fun Cover(url: String, size: Dp, key: String, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(8.dp), @androidx.annotation.DrawableRes icon: Int = R.drawable.ic_note) {
    var failed by remember(url) { mutableStateOf(false) }
    val tint = tintFor(key)
    Box(
        modifier.size(size).clip(shape).background(Brush.linearGradient(listOf(tint, tint.copy(alpha = 0.55f)))),
        contentAlignment = Alignment.Center,
    ) {
        Ic(icon, tint = Color.White.copy(alpha = 0.8f), size = size * 0.4f)
        if (url.isNotBlank() && !failed) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), onError = { failed = true })
        }
    }
}

@Composable
fun SmallBadge(text: String) {
    val p = LocalPalette.current
    Text(
        text, color = p.text2, fontSize = 9.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.border(1.dp, p.text2.copy(alpha = 0.4f), RoundedCornerShape(3.dp)).padding(horizontal = 3.dp),
        maxLines = 1,
    )
}

/** Строка трека: обложка (или номер в альбоме), название, исполнитель · длительность, ♡ и ⋮. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    t: Track,
    playing: Boolean,
    liked: Boolean,
    onClick: () -> Unit,
    onMenu: () -> Unit,
    index: Int? = null,
    showAlbum: Boolean = false,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val p = LocalPalette.current
    Row(
        modifier.fillMaxWidth().background(if (playing) p.hl else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onMenu)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
            .testTag("track:${t.videoId}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (index != null) {
            Box(Modifier.width(32.dp), contentAlignment = Alignment.Center) {
                if (playing) Ic(R.drawable.ic_vol2, tint = p.text, size = 18.dp)
                else Text("$index", color = p.text2, fontSize = 14.sp)
            }
        } else {
            Box {
                Cover(t.thumbOrDefault, 48.dp, t.videoId, shape = RoundedCornerShape(6.dp))
                if (playing) Box(Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    Ic(R.drawable.ic_vol2, tint = Color.White, size = 20.dp)
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, color = p.text, style = MaterialTheme.typography.bodyLarge, fontWeight = if (playing) FontWeight.SemiBold else null, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (t.explicit) { SmallBadge(stringResource(R.string.explicit_badge)); Spacer(Modifier.width(4.dp)) }
                if (t.isVideo) { SmallBadge(stringResource(R.string.video_badge)); Spacer(Modifier.width(4.dp)) }
                val sub = listOfNotNull(t.artist.ifBlank { null }, if (showAlbum) t.album.ifBlank { null } else null, t.duration.ifBlank { null }).joinToString(" · ")
                Text(sub, color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) trailing()
        else {
            if (liked) Ic(R.drawable.ic_heartf, tint = p.text2, size = 16.dp, modifier = Modifier.padding(horizontal = 4.dp))
            IconBtn(R.drawable.ic_more, onMenu, tint = p.text2, size = 20.dp)
        }
    }
}

private fun isRound(item: YtItem) = item is YtItem.Artist

/** Карточка для каруселей (главная, страница исполнителя). */
@Composable
fun ItemCard(item: YtItem, onClick: () -> Unit, onLong: (() -> Unit)? = null, width: Dp = 140.dp) {
    val p = LocalPalette.current
    Column(
        Modifier.width(width).clip(RoundedCornerShape(10.dp)).combinedClickableCompat(onClick, onLong).padding(bottom = 4.dp),
        horizontalAlignment = if (isRound(item)) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Cover(
            item.thumb, width, item.key, shape = if (isRound(item)) CircleShape else RoundedCornerShape(10.dp),
            icon = when (item) { is YtItem.Artist -> R.drawable.ic_mic; is YtItem.Playlist -> R.drawable.ic_list; else -> R.drawable.ic_note },
        )
        Spacer(Modifier.height(6.dp))
        Text(item.title, color = p.text, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (item.subtitle.isNotBlank()) Text(item.subtitle, color = p.text2, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.combinedClickableCompat(onClick: () -> Unit, onLong: (() -> Unit)?): Modifier =
    combinedClickable(onClick = onClick, onLongClick = onLong)

/** Строка альбома / исполнителя / плейлиста в списках поиска. */
@Composable
fun ItemRow(item: YtItem, onClick: () -> Unit, label: String = "") {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp).testTag("item:${item.key}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(
            item.thumb, 56.dp, item.key, shape = if (isRound(item)) CircleShape else RoundedCornerShape(6.dp),
            icon = when (item) { is YtItem.Artist -> R.drawable.ic_mic; is YtItem.Playlist -> R.drawable.ic_list; else -> R.drawable.ic_note },
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, color = p.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOf(label, item.subtitle).filter { it.isNotBlank() }.joinToString(" · ")
            if (sub.isNotBlank()) Text(sub, color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Ic(R.drawable.ic_chev, tint = p.text2, size = 18.dp)
    }
}

/** Цветная плитка «настроения / жанра». */
@Composable
fun MoodTile(m: YtItem.Mood, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val stripe = if (m.color != 0L) Color(m.color.toInt()) else tintFor(m.title)
    Row(
        modifier.height(48.dp).clip(RoundedCornerShape(8.dp)).background(p.card).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(6.dp).fillMaxSize().background(stripe))
        Text(m.title, color = p.text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp))
    }
}

/** Полка: заголовок и горизонтальная карусель (треки — тоже карточками). */
@Composable
fun ShelfRow(shelf: Shelf, onItem: (YtItem, List<YtItem>) -> Unit, onLong: ((YtItem) -> Unit)? = null) {
    if (shelf.title.isNotBlank()) SectionTitle(shelf.title)
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(shelf.items, key = { it.key }) { item ->
            ItemCard(item, onClick = { onItem(item, shelf.items) }, onLong = onLong?.let { { it(item) } })
        }
    }
}

/** Шапка страницы альбома / плейлиста / исполнителя: обложка, название, подписи и кнопки. */
@Composable
fun CollectionHeader(
    cover: String,
    key: String,
    title: String,
    subtitle: String,
    label: String,
    round: Boolean = false,
    onSubtitle: (() -> Unit)? = null,
    buttons: @Composable () -> Unit,
) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Cover(cover, 200.dp, key, shape = if (round) CircleShape else RoundedCornerShape(12.dp), icon = if (round) R.drawable.ic_mic else R.drawable.ic_note)
        Spacer(Modifier.height(14.dp))
        Text(title, color = p.text, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (subtitle.isNotBlank()) {
            Text(
                subtitle, color = p.text2, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = if (onSubtitle != null) Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onSubtitle).padding(4.dp) else Modifier.padding(4.dp),
            )
        }
        if (label.isNotBlank()) Text(label, color = p.text2, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { buttons() }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
fun HeaderButtons(onPlay: () -> Unit, onShuffle: () -> Unit, extra: (@Composable () -> Unit)? = null) {
    PillButton(stringResource(R.string.play), onPlay, icon = R.drawable.ic_play)
    PillButton(stringResource(R.string.shuffle), onShuffle, icon = R.drawable.ic_shuf, primary = false)
    extra?.invoke()
}
