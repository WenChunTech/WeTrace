package com.wetrace.app.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.model.ContactCategory
import com.wetrace.app.data.model.ContactSearchItem
import com.wetrace.app.data.model.DateRange
import com.wetrace.app.data.model.ExportQuery
import com.wetrace.app.data.model.MessageCategory
import com.wetrace.app.data.model.SearchHit
import com.wetrace.app.data.repository.ArchiveRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SearchMode(val label: String) {
    MESSAGES("聊天记录"),
    CONTACTS("联系人"),
}

data class SearchUiState(
    val mode: SearchMode = SearchMode.MESSAGES,
    val query: String = "",
    // 消息搜索
    val category: MessageCategory = MessageCategory.ALL,
    val dateRange: DateRange = DateRange.ALL,
    val results: List<SearchHit> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val searched: Boolean = false,
    val error: String? = null,
    // 联系人搜索（用户 / 群聊 / 公众号 / 服务号 / 其他）
    val contactCategory: ContactCategory? = null,
    val contactResults: List<ContactSearchItem> = emptyList(),
    val contactTotal: Int = 0,
    val contactCounts: Map<ContactCategory, Int> = emptyMap(),
    val contactCategoryCounts: Map<ContactCategory, Int> = emptyMap(),
    val contactLoading: Boolean = false,
    val contactLoadingMore: Boolean = false,
    val contactHasMore: Boolean = false,
    val contactSearched: Boolean = false,
    val contactError: String? = null,
)

class SearchViewModel(
    private val repository: ArchiveRepository,
    private val mediaRepository: MediaRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private var loadMoreJob: Job? = null
    private var contactJob: Job? = null
    private var contactLoadMoreJob: Job? = null

    init {
        loadContactCategoryCounts()
        viewModelScope.launch {
            repository.archiveVersion.drop(1).collect {
                loadContactCategoryCounts()
                if (_uiState.value.query.isNotBlank()) triggerForMode(delayMillis = 0) else resetResults()
            }
        }
    }

    private fun loadContactCategoryCounts() {
        viewModelScope.launch {
            val counts = runCatching {
                withContext(Dispatchers.IO) { repository.requireDatabase().getContactCategoryCounts() }
            }.getOrNull() ?: return@launch
            _uiState.update { it.copy(contactCategoryCounts = counts) }
        }
    }

    fun onQueryChange(value: String) {
        _uiState.update { it.copy(query = value) }
        cancelAllJobs()
        if (value.isBlank()) {
            resetResults()
            return
        }
        triggerForMode(delayMillis = 300)
    }

    fun onModeChange(mode: SearchMode) {
        if (_uiState.value.mode == mode) return
        cancelAllJobs()
        _uiState.update { it.copy(mode = mode) }
        if (_uiState.value.query.isNotBlank()) triggerForMode(delayMillis = 0)
    }

    fun onCategoryChange(category: MessageCategory) {
        if (_uiState.value.category == category) return
        _uiState.update { it.copy(category = category) }
        if (_uiState.value.mode == SearchMode.MESSAGES && _uiState.value.query.isNotBlank()) {
            triggerSearch(delayMillis = 0)
        }
    }

    fun onDateRangeChange(range: DateRange) {
        if (_uiState.value.dateRange == range) return
        _uiState.update { it.copy(dateRange = range) }
        if (_uiState.value.mode == SearchMode.MESSAGES && _uiState.value.query.isNotBlank()) {
            triggerSearch(delayMillis = 0)
        }
    }

    fun onContactCategoryChange(category: ContactCategory?) {
        if (_uiState.value.contactCategory == category) return
        contactLoadMoreJob?.cancel()
        _uiState.update { it.copy(contactCategory = category) }
        if (_uiState.value.mode == SearchMode.CONTACTS && _uiState.value.query.isNotBlank()) {
            triggerContacts(delayMillis = 0)
        }
    }

    fun clearQuery() {
        onQueryChange("")
    }

    fun retry() {
        if (_uiState.value.query.isNotBlank()) triggerForMode(delayMillis = 0)
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.loading || state.loadingMore || !state.hasMore || state.query.isBlank()) return
        val keyword = state.query.trim()
        val category = state.category
        val dateRange = state.dateRange
        val offset = state.results.size
        loadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(loadingMore = true) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    repository.requireDatabase().search(keyword, category, dateRange, PAGE_SIZE, offset)
                }
            }
            result.onSuccess { page ->
                _uiState.update { current ->
                    if (current.query.trim() != keyword || current.category != category || current.dateRange != dateRange) {
                        current
                    } else {
                        current.copy(
                            results = current.results + page.items,
                            total = page.total,
                            hasMore = page.hasMore,
                            loadingMore = false,
                            error = null,
                        )
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                _uiState.update {
                    it.copy(loadingMore = false, error = error.message?.takeIf { msg -> msg.isNotBlank() } ?: "加载更多失败")
                }
            }
        }
    }

    fun loadMoreContacts() {
        val state = _uiState.value
        if (state.contactLoading || state.contactLoadingMore || !state.contactHasMore || state.query.isBlank()) return
        val keyword = state.query.trim()
        val category = state.contactCategory
        val offset = state.contactResults.size
        contactLoadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(contactLoadingMore = true) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    repository.requireDatabase().searchContacts(keyword, category, PAGE_SIZE_CONTACTS, offset)
                }
            }
            result.onSuccess { page ->
                _uiState.update { current ->
                    if (current.query.trim() != keyword || current.contactCategory != category) {
                        current
                    } else {
                        current.copy(
                            contactResults = current.contactResults + page.items,
                            contactTotal = page.total,
                            contactCounts = page.counts,
                            contactHasMore = page.hasMore,
                            contactLoadingMore = false,
                            contactError = null,
                        )
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                _uiState.update {
                    it.copy(
                        contactLoadingMore = false,
                        contactError = error.message?.takeIf { msg -> msg.isNotBlank() } ?: "加载更多失败",
                    )
                }
            }
        }
    }

    fun buildExportQuery(): ExportQuery = with(_uiState.value) {
        ExportQuery(
            talkers = null,
            keyword = query.trim(),
            category = category,
            dateRange = dateRange,
            fileStem = "搜索结果",
        )
    }

    private fun cancelAllJobs() {
        searchJob?.cancel()
        loadMoreJob?.cancel()
        contactJob?.cancel()
        contactLoadMoreJob?.cancel()
    }

    private fun triggerForMode(delayMillis: Long) {
        when (_uiState.value.mode) {
            SearchMode.MESSAGES -> triggerSearch(delayMillis)
            SearchMode.CONTACTS -> triggerContacts(delayMillis)
        }
    }

    private fun resetResults() {
        _uiState.update {
            it.copy(
                results = emptyList(),
                total = 0,
                loading = false,
                loadingMore = false,
                hasMore = false,
                searched = false,
                error = null,
                contactResults = emptyList(),
                contactTotal = 0,
                contactCounts = emptyMap(),
                contactLoading = false,
                contactLoadingMore = false,
                contactHasMore = false,
                contactSearched = false,
                contactError = null,
            )
        }
    }

    private fun triggerSearch(delayMillis: Long) {
        searchJob?.cancel()
        loadMoreJob?.cancel()
        val snapshot = _uiState.value
        val keyword = snapshot.query.trim()
        if (keyword.isEmpty()) return
        searchJob = viewModelScope.launch {
            if (delayMillis > 0) delay(delayMillis)
            _uiState.update { it.copy(loading = true, loadingMore = false, error = null) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    repository.requireDatabase().search(keyword, snapshot.category, snapshot.dateRange, PAGE_SIZE, 0)
                }
            }
            result.onSuccess { page ->
                _uiState.update { current ->
                    if (current.query.trim() != keyword || current.category != snapshot.category || current.dateRange != snapshot.dateRange) {
                        current
                    } else {
                        current.copy(
                            results = page.items,
                            total = page.total,
                            hasMore = page.hasMore,
                            loading = false,
                            loadingMore = false,
                            searched = true,
                            error = null,
                        )
                    }
                }
                launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            mediaRepository.prefetchAvatars(page.items.map { it.talker }.distinct())
                        }
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                _uiState.update {
                    it.copy(
                        loading = false,
                        loadingMore = false,
                        searched = true,
                        error = error.message?.takeIf { msg -> msg.isNotBlank() } ?: "搜索失败",
                    )
                }
            }
        }
    }

    private fun triggerContacts(delayMillis: Long) {
        contactJob?.cancel()
        contactLoadMoreJob?.cancel()
        val snapshot = _uiState.value
        val keyword = snapshot.query.trim()
        if (keyword.isEmpty()) return
        contactJob = viewModelScope.launch {
            if (delayMillis > 0) delay(delayMillis)
            _uiState.update { it.copy(contactLoading = true, contactLoadingMore = false, contactError = null) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    repository.requireDatabase().searchContacts(keyword, snapshot.contactCategory, PAGE_SIZE_CONTACTS, 0)
                }
            }
            result.onSuccess { page ->
                _uiState.update { current ->
                    if (current.query.trim() != keyword || current.contactCategory != snapshot.contactCategory) {
                        current
                    } else {
                        current.copy(
                            contactResults = page.items,
                            contactTotal = page.total,
                            contactCounts = page.counts,
                            contactHasMore = page.hasMore,
                            contactLoading = false,
                            contactLoadingMore = false,
                            contactSearched = true,
                            contactError = null,
                        )
                    }
                }
                launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            mediaRepository.prefetchAvatars(page.items.map { it.username }.distinct())
                        }
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                _uiState.update {
                    it.copy(
                        contactLoading = false,
                        contactLoadingMore = false,
                        contactSearched = true,
                        contactError = error.message?.takeIf { msg -> msg.isNotBlank() } ?: "搜索联系人失败",
                    )
                }
            }
        }
    }

    companion object {
        const val PAGE_SIZE = 40
        const val PAGE_SIZE_CONTACTS = 40
    }
}
