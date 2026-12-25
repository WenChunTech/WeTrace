package com.wetrace.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.model.ContactCategory
import com.wetrace.app.data.model.ConversationFolder
import com.wetrace.app.data.model.ConversationSummary
import com.wetrace.app.data.repository.ArchiveRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 会话列表的时间排序方向。 */
enum class ConversationSort(val label: String, val shortLabel: String) {
    DESC("最新在前", "最新"),
    ASC("最早在前", "最早"),
}

/** 会话列表的分组筛选。 */
enum class ConversationGroupFilter(val label: String) {
    ALL("全部"),
    GROUP("群聊"),
    PRIVATE("私聊"),
}

/** 会话列表中的一行：普通会话或公众号 / 服务号折叠入口。 */
sealed interface ChatListEntry {
    val key: String
    val lastTimestamp: Long

    data class Conversation(val summary: ConversationSummary) : ChatListEntry {
        override val key: String get() = "conv:${summary.talker}"
        override val lastTimestamp: Long get() = summary.lastTimestamp
    }

    data class Folder(val folder: ConversationFolder) : ChatListEntry {
        override val key: String get() = "folder:${folder.category.name}"
        override val lastTimestamp: Long get() = folder.lastTimestamp
    }
}

data class ConversationsUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    /** 当前筛选与排序后可见的顶层会话（已折叠公众号 / 服务号）。 */
    val conversations: List<ConversationSummary> = emptyList(),
    /** 当前可见的公众号 / 服务号折叠入口（仅在“全部”分组下显示）。 */
    val folders: List<ConversationFolder> = emptyList(),
    val entries: List<ChatListEntry> = emptyList(),
    /** 全部会话（含折叠的公众号 / 服务号），供导出等场景使用。 */
    val allConversations: List<ConversationSummary> = emptyList(),
    val totalUnread: Int = 0,
    val sort: ConversationSort = ConversationSort.DESC,
    val groupFilter: ConversationGroupFilter = ConversationGroupFilter.ALL,
    val error: String? = null,
)

class ConversationsViewModel(
    private val repository: ArchiveRepository,
    private val mediaRepository: MediaRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(ConversationsUiState())
    val uiState: StateFlow<ConversationsUiState> = _uiState.asStateFlow()

    private var refreshJob: Job? = null
    private var rawTopLevel: List<ConversationSummary> = emptyList()
    private var rawFolders: List<ConversationFolder> = emptyList()

    init {
        refresh()
        viewModelScope.launch {
            repository.archiveVersion.drop(1).collect { refresh() }
        }
    }

    fun setSort(sort: ConversationSort) {
        if (_uiState.value.sort == sort) return
        _uiState.update { it.copy(sort = sort) }
        applyView()
    }

    fun setGroupFilter(filter: ConversationGroupFilter) {
        if (_uiState.value.groupFilter == filter) return
        _uiState.update { it.copy(groupFilter = filter) }
        applyView()
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.update { it.copy(loading = it.conversations.isEmpty(), refreshing = true, error = null) }
            val result = runCatching {
                withContext(Dispatchers.IO) { repository.requireDatabase().getConversations() }
            }
            result.onSuccess { list ->
                val topLevel = list.filter { !it.category.isFoldable }
                val folders = ContactCategory.folderCategories.mapNotNull { category ->
                    val members = list.filter { it.category == category }
                    val latest = members.maxByOrNull { it.lastTimestamp } ?: return@mapNotNull null
                    ConversationFolder(
                        category = category,
                        accountCount = members.size,
                        unreadCount = members.sumOf { it.unreadCount },
                        lastTimestamp = latest.lastTimestamp,
                        lastPreview = latest.lastPreview,
                    )
                }
                rawTopLevel = topLevel
                rawFolders = folders
                val sort = _uiState.value.sort
                val groupFilter = _uiState.value.groupFilter
                _uiState.value = ConversationsUiState(
                    loading = false,
                    refreshing = false,
                    conversations = topLevel,
                    folders = folders,
                    entries = emptyList(),
                    allConversations = list,
                    totalUnread = list.sumOf { it.unreadCount },
                    sort = sort,
                    groupFilter = groupFilter,
                    error = null,
                )
                applyView()
                launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            mediaRepository.prefetchAvatars(list.map { it.talker })
                        }
                    }
                }
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) return@onFailure
                _uiState.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        error = error.message?.takeIf { msg -> msg.isNotBlank() } ?: "读取会话列表失败",
                    )
                }
            }
        }
    }

    /** 依据当前的排序方向与分组筛选，从缓存的原始会话列表重新计算可见条目。 */
    private fun applyView() {
        val state = _uiState.value
        val descending = state.sort == ConversationSort.DESC
        val visibleConversations = when (state.groupFilter) {
            ConversationGroupFilter.ALL -> rawTopLevel
            ConversationGroupFilter.GROUP -> rawTopLevel.filter { it.isGroup }
            ConversationGroupFilter.PRIVATE -> rawTopLevel.filter { !it.isGroup }
        }.let { list ->
            if (descending) list.sortedByDescending { it.lastTimestamp } else list.sortedBy { it.lastTimestamp }
        }
        val visibleFolders = if (state.groupFilter == ConversationGroupFilter.ALL) rawFolders else emptyList()
        val entries = (visibleConversations.map { ChatListEntry.Conversation(it) } + visibleFolders.map { ChatListEntry.Folder(it) })
            .sortedWith(
                if (descending) {
                    compareByDescending<ChatListEntry> { it.lastTimestamp }
                } else {
                    compareBy<ChatListEntry> { it.lastTimestamp }
                },
            )
        _uiState.update {
            it.copy(
                conversations = visibleConversations,
                folders = visibleFolders,
                entries = entries,
            )
        }
    }
}
