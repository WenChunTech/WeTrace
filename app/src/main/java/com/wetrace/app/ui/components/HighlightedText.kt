package com.wetrace.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle

@Composable
fun HighlightedText(
    text: String,
    keyword: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = MaterialTheme.colorScheme.onSurface,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    val highlightBackground = MaterialTheme.colorScheme.tertiaryContainer
    val highlightColor = MaterialTheme.colorScheme.onTertiaryContainer
    val annotated = remember(text, keyword, highlightBackground, highlightColor) {
        buildHighlighted(text, keyword, highlightBackground, highlightColor)
    }
    Text(
        text = annotated,
        modifier = modifier,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = overflow,
    )
}

private fun buildHighlighted(
    text: String,
    keyword: String,
    background: Color,
    foreground: Color,
): AnnotatedString {
    val needle = keyword.trim()
    if (needle.isEmpty()) return AnnotatedString(text)
    val haystackLower = text.lowercase()
    val needleLower = needle.lowercase()
    if (needleLower.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var cursor = 0
        while (cursor < text.length) {
            val index = haystackLower.indexOf(needleLower, cursor)
            if (index < 0) {
                append(text.substring(cursor))
                break
            }
            if (index > cursor) append(text.substring(cursor, index))
            val end = (index + needleLower.length).coerceAtMost(text.length)
            withStyle(SpanStyle(background = background, color = foreground, fontWeight = FontWeight.Bold)) {
                append(text.substring(index, end))
            }
            cursor = end
        }
    }
}
