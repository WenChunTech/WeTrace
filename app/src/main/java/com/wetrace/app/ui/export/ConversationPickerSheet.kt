package com.wetrace.app.ui.export

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wetrace.app.data.model.ConversationSummary
import com.wetrace.app.ui.components.WeAvatar
import com.wetrace.app.ui.components.WeFilterChip
import com.wetrace.app.ui.components.WeSearchField
import com.wetrace.app.util.Formatters

private enum class PickerFilter(val label: String) {
    ALL("全部"),
    SELECTED("已选"),
    UNSELECTED("未选"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationPickerSheet(
    conversations: List<ConversationSummary>,
    initialSelected: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selected by remember { mutableStateOf(initialSelected.toSet()) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(PickerFilter.ALL) }
    val filtered = remember(conversations, query, filter, selected) {
        val keyword = query.trim()
        conversations.filter { conversation ->
            val matchesQuery = keyword.isEmpty() ||
                conversation.displayName.contains(keyword, ignoreCase = true) ||
                conversation.talker.contains(keyword, ignoreCase = true)
            val matchesFilter = when (filter) {
                PickerFilter.ALL -> true
                PickerFilter.SELECTED -> conversation.talker in selected
                PickerFilter.UNSELECTED -> conversation.talker !in selected
            }
            matchesQuery && matchesFilter
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
                .imePadding(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("选择会话", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "已选 ${selected.size} / ${conversations.size} 个",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }
            Spacer(Modifier.height(10.dp))
            WeSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索会话名称…",
                onClear = { query = "" },
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                WeFilterChip(
                    label = "${PickerFilter.ALL.label} ${conversations.size}",
                    selected = filter == PickerFilter.ALL,
                    onClick = { filter = PickerFilter.ALL },
                )
                WeFilterChip(
                    label = "${PickerFilter.SELECTED.label} ${selected.size}",
                    selected = filter == PickerFilter.SELECTED,
                    onClick = { filter = PickerFilter.SELECTED },
                )
                WeFilterChip(
                    label = "${PickerFilter.UNSELECTED.label} ${conversations.size - selected.size}",
                    selected = filter == PickerFilter.UNSELECTED,
                    onClick = { filter = PickerFilter.UNSELECTED },
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selected = selected + filtered.map { it.talker } }) {
                    Text("全选当前")
                }
                TextButton(onClick = { selected = selected - filtered.map { it.talker }.toSet() }) {
                    Text("取消当前")
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${filtered.size} 个会话",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 340.dp),
            ) {
                itemsIndexed(filtered, key = { _, item -> item.talker }) { index, conversation ->
                    val checked = conversation.talker in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selected = if (checked) selected - conversation.talker else selected + conversation.talker
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { value ->
                                selected = if (value) selected + conversation.talker else selected - conversation.talker
                            },
                        )
                        Spacer(Modifier.width(6.dp))
                        WeAvatar(
                            name = conversation.displayName,
                            seed = conversation.talker,
                            isGroup = conversation.isGroup,
                            size = 38.dp,
                            corner = 13.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = conversation.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${Formatters.formatCount(conversation.messageCount)} 条消息",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (index < filtered.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    }
                }
                if (filtered.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = when (filter) {
                                PickerFilter.SELECTED -> if (selected.isEmpty()) "还没有选择会话" else "没有匹配的已选会话"
                                PickerFilter.UNSELECTED -> "所有会话都已选择"
                                PickerFilter.ALL -> "没有匹配的会话"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { onConfirm(conversations.map { it.talker }.filter { it in selected }) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(18.dp),
            ) {
                Text("完成（已选 ${selected.size} 个）", style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}
