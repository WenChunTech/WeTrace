package com.wetrace.app.data.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.core.graphics.scale
import com.wetrace.app.data.db.ChatDatabase
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.remote.RemoteMediaUploader
import java.io.ByteArrayOutputStream

/**
 * 导出时按用户名直接读取微信头像字节（只读、不复制文件），供 HTML / SVG 内嵌与 PNG 长图绘制复用。
 * 每个用户名只解析一次；头像缺失时返回 null，由调用方回退为渐变首字头像。
 * 配置了媒体服务器时，头像会先上传并返回远程地址；上传失败则回退为内嵌 data URI。
 */
class AvatarStore(
    private val media: MediaRepository?,
    private val database: ChatDatabase,
    private val remote: RemoteMediaUploader? = null,
) {
    private val selfName: String? by lazy { runCatching { database.selfUsername() }.getOrNull() }
    private val uris = HashMap<String, String?>()
    private val jpegs = HashMap<String, ByteArray?>()
    private val bitmaps = HashMap<String, Bitmap?>()

    fun selfUsername(): String? = selfName

    /** 某条消息对应的头像用户名：自己 / 群成员 / 单聊对象。 */
    fun usernameFor(talker: String, isGroup: Boolean, isSend: Boolean, senderId: String?): String? = when {
        isSend -> selfName
        isGroup -> senderId?.trim()?.takeIf { it.isNotEmpty() } ?: talker
        else -> talker
    }

    /**
     * 头像地址：配置媒体服务器时返回远程 URL（JPEG，最长边 128px），否则返回内嵌的 base64 data URI。
     */
    suspend fun uri(username: String?): String? {
        val name = username?.trim().orEmpty()
        if (name.isEmpty()) return null
        if (uris.containsKey(name)) return uris[name]
        val bytes = jpegBytes(name)
        val uri = if (bytes == null) {
            null
        } else {
            val uploaded = remote?.upload(
                key = "avatar:$name",
                bytes = bytes,
                kind = "avatar",
                name = "avatar_${RemoteMediaUploader.md5Hex(name).take(12)}.jpg",
                mimeHint = "image/jpeg",
            )
            uploaded ?: ("data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
        uris[name] = uri
        return uri
    }

    /** 头像 JPEG 字节（最长边 128px，质量 82），供远程上传与内嵌共用。 */
    suspend fun jpegBytes(username: String?): ByteArray? {
        val name = username?.trim().orEmpty()
        if (name.isEmpty()) return null
        if (jpegs.containsKey(name)) return jpegs[name]
        val bytes = decodeAvatar(name, maxSize = 128)?.let { bmp ->
            try {
                ByteArrayOutputStream().use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                    out.toByteArray()
                }
            } finally {
                bmp.recycle()
            }
        }?.takeIf { it.isNotEmpty() }
        jpegs[name] = bytes
        return bytes
    }

    /** 头像位图（最长边 maxSize px），用于 PNG 长图绘制；调用方不要回收，统一由 [recycle] 释放。 */
    suspend fun bitmap(username: String?, maxSize: Int = 160): Bitmap? {
        val name = username?.trim().orEmpty()
        if (name.isEmpty()) return null
        if (bitmaps.containsKey(name)) return bitmaps[name]
        val bmp = decodeAvatar(name, maxSize)
        bitmaps[name] = bmp
        return bmp
    }

    fun recycle() {
        bitmaps.values.forEach { bmp -> if (bmp != null && !bmp.isRecycled) bmp.recycle() }
        bitmaps.clear()
    }

    private suspend fun decodeAvatar(name: String, maxSize: Int): Bitmap? {
        val repo = media ?: return null
        val bytes = runCatching { repo.avatarBytes(name) }.getOrNull() ?: return null
        return decodeScaled(bytes, maxSize)
    }

    private fun decodeScaled(bytes: ByteArray, maxSize: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (w / 2 >= maxSize && h / 2 >= maxSize) {
            w /= 2
            h /= 2
            sample *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= maxSize) {
            decoded
        } else {
            val scale = maxSize.toFloat() / longest
            val scaled = decoded.scale(
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
            )
            if (scaled !== decoded) decoded.recycle()
            scaled
        }
    }.getOrNull()
}
