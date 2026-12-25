package com.wetrace.app.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wetrace.app.data.model.ContactCategory
import com.wetrace.app.data.model.ImportState
import com.wetrace.app.ui.AppViewModelFactory
import com.wetrace.app.ui.archive.ArchiveViewModel
import com.wetrace.app.ui.archive.ImportSheet
import com.wetrace.app.ui.archive.SettingsSheet
import com.wetrace.app.ui.export.ExportFormatSheet
import com.wetrace.app.ui.export.ExportTab
import com.wetrace.app.ui.export.ExportViewModel
import com.wetrace.app.ui.search.SearchMode
import com.wetrace.app.ui.search.SearchTab
import com.wetrace.app.ui.search.SearchViewModel
import com.wetrace.app.ui.theme.WeChatRed
import com.wetrace.app.util.Formatters

enum class HomeTab(val label: String, val icon: ImageVector) {
    CHATS("会话", Icons.Rounded.ChatBubbleOutline),
    SEARCH("搜索", Icons.Rounded.Search),
    EXPORT("导出", Icons.Rounded.FileDownload),
}

@Composable
fun HomeScreen(
    archiveViewModel: ArchiveViewModel,
    exportViewModel: ExportViewModel,
    selectedTab: HomeTab,
    onSelectTab: (HomeTab) -> Unit,
    onOpenChat: (talker: String, messageId: Long?) -> Unit,
    onOpenBrands: (ContactCategory) -> Unit,
) {
    val info by archiveViewModel.archiveInfo.collectAsStateWithLifecycle()
    val archive = info ?: return

    val conversationsViewModel: ConversationsViewModel = viewModel(factory = AppViewModelFactory)
    val searchViewModel: SearchViewModel = viewModel(factory = AppViewModelFactory)
    val conversationsState by conversationsViewModel.uiState.collectAsStateWithLifecycle()
    val searchState by searchViewModel.uiState.collectAsStateWithLifecycle()

    var searchAutoFocus by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showReimport by rememberSaveable { mutableStateOf(false) }
    var showSearchExportSheet by rememberSaveable { mutableStateOf(false) }

    // 离开搜索 Tab（含系统返回键切回会话 Tab）后取消自动聚焦，下次从底部栏进入搜索不再抢焦点。
    LaunchedEffect(selectedTab) {
        if (selectedTab != HomeTab.SEARCH) searchAutoFocus = false
    }

    // 引导页导入成功后进入首页，此时清掉 Success 状态，避免下次打开导入弹层时立即关闭。
    LaunchedEffect(Unit) {
        if (archiveViewModel.importState.value is ImportState.Success) {
            archiveViewModel.resetImportState()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            HomeBottomBar(
                selected = selectedTab,
                unreadCount = conversationsState.totalUnread,
                onSelect = { tab ->
                    if (tab != HomeTab.SEARCH) searchAutoFocus = false
                    onSelectTab(tab)
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding()),
        ) {
            when (selectedTab) {
                HomeTab.CHATS -> ChatsTab(
                    info = archive,
                    state = conversationsState,
                    onRefresh = conversationsViewModel::refresh,
                    onOpenChat = { talker -> onOpenChat(talker, null) },
                    onOpenBrands = onOpenBrands,
                    onOpenSettings = { showSettings = true },
                    onSearchClick = {
                        searchAutoFocus = true
                        onSelectTab(HomeTab.SEARCH)
                    },
                    onSortChange = conversationsViewModel::setSort,
                    onGroupFilterChange = conversationsViewModel::setGroupFilter,
                )
                HomeTab.SEARCH -> SearchTab(
                    info = archive,
                    state = searchState,
                    autoFocus = searchAutoFocus,
                    onOpenChat = onOpenChat,
                    onExportClick = { showSearchExportSheet = true },
                    onQueryChange = searchViewModel::onQueryChange,
                    onClearQuery = searchViewModel::clearQuery,
                    onModeChange = searchViewModel::onModeChange,
                    onCategoryChange = searchViewModel::onCategoryChange,
                    onDateRangeChange = searchViewModel::onDateRangeChange,
                    onContactCategoryChange = searchViewModel::onContactCategoryChange,
                    onLoadMore = searchViewModel::loadMore,
                    onLoadMoreContacts = searchViewModel::loadMoreContacts,
                    onRetry = searchViewModel::retry,
                )
                HomeTab.EXPORT -> ExportTab(
                    info = archive,
                    conversationsState = conversationsState,
                    exportViewModel = exportViewModel,
                    onOpenSettings = { showSettings = true },
                )
            }
        }
    }

    if (showSettings) {
        SettingsSheet(
            info = archive,
            archiveViewModel = archiveViewModel,
            onDismiss = { showSettings = false },
            onReimport = {
                showSettings = false
                archiveViewModel.resetImportState()
                showReimport = true
            },
            onClear = { archiveViewModel.clearArchive() },
        )
    }

    if (showReimport) {
        ImportSheet(
            viewModel = archiveViewModel,
            onDismiss = { showReimport = false },
        )
    }

    if (showSearchExportSheet && searchState.mode == SearchMode.MESSAGES && searchState.query.isNotBlank()) {
        ExportFormatSheet(
            title = "导出搜索结果",
            subtitle = "“${searchState.query.trim().take(20)}” · 共 ${Formatters.formatCount(searchState.total)} 条匹配 · " +
                "${searchState.category.label} · ${searchState.dateRange.label}",
            onDismiss = { showSearchExportSheet = false },
            onExport = { format ->
                showSearchExportSheet = false
                exportViewModel.start(searchViewModel.buildExportQuery(), format)
            },
        )
    }
}

@Composable
private fun HomeBottomBar(
    selected: HomeTab,
    unreadCount: Int,
    onSelect: (HomeTab) -> Unit,
) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
        ) {
            HomeTab.entries.forEach { tab ->
                NavigationBarItem(
                    selected = selected == tab,
                    onClick = { onSelect(tab) },
                    icon = {
                        if (tab == HomeTab.CHATS && unreadCount > 0) {
                            BadgedBox(
                                badge = {
                                    Badge(containerColor = WeChatRed, contentColor = Color.White) {
                                        Text(
                                            text = Formatters.formatBadgeCount(unreadCount),
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                },
                            ) {
                                Icon(imageVector = tab.icon, contentDescription = null)
                            }
                        } else {
                            Icon(imageVector = tab.icon, contentDescription = null)
                        }
                    },
                    label = { Text(text = tab.label, style = MaterialTheme.typography.labelMedium) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}
