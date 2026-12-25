package com.wetrace.app.ui.chat

import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.model.ChatMessage
import com.wetrace.app.data.model.ImageContent
import com.wetrace.app.data.model.MessageKind
import com.wetrace.app.data.model.VideoContent
import com.wetrace.app.ui.AppViewModelFactory
import com.wetrace.app.ui.components.WeAvatar
import com.wetrace.app.ui.export.ExportFormatSheet
import com.wetrace.app.ui.export.ExportViewModel
import com.wetrace.app.ui.media.rememberMediaRepository
import com.wetrace.app.util.Formatters
import java.time.LocalDate

private sealed interface ChatListItem {
    val key: String

    data class DayHeader(val label: String, override val key: String) : ChatListItem
    data class MessageItem(val message: ChatMessage, override val key: String) : ChatListItem
}

private fun buildChatListItems(messages: List<ChatMessage>): List<ChatListItem> {
    val result = ArrayList<ChatListItem>(messages.size + 8)
    var lastDay: LocalDate? = null
    for (message in messages) {
        val day = Formatters.dayKey(message.timestamp)
        if (day != lastDay) {
            result += ChatListItem.DayHeader(
                label = Formatters.formatDayLabel(message.timestamp),
                key = "day-$day",
            )
            lastDay = day
        }
        result += ChatListItem.MessageItem(message = message, key = "msg-${message.id}")
    }
    return result
}

@Composable
fun ChatDetailScreen(
    exportViewModel: ExportViewModel,
    onBack: () -> Unit,
) {
    val viewModel: ChatDetailViewModel = viewModel(factory = AppViewModelFactory)
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val items = remember(state.messages) { buildChatListItems(state.messages) }
    var didInitialScroll by rememberSaveable(state.talker) { mutableStateOf(false) }
    var showFormatSheet by rememberSaveable { mutableStateOf(false) }
    val mediaRepository = rememberMediaRepository()
    val scope = rememberCoroutineScope()
    val voiceController = remember(scope) { VoicePlaybackController(scope) }
    val context = LocalContext.current
    var viewerImage by remember { mutableStateOf<ImageContent?>(null) }
    var playerVideo by remember { mutableStateOf<VideoContent?>(null) }

    DisposableEffect(voiceController) {
        onDispose { voiceController.release() }
    }
    val voiceError = voiceController.error
    LaunchedEffect(voiceError) {
        if (voiceError != null) {
            Toast.makeText(context, voiceError, Toast.LENGTH_SHORT).show()
            voiceController.clearError()
        }
    }
    LaunchedEffect(state.talker) {
        voiceController.stop()
        viewerImage = null
        playerVideo = null
    }

    LaunchedEffect(state.loading, state.error, items.size, state.talker) {
        if (!didInitialScroll && !state.loading && state.error == null && items.isNotEmpty()) {
            // 从搜索结果进入时滚动到命中的消息（上方留一条作为上下文），否则停留在最新消息。
            val targetId = state.scrollTargetId
            val targetIndex = if (targetId != null) {
                items.indexOfFirst { it.key == "msg-$targetId" }
            } else {
                -1
            }
            if (targetIndex >= 0) {
                listState.scrollToItem((targetIndex - 1).coerceAtLeast(0))
            } else {
                listState.scrollToItem(items.lastIndex)
            }
            didInitialScroll = true
        }
    }

    val shouldLoadOlder by remember {
        derivedStateOf {
            val firstVisible = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.index ?: Int.MAX_VALUE
            firstVisible <= 3
        }
    }
    LaunchedEffect(shouldLoadOlder, state.hasMore, state.loadingOlder, state.loading) {
        if (shouldLoadOlder && state.hasMore && !state.loadingOlder && !state.loading) {
            viewModel.loadOlder()
        }
    }

    val shouldLoadNewer by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= 0 && info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(shouldLoadNewer, state.hasNewer, state.loadingNewer, state.loading) {
        if (shouldLoadNewer && state.hasNewer && !state.loadingNewer && !state.loading) {
            viewModel.loadNewer()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ChatTopBar(
                state = state,
                onBack = onBack,
                onExport = { if (state.total > 0) showFormatSheet = true },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when {
                state.loading -> ChatLoading()
                state.error != null -> ChatError(message = state.error.orEmpty(), onRetry = viewModel::loadInitial)
                items.isEmpty() -> ChatEmpty()
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (state.loadingOlder) {
                        item(key = "loading-older") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "正在加载更早的消息…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else if (!state.hasMore) {
                        item(key = "start-of-chat") {
                            Text(
                                text = "已到达会话起点",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                            )
                        }
                    }
                    items(items, key = { it.key }) { item ->
                        when (item) {
                            is ChatListItem.DayHeader -> DaySeparator(item.label)
                            is ChatListItem.MessageItem -> MessageRow(
                                message = item.message,
                                isGroup = state.isGroup,
                                selfUsername = state.selfUsername,
                                media = mediaRepository,
                                voiceController = voiceController,
                                highlighted = state.highlightMessageId == item.message.id,
                                onOpenImage = { viewerImage = it.image },
                                onOpenVideo = { playerVideo = it.video },
                            )
                        }
                    }
                    if (state.loadingNewer) {
                        item(key = "loading-newer") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "正在加载更新的消息…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFormatSheet) {
        ExportFormatSheet(
            title = "导出这个会话",
            subtitle = "${state.displayName} · ${Formatters.formatCount(state.total)} 条消息",
            onDismiss = { showFormatSheet = false },
            onExport = { format ->
                showFormatSheet = false
                exportViewModel.start(viewModel.buildExportQuery(), format)
            },
        )
    }

    viewerImage?.let { image ->
        ImageViewerDialog(image = image, onDismiss = { viewerImage = null })
    }
    playerVideo?.let { video ->
        VideoPlayerDialog(video = video, onDismiss = { playerVideo = null })
    }
}

@Composable
private fun ChatTopBar(
    state: ChatDetailUiState,
    onBack: () -> Unit,
    onExport: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                }
                WeAvatar(
                    name = state.displayName.ifBlank { "聊" },
                    seed = state.talker,
                    isGroup = state.isGroup,
                    size = 38.dp,
                    corner = 12.dp,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.displayName.ifBlank { "聊天记录" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${Formatters.formatCount(state.total)} 条消息 · ${if (state.isGroup) "群聊" else "单聊"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onExport, enabled = state.total > 0) {
                    Icon(Icons.Rounded.FileDownload, contentDescription = "导出此会话")
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        }
    }
}

@Composable
private fun DaySeparator(label: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun MessageRow(
    message: ChatMessage,
    isGroup: Boolean,
    selfUsername: String?,
    media: MediaRepository?,
    voiceController: VoicePlaybackController,
    highlighted: Boolean = false,
    onOpenImage: (ChatMessage) -> Unit,
    onOpenVideo: (ChatMessage) -> Unit,
) {
    if (message.kind == MessageKind.SYSTEM) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 320.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.75f),
            ) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.labelSmall.copy(lineHeight = 17.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
        return
    }

    val own = message.isSend
    val rowModifier = if (highlighted) {
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f))
            .padding(horizontal = 4.dp, vertical = 5.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    }
    Row(
        modifier = rowModifier,
        horizontalArrangement = if (own) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        if (!own) {
            WeAvatar(
                name = message.senderName,
                seed = message.senderId ?: message.talker,
                isGroup = false,
                size = 36.dp,
                corner = 12.dp,
                username = message.senderId ?: message.talker,
            )
            Spacer(Modifier.width(8.dp))
        }
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .widthIn(max = 340.dp),
            horizontalAlignment = if (own) Alignment.End else Alignment.Start,
        ) {
            Row(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .padding(bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!own && isGroup) {
                    Text(
                        text = message.senderName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 140.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = Formatters.formatClock(message.timestamp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                )
            }
            MessageBubble(
                message = message,
                own = own,
                media = media,
                voiceController = voiceController,
                onOpenImage = onOpenImage,
                onOpenVideo = onOpenVideo,
            )
        }
        if (own) {
            Spacer(Modifier.width(8.dp))
            WeAvatar(
                name = "我",
                seed = "self",
                isGroup = false,
                size = 36.dp,
                corner = 12.dp,
                username = selfUsername,
            )
        }
    }
}

@Composable
private fun ChatLoading() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 3.dp)
        Spacer(Modifier.height(14.dp))
        Text(
            text = "正在读取聊天记录…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ChatError(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(38.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text("无法读取聊天记录", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRetry, shape = RoundedCornerShape(16.dp)) { Text("重试") }
    }
}

@Composable
private fun ChatEmpty() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "这个会话没有可显示的消息",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
