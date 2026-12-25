package com.wetrace.app.ui.chat

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.model.ChatMessage
import com.wetrace.app.data.model.ExportQuery
import com.wetrace.app.data.repository.ArchiveRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatDetailUiState(
    val talker: String = "",
    val displayName: String = "",
    val isGroup: Boolean = false,
    val selfUsername: String? = null,
    val total: Int = 0,
    val messages: List<ChatMessage> = emptyList(),
    val loading: Boolean = true,
    val loadingOlder: Boolean = false,
    val loadingNewer: Boolean = false,
    /** 是否还有更早的消息可以加载。 */
    val hasMore: Boolean = false,
    /** 是否还有更新的消息可以加载（从搜索结果跳转到中间位置时为 true）。 */
    val hasNewer: Boolean = false,
    val error: String? = null,
    /** 进入会话后需要滚动定位到的消息 id（来自搜索结果）。 */
    val scrollTargetId: Long? = null,
    /** 当前高亮显示的消息 id（搜索命中的那条消息）。 */
    val highlightMessageId: Long? = null,
)

class ChatDetailViewModel(
    private val repository: ArchiveRepository,
    private val mediaRepository: MediaRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val talker: String = savedStateHandle.get<String>("talker").orEmpty()
    private val targetMessageId: Long? = savedStateHandle.get<Long>("msgId")?.takeIf { it > 0 }

    private val _uiState = MutableStateFlow(ChatDetailUiState(talker = talker))
    val uiState: StateFlow<ChatDetailUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var loadOlderJob: Job? = null
    private var loadNewerJob: Job? = null

    /** 已加载窗口之外、更早的消息条数（getMessages 的 offset 口径，从最新消息往前数）。 */
    private var olderOffset: Int = 0

    /** 已加载窗口之外、更新的消息条数；从搜索结果定位到中间位置时大于 0。 */
    private var newerOffset: Int = 0

    init {
        loadInitial()
    }

    fun loadInitial() {
        loadJob?.cancel()
        loadOlderJob?.cancel()
        loadNewerJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(loading = true, error = null) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val database = repository.requireDatabase()
                    val summary = database.getConversation(talker) ?: error("会话不存在或已被清空")
                    val total = summary.messageCount
                    val target = targetMessageId
                    val startOffset: Int
                    val page: List<ChatMessage>
                    if (target != null) {
                        val newerCount = database.locateMessageOffset(talker, target)
                        startOffset = if (newerCount != null) {
                            (newerCount - PAGE_SIZE / 2).coerceAtLeast(0)
                        } else {
                            0
                        }
                        page = database.getMessages(talker, PAGE_SIZE, startOffset)
                    } else {
                        startOffset = 0
                        page = database.getMessages(talker, PAGE_SIZE, 0)
                    }
                    val located = target?.takeIf { id -> page.any { it.id == id } }
                    InitialLoad(summary, page, total, startOffset, located) to database.selfUsername()
                }
            }
            result.onSuccess { (data, selfUsername) ->
                val (summary, page, total, startOffset, located) = data
                olderOffset = startOffset + page.size
                newerOffset = startOffset
                _uiState.value = ChatDetailUiState(
                    talker = talker,
                    displayName = summary.displayName,
                    isGroup = summary.isGroup,
                    selfUsername = selfUsername,
                    total = total,
                    messages = page,
                    loading = false,
                    loadingOlder = false,
                    loadingNewer = false,
                    hasMore = olderOffset < total,
                    hasNewer = newerOffset > 0,
                    error = null,
                    scrollTargetId = located,
                    highlightMessageId = located,
                )
                prefetchAvatars(page, summary.isGroup, selfUsername)
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                _uiState.update {
                    it.copy(
                        loading = false,
                        error = error.message?.takeIf { msg -> msg.isNotBlank() } ?: "读取聊天记录失败",
                    )
                }
            }
        }
    }

    /** 向上滚动时加载更早的消息，插入到列表头部。 */
    fun loadOlder() {
        val state = _uiState.value
        if (state.loading || state.loadingOlder || !state.hasMore) return
        loadOlderJob = viewModelScope.launch {
            _uiState.update { it.copy(loadingOlder = true) }
            val offset = olderOffset
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    repository.requireDatabase().getMessages(talker, PAGE_SIZE, offset)
                }
            }
            result.onSuccess { older ->
                if (older.isEmpty()) {
                    _uiState.update { it.copy(loadingOlder = false, hasMore = false) }
                    return@onSuccess
                }
                olderOffset = offset + older.size
                _uiState.update { current ->
                    val merged = older + current.messages
                    current.copy(
                        messages = merged,
                        loadingOlder = false,
                        hasMore = olderOffset < current.total,
                    )
                }
                prefetchAvatars(older, state.isGroup, state.selfUsername)
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                _uiState.update { it.copy(loadingOlder = false) }
            }
        }
    }

    /** 向下滚动时加载更新的消息（从搜索结果定位到中间位置后使用），追加到列表尾部。 */
    fun loadNewer() {
        val state = _uiState.value
        if (state.loading || state.loadingNewer || !state.hasNewer) return
        loadNewerJob = viewModelScope.launch {
            val start = (newerOffset - PAGE_SIZE).coerceAtLeast(0)
            val count = newerOffset - start
            if (count <= 0) {
                _uiState.update { it.copy(loadingNewer = false, hasNewer = false) }
                return@launch
            }
            _uiState.update { it.copy(loadingNewer = true) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    repository.requireDatabase().getMessages(talker, count, start)
                }
            }
            result.onSuccess { newer ->
                newerOffset = start
                _uiState.update { current ->
                    current.copy(
                        messages = current.messages + newer,
                        loadingNewer = false,
                        hasNewer = newerOffset > 0,
                    )
                }
                prefetchAvatars(newer, state.isGroup, state.selfUsername)
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                _uiState.update { it.copy(loadingNewer = false) }
            }
        }
    }

    fun buildExportQuery(): ExportQuery = with(_uiState.value) {
        ExportQuery(
            talkers = listOf(talker),
            fileStem = "聊天记录_$displayName",
        )
    }

    private fun prefetchAvatars(messages: List<ChatMessage>, isGroup: Boolean, selfUsername: String?) {
        val names = buildList {
            add(talker)
            if (isGroup) messages.forEach { msg -> msg.senderId?.let(::add) }
            selfUsername?.let(::add)
        }.distinct()
        val stickerIds = messages.mapNotNull { msg ->
            msg.sticker?.md5?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct()
        if (names.isEmpty() && stickerIds.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    if (names.isNotEmpty()) mediaRepository.prefetchAvatars(names)
                    if (stickerIds.isNotEmpty()) mediaRepository.prefetchStickers(stickerIds)
                }
            }
        }
    }

    private data class InitialLoad(
        val summary: com.wetrace.app.data.model.ConversationSummary,
        val page: List<ChatMessage>,
        val total: Int,
        val startOffset: Int,
        val locatedTarget: Long?,
    )

    companion object {
        const val PAGE_SIZE = 60
    }
}
