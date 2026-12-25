package com.wetrace.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wetrace.app.ui.media.decodeBitmapBytes
import com.wetrace.app.ui.media.rememberMediaRepository
import com.wetrace.app.util.AvatarPalette

/**
 * 头像组件：优先直接读取微信账号目录中的真实头像字节（只读、不复制文件），
 * 加载中、加载失败或演示数据缺失时回退为渐变首字头像。
 */
@Composable
fun WeAvatar(
    name: String,
    seed: String,
    isGroup: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    corner: Dp = 16.dp,
    username: String? = null,
) {
    val colors = remember(seed) { AvatarPalette.colorsFor(seed) }
    val initial = remember(name, isGroup) { AvatarPalette.initial(name, isGroup) }
    val shape = RoundedCornerShape(corner)
    val media = rememberMediaRepository()
    val lookup = username?.takeIf { it.isNotBlank() } ?: seed

    val bitmap by produceState<ImageBitmap?>(initialValue = null, lookup, media) {
        value = null
        if (media == null || lookup.isBlank()) return@produceState
        val bytes = runCatching { media.avatarBytes(lookup) }.getOrNull() ?: return@produceState
        val decoded = decodeBitmapBytes(bytes, 256, "avatar:$lookup")
        if (decoded != null) value = decoded.asImageBitmap()
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(Brush.linearGradient(listOf(Color(colors.first), Color(colors.second)))),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = initial,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.36f).coerceIn(11f, 26f).sp,
                maxLines = 1,
            )
        }
    }
}
