package com.music.musica.ui.viewmodel

import com.music.musica.core.database.SearchHistoryEntity
import com.music.musica.core.database.SearchHistoryKind
import com.music.musica.core.model.SearchFilter
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.UiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Constructor-injected state holder for Search queries, debounced suggestions/typeahead,
 * filter pills, pagination, and recent search history actions.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class SearchController(
    private val scope: CoroutineScope,
    private val port: SearchPort,
    private val onShelfItemClick: (ShelfItem) -> Unit,
    private val formatError: (Throwable) -> String,
    private val suggestionDebounceMs: Long = 260L,
) {
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchFilter = MutableStateFlow(SearchFilter.ALL)
    val searchFilter: StateFlow<SearchFilter> = _searchFilter.asStateFlow()

    private val _searchSuggestions = MutableStateFlow<List<String>>(emptyList())
    val searchSuggestions: StateFlow<List<String>> = _searchSuggestions.asStateFlow()

    private val _searchTypeaheadItems = MutableStateFlow<List<ShelfItem>>(emptyList())
    val searchTypeaheadItems: StateFlow<List<ShelfItem>> = _searchTypeaheadItems.asStateFlow()

    private val _searchResults = MutableStateFlow<UiState<List<ShelfItem>>?>(null)
    val searchResults: StateFlow<UiState<List<ShelfItem>>?> = _searchResults.asStateFlow()

    private val _searchHasMore = MutableStateFlow(false)
    val searchHasMore: StateFlow<Boolean> = _searchHasMore.asStateFlow()

    private val _searchLoadingMore = MutableStateFlow(false)
    val searchLoadingMore: StateFlow<Boolean> = _searchLoadingMore.asStateFlow()

    private val _searchLoadMoreError = MutableStateFlow<String?>(null)
    val searchLoadMoreError: StateFlow<String?> = _searchLoadMoreError.asStateFlow()

    private var searchContinuation: String? = null
    private var consecutiveEmptyPages = 0
    private var searchJob: Job? = null
    private var searchLoadMoreJob: Job? = null

    init {
        observeSuggestions()
    }

    private fun observeSuggestions() {
        scope.launch {
            combine(
                _searchQuery.debounce(suggestionDebounceMs),
                _searchResults.map { it == null }.distinctUntilChanged(),
            ) { q, resultsCleared -> q to resultsCleared }
                .distinctUntilChanged()
                .collectLatest { (q, resultsCleared) ->
                    if (q.isBlank()) {
                        _searchSuggestions.value = emptyList()
                        _searchTypeaheadItems.value = emptyList()
                    } else if (resultsCleared) {
                        val bundle = port.suggestionBundle(q)
                        if (_searchQuery.value != q || _searchResults.value != null) return@collectLatest
                        _searchSuggestions.value = bundle.queries
                        _searchTypeaheadItems.value = bundle.entities

                        val trimmed = q.trim()
                        if (bundle.entities.size < 2 && trimmed.length >= 2) {
                            val fallback = port.searchTypeahead(trimmed)
                                .getOrNull()?.items.orEmpty()
                            if (_searchQuery.value != q || _searchResults.value != null) return@collectLatest
                            if (fallback.isNotEmpty()) {
                                val seen = bundle.entities.mapTo(HashSet()) { it.id + it::class.simpleName }
                                val merged = bundle.entities + fallback.filter { seen.add(it.id + it::class.simpleName) }
                                _searchTypeaheadItems.value = merged.take(10)
                            }
                        }
                    }
                }
        }
    }

    fun onQueryChange(newQuery: String) {
        _searchQuery.value = newQuery
        if (newQuery.isBlank()) {
            _searchSuggestions.value = emptyList()
            _searchTypeaheadItems.value = emptyList()
        }
        if (_searchResults.value != null) {
            searchJob?.cancel()
            searchLoadMoreJob?.cancel()
            searchContinuation = null
            consecutiveEmptyPages = 0
            _searchHasMore.value = false
            _searchLoadingMore.value = false
            _searchLoadMoreError.value = null
            _searchResults.value = null
        }
    }

    fun submitSearch(query: String, filter: SearchFilter = _searchFilter.value) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        _searchQuery.value = clean
        _searchFilter.value = filter
        _searchSuggestions.value = emptyList()
        _searchTypeaheadItems.value = emptyList()
        _searchResults.value = UiState.Loading
        searchContinuation = null
        consecutiveEmptyPages = 0
        _searchHasMore.value = false
        _searchLoadingMore.value = false
        _searchLoadMoreError.value = null
        searchJob?.cancel()
        searchLoadMoreJob?.cancel()
        searchJob = scope.launch {
            port.search(clean, filter)
                .onSuccess { page ->
                    searchContinuation = page.continuation
                    _searchHasMore.value = !page.continuation.isNullOrBlank()
                    _searchResults.value = UiState.Success(page.items)
                }
                .onFailure { err ->
                    _searchResults.value = UiState.Error(formatError(err), err)
                }
        }
    }

    fun loadMore() {
        val token = searchContinuation?.takeIf { it.isNotBlank() } ?: return
        if (_searchLoadingMore.value) return
        val currentQuery = _searchQuery.value
        val currentFilter = _searchFilter.value
        _searchLoadingMore.value = true
        _searchLoadMoreError.value = null
        searchLoadMoreJob?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                port.search(currentQuery, currentFilter, continuation = token)
                    .onSuccess { page ->
                        if (_searchQuery.value != currentQuery || _searchFilter.value != currentFilter) return@onSuccess
                        val existing = (_searchResults.value as? UiState.Success)?.data.orEmpty()
                        val seen = existing.map { it.id + it::class.simpleName }.toHashSet()
                        val fresh = page.items.filter { seen.add(it.id + it::class.simpleName) }
                        if (fresh.isNotEmpty()) {
                            consecutiveEmptyPages = 0
                            _searchResults.value = UiState.Success(existing + fresh)
                        } else {
                            consecutiveEmptyPages++
                        }
                        val nextToken = page.continuation?.takeIf {
                            it.isNotBlank() && it != token && consecutiveEmptyPages < MAX_CONSECUTIVE_EMPTY_PAGES
                        }
                        searchContinuation = nextToken
                        _searchHasMore.value = nextToken != null
                    }
                    .onFailure { err ->
                        // Preserve searchContinuation and hasMore so the user can retry cleanly.
                        _searchLoadMoreError.value = formatError(err)
                    }
            } finally {
                if (searchLoadMoreJob === coroutineContext[Job]) {
                    _searchLoadingMore.value = false
                }
            }
        }
        searchLoadMoreJob = job
        job.start()
    }

    companion object {
        private const val MAX_CONSECUTIVE_EMPTY_PAGES = 3
    }

    fun selectFilter(filter: SearchFilter) {
        _searchFilter.value = filter
        if (_searchQuery.value.isNotBlank()) {
            submitSearch(_searchQuery.value, filter)
        }
    }

    fun handleResultClick(item: ShelfItem) {
        scope.launch { port.recordSearchEntity(item) }
        onShelfItemClick(item)
    }

    fun handleRecentClick(entity: SearchHistoryEntity) {
        if (entity.kind == SearchHistoryKind.QUERY) {
            submitSearch(entity.title)
            return
        }
        scope.launch { port.recordSearchEntity(entity) }
        entity.toShelfItemOrNull()?.let(onShelfItemClick)
    }

    fun deleteRecent(id: String) {
        scope.launch { port.deleteRecentSearch(id) }
    }

    fun clearRecent() {
        scope.launch { port.clearSearchHistory() }
    }

    /**
     * Clears in-memory search query, suggestions, typeahead, results, pagination state, and
     * persisted `search_history` synchronously before an account switch or sign-out (#10).
     */
    suspend fun resetForAccountChange() {
        searchJob?.cancel()
        searchLoadMoreJob?.cancel()
        searchJob = null
        searchLoadMoreJob = null
        searchContinuation = null
        consecutiveEmptyPages = 0
        _searchQuery.value = ""
        _searchFilter.value = SearchFilter.ALL
        _searchSuggestions.value = emptyList()
        _searchTypeaheadItems.value = emptyList()
        _searchResults.value = null
        _searchHasMore.value = false
        _searchLoadingMore.value = false
        _searchLoadMoreError.value = null
        port.clearSearchHistory()
    }
}
