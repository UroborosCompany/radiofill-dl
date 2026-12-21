package com.radiofill.dl.ui

import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.ui.theme.LocalPalette
import com.radiofill.dl.ui.theme.tintFor

@Composable
fun Ic(@DrawableRes id: Int, modifier: Modifier = Modifier, tint: Color = LocalPalette.current.text, size: Dp = 22.dp) {
    Icon(painterResource(id), contentDescription = null, modifier = modifier.size(size), tint = tint)
}

/** Круглая кнопка-иконка 44 dp. */
@Composable
fun IconBtn(
    @DrawableRes id: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalPalette.current.text,
    size: Dp = 22.dp,
    box: Dp = 44.dp,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .size(box)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Ic(id, tint = if (enabled) tint else tint.copy(alpha = 0.35f), size = size) }
}

/** Обложка станции: логотип, а если его нет или он не загрузился — цветная плашка со значком радио. */
@Composable
fun StationCover(station: Station?, size: Dp, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(12.dp)) {
    val key = station?.uuid ?: "none"
    var failed by remember(key) { mutableStateOf(false) }
    val tint = tintFor(station?.name ?: key)
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(Brush.linearGradient(listOf(tint, tint.copy(alpha = 0.55f)))),
        contentAlignment = Alignment.Center,
    ) {
        Ic(R.drawable.ic_radio, tint = Color.White.copy(alpha = 0.85f), size = size * 0.42f)
        val fav = station?.favicon.orEmpty()
        if (fav.isNotBlank() && !failed) {
            AsyncImage(
                model = fav,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.0f)),
                onError = { failed = true },
            )
        }
    }
}

@Composable
fun FormatBadge(text: String) {
    if (text.isBlank()) return
    val p = LocalPalette.current
    Text(
        text,
        color = p.text2,
        fontSize = 9.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .border(1.dp, p.text2.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp),
        maxLines = 1,
    )
}

/** Строка станции в списке. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StationRow(
    station: Station,
    subtitle: String,
    isFav: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
    onFav: () -> Unit,
    onLong: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationCover(station, 46.dp, shape = CircleShape)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    station.name, color = if (playing) p.text else p.text, style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (playing) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                FormatBadge(station.formatBadge)
            }
            Text(subtitle, color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (playing) Ic(R.drawable.ic_eqbars, tint = p.text2, size = 18.dp, modifier = Modifier.padding(horizontal = 4.dp))
        IconBtn(if (isFav) R.drawable.ic_starf else R.drawable.ic_star, onFav, tint = if (isFav) p.text else p.text2)
    }
}

/** Плитка станции для горизонтальных лент на главной. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StationTile(station: Station, sub: String, onClick: () -> Unit, onLong: (() -> Unit)? = null) {
    val p = LocalPalette.current
    Column(Modifier.width(106.dp).combinedClickable(onClick = onClick, onLongClick = onLong)) {
        StationCover(station, 106.dp, shape = RoundedCornerShape(14.dp))
        Spacer(Modifier.height(6.dp))
        Text(station.name, color = p.text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sub, color = p.text2, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) {
    val p = LocalPalette.current
    Row(
        modifier
            .height(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(if (selected) p.btn else p.card)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Ic(icon, tint = if (selected) p.btnIcon else p.text2, size = 15.dp)
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = if (selected) p.btnIcon else p.text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
fun SectionTitle(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = p.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) {
            Text(
                action, color = p.text2, fontSize = 12.5.sp,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onAction).padding(8.dp),
            )
        }
    }
}

/** Заголовок раздела: крупное название слева, кнопки справа. */
@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(start = if (onBack != null) 4.dp else 16.dp, end = 6.dp, top = 6.dp, bottom = 4.dp).height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) IconBtn(R.drawable.ic_back, onBack)
        Text(
            title, color = p.text,
            style = if (onBack != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        actions()
    }
}

@Composable
fun EmptyState(@DrawableRes icon: Int, title: String, text: String = "", modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Ic(icon, tint = p.dim, size = 44.dp)
        Text(title, color = p.text, style = MaterialTheme.typography.titleMedium)
        if (text.isNotBlank()) Text(text, color = p.text2, style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
fun Loading(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = LocalPalette.current.text2, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
    }
}

/** Кнопка-«таблетка» (Играть, Стоп…). */
@Composable
fun PillButton(text: String, onClick: () -> Unit, @DrawableRes icon: Int? = null, primary: Boolean = true, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(
        modifier
            .height(42.dp)
            .clip(RoundedCornerShape(21.dp))
            .background(if (primary) p.btn else p.card)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Ic(icon, tint = if (primary) p.btnIcon else p.text, size = 18.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = if (primary) p.btnIcon else p.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

/** Пункт списка-меню (Библиотека, Настройки). */
@Composable
fun MenuRow(
    @DrawableRes icon: Int,
    title: String,
    subtitle: String = "",
    onClick: () -> Unit,
    iconBg: Color? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconBg != null) {
            Box(Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)).background(iconBg), contentAlignment = Alignment.Center) {
                Ic(icon, tint = Color.White, size = 22.dp)
            }
        } else {
            Ic(icon, tint = p.text, size = 22.dp, modifier = Modifier.padding(end = 2.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = p.text, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotBlank()) Text(subtitle, color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 2)
        }
        if (trailing != null) trailing() else Ic(R.drawable.ic_chev, tint = p.text2, size = 18.dp)
    }
}

val ListBottomPadding = PaddingValues(bottom = 16.dp)

/** Цвета переключателей: у выключенного точка заметно светлее дорожки (иначе сливается с фоном). */
@androidx.compose.runtime.Composable
fun rfSwitchColors(): androidx.compose.material3.SwitchColors {
    val p = com.radiofill.dl.ui.theme.LocalPalette.current
    return androidx.compose.material3.SwitchDefaults.colors(
        checkedThumbColor = p.btnIcon, checkedTrackColor = p.fill2, checkedBorderColor = p.fill2,
        uncheckedThumbColor = p.text2, uncheckedTrackColor = p.track.copy(alpha = 0.55f), uncheckedBorderColor = p.text2.copy(alpha = 0.7f),
    )
}
