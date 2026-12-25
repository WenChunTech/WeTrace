package com.wetrace.app.ui.search

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.EditCalendar
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wetrace.app.data.model.ArchiveInfo
import com.wetrace.app.data.model.ContactCategory
import com.wetrace.app.data.model.ContactSearchItem
import com.wetrace.app.data.model.DateRange
import com.wetrace.app.data.model.MessageCategory
import com.wetrace.app.data.model.SearchHit
import com.wetrace.app.ui.components.HighlightedText
import com.wetrace.app.ui.components.UnreadBadge
import com.wetrace.app.ui.components.WeAvatar
import com.wetrace.app.ui.components.WeDateRangePickerDialog
import com.wetrace.app.ui.components.WeFilterChip
import com.wetrace.app.ui.components.WeSearchField
import com.wetrace.app.ui.components.messageKindIcon
import com.wetrace.app.util.Formatters

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchTab(
    info: ArchiveInfo,
    state: SearchUiState,
    autoFocus: Boolean,
    onOpenChat: (talker: String, messageId: Long?) -> Unit,
    onExportClick: () -> Unit,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onModeChange: (SearchMode) -> Unit,
    onCategoryChange: (MessageCategory) -> Unit,
    onDateRangeChange: (DateRange) -> Unit,
    onContactCategoryChange: (ContactCategory?) -> Unit,
    onLoadMore: () -> Unit,
    onLoadMoreContacts: () -> Unit,
    onRetry: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var dateMenuExpanded by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var detailContact by remember { mutableStateOf<ContactSearchItem?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "搜索",
                        style = MaterialTheme.typography.headlineLarge.copy(fontSize = 28.sp),
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = when (state.mode) {
                            SearchMode.MESSAGES -> "在 ${Formatters.formatCount(info.messageCount)} 条消息中查找"
                            SearchMode.CONTACTS -> {
                                val total = state.contactCategoryCounts.values.sum()
                                if (total > 0) "在 ${Formatters.formatCount(total)} 个联系人、群聊与账号中查找"
                                else "搜索用户、群聊、公众号与服务号"
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val resultPill: String? = when (state.mode) {
                    SearchMode.MESSAGES -> if (state.searched && state.total > 0) "${Formatters.formatCount(state.total)} 条结果" else null
                    SearchMode.CONTACTS -> if (state.contactSearched && state.contactTotal > 0) "${Formatters.formatCount(state.contactTotal)} 个结果" else null
                }
                if (resultPill != null) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = resultPill,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            WeSearchField(
                value = state.query,
                onValueChange = onQueryChange,
                placeholder = when (state.mode) {
                    SearchMode.MESSAGES -> "输入关键词，如：徒步、周报、地址"
                    SearchMode.CONTACTS -> {
                        val category = state.contactCategory
                        if (category != null) "在${category.label}中搜索备注、昵称、微信号…"
                        else "搜索用户、群聊、公众号、服务号…"
                    }
                },
                autoFocus = autoFocus,
                onClear = onClearQuery,
                onSearch = { focusManager.clearFocus() },
            )
            Spacer(Modifier.height(10.dp))
            SearchModeSwitch(selected = state.mode, onSelect = onModeChange)
            Spacer(Modifier.height(10.dp))
            when (state.mode) {
                SearchMode.MESSAGES -> {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MessageCategory.entries.forEach { category ->
                            WeFilterChip(
                                label = category.label,
                                selected = state.category == category,
                                onClick = { onCategoryChange(category) },
                            )
                        }
                        Box {
                            WeFilterChip(
                                label = state.dateRange.label,
                                selected = state.dateRange != DateRange.ALL,
                                leadingIcon = Icons.Rounded.CalendarMonth,
                                onClick = { dateMenuExpanded = true },
                            )
                            DropdownMenu(
                                expanded = dateMenuExpanded,
                                onDismissRequest = { dateMenuExpanded = false },
                            ) {
                                DateRange.PRESETS.forEach { range ->
                                    DropdownMenuItem(
                                        text = { Text(range.label) },
                                        leadingIcon = {
                                            if (range == state.dateRange) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Done,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        },
                                        onClick = {
                                            dateMenuExpanded = false
                                            onDateRangeChange(range)
                                        },
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (state.dateRange.isCustom) state.dateRange.label else "自定义时间…",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    leadingIcon = {
                                        if (state.dateRange.isCustom) {
                                            Icon(
                                                imageVector = Icons.Rounded.Done,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Rounded.EditCalendar,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    },
                                    onClick = {
                                        dateMenuExpanded = false
                                        showDatePicker = true
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
                SearchMode.CONTACTS -> {
                    val counts = if (state.query.isNotBlank()) state.contactCounts else state.contactCategoryCounts
                    val total = counts.values.sum()
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(end = 8.dp),
                    ) {
                        item(key = "contact-all") {
                            WeFilterChip(
                                label = if (total > 0) "全部 ${Formatters.formatCount(total)}" else "全部",
                                selected = state.contactCategory == null,
                                onClick = { onContactCategoryChange(null) },
                            )
                        }
                        items(ContactCategory.entries, key = { it.name }) { category ->
                            val count = counts[category] ?: 0
                            WeFilterChip(
                                label = if (count > 0) "${category.label} ${Formatters.formatCount(count)}" else category.label,
                                selected = state.contactCategory == category,
                                onClick = { onContactCategoryChange(category) },
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            when (state.mode) {
                SearchMode.MESSAGES -> when {
                    state.query.isBlank() -> SearchPrompt()
                    state.loading && state.results.isEmpty() -> SearchLoading()
                    state.error != null && state.results.isEmpty() -> SearchError(state.error, onRetry)
                    state.searched && state.results.isEmpty() -> SearchEmpty(state.query, onClearQuery)
                    else -> SearchResults(
                        state = state,
                        onOpenChat = onOpenChat,
                        onExportClick = onExportClick,
                        onLoadMore = onLoadMore,
                        onRetry = onRetry,
                    )
                }
                SearchMode.CONTACTS -> when {
                    state.query.isBlank() -> ContactCategoryPrompt(
                        state = state,
                        onSelect = onContactCategoryChange,
                    )
                    state.contactLoading && state.contactResults.isEmpty() -> ContactLoading()
                    state.contactError != null && state.contactResults.isEmpty() -> ContactError(
                        message = state.contactError,
                        onRetry = onRetry,
                    )
                    state.contactSearched && state.contactResults.isEmpty() -> ContactEmpty(
                        query = state.query,
                        category = state.contactCategory,
                        onClearQuery = onClearQuery,
                        onClearCategory = { onContactCategoryChange(null) },
                    )
                    else -> ContactResults(
                        state = state,
                        onOpenChat = onOpenChat,
                        onShowDetail = { detailContact = it },
                        onContactCategoryChange = onContactCategoryChange,
                        onLoadMoreContacts = onLoadMoreContacts,
                        onRetry = onRetry,
                    )
                }
            }
        }
    }

    if (showDatePicker) {
        WeDateRangePickerDialog(
            initialRange = state.dateRange,
            onDismiss = { showDatePicker = false },
            onConfirm = { range ->
                showDatePicker = false
                onDateRangeChange(range)
            },
        )
    }

    detailContact?.let { contact ->
        ContactDetailDialog(
            item = contact,
            onDismiss = { detailContact = null },
            onOpenChat = {
                detailContact = null
                onOpenChat(contact.username, null)
            },
        )
    }
}

@Composable
private fun SearchModeSwitch(
    selected: SearchMode,
    onSelect: (SearchMode) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(modifier = Modifier.padding(4.dp)) {
            SearchMode.entries.forEach { mode ->
                val active = mode == selected
                val background by animateColorAsState(
                    targetValue = if (active) MaterialTheme.colorScheme.primary else Color.Transparent,
                    label = "search-mode-bg",
                )
                val foreground by animateColorAsState(
                    targetValue = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "search-mode-fg",
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(background)
                        .clickable { onSelect(mode) }
                        .padding(vertical = 9.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (mode == SearchMode.MESSAGES) Icons.Rounded.ChatBubbleOutline else Icons.Rounded.Contacts,
                        contentDescription = null,
                        tint = foreground,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = foreground,
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResults(
    state: SearchUiState,
    onOpenChat: (talker: String, messageId: Long?) -> Unit,
    onExportClick: () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
) {
    val listState = rememberLazyListState()
    val shouldLoadMore by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 3
        }
    }
    LaunchedEffect(state.query, state.category, state.dateRange) {
        if (state.results.isNotEmpty()) listState.scrollToItem(0)
    }
    LaunchedEffect(shouldLoadMore, state.hasMore, state.loadingMore, state.loading) {
        if (shouldLoadMore && state.hasMore && !state.loadingMore && !state.loading) onLoadMore()
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "找到 ${Formatters.formatCount(state.total)} 条",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            if (state.loading) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
            }
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = onExportClick,
                enabled = state.results.isNotEmpty(),
            ) {
                Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("导出结果")
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(
                items = state.results,
                key = { _, hit -> "${hit.talker}#${hit.message.id}" },
            ) { _, hit ->
                SearchResultCard(
                    hit = hit,
                    keyword = state.query,
                    onClick = { onOpenChat(hit.talker, hit.message.id) },
                )
            }
            if (state.error != null) {
                item(key = "search-inline-error") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = state.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(onClick = onRetry) { Text("重试") }
                    }
                }
            }
            if (state.hasMore) {
                item(key = "load-more-${state.results.size}") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "正在加载更多…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                item(key = "all-loaded") {
                    Text(
                        text = "已显示全部 ${Formatters.formatCount(state.total)} 条结果",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResultCard(
    hit: SearchHit,
    keyword: String,
    onClick: () -> Unit,
) {
    val message = hit.message
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WeAvatar(
                    name = hit.conversationName,
                    seed = hit.talker,
                    isGroup = hit.isGroup,
                    size = 38.dp,
                    corner = 13.dp,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = hit.conversationName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (hit.isGroup) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = "群聊",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${message.senderName} · ${Formatters.formatDateTime(message.timestamp)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            HighlightedText(
                text = message.text,
                keyword = keyword,
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        messageKindIcon(message.kind)?.let { icon ->
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            text = message.kind.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "查看会话",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun ContactCategoryPrompt(
    state: SearchUiState,
    onSelect: (ContactCategory?) -> Unit,
) {
    val total = state.contactCategoryCounts.values.sum()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "contact-prompt-title") {
            Column {
                Text("搜索指定内容", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (total > 0) {
                        "支持备注、昵称、微信号、群名、公众号/服务号名称与拼音首字母；共 ${Formatters.formatCount(total)} 个可搜索对象"
                    } else {
                        "支持备注、昵称、微信号、群名、公众号/服务号名称与拼音首字母"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(ContactCategory.entries, key = { it.name }) { category ->
            val selected = state.contactCategory == category
            val count = state.contactCategoryCounts[category] ?: 0
            Surface(
                onClick = { onSelect(if (selected) null else category) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.surface
                },
                border = BorderStroke(
                    width = if (selected) 1.5.dp else 1.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(categoryContainer(category)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = categoryIcon(category),
                            contentDescription = null,
                            tint = categoryContent(category),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(category.label, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = categoryDescription(category),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (count > 0) {
                        Text(
                            text = "${Formatters.formatCount(count)} 个",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ContactResults(
    state: SearchUiState,
    onOpenChat: (talker: String, messageId: Long?) -> Unit,
    onShowDetail: (ContactSearchItem) -> Unit,
    onContactCategoryChange: (ContactCategory?) -> Unit,
    onLoadMoreContacts: () -> Unit,
    onRetry: () -> Unit,
) {
    val listState = rememberLazyListState()
    val shouldLoadMore by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 3
        }
    }
    LaunchedEffect(state.query, state.contactCategory) {
        if (state.contactResults.isNotEmpty()) listState.scrollToItem(0)
    }
    LaunchedEffect(shouldLoadMore, state.contactHasMore, state.contactLoadingMore, state.contactLoading) {
        if (shouldLoadMore && state.contactHasMore && !state.contactLoadingMore && !state.contactLoading) {
            onLoadMoreContacts()
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val scope = state.contactCategory?.label
            Text(
                text = buildString {
                    append("找到 ${Formatters.formatCount(state.contactTotal)} 个")
                    if (scope != null) append(scope)
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            if (state.contactLoading) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
            }
            Spacer(Modifier.weight(1f))
            if (state.contactCategory != null) {
                TextButton(onClick = { onContactCategoryChange(null) }) {
                    Text("查看全部")
                }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(
                items = state.contactResults,
                key = { _, item -> item.username },
            ) { _, item ->
                ContactResultRow(
                    item = item,
                    onClick = {
                        if (item.hasConversation) onOpenChat(item.username, null) else onShowDetail(item)
                    },
                )
            }
            if (state.contactError != null) {
                item(key = "contact-inline-error") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = state.contactError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(onClick = onRetry) { Text("重试") }
                    }
                }
            }
            if (state.contactHasMore) {
                item(key = "contact-load-more-${state.contactResults.size}") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "正在加载更多…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                item(key = "contact-all-loaded") {
                    Text(
                        text = "已显示全部 ${Formatters.formatCount(state.contactTotal)} 个结果",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ContactResultRow(
    item: ContactSearchItem,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeAvatar(
                name = item.displayName,
                seed = item.username,
                isGroup = item.category == ContactCategory.GROUP,
                size = 46.dp,
                corner = 15.dp,
                username = item.username,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    CategoryPill(item.category)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = contactSubtitle(item),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                if (item.lastTimestamp != null && item.hasConversation) {
                    Text(
                        text = Formatters.formatListTime(item.lastTimestamp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                when {
                    item.unreadCount > 0 -> UnreadBadge(count = item.unreadCount)
                    item.hasConversation -> {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Text(
                                text = "${Formatters.formatCount(item.messageCount)} 条",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    else -> Text(
                        text = "未聊过",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryPill(category: ContactCategory) {
    Surface(
        shape = RoundedCornerShape(50),
        color = categoryContainer(category),
    ) {
        Text(
            text = category.label,
            style = MaterialTheme.typography.labelSmall,
            color = categoryContent(category),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun categoryContainer(category: ContactCategory): Color = when (category) {
    ContactCategory.GROUP -> MaterialTheme.colorScheme.secondaryContainer
    ContactCategory.OFFICIAL -> MaterialTheme.colorScheme.primaryContainer
    ContactCategory.SERVICE -> MaterialTheme.colorScheme.tertiaryContainer
    ContactCategory.USER, ContactCategory.OTHER -> MaterialTheme.colorScheme.surfaceContainerHigh
}

@Composable
private fun categoryContent(category: ContactCategory): Color = when (category) {
    ContactCategory.GROUP -> MaterialTheme.colorScheme.onSecondaryContainer
    ContactCategory.OFFICIAL -> MaterialTheme.colorScheme.onPrimaryContainer
    ContactCategory.SERVICE -> MaterialTheme.colorScheme.onTertiaryContainer
    ContactCategory.USER, ContactCategory.OTHER -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun categoryIcon(category: ContactCategory): ImageVector = when (category) {
    ContactCategory.USER -> Icons.Rounded.PersonOutline
    ContactCategory.GROUP -> Icons.Rounded.Groups
    ContactCategory.OFFICIAL -> Icons.AutoMirrored.Rounded.Article
    ContactCategory.SERVICE -> Icons.Rounded.Campaign
    ContactCategory.OTHER -> Icons.Rounded.Apps
}

private fun categoryDescription(category: ContactCategory): String = when (category) {
    ContactCategory.USER -> "微信好友与个人联系人"
    ContactCategory.GROUP -> "群聊会话"
    ContactCategory.OFFICIAL -> "订阅号与公众号（会话列表折叠）"
    ContactCategory.SERVICE -> "服务号（会话列表折叠）"
    ContactCategory.OTHER -> "文件传输助手、微信客服、小程序与系统账号"
}

private fun contactSubtitle(item: ContactSearchItem): String {
    val parts = ArrayList<String>(3)
    if (item.category == ContactCategory.USER) {
        if (item.remark.isNotBlank() && item.nickname.isNotBlank() && item.remark != item.nickname) {
            parts += "昵称：${item.nickname}"
        }
        if (item.alias.isNotBlank()) parts += "微信号：${item.alias}"
    } else {
        if (item.remark.isNotBlank() && item.remark != item.displayName) parts += "备注：${item.remark}"
        if (item.alias.isNotBlank()) parts += "微信号：${item.alias}"
    }
    if (parts.isEmpty()) parts += "ID：${item.username}"
    return parts.joinToString(" · ")
}

@Composable
private fun ContactDetailDialog(
    item: ContactSearchItem,
    onDismiss: () -> Unit,
    onOpenChat: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WeAvatar(
                    name = item.displayName,
                    seed = item.username,
                    isGroup = item.category == ContactCategory.GROUP,
                    size = 38.dp,
                    corner = 12.dp,
                    username = item.username,
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.category.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DetailRow("备注", item.remark.ifBlank { "无" })
                DetailRow("昵称", item.nickname.ifBlank { "无" })
                DetailRow("微信号", item.alias.ifBlank { "无" })
                DetailRow("账号 ID", item.username)
                DetailRow(
                    "聊天记录",
                    if (item.hasConversation) "${Formatters.formatCount(item.messageCount)} 条消息"
                    else "归档中没有与该联系人的聊天记录",
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
        dismissButton = if (item.hasConversation) {
            {
                TextButton(onClick = onOpenChat) { Text("查看会话") }
            }
        } else {
            null
        },
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(64.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ContactLoading() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
        Spacer(Modifier.height(14.dp))
        Text("正在搜索联系人…", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            text = "首次搜索会建立联系人索引",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ContactError(message: String, onRetry: () -> Unit) {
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
        Text("搜索联系人失败", style = MaterialTheme.typography.titleLarge)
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
private fun ContactEmpty(
    query: String,
    category: ContactCategory?,
    onClearQuery: () -> Unit,
    onClearCategory: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Contacts,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = if (category != null) {
                "没有找到${category.label}“${query.trim().take(20)}”"
            } else {
                "没有找到“${query.trim().take(20)}”"
            },
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (category != null) "当前只筛选了${category.label}，可以切换到「全部」再试试。" else "试试更短的昵称、备注或微信号关键词。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (category != null) {
                TextButton(onClick = onClearCategory) { Text("查看全部分类") }
            }
            TextButton(onClick = onClearQuery) { Text("清空搜索") }
        }
    }
}

@Composable
private fun SearchPrompt() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(34.dp),
            )
        }
        Spacer(Modifier.height(18.dp))
        Text("搜索整个聊天档案", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            text = "输入关键词即可检索所有会话的文本、文件名、链接标题与系统提示，结果只在本机数据库中匹配。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            lineHeight = 22.sp,
        )
        Spacer(Modifier.height(22.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                HintRow(Icons.Rounded.Search, "支持中文与英文关键词，忽略大小写")
                Spacer(Modifier.height(10.dp))
                HintRow(Icons.Rounded.CalendarMonth, "可叠加消息类型与时间范围筛选")
                Spacer(Modifier.height(10.dp))
                HintRow(Icons.Rounded.FileDownload, "搜索结果可一键导出为 HTML / Excel / CSV / PNG")
            }
        }
    }
}

@Composable
private fun HintRow(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(9.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SearchLoading() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
        Spacer(Modifier.height(14.dp))
        Text("正在搜索全部会话…", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            text = "首次搜索较大的数据库可能需要几秒",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SearchError(message: String, onRetry: () -> Unit) {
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
        Text("搜索失败", style = MaterialTheme.typography.titleLarge)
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
private fun SearchEmpty(query: String, onClear: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "没有找到“${query.trim().take(20)}”",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "试试更短的关键词，或切换消息类型与时间范围。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        TextButton(onClick = onClear) { Text("清空搜索") }
    }
}
