package com.wetrace.app.ui.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.ViewGroup
import android.widget.ImageView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.wetrace.app.WeTraceApplication
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.media.StickerMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

@Composable
fun rememberMediaRepository(): MediaRepository? {
    val context = LocalContext.current
    return remember(context) {
        (context.applicationContext as? WeTraceApplication)?.container?.mediaRepository
    }
}

/** 轻量 LRU 缓存，避免滚动时重复解码同一张头像、缩略图或表情。 */
private object BitmapCache {
    private val cache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(key: String): Bitmap? = cache.get(key)
    fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
    }
}

/** 从内存字节解码位图（按 [maxDimension] 降采样）；不落盘，直接使用 root 读入的原始字节。 */
suspend fun decodeBitmapBytes(bytes: ByteArray, maxDimension: Int, cacheKey: String? = null): Bitmap? =
    withContext(Dispatchers.IO) {
        val key = "${cacheKey ?: bytes.contentHashCode()}:$maxDimension"
        BitmapCache.get(key)?.let { return@withContext it }
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxSide / sample > maxDimension * 2) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }.getOrNull()?.also { bitmap -> BitmapCache.put(key, bitmap) }
    }

/** 异步媒体加载状态：区分“仍在读取”与“本机确实没有该文件”。 */
sealed interface MediaLoad {
    data object Loading : MediaLoad
    data object Missing : MediaLoad
    data class Ready(val bitmap: Bitmap) : MediaLoad
}

@Composable
fun rememberMediaLoad(
    key: Any?,
    maxDimension: Int,
    loader: suspend () -> ByteArray?,
): State<MediaLoad> {
    val media = rememberMediaRepository()
    return produceState<MediaLoad>(initialValue = MediaLoad.Loading, key, media) {
        value = MediaLoad.Loading
        if (key == null || media == null) {
            value = MediaLoad.Missing
            return@produceState
        }
        val bytes = runCatching { loader() }.getOrNull()
        if (bytes == null) {
            value = MediaLoad.Missing
            return@produceState
        }
        val bitmap = decodeBitmapBytes(bytes, maxDimension, key.toString())
        value = if (bitmap != null) MediaLoad.Ready(bitmap) else MediaLoad.Missing
    }
}

/**
 * 显示内存中的静态图或 GIF（表情包）。使用平台 ImageDecoder，GIF 会通过 AnimatedImageDrawable 自动播放。
 */
@Composable
fun AnimatedBytesImage(
    bytes: ByteArray?,
    modifier: Modifier = Modifier,
) {
    val drawable by produceState<Drawable?>(initialValue = null, bytes?.contentHashCode()) {
        value = null
        val current = bytes ?: return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(current)))
            }.getOrNull()
        }
    }
    val current = drawable
    if (current == null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        return
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            ImageView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
            }
        },
        update = { view ->
            if (view.drawable !== current) {
                view.setImageDrawable(current)
                (current as? Animatable)?.start()
            }
        },
        onRelease = { view ->
            (view.drawable as? Animatable)?.stop()
            view.setImageDrawable(null)
        },
    )
}

/**
 * 显示表情资源：明文图片（PNG/JPEG/动画 GIF）直接从内存解码；
 * WXGF/HEVC 解码出的帧序列按约 10fps 循环播放。
 */
@Composable
fun StickerMediaImage(
    media: StickerMedia,
    modifier: Modifier = Modifier,
) {
    when (media) {
        is StickerMedia.Plain -> AnimatedBytesImage(media.bytes, modifier)
        is StickerMedia.Frames -> {
            val frames = remember(media) { media.frames.map { it.asImageBitmap() } }
            if (frames.size <= 1) {
                Image(
                    bitmap = frames.first(),
                    contentDescription = "表情",
                    contentScale = ContentScale.Fit,
                    modifier = modifier,
                )
                return
            }
            var index by remember(frames) { mutableIntStateOf(0) }
            LaunchedEffect(frames, media.frameDurationMs) {
                val interval = media.frameDurationMs.coerceIn(40, 400).toLong()
                while (true) {
                    delay(interval)
                    index = (index + 1) % frames.size
                }
            }
            Image(
                bitmap = frames[index.coerceIn(0, frames.lastIndex)],
                contentDescription = "表情",
                contentScale = ContentScale.Fit,
                modifier = modifier,
            )
        }
    }
}
