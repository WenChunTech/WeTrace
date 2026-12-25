package com.wetrace.app.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.ui.graphics.vector.ImageVector
import com.wetrace.app.data.model.MessageKind

fun messageKindIcon(kind: MessageKind): ImageVector? = when (kind) {
    MessageKind.IMAGE -> Icons.Rounded.Image
    MessageKind.VOICE -> Icons.Rounded.Mic
    MessageKind.VIDEO -> Icons.Rounded.Videocam
    MessageKind.STICKER -> Icons.Rounded.EmojiEmotions
    MessageKind.FILE -> Icons.AutoMirrored.Rounded.InsertDriveFile
    MessageKind.LINK -> Icons.Rounded.Link
    MessageKind.APP -> Icons.Rounded.Apps
    MessageKind.TEXT, MessageKind.SYSTEM, MessageKind.OTHER -> null
}
