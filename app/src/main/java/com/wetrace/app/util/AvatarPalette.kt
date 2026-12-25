package com.wetrace.app.util

import java.util.Locale

object AvatarPalette {
    /** 头像渐变色对（起始色、结束色），按会话标识稳定取色。 */
    val gradients: List<Pair<Long, Long>> = listOf(
        0xFF0F6B57L to 0xFF2FA98C,
        0xFFB86B2BL to 0xFFE0A458,
        0xFF3B5B92L to 0xFF6C8FD0,
        0xFF7A4B8CL to 0xFFB07CC6,
        0xFF9A3F4FL to 0xFFD97786,
        0xFF2E6F7AL to 0xFF5CB3BF,
        0xFF5B6E2FL to 0xFF9CB85C,
        0xFF8A5A2BL to 0xFFC9935A,
    )

    fun colorsFor(seed: String): Pair<Long, Long> {
        if (seed == "self") return gradients.first()
        val index = (seed.hashCode() and 0x7FFFFFFF) % gradients.size
        return gradients[index]
    }

    fun initial(name: String, isGroup: Boolean): String {
        if (isGroup) return "群"
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "?"
        val first = trimmed.codePointAt(0)
        return String(Character.toChars(first)).uppercase(Locale.getDefault())
    }

    fun hex(color: Long): String = String.format(Locale.US, "#%06X", color and 0xFFFFFF)
}
