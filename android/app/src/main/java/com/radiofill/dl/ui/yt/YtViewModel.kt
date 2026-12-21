package com.radiofill.dl.ui.yt

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radiofill.dl.Graph
import com.radiofill.dl.feature.youtube.SearchAll
import com.radiofill.dl.feature.youtube.Shelf
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.feature.youtube.YtClient
import com.radiofill.dl.feature.youtube.YtItem
import com.radiofill.dl.feature.youtube.YtLink
import com.radiofill.dl.feature.youtube.YtPage
import com.radiofill.dl.feature.youtube.YtParser
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Загружаемое значение: данные, загрузка или ошибка. */
data class Loadable<T>(val data: T? = null, val loading: Boolean = false, val error: String? = null) {
    val ready get() = data != null
}

/** Вкладки поиска. STATIONS — радио (MainViewModel), остальные — YouTube Music. */
enum class SearchTab(val filter: YtClient.Filter?) {
    ALL(null), STATIONS(null), TRACKS(YtClient.Filter.SONGS), ALBUMS(YtClient.Filter.ALBUMS),
    ARTISTS(YtClient.Filter.ARTISTS), PLAYLISTS(YtClient.Filter.PLAYLISTS),
}

data class YtSearchList(
    val query: String = "",
    val items: List<YtItem> = emptyList(),
    val next: String = "",
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
)

enum class HomeTab { HOME, CHARTS, MOODS }

class YtViewModel : ViewModel() {
    private val yt = Graph.yt

    /** Страница, которую нужно открыть (ссылка из «Поделиться» / поиска). */
    val openRequest = MutableStateFlow<com.radiofill.dl.ui.Page?>(null)

    // ---------------------------------------------------------------- вкладка YouTube
    private val _homeTab = MutableStateFlow(HomeTab.HOME)
    val homeTab: StateFlow<HomeTab> = _homeTab.asStateFlow()
    private val _home = MutableStateFlow(Loadable<List<Shelf>>())
    val home: StateFlow<Loadable<List<Shelf>>> = _home.asStateFlow()
    private val _charts = MutableStateFlow(Loadable<List<Shelf>>())
    val charts: StateFlow<Loadable<List<Shelf>>> = _charts.asStateFlow()
    private val _moods = MutableStateFlow(Loadable<List<Shelf>>())
    val moods: StateFlow<Loadable<List<Shelf>>> = _moods.asStateFlow()

    fun setHomeTab(t: HomeTab) { _homeTab.value = t; ensureHomeTab(t) }

    fun ensureHomeTab(t: HomeTab = _homeTab.value, force: Boolean = false) {
        val flow = when (t) { HomeTab.HOME -> _home; HomeTab.CHARTS -> _charts; HomeTab.MOODS -> _moods }
        if (!force && (flow.value.ready || flow.value.loading)) return
        flow.value = Loadable(flow.value.data, loading = true)
        viewModelScope.launch {
            flow.value = try {
                Loadable(when (t) { HomeTab.HOME -> yt.home(); HomeTab.CHARTS -> yt.charts(); HomeTab.MOODS -> yt.moods() })
            } catch (e: Exception) {
                Loadable(flow.value.data, error = e.message ?: "error")
            }
        }
    }

    // ---------------------------------------------------------------- страницы (альбом, исполнитель, плейлист, подборка)
    private val pages = HashMap<String, MutableStateFlow<Loadable<YtPage>>>()

    fun page(key: String): StateFlow<Loadable<YtPage>> = pages.getOrPut(key) { MutableStateFlow(Loadable()) }

    fun loadPage(key: String, force: Boolean = false, fetch: suspend YtClient.() -> YtPage) {
        val f = pages.getOrPut(key) { MutableStateFlow(Loadable()) }
        if (!force && (f.value.ready || f.value.loading)) return
        f.value = Loadable(f.value.data, loading = true)
        viewModelScope.launch {
            f.value = try { Loadable(yt.fetch()) } catch (e: Exception) { Loadable(f.value.data, error = e.message ?: "error") }
        }
    }

    // ---------------------------------------------------------------- поиск
    private val _tab = MutableStateFlow(SearchTab.ALL)
    val tab: StateFlow<SearchTab> = _tab.asStateFlow()
    fun setTab(t: SearchTab) { _tab.value = t }

    private val _all = MutableStateFlow(Loadable<SearchAll>())
    val all: StateFlow<Loadable<SearchAll>> = _all.asStateFlow()
    private var allQuery = ""

    private val _lists = MutableStateFlow<Map<SearchTab, YtSearchList>>(emptyMap())
    val lists: StateFlow<Map<SearchTab, YtSearchList>> = _lists.asStateFlow()
    private val jobs = HashMap<SearchTab, Job>()

    /** Ссылка YouTube в поле поиска. */
    private val _link = MutableStateFlow<LinkResult?>(null)
    val link: StateFlow<LinkResult?> = _link.asStateFlow()

    data class LinkResult(val link: YtLink, val track: Track? = null, val loading: Boolean = false)

    /**
     * Результаты для [query] на вкладке [tab]; ничего не делает, если они уже есть
     * (возврат со страницы альбома не запускает поиск заново).
     */
    fun ensureSearch(query: String, tab: SearchTab) {
        val q = query.trim()
        if (q.isEmpty()) return
        val link = YtParser.parseLink(q)
        if (link != null) { resolveLink(link); return }
        _link.value = null
        when (tab) {
            SearchTab.STATIONS -> Unit
            SearchTab.ALL -> if (allQuery != q || (_all.value.error != null && !_all.value.loading)) {
                allQuery = q
                jobs[SearchTab.ALL]?.cancel()
                _all.value = Loadable(loading = true)
                jobs[SearchTab.ALL] = viewModelScope.launch {
                    _all.value = try { Loadable(yt.searchAll(q)) } catch (e: Exception) { Loadable(error = e.message ?: "error") }
                }
            }
            else -> {
                val cur = _lists.value[tab]
                if (cur != null && cur.query == q && (cur.loading || cur.error == null)) return
                jobs[tab]?.cancel()
                put(tab, YtSearchList(q, loading = true))
                jobs[tab] = viewModelScope.launch {
                    put(tab, try {
                        val r = yt.search(q, tab.filter!!)
                        YtSearchList(q, r.items, r.next)
                    } catch (e: Exception) { YtSearchList(q, error = e.message ?: "error") })
                }
            }
        }
    }

    fun loadMore(tab: SearchTab) {
        val cur = _lists.value[tab] ?: return
        if (cur.loading || cur.loadingMore || cur.next.isEmpty()) return
        put(tab, cur.copy(loadingMore = true))
        jobs[tab] = viewModelScope.launch {
            put(tab, try {
                val r = yt.search(cur.query, tab.filter!!, cur.next)
                val seen = cur.items.map { it.key }.toHashSet()
                cur.copy(items = cur.items + r.items.filter { it.key !in seen }, next = if (r.items.isEmpty()) "" else r.next, loadingMore = false)
            } catch (e: Exception) { cur.copy(loadingMore = false) })
        }
    }

    private fun put(tab: SearchTab, v: YtSearchList) = _lists.update { it + (tab to v) }

    fun clearSearch() {
        jobs.values.forEach { it.cancel() }
        _all.value = Loadable(); allQuery = ""
        _lists.value = emptyMap()
        _link.value = null
    }

    private fun resolveLink(link: YtLink) {
        if (_link.value?.link == link) return
        _link.value = LinkResult(link, loading = link.type == YtLink.Type.VIDEO)
        if (link.type != YtLink.Type.VIDEO) return
        viewModelScope.launch {
            val t = yt.track(link.id) ?: Track(link.id, "YouTube · ${link.id}")
            if (_link.value?.link == link) _link.value = LinkResult(link, t)
        }
    }

    // ---------------------------------------------------------------- импорт плейлиста
    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    /** Импорт публичного плейлиста YouTube в «Плейлисты». Результат: название или null (ошибка). */
    fun importPlaylist(id: String, done: (String?) -> Unit) {
        if (_importing.value) return
        _importing.value = true
        viewModelScope.launch {
            val name = try {
                val p = yt.playlist(id, limit = 2000)
                if (p.tracks.isEmpty()) null
                else { Graph.ytLibrary.createPlaylist(p.title.ifBlank { id }, p.tracks, source = "yt:${p.id}"); p.title.ifBlank { id } }
            } catch (e: Exception) { null }
            _importing.value = false
            done(name)
        }
    }

    /** «Сохранить» альбом / плейлист как свой плейлист. */
    fun saveAsPlaylist(page: YtPage, done: () -> Unit) {
        viewModelScope.launch {
            Graph.ytLibrary.createPlaylist(page.title, page.tracks, source = "yt:${page.id}")
            done()
        }
    }
}
