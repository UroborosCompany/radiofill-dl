package com.radiofill.dl.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.radio.Collection
import com.radiofill.dl.feature.radio.FilterOption
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.Chip
import com.radiofill.dl.ui.EmptyState
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.Loading
import com.radiofill.dl.ui.MainViewModel
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.ScreenHeader
import com.radiofill.dl.ui.StationRow
import com.radiofill.dl.ui.Tab
import com.radiofill.dl.ui.theme.LocalPalette
import java.util.Locale

private enum class FilterKind { COUNTRY, TAG, LANGUAGE, CODEC, BITRATE }

@Composable
fun RadioScreen(vm: MainViewModel, a: AppActions) {
    val p = LocalPalette.current
    val coll by vm.collection.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val list by vm.browse.collectAsStateWithLifecycle()
    val favUuids by Graph.library.favoriteUuids.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    var picker by remember { mutableStateOf<FilterKind?>(null) }
    var addOpen by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) { if (list.items.isEmpty() && !list.loading) vm.reloadBrowse() }
    LaunchedEffect(coll, filter) { listState.scrollToItem(0) }

    val nearEnd by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 6
        }
    }
    LaunchedEffect(nearEnd) { if (nearEnd) vm.loadMoreBrowse() }

    Column {
        ScreenHeader(stringResource(R.string.tab_radio)) {
            IconBtn(R.drawable.ic_search, { a.openTab(Tab.SEARCH) })
            IconBtn(R.drawable.ic_plus, { addOpen = true })
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(Collection.entries) { c ->
                Chip(stringResource(collectionLabel(c)), c == coll, { vm.setCollection(c) })
            }
        }
        Spacer(Modifier.height(8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                val cc = filter.countrycode
                Chip(
                    if (cc.isBlank()) stringResource(R.string.f_country) else countryName(cc),
                    cc.isNotBlank(), { picker = FilterKind.COUNTRY }, icon = R.drawable.ic_globe,
                )
            }
            item {
                Chip(if (filter.tag.isBlank()) stringResource(R.string.f_genre) else stringResource(R.string.f_genre_value, filter.tag), filter.tag.isNotBlank(), { picker = FilterKind.TAG })
            }
            item {
                Chip(if (filter.language.isBlank()) stringResource(R.string.f_language) else filter.language, filter.language.isNotBlank(), { picker = FilterKind.LANGUAGE })
            }
            item {
                Chip(if (filter.codec.isBlank()) stringResource(R.string.f_codec) else filter.codec, filter.codec.isNotBlank(), { picker = FilterKind.CODEC })
            }
            item {
                Chip(if (filter.bitrateMin == 0) stringResource(R.string.f_bitrate) else "≥ ${filter.bitrateMin} kbps", filter.bitrateMin > 0, { picker = FilterKind.BITRATE })
            }
            if (!filter.isEmpty) {
                item { Chip(stringResource(R.string.reset), false, { vm.setFilter(com.radiofill.dl.feature.radio.StationFilter()) }, icon = R.drawable.ic_x) }
            }
        }
        Spacer(Modifier.height(6.dp))
        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
            when {
                list.loading -> item { Loading() }
                list.error != null -> item {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        EmptyState(R.drawable.ic_wifi, stringResource(R.string.net_error), stringResource(R.string.net_error_text))
                        PillButton(stringResource(R.string.retry), vm::reloadBrowse)
                    }
                }
                list.items.isEmpty() -> item { EmptyState(R.drawable.ic_radio, stringResource(R.string.nothing_found), stringResource(R.string.change_filters)) }
                else -> {
                    items(list.items, key = { it.uuid }) { st ->
                        StationRow(
                            st, radioSub(st), st.uuid in favUuids, now.station?.uuid == st.uuid,
                            onClick = { a.play(st) }, onFav = { Graph.library.toggleFavorite(st) }, onLong = { a.stationMenu(st) },
                        )
                    }
                    if (list.loadingMore) item { Loading() }
                }
            }
        }
    }

    picker?.let { kind -> FilterPicker(kind, vm, onDismiss = { picker = null }) }
    if (addOpen) AddStationDialog(a, onDismiss = { addOpen = false })
}

private fun radioSub(st: com.radiofill.dl.core.data.Station): String {
    val parts = mutableListOf<String>()
    if (st.country.isNotBlank()) parts += st.country
    if (st.tags.isNotEmpty()) parts += st.tags.take(2).joinToString(", ")
    if (st.votes > 0) parts += "♥ " + String.format(Locale.getDefault(), "%,d", st.votes).replace(',', ' ')
    return parts.joinToString(" · ")
}

fun collectionLabel(c: Collection): Int = when (c) {
    Collection.TOP -> R.string.c_top
    Collection.TRENDING -> R.string.c_trending
    Collection.MY_COUNTRY -> R.string.c_my_country
    Collection.NEW -> R.string.c_new
    Collection.LISTENING -> R.string.c_listening
    Collection.RANDOM -> R.string.c_random
}

fun countryName(code: String): String =
    Locale("", code).getDisplayCountry(Locale.getDefault()).ifBlank { code }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterPicker(kind: FilterKind, vm: MainViewModel, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val opts by vm.options.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    var q by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { vm.ensureOptions() }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val source: List<FilterOption> = when (kind) {
        FilterKind.COUNTRY -> opts.countries.map { it.copy(label = countryName(it.value)) }
        FilterKind.TAG -> opts.tags
        FilterKind.LANGUAGE -> opts.languages
        FilterKind.CODEC -> opts.codecs
        FilterKind.BITRATE -> listOf(64, 96, 128, 192, 256, 320).map { FilterOption(it.toString(), "≥ $it kbps", 0) }
    }
    val shown = if (q.isBlank()) source else source.filter { it.label.contains(q, true) || it.value.contains(q, true) }
    val current = when (kind) {
        FilterKind.COUNTRY -> filter.countrycode
        FilterKind.TAG -> filter.tag
        FilterKind.LANGUAGE -> filter.language
        FilterKind.CODEC -> filter.codec
        FilterKind.BITRATE -> if (filter.bitrateMin > 0) filter.bitrateMin.toString() else ""
    }

    fun choose(v: String) {
        vm.setFilter(
            when (kind) {
                FilterKind.COUNTRY -> filter.copy(countrycode = v)
                FilterKind.TAG -> filter.copy(tag = v)
                FilterKind.LANGUAGE -> filter.copy(language = v)
                FilterKind.CODEC -> filter.copy(codec = v)
                FilterKind.BITRATE -> filter.copy(bitrateMin = v.toIntOrNull() ?: 0)
            },
        )
        onDismiss()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = p.sheet) {
        Column(Modifier.fillMaxWidth().heightIn(max = 620.dp)) {
            Text(
                stringResource(
                    when (kind) {
                        FilterKind.COUNTRY -> R.string.f_country
                        FilterKind.TAG -> R.string.f_genre
                        FilterKind.LANGUAGE -> R.string.f_language
                        FilterKind.CODEC -> R.string.f_codec
                        FilterKind.BITRATE -> R.string.f_bitrate
                    },
                ),
                color = p.text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            if (kind != FilterKind.BITRATE && kind != FilterKind.CODEC) {
                Row(
                    Modifier.padding(16.dp, 8.dp).fillMaxWidth().height(44.dp).clip(RoundedCornerShape(22.dp)).background(p.card).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Ic(R.drawable.ic_search, tint = p.text2, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (q.isEmpty()) Text(stringResource(R.string.filter_search_hint), color = p.text2, fontSize = 14.sp)
                        BasicTextField(q, { q = it }, singleLine = true, textStyle = TextStyle(color = p.text, fontSize = 14.sp), cursorBrush = SolidColor(p.text), modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                item { OptionRow(stringResource(R.string.any), "", current.isBlank()) { choose("") } }
                if (opts.loading && kind != FilterKind.BITRATE) item { Loading() }
                items(shown, key = { it.value }) { o ->
                    OptionRow(o.label, if (o.count > 0) o.count.toString() else "", o.value.equals(current, true)) { choose(o.value) }
                }
            }
        }
    }
}

@Composable
private fun OptionRow(label: String, count: String, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).background(if (selected) p.hl else androidx.compose.ui.graphics.Color.Transparent)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = p.text, fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
        if (count.isNotBlank()) Text(count, color = p.text2, fontSize = 12.sp)
    }
}
