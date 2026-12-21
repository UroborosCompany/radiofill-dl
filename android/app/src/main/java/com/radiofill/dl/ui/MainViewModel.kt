package com.radiofill.dl.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radiofill.dl.Graph
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.feature.radio.Collection
import com.radiofill.dl.feature.radio.FilterOption
import com.radiofill.dl.feature.radio.RadioBrowser
import com.radiofill.dl.feature.radio.StationFilter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class StationList(
    val items: List<Station> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val end: Boolean = false,
)

data class FilterOptions(
    val countries: List<FilterOption> = emptyList(),
    val tags: List<FilterOption> = emptyList(),
    val languages: List<FilterOption> = emptyList(),
    val codecs: List<FilterOption> = emptyList(),
    val loading: Boolean = false,
)

class MainViewModel : ViewModel() {
    private val radio = Graph.radio

    // ---------------------------------------------------------------- Радио
    private val _collection = MutableStateFlow(Collection.TOP)
    val collection: StateFlow<Collection> = _collection.asStateFlow()
    private val _filter = MutableStateFlow(StationFilter())
    val filter: StateFlow<StationFilter> = _filter.asStateFlow()
    private val _browse = MutableStateFlow(StationList())
    val browse: StateFlow<StationList> = _browse.asStateFlow()
    private var browseJob: Job? = null

    private val _options = MutableStateFlow(FilterOptions())
    val options: StateFlow<FilterOptions> = _options.asStateFlow()

    fun setCollection(c: Collection) {
        if (c == _collection.value && _browse.value.items.isNotEmpty() && c != Collection.RANDOM) return
        _collection.value = c
        reloadBrowse()
    }

    fun setFilter(f: StationFilter) {
        _filter.value = f
        reloadBrowse()
    }

    fun reloadBrowse() {
        browseJob?.cancel()
        _browse.value = StationList(loading = true)
        browseJob = viewModelScope.launch {
            try {
                val list = radio.browse(_collection.value, _filter.value, Graph.settings.country)
                _browse.value = StationList(items = list, end = list.size < RadioBrowser.PAGE)
            } catch (e: Exception) {
                _browse.value = StationList(error = e.message ?: "error")
            }
        }
    }

    fun loadMoreBrowse() {
        val cur = _browse.value
        if (cur.loading || cur.loadingMore || cur.end || cur.items.isEmpty() || _collection.value == Collection.RANDOM) return
        _browse.value = cur.copy(loadingMore = true)
        browseJob = viewModelScope.launch {
            try {
                val more = radio.browse(_collection.value, _filter.value, Graph.settings.country, offset = cur.items.size)
                val seen = cur.items.map { it.uuid }.toHashSet()
                _browse.value = cur.copy(items = cur.items + more.filter { it.uuid !in seen }, loadingMore = false, end = more.size < RadioBrowser.PAGE)
            } catch (e: Exception) {
                _browse.value = cur.copy(loadingMore = false)
            }
        }
    }

    fun ensureOptions() {
        val o = _options.value
        if (o.loading || o.countries.isNotEmpty()) return
        _options.value = o.copy(loading = true)
        viewModelScope.launch {
            val countries = runCatching { radio.countries() }.getOrDefault(emptyList())
            val tags = runCatching { radio.tags() }.getOrDefault(emptyList())
            val langs = runCatching { radio.languages() }.getOrDefault(emptyList())
            val codecs = runCatching { radio.codecs() }.getOrDefault(emptyList())
            _options.value = FilterOptions(countries, tags, langs, codecs, loading = false)
        }
    }

    // ---------------------------------------------------------------- Главная: популярное в стране
    private val _popular = MutableStateFlow(StationList())
    val popular: StateFlow<StationList> = _popular.asStateFlow()

    fun loadPopular(force: Boolean = false) {
        if (!force && (_popular.value.items.isNotEmpty() || _popular.value.loading)) return
        _popular.value = StationList(loading = true)
        viewModelScope.launch {
            _popular.value = try {
                StationList(items = radio.search(StationFilter(countrycode = Graph.settings.country), "votes", true, 0, 20))
            } catch (e: Exception) {
                StationList(error = e.message ?: "error")
            }
        }
    }

    // ---------------------------------------------------------------- Поиск
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()
    private val _results = MutableStateFlow(StationList())
    val results: StateFlow<StationList> = _results.asStateFlow()
    private var searchJob: Job? = null

    private val _history = MutableStateFlow(loadHistory())
    val searchHistory: StateFlow<List<String>> = _history.asStateFlow()

    private fun loadHistory(): List<String> =
        (Graph.settings.raw(Settings.SEARCH_HISTORY) as? List<*>)?.mapNotNull { it as? String } ?: emptyList()

    fun setQuery(q: String) {
        _query.value = q
        searchJob?.cancel()
        if (q.isBlank()) { _results.value = StationList(); lastSearched = ""; _searched.value = ""; return }
        val r = _results.value
        if (q.trim() == lastSearched && !r.loading && r.error == null) return   // уже показаны результаты этого запроса
        searchJob = viewModelScope.launch {
            delay(450)
            runSearch(q)
        }
    }

    /** Кнопка «Найти» на клавиатуре: запомнить запрос; искать заново, только если результатов по нему ещё нет. */
    fun submitSearch() {
        val q = _query.value.trim()
        if (q.isEmpty()) return
        rememberQuery(q)
        val r = _results.value
        if (q == lastSearched && (r.loading || r.error == null)) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch { runSearch(q) }
    }

    /** Выбрали результат — запрос в историю, а список остаётся как есть (без повторного поиска). */
    fun rememberQuery(q: String = _query.value.trim()) {
        if (q.isEmpty()) return
        _history.update { (listOf(q) + it.filter { h -> !h.equals(q, true) }).take(12) }
        Graph.settings.set(Settings.SEARCH_HISTORY, _history.value)
    }

    fun clearSearchHistory() {
        _history.value = emptyList()
        Graph.settings.set(Settings.SEARCH_HISTORY, emptyList<String>())
    }

    private var lastSearched = ""

    /** Запрос, по которому последний раз искали (YouTube-поиск подхватывает его). */
    private val _searched = MutableStateFlow("")
    val searched: StateFlow<String> = _searched.asStateFlow()

    private suspend fun runSearch(q: String) {
        lastSearched = q.trim()
        _searched.value = lastSearched
        // ссылку YouTube по станциям не ищем
        if (com.radiofill.dl.feature.youtube.YtParser.parseLink(lastSearched) != null) { _results.value = StationList(end = true); return }
        _results.value = StationList(loading = true)
        _results.value = try {
            val byName = radio.search(StationFilter(name = q), "votes", true, 0, 60)
            val byTag = if (byName.size < 15) radio.search(StationFilter(tag = q.lowercase()), "votes", true, 0, 30) else emptyList()
            val seen = byName.map { it.uuid }.toHashSet()
            StationList(items = byName + byTag.filter { it.uuid !in seen }, end = true)
        } catch (e: Exception) {
            StationList(error = e.message ?: "error")
        }
    }
}
