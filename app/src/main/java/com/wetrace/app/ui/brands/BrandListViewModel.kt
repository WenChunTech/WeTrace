package com.wetrace.app.ui.brands

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.model.ContactCategory
import com.wetrace.app.data.model.ConversationSummary
import com.wetrace.app.data.repository.ArchiveRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BrandListUiState(
    val category: ContactCategory = ContactCategory.OFFICIAL,
    val loading: Boolean = true,
    val conversations: List<ConversationSummary> = emptyList(),
    val totalUnread: Int = 0,
    val error: String? = null,
)

/** 公众号 / 服务号二级列表：按最近消息时间展示该目录下的账号。 */
class BrandListViewModel(
    private val repository: ArchiveRepository,
    private val mediaRepository: MediaRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val category: ContactCategory = runCatching {
        ContactCategory.valueOf(savedStateHandle.get<String>("category").orEmpty())
    }.getOrDefault(ContactCategory.OFFICIAL)

    private val _uiState = MutableStateFlow(BrandListUiState(category = category))
    val uiState: StateFlow<BrandListUiState> = _uiState.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            repository.archiveVersion.drop(1).collect { load() }
        }
    }

    fun load() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    repository.requireDatabase().getConversations()
                        .filter { it.category == category }
                        .sortedByDescending { it.lastTimestamp }
                }
            }
            result.onSuccess { list ->
                _uiState.value = BrandListUiState(
                    category = category,
                    loading = false,
                    conversations = list,
                    totalUnread = list.sumOf { it.unreadCount },
                    error = null,
                )
                launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            mediaRepository.prefetchAvatars(list.map { it.talker })
                        }
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    error = error.message?.takeIf { it.isNotBlank() } ?: "读取账号列表失败",
                )
            }
        }
    }
}
