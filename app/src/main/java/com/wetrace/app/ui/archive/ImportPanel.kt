package com.wetrace.app.ui.archive

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wetrace.app.data.model.ImportStage
import com.wetrace.app.data.model.ImportState
import com.wetrace.app.data.source.WeChatAccount
import com.wetrace.app.util.Formatters

/**
 * 导入流程的共享面板：引导页与“重新读取微信数据”弹层复用同一套状态机与交互。
 */
@Composable
fun ImportPanel(
    importState: ImportState,
    discovery: AccountDiscoveryUiState,
    demoAvailable: Boolean,
    onDiscover: (Boolean) -> Unit,
    onSelectAccount: (WeChatAccount) -> Unit,
    onImportSelected: (String?) -> Unit,
    onImportDemo: (String?) -> Unit,
    onRetryPassword: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var manualExpanded by remember { mutableStateOf(false) }
    var manualPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    val failed = importState as? ImportState.Failed

    LaunchedEffect(failed?.needsManualPassword) {
        if (failed?.needsManualPassword == true) manualExpanded = true
    }

    Column(modifier = modifier.fillMaxWidth()) {
        when {
            importState is ImportState.Running -> ImportProgressCard(importState)
            failed != null -> ImportErrorCard(
                failed = failed,
                manualPassword = manualPassword,
                onManualPasswordChange = { manualPassword = it },
                passwordVisible = passwordVisible,
                onTogglePasswordVisible = { passwordVisible = !passwordVisible },
                onRetryPassword = { onRetryPassword(manualPassword.trim()) },
                onDiscover = { onDiscover(true) },
                onImportDemo = { onImportDemo(null) },
                demoAvailable = demoAvailable,
            )
            discovery.discovering -> DiscoveringCard()
            discovery.attempted && discovery.error != null && discovery.accounts.isEmpty() -> DiscoveryErrorCard(
                message = discovery.error,
                demoAvailable = demoAvailable,
                onDiscover = { onDiscover(true) },
                onImportDemo = { onImportDemo(null) },
            )
            discovery.accounts.isNotEmpty() -> AccountSelectionCard(
                discovery = discovery,
                manualExpanded = manualExpanded,
                onToggleManual = { manualExpanded = !manualExpanded },
                manualPassword = manualPassword,
                onManualPasswordChange = { manualPassword = it },
                passwordVisible = passwordVisible,
                onTogglePasswordVisible = { passwordVisible = !passwordVisible },
                onSelectAccount = onSelectAccount,
                onImportSelected = {
                    onImportSelected(manualPassword.trim().takeIf { manualExpanded && it.isNotBlank() })
                },
                demoAvailable = demoAvailable,
                onImportDemo = { onImportDemo(null) },
            )
            else -> ConnectCard(
                demoAvailable = demoAvailable,
                onDiscover = { onDiscover(true) },
                onImportDemo = { onImportDemo(null) },
            )
        }
    }
}

@Composable
private fun ConnectCard(
    demoAvailable: Boolean,
    onDiscover: () -> Unit,
    onImportDemo: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("连接你的微信数据", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "需要 root 权限 · 只读访问",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = "微迹会通过 su 将 EnMicroMsg.db 与 WAL 复制为应用私有快照，再在应用私有目录内解密。不会写入或改动微信原始数据库。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 22.sp,
            )
            Spacer(Modifier.height(18.dp))
            PrimaryActionButton(
                text = "连接微信数据",
                icon = Icons.Rounded.Shield,
                enabled = true,
                onClick = onDiscover,
            )
            if (demoAvailable) {
                Spacer(Modifier.height(6.dp))
                DemoButton(onClick = onImportDemo)
            }
        }
    }
}

@Composable
private fun DiscoveringCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(26.dp),
                strokeWidth = 2.5.dp,
            )
            Spacer(Modifier.width(14.dp))
            Column {
                Text("正在检测 root 权限与微信目录…", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "首次检测可能需要在 Root 管理器中授权；OPPO / ColorOS 会同时检查 data_mirror 路径。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiscoveryErrorCard(
    message: String,
    demoAvailable: Boolean,
    onDiscover: () -> Unit,
    onImportDemo: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.25f)),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = "暂时无法连接",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        lineHeight = 21.sp,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            PrimaryActionButton(
                text = "重新检测",
                icon = Icons.Rounded.Refresh,
                enabled = true,
                onClick = onDiscover,
            )
            if (demoAvailable) {
                Spacer(Modifier.height(6.dp))
                DemoButton(onClick = onImportDemo)
            }
        }
    }
}

@Composable
private fun ImportProgressCard(progress: ImportState.Running) {
    val stages = ImportStage.entries
    val currentIndex = stages.indexOf(progress.stage).coerceAtLeast(0)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.5.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("正在导入归档", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = progress.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            LinearProgressIndicator(
                progress = { (progress.fraction ?: 0.03f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(50)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            Spacer(Modifier.height(16.dp))
            stages.forEachIndexed { index, stage ->
                val completed = index < currentIndex || progress.stage == ImportStage.DONE
                val current = index == currentIndex && progress.stage != ImportStage.DONE
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when {
                        completed -> Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        current -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        else -> Icon(
                            imageVector = Icons.Rounded.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = stage.label,
                        style = if (current) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                        color = when {
                            current -> MaterialTheme.colorScheme.onSurface
                            completed -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
                        },
                    )
                    if (current) {
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "进行中",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "请保持应用在前台。临时加密快照会在导入完成后自动删除。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ImportErrorCard(
    failed: ImportState.Failed,
    manualPassword: String,
    onManualPasswordChange: (String) -> Unit,
    passwordVisible: Boolean,
    onTogglePasswordVisible: () -> Unit,
    onRetryPassword: () -> Unit,
    onDiscover: () -> Unit,
    onImportDemo: () -> Unit,
    demoAvailable: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.25f)),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = failed.message,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = failed.hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f),
                        lineHeight = 19.sp,
                    )
                }
            }
            if (failed.needsManualPassword) {
                Spacer(Modifier.height(14.dp))
                PasswordField(
                    value = manualPassword,
                    onValueChange = onManualPasswordChange,
                    visible = passwordVisible,
                    onToggleVisible = onTogglePasswordVisible,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "输入 7 位口令后重试。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                )
                Spacer(Modifier.height(12.dp))
                PrimaryActionButton(
                    text = "用此口令重试",
                    icon = Icons.Rounded.Lock,
                    enabled = manualPassword.isNotBlank(),
                    onClick = onRetryPassword,
                )
                Spacer(Modifier.height(2.dp))
                TextButton(onClick = onDiscover, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("重新自动检测")
                }
            } else if (failed.needsRoot) {
                Spacer(Modifier.height(14.dp))
                PrimaryActionButton(
                    text = "重新检测 root 权限",
                    icon = Icons.Rounded.Refresh,
                    enabled = true,
                    onClick = onDiscover,
                )
                if (demoAvailable) {
                    Spacer(Modifier.height(6.dp))
                    DemoButton(onClick = onImportDemo)
                }
            } else {
                Spacer(Modifier.height(14.dp))
                PrimaryActionButton(
                    text = "重新检测并重试",
                    icon = Icons.Rounded.Refresh,
                    enabled = true,
                    onClick = onDiscover,
                )
                if (demoAvailable) {
                    Spacer(Modifier.height(6.dp))
                    DemoButton(onClick = onImportDemo)
                }
            }
        }
    }
}

@Composable
private fun AccountSelectionCard(
    discovery: AccountDiscoveryUiState,
    manualExpanded: Boolean,
    onToggleManual: () -> Unit,
    manualPassword: String,
    onManualPasswordChange: (String) -> Unit,
    passwordVisible: Boolean,
    onTogglePasswordVisible: () -> Unit,
    onSelectAccount: (WeChatAccount) -> Unit,
    onImportSelected: () -> Unit,
    demoAvailable: Boolean,
    onImportDemo: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "已找到 ${discovery.accounts.size} 个微信账号",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "只读",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "选择一个账号作为归档来源",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            discovery.accounts.forEach { account ->
                AccountRow(
                    account = account,
                    selected = account.dbPath == discovery.selectedAccount?.dbPath,
                    onClick = { onSelectAccount(account) },
                )
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(2.dp))
            TextButton(onClick = onToggleManual) {
                Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (manualExpanded) "收起手动口令" else "高级：手动输入解密口令")
            }
            AnimatedVisibility(visible = manualExpanded) {
                Column {
                    PasswordField(
                        value = manualPassword,
                        onValueChange = onManualPasswordChange,
                        visible = passwordVisible,
                        onToggleVisible = onTogglePasswordVisible,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "留空时会自动读取设备凭据并派生候选口令；自动失败时可填写 7 位口令。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            PrimaryActionButton(
                text = "开始解密并导入",
                icon = Icons.Rounded.Lock,
                enabled = discovery.selectedAccount != null,
                onClick = onImportSelected,
            )
            if (demoAvailable) {
                Spacer(Modifier.height(6.dp))
                DemoButton(onClick = onImportDemo)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "只读快照 · 原库零写入 · 本机解密",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AccountRow(
    account: WeChatAccount,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(21.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${account.accountHash.take(8)}…",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (account.hasWal) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                        ) {
                            Text(
                                text = "含 WAL 增量",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${Formatters.formatBytes(account.dbSizeBytes)} · 更新于 ${Formatters.formatImportTime(account.modifiedAtSeconds * 1000)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RadioButton(selected = selected, onClick = null)
        }
    }
}

@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    visible: Boolean,
    onToggleVisible: () -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("7 位解密口令") },
        leadingIcon = {
            Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(20.dp))
        },
        trailingIcon = {
            IconButton(onClick = onToggleVisible) {
                Icon(
                    imageVector = if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (visible) "隐藏口令" else "显示口令",
                    modifier = Modifier.size(20.dp),
                )
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
            cursorColor = MaterialTheme.colorScheme.primary,
        ),
    )
}

@Composable
private fun PrimaryActionButton(
    text: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp),
        shape = RoundedCornerShape(18.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(8.dp))
        Text(text = text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DemoButton(onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp),
    ) {
        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(6.dp))
        Text("先体验演示数据（合成样本）", style = MaterialTheme.typography.labelLarge)
    }
}
