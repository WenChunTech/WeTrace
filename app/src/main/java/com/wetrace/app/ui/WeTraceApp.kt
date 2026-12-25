package com.wetrace.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.wetrace.app.ui.archive.ArchiveViewModel
import com.wetrace.app.ui.archive.OnboardingScreen
import com.wetrace.app.ui.brands.BrandListScreen
import com.wetrace.app.ui.chat.ChatDetailScreen
import com.wetrace.app.ui.export.ExportStatusOverlay
import com.wetrace.app.ui.export.ExportViewModel
import com.wetrace.app.ui.home.HomeScreen
import com.wetrace.app.ui.home.HomeTab
import com.wetrace.app.ui.theme.Jade
import com.wetrace.app.ui.theme.JadeBright
import com.wetrace.app.ui.theme.JadeDeep
import com.wetrace.app.ui.theme.MintMist

private const val TRANSITION_MS = 300

/** 会话路由：messageId 非空时进入会话后自动定位并高亮该消息（来自搜索结果）。 */
private fun chatRoute(talker: String, messageId: Long?): String {
    val base = "chat/${Uri.encode(talker)}"
    return if (messageId != null && messageId > 0) "$base?msgId=$messageId" else base
}

@Composable
fun WeTraceApp() {
    val archiveViewModel: ArchiveViewModel = viewModel(factory = AppViewModelFactory)
    val exportViewModel: ExportViewModel = viewModel(factory = AppViewModelFactory)
    val initializing by archiveViewModel.initializing.collectAsStateWithLifecycle()
    val archiveInfo by archiveViewModel.archiveInfo.collectAsStateWithLifecycle()
    val exportState by exportViewModel.state.collectAsStateWithLifecycle()
    val activity = LocalContext.current.findActivity()
    var showExitDialog by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        when {
            initializing -> SplashScreen()
            archiveInfo == null -> {
                BackHandler { showExitDialog = true }
                OnboardingScreen(archiveViewModel)
            }
            else -> key(archiveInfo?.importedAt) {
                val navController = rememberNavController()
                var homeTab by rememberSaveable { mutableStateOf(HomeTab.CHATS) }
                NavHost(
                    navController = navController,
                    startDestination = "home",
                    modifier = Modifier.fillMaxSize(),
                    // 微信式转场：下层页面保持静止不动，新页面从右侧滑入覆盖；
                    // 返回时当前页面向右滑出，直接露出下方原样的页面（无位移、无淡入淡出）。
                    enterTransition = {
                        slideIntoContainer(
                            towards = AnimatedContentTransitionScope.SlideDirection.Left,
                            animationSpec = tween(TRANSITION_MS, easing = FastOutSlowInEasing),
                        )
                    },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = {
                        slideOutOfContainer(
                            towards = AnimatedContentTransitionScope.SlideDirection.Right,
                            animationSpec = tween(TRANSITION_MS, easing = FastOutSlowInEasing),
                        )
                    },
                    // 侧滑返回手势（预测性返回）：默认实现是 scaleOut(0.7f) 缩小画面，
                    // 这里显式覆盖为与返回键一致的翻页效果——当前页跟随手势向右滑出，下层页面静止。
                    predictivePopEnterTransition = { EnterTransition.None },
                    predictivePopExitTransition = {
                        slideOutOfContainer(
                            towards = AnimatedContentTransitionScope.SlideDirection.Right,
                            animationSpec = tween(TRANSITION_MS, easing = FastOutSlowInEasing),
                        )
                    },
                ) {
                    composable("home") {
                        HomeScreen(
                            archiveViewModel = archiveViewModel,
                            exportViewModel = exportViewModel,
                            selectedTab = homeTab,
                            onSelectTab = { homeTab = it },
                            onOpenChat = { talker, messageId ->
                                navController.navigate(chatRoute(talker, messageId))
                            },
                            onOpenBrands = { category -> navController.navigate("brands/${category.name}") },
                        )
                    }
                    composable(
                        route = "brands/{category}",
                        arguments = listOf(navArgument("category") { type = NavType.StringType }),
                    ) {
                        BrandListScreen(
                            onBack = { navController.popBackStack() },
                            onOpenChat = { talker -> navController.navigate(chatRoute(talker, null)) },
                        )
                    }
                    composable(
                        route = "chat/{talker}?msgId={msgId}",
                        arguments = listOf(
                            navArgument("talker") { type = NavType.StringType },
                            navArgument("msgId") {
                                type = NavType.LongType
                                defaultValue = -1L
                            },
                        ),
                    ) {
                        ChatDetailScreen(
                            exportViewModel = exportViewModel,
                            onBack = { navController.popBackStack() },
                        )
                    }
                }
                // 仅在首页（导航栈根）拦截返回键：先回到“会话”Tab，再按一次才弹退出确认，避免误触直接退出。
                val backStackEntry by navController.currentBackStackEntryAsState()
                val atRoot = backStackEntry?.destination?.route == "home"
                BackHandler(enabled = atRoot) {
                    if (homeTab != HomeTab.CHATS) {
                        homeTab = HomeTab.CHATS
                    } else {
                        showExitDialog = true
                    }
                }
            }
        }
        ExportStatusOverlay(
            state = exportState,
            onDismiss = exportViewModel::dismiss,
        )
    }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Logout,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = { Text("要退出微迹吗？") },
            text = {
                Text(
                    text = when {
                        exportState.running && exportState.background ->
                            "后台上传正在后台进行，退出应用不会中断，完成后会发送通知。本机归档与已导出的文件不会被删除。"
                        exportState.running ->
                            "正在导出文件，退出会中断本次导出。本机归档与已导出的文件不会被删除。"
                        else ->
                            "退出后不会删除本机归档和已导出的文件，下次打开可以继续查看。"
                    },
                    textAlign = TextAlign.Center,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExitDialog = false
                        activity?.finish()
                    },
                ) {
                    Text("退出")
                }
            },
            dismissButton = {
                TextButton(onClick = { showExitDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun SplashScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(listOf(JadeDeep, Jade, JadeBright))),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color.White.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "微",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 42.sp,
                )
            }
            Spacer(Modifier.height(18.dp))
            Text(
                text = "微迹",
                style = MaterialTheme.typography.headlineLarge,
                color = Color.White,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "正在打开本机归档…",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                color = MintMist,
                strokeWidth = 2.5.dp,
            )
        }
    }
}
