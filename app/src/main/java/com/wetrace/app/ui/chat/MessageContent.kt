package com.wetrace.app.ui.chat

import android.graphics.Bitmap
import androidx.core.net.toUri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.wetrace.app.data.media.EmojiCatalog
import com.wetrace.app.data.media.EmojiSegment
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.media.StickerMedia
import com.wetrace.app.data.model.ChatMessage
import com.wetrace.app.data.model.ImageContent
import com.wetrace.app.data.model.MessageKind
import com.wetrace.app.data.model.VideoContent
import com.wetrace.app.ui.components.messageKindIcon
import com.wetrace.app.ui.media.MediaLoad
import com.wetrace.app.ui.media.StickerMediaImage
import com.wetrace.app.ui.media.rememberMediaLoad
import com.wetrace.app.ui.media.rememberMediaRepository
import com.wetrace.app.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private data class BubblePalette(
    val container: Color,
    val content: Color,
    val border: BorderStroke?,
    val muted: Color,
)

@Composable
private fun bubblePalette(own: Boolean): BubblePalette {
    val scheme = MaterialTheme.colorScheme
    return if (own) {
        BubblePalette(
            container = scheme.primary,
            content = scheme.onPrimary,
            border = null,
            muted = scheme.onPrimary.copy(alpha = 0.78f),
        )
    } else {
        BubblePalette(
            container = scheme.surface,
            content = scheme.onSurface,
            border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.7f)),
            muted = scheme.onSurfaceVariant,
        )
    }
}

private fun bubbleShape(own: Boolean) = if (own) {
    RoundedCornerShape(topStart = 20.dp, topEnd = 6.dp, bottomStart = 20.dp, bottomEnd = 20.dp)
} else {
    RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 20.dp)
}

@Composable
fun MessageBubble(
    message: ChatMessage,
    own: Boolean,
    media: MediaRepository?,
    voiceController: VoicePlaybackController,
    onOpenImage: (ChatMessage) -> Unit,
    onOpenVideo: (ChatMessage) -> Unit,
) {
    val app = message.app
    when {
        media == null -> TextBubble(message, own)
        message.kind == MessageKind.IMAGE && message.image != null ->
            ImageMessage(message, media) { onOpenImage(message) }
        message.kind == MessageKind.VIDEO && message.video != null ->
            VideoMessage(message, media) { onOpenVideo(message) }
        message.kind == MessageKind.VOICE && message.voice != null ->
            VoiceMessage(message, own, media, voiceController)
        message.kind == MessageKind.STICKER && message.sticker != null ->
            StickerMessage(message, own, media)
        app != null && app.appType == 57 -> QuoteMessage(message, own)
        app != null && app.isLink -> LinkCard(message, own, media)
        app != null && app.isMiniProgram -> MiniProgramCard(message, own, media)
        app != null && app.isFile -> FileCard(message, own)
        app != null && app.isChatHistory -> ChatHistoryCard(message, own)
        app != null && app.isTransfer -> TransferCard(message, own)
        app != null && app.isChannel -> ChannelCard(message, own)
        app != null && app.isSolitaire -> TextBubble(message, own, overrideText = app.title.ifBlank { message.text })
        else -> TextBubble(message, own)
    }
}

@Composable
private fun TextBubble(
    message: ChatMessage,
    own: Boolean,
    modifier: Modifier = Modifier,
    overrideText: String? = null,
    hint: String? = null,
) {
    val palette = bubblePalette(own)
    Surface(
        modifier = modifier,
        shape = bubbleShape(own),
        color = palette.container,
        contentColor = palette.content,
        border = palette.border,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            messageKindIcon(message.kind)?.let { icon ->
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (own) palette.content.copy(alpha = 0.85f) else MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(17.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            Column {
                SelectionContainer {
                    EmojiText(
                        text = overrideText ?: message.text,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
                        color = palette.content,
                    )
                }
                if (!hint.isNullOrBlank()) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.muted,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

/**
 * 渲染聊天文本，并把微信内置表情标记（`[裂开]`、`[微笑]`、`/::)` 等）替换为内联表情图片。
 * 表情资源直接从微信目录读取到内存并缓存；未识别或加载中的标记保持原样显示。
 */
@Composable
fun EmojiText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val media = rememberMediaRepository()
    var catalog by remember { mutableStateOf<EmojiCatalog?>(null) }
    LaunchedEffect(media) {
        catalog = if (media == null) null else runCatching { media.emojiCatalog() }.getOrNull()
    }
    val currentCatalog = catalog
    val segments = remember(text, currentCatalog) {
        currentCatalog?.split(text) ?: listOf(EmojiSegment.Text(text))
    }
    val refs = remember(segments) {
        segments.filterIsInstance<EmojiSegment.Emoji>().map { it.ref }.distinctBy { it.key }
    }
    var bitmaps by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    LaunchedEffect(refs, media) {
        if (media == null || refs.isEmpty()) {
            bitmaps = emptyMap()
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) {
            refs.mapNotNull { ref ->
                val bitmap = runCatching { media.emojiBitmap(ref) }.getOrNull() ?: return@mapNotNull null
                ref.key to bitmap.asImageBitmap()
            }.toMap()
        }
        bitmaps = loaded
    }
    if (refs.isEmpty()) {
        Text(
            text = text,
            style = style,
            color = color,
            modifier = modifier,
            maxLines = maxLines,
            overflow = overflow,
        )
        return
    }
    val loadedMap = bitmaps
    val annotated = remember(segments, loadedMap) {
        buildAnnotatedString {
            for (segment in segments) {
                when (segment) {
                    is EmojiSegment.Text -> append(segment.text)
                    is EmojiSegment.Emoji -> {
                        if (loadedMap.containsKey(segment.ref.key)) {
                            appendInlineContent(segment.ref.key, segment.token)
                        } else {
                            append(segment.token)
                        }
                    }
                }
            }
        }
    }
    val emojiSize = if (style.fontSize.isSp) (style.fontSize.value * 1.45f).sp else 22.sp
    val inlineContent = remember(loadedMap, emojiSize) {
        loadedMap.mapValues { (_, image) ->
            InlineTextContent(
                Placeholder(
                    width = emojiSize,
                    height = emojiSize,
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                ),
            ) {
                Image(
                    bitmap = image,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
    Text(
        text = annotated,
        inlineContent = inlineContent,
        style = style,
        color = color,
        modifier = modifier,
        maxLines = maxLines,
        overflow = overflow,
    )
}

@Composable
private fun ImageMessage(message: ChatMessage, media: MediaRepository, onOpen: () -> Unit) {
    val image = message.image ?: return
    val hash = image.hash
    val thumb by rememberMediaLoad(hash?.let { "thumb:$it" }, 720) { media.imageThumbBytes(hash) }
    val original by rememberMediaLoad(hash?.let { "orig:$it" }, 1800) { media.imageOriginalBytes(hash) }
    val bitmap = (original as? MediaLoad.Ready)?.bitmap ?: (thumb as? MediaLoad.Ready)?.bitmap
    val loading = thumb is MediaLoad.Loading || original is MediaLoad.Loading
    val ratio = when {
        image.width > 0 && image.height > 0 -> image.width.toFloat() / image.height
        bitmap != null && bitmap.height > 0 -> bitmap.width.toFloat() / bitmap.height
        else -> 4f / 3f
    }.coerceIn(0.5f, 1.8f)
    val width = 208.dp
    val height = (width / ratio).coerceIn(96.dp, 280.dp)
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (hash != null) Modifier.clickable(onClick = onOpen) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "图片",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (loading && hash != null) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(26.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (hash == null) "图片无法显示" else "图片未下载",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun VideoMessage(message: ChatMessage, media: MediaRepository, onOpen: () -> Unit) {
    val video = message.video ?: return
    val fileName = video.fileName.ifBlank { video.thumbName.orEmpty() }
    val thumb by rememberMediaLoad(fileName.takeIf { it.isNotBlank() }?.let { "vthumb:$it" }, 720) {
        media.videoThumbBytes(fileName)
    }
    Box(
        modifier = Modifier
            .width(220.dp)
            .height(140.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF1C2420))
            .clickable(enabled = fileName.isNotBlank(), onClick = onOpen),
        contentAlignment = Alignment.Center,
    ) {
        val ready = thumb as? MediaLoad.Ready
        if (ready != null) {
            Image(
                bitmap = ready.bitmap.asImageBitmap(),
                contentDescription = "视频封面",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.48f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = "播放视频",
                tint = Color.White,
                modifier = Modifier.size(30.dp),
            )
        }
        if (video.durationSeconds > 0) {
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.55f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp),
            ) {
                Text(
                    text = formatVideoDuration(video.durationSeconds),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        if (fileName.isBlank()) {
            Text(
                text = "视频文件缺失",
                color = Color.White.copy(alpha = 0.75f),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
            )
        }
    }
}

@Composable
private fun VoiceMessage(
    message: ChatMessage,
    own: Boolean,
    media: MediaRepository,
    controller: VoicePlaybackController,
) {
    val voice = message.voice ?: return
    val palette = bubblePalette(own)
    val playing = controller.playingId == message.id
    val preparing = controller.preparingId == message.id
    val enabled = voice.fileName.isNotBlank()
    val seconds = voice.durationSeconds
    val width = (100f + seconds.coerceIn(0, 60) * 2.2f).coerceAtMost(220f).dp
    val accent = if (own) palette.content else MaterialTheme.colorScheme.primary
    val track = if (own) palette.content.copy(alpha = 0.25f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    Surface(
        shape = bubbleShape(own),
        color = palette.container,
        contentColor = palette.content,
        border = palette.border,
        modifier = Modifier
            .width(width)
            .then(
                if (enabled) {
                    Modifier.clickable { controller.toggle(message.id, voice.fileName, media, voice.durationMs) }
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (preparing) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = accent)
            } else {
                Icon(
                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playing) "暂停语音" else "播放语音",
                    tint = if (enabled) accent else accent.copy(alpha = 0.4f),
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (seconds > 0) "$seconds″" else "语音",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.content,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.weight(1f))
            if (playing) {
                Box(
                    modifier = Modifier
                        .width(42.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(track),
                ) {
                    val progress = controller.progress
                    if (progress > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .fillMaxHeight()
                                .background(accent),
                        )
                    }
                }
            } else if (!enabled) {
                Text(
                    text = "未下载",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.muted,
                )
            }
        }
    }
}

@Composable
private fun StickerMessage(message: ChatMessage, own: Boolean, media: MediaRepository) {
    val sticker = message.sticker ?: return
    val md5 = sticker.md5
    var reloadKey by remember(md5) { mutableIntStateOf(0) }
    var loaded by remember(md5) { mutableStateOf(false) }
    var mediaState by remember(md5) { mutableStateOf<StickerMedia?>(null) }

    LaunchedEffect(md5, media, reloadKey) {
        loaded = false
        mediaState = null
        if (md5.isBlank()) {
            loaded = true
            return@LaunchedEffect
        }
        val first = withContext(Dispatchers.IO) {
            runCatching { media.stickerMedia(md5, sticker.remoteUrls) }.getOrNull()
        }
        mediaState = first
        loaded = true
        if (first == null) {
            // 微信可能稍后才把表情文件下载到本机；静默重试几次，文件出现后自动替换占位气泡。
            for (delayMs in STICKER_RETRY_DELAYS) {
                delay(delayMs)
                val retry = withContext(Dispatchers.IO) {
                    runCatching { media.stickerMedia(md5, sticker.remoteUrls) }.getOrNull()
                }
                if (retry != null) {
                    mediaState = retry
                    break
                }
            }
        }
    }

    val currentMedia = mediaState
    if (loaded && currentMedia != null) {
        val (width, height) = stickerSize(sticker.width, sticker.height)
        StickerMediaImage(
            media = currentMedia,
            modifier = Modifier
                .size(width.dp, height.dp)
                .clip(RoundedCornerShape(10.dp)),
        )
    } else if (!loaded) {
        Box(
            modifier = Modifier
                .size(120.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    } else {
        TextBubble(
            message = message,
            own = own,
            modifier = Modifier.clickable { reloadKey++ },
            hint = "表情未缓存 · 点击重试",
        )
    }
}

private val STICKER_RETRY_DELAYS = longArrayOf(1_500L)

private fun stickerSize(width: Int, height: Int): Pair<Float, Float> {
    val max = 140f
    if (width <= 0 || height <= 0) return 120f to 120f
    val ratio = width.toFloat() / height
    return if (ratio >= 1f) {
        max to (max / ratio).coerceAtLeast(48f)
    } else {
        (max * ratio).coerceAtLeast(48f) to max
    }
}

@Composable
private fun AppCardSurface(
    own: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val palette = bubblePalette(own)
    val shape = bubbleShape(own)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            shape = shape,
            color = palette.container,
            contentColor = palette.content,
            border = palette.border,
            modifier = modifier,
        ) { content() }
    } else {
        Surface(
            shape = shape,
            color = palette.container,
            contentColor = palette.content,
            border = palette.border,
            modifier = modifier,
        ) { content() }
    }
}

@Composable
private fun AppThumbnail(hash: String?, media: MediaRepository, size: Dp, fallbackIcon: ImageVector) {
    val state by rememberMediaLoad(hash?.let { "appthumb:$it" }, 480) { media.appThumbBytes(hash) }
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        val ready = state as? MediaLoad.Ready
        if (ready != null) {
            Image(
                bitmap = ready.bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(size * 0.42f),
            )
        }
    }
}

@Composable
private fun LinkCard(message: ChatMessage, own: Boolean, media: MediaRepository) {
    val app = message.app ?: return
    val palette = bubblePalette(own)
    val uriHandler = LocalUriHandler.current
    val url = app.url.trim()
    val open: (() -> Unit)? = if (url.startsWith("http://") || url.startsWith("https://")) {
        { runCatching { uriHandler.openUri(url) } }
    } else {
        null
    }
    AppCardSurface(own = own, modifier = Modifier.widthIn(max = 300.dp), onClick = open) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                EmojiText(
                    text = app.title.ifBlank { "[链接]" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.content,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (app.description.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    EmojiText(
                        text = app.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        tint = palette.muted,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = hostOf(url).ifBlank { "链接" },
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (app.thumbHash != null) {
                Spacer(Modifier.width(10.dp))
                AppThumbnail(app.thumbHash, media, 64.dp, Icons.Rounded.Link)
            }
        }
    }
}

@Composable
private fun MiniProgramCard(message: ChatMessage, own: Boolean, media: MediaRepository) {
    val app = message.app ?: return
    val palette = bubblePalette(own)
    AppCardSurface(own = own, modifier = Modifier.widthIn(max = 300.dp)) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                EmojiText(
                    text = app.title.ifBlank { "[小程序]" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.content,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (app.description.isNotBlank() && app.description != app.title) {
                    Spacer(Modifier.height(4.dp))
                    EmojiText(
                        text = app.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (own) Color.White.copy(alpha = 0.18f) else MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = "小程序",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (own) Color.White else MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    if (app.source.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = app.source,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            AppThumbnail(app.thumbHash, media, 60.dp, Icons.Rounded.Apps)
        }
    }
}

@Composable
private fun FileCard(message: ChatMessage, own: Boolean) {
    val app = message.app ?: return
    val palette = bubblePalette(own)
    AppCardSurface(own = own, modifier = Modifier.widthIn(max = 300.dp)) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (own) Color.White.copy(alpha = 0.16f) else MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.InsertDriveFile,
                    contentDescription = null,
                    tint = if (own) Color.White else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                EmojiText(
                    text = app.title.ifBlank { "[文件]" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.content,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                val meta = buildString {
                    if (app.totalLen > 0) append(Formatters.formatBytes(app.totalLen))
                    if (app.fileExt.isNotBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(app.fileExt.uppercase(Locale.US))
                    }
                }
                Text(
                    text = meta.ifBlank { "文件" },
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.muted,
                )
            }
        }
    }
}

@Composable
private fun ChatHistoryCard(message: ChatMessage, own: Boolean) {
    val app = message.app ?: return
    val palette = bubblePalette(own)
    AppCardSurface(own = own, modifier = Modifier.widthIn(max = 300.dp)) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.ChatBubbleOutline,
                    contentDescription = null,
                    tint = if (own) Color.White else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                EmojiText(
                    text = app.title.ifBlank { "聊天记录" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (app.description.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                EmojiText(
                    text = app.description,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                    color = palette.muted,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun TransferCard(message: ChatMessage, own: Boolean) {
    val app = message.app ?: return
    val palette = bubblePalette(own)
    AppCardSurface(own = own, modifier = Modifier.widthIn(max = 300.dp)) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFE0A458)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                EmojiText(
                    text = app.title.ifBlank { app.label },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (app.description.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    EmojiText(
                        text = app.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.muted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelCard(message: ChatMessage, own: Boolean) {
    val app = message.app ?: return
    val palette = bubblePalette(own)
    AppCardSurface(own = own, modifier = Modifier.widthIn(max = 300.dp)) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (own) Color.White.copy(alpha = 0.16f) else MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Videocam,
                    contentDescription = null,
                    tint = if (own) Color.White else MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                EmojiText(
                    text = app.title.ifBlank { "视频号" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.content,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (app.description.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    EmojiText(
                        text = app.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuoteMessage(message: ChatMessage, own: Boolean) {
    val app = message.app ?: return
    val palette = bubblePalette(own)
    val quote = app.quote
    val mainText = app.title.ifBlank { app.description }.ifBlank { message.text }
    AppCardSurface(own = own, modifier = Modifier.widthIn(max = 320.dp)) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            if (mainText.isNotBlank()) {
                SelectionContainer {
                    EmojiText(
                        text = mainText,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
                        color = palette.content,
                    )
                }
            }
            if (quote != null && (quote.senderName.isNotBlank() || quote.snippet.isNotBlank())) {
                if (mainText.isNotBlank()) Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (own) Color.White.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        if (quote.senderName.isNotBlank()) {
                            Text(
                                text = quote.senderName,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (own) Color.White.copy(alpha = 0.92f) else MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (quote.snippet.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            EmojiText(
                                text = quote.snippet,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                color = palette.muted,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ImageViewerDialog(image: ImageContent, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val media = rememberMediaRepository()
        val hash = image.hash
        val thumb by rememberMediaLoad(hash?.let { "view-thumb:$it" }, 1400) { media?.imageThumbBytes(hash) }
        val original by rememberMediaLoad(hash?.let { "view-orig:$it" }, 3200) { media?.imageOriginalBytes(hash) }
        val bitmap = (original as? MediaLoad.Ready)?.bitmap ?: (thumb as? MediaLoad.Ready)?.bitmap
        val loading = thumb is MediaLoad.Loading || original is MediaLoad.Loading
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            when {
                bitmap != null -> ZoomableImage(bitmap, Modifier.fillMaxSize())
                loading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = Color.White,
                )
                else -> Text(
                    text = "图片未下载或无法显示",
                    color = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    tint = Color.White,
                )
            }
            if (bitmap != null && original !is MediaLoad.Ready) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color.White.copy(alpha = 0.16f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 24.dp),
                ) {
                    Text(
                        text = if (thumb is MediaLoad.Ready) "当前为本机缩略图" else "加载中…",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ZoomableImage(bitmap: Bitmap, modifier: Modifier = Modifier) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier = modifier
            .clipToBounds()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    offset = if (scale > 1f) offset + pan else Offset.Zero
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "查看图片",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
        )
    }
}

@Composable
fun VideoPlayerDialog(video: VideoContent, onDismiss: () -> Unit) {
    val fileName = video.fileName.ifBlank { video.thumbName.orEmpty() }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val media = rememberMediaRepository()
        var loading by remember(fileName) { mutableStateOf(true) }
        var file by remember(fileName) { mutableStateOf<File?>(null) }
        LaunchedEffect(fileName, media) {
            loading = true
            file = if (media == null || fileName.isBlank()) {
                null
            } else {
                withContext(Dispatchers.IO) { runCatching { media.videoTempFile(fileName) }.getOrNull() }
            }
            loading = false
        }
        DisposableEffect(Unit) {
            onDispose { file?.delete() }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            val playable = file
            when {
                loading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = Color.White,
                )
                playable == null -> Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(36.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "视频文件不在本机或尚未下载",
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                else -> AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        VideoView(context).apply {
                            setVideoPath(playable.absolutePath)
                            val controller = MediaController(context)
                            controller.setAnchorView(this)
                            setMediaController(controller)
                            setOnPreparedListener { mp ->
                                mp.isLooping = false
                                start()
                                controller.show()
                            }
                            setOnErrorListener { _, _, _ -> true }
                        }
                    },
                    onRelease = { view -> runCatching { view.stopPlayback() } },
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    tint = Color.White,
                )
            }
        }
    }
}

private fun formatVideoDuration(seconds: Int): String {
    return if (seconds >= 60) {
        String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    } else {
        "${seconds}″"
    }
}

private fun hostOf(url: String): String {
    if (url.isBlank()) return ""
    return runCatching { url.toUri().host.orEmpty() }.getOrDefault("")
}
