package com.wetrace.app.ui.archive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wetrace.app.data.prefs.ArchivePreferences
import com.wetrace.app.data.remote.MediaServerConfig
import com.wetrace.app.data.remote.RemoteMediaUploader
import com.wetrace.app.data.repository.ArchiveRepository
import com.wetrace.app.data.source.DemoDataProvider
import com.wetrace.app.data.source.WeChatAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AccountDiscoveryUiState(
    val attempted: Boolean = false,
    val discovering: Boolean = false,
    val accounts: List<WeChatAccount> = emptyList(),
    val selectedAccount: WeChatAccount? = null,
    val error: String? = null,
    val rootMissing: Boolean = false,
)

sealed interface MediaServerTestState {
    data object Idle : MediaServerTestState
    data object Testing : MediaServerTestState
    data class Success(val message: String) : MediaServerTestState
    data class Failure(val message: String) : MediaServerTestState
}

class ArchiveViewModel(
    private val repository: ArchiveRepository,
    private val demoProvider: DemoDataProvider,
    private val preferences: ArchivePreferences,
) : ViewModel() {
    val archiveInfo = repository.archiveInfo
    val initializing = repository.initializing
    val importState = repository.importState
    val demoAvailable: Boolean = demoProvider.available

    val mediaServerConfig: StateFlow<MediaServerConfig> = preferences.mediaServerConfig.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = MediaServerConfig.DEFAULT,
    )

    private val _mediaServerTest = MutableStateFlow<MediaServerTestState>(MediaServerTestState.Idle)
    val mediaServerTest: StateFlow<MediaServerTestState> = _mediaServerTest.asStateFlow()
    private var mediaTestJob: Job? = null

    private val _discovery = MutableStateFlow(AccountDiscoveryUiState())
    val discovery: StateFlow<AccountDiscoveryUiState> = _discovery.asStateFlow()

    private var discoveryJob: Job? = null
    private var lastImportWasDemo = false

    init {
        viewModelScope.launch { repository.initialize() }
    }

    fun discoverAccounts(force: Boolean = true) {
        if (!force && _discovery.value.attempted) return
        if (discoveryJob?.isActive == true) {
            if (!force) return
            discoveryJob?.cancel()
        }
        repository.resetImportState()
        discoveryJob = viewModelScope.launch {
            _discovery.update {
                it.copy(discovering = true, attempted = true, error = null, rootMissing = false)
            }
            val root = runCatching { repository.isRootAvailable() }.getOrDefault(false)
            if (!root) {
                _discovery.update {
                    it.copy(
                        discovering = false,
                        accounts = emptyList(),
                        selectedAccount = null,
                        rootMissing = true,
                        error = "未检测到 root 权限。请确认手机已 root，并在 Root 管理器中允许“微迹”使用 su。",
                    )
                }
                return@launch
            }
            val result = runCatching { withContext(Dispatchers.IO) { repository.discoverAccounts() } }
            result.onSuccess { accounts ->
                _discovery.update { state ->
                    val selected = state.selectedAccount?.takeIf { old -> accounts.any { it.dbPath == old.dbPath } }
                        ?: accounts.firstOrNull()
                    state.copy(
                        discovering = false,
                        accounts = accounts,
                        selectedAccount = selected,
                        rootMissing = false,
                        error = if (accounts.isEmpty()) {
                            "没有找到微信主库 EnMicroMsg.db。请确认微信已登录并产生过聊天记录，然后重试。"
                        } else {
                            null
                        },
                    )
                }
            }.onFailure { error ->
                _discovery.update {
                    it.copy(
                        discovering = false,
                        error = error.message?.takeIf { msg -> msg.isNotBlank() } ?: "读取微信数据目录失败",
                    )
                }
            }
        }
    }

    fun selectAccount(account: WeChatAccount) {
        _discovery.update { it.copy(selectedAccount = account) }
    }

    fun importSelected(manualPassword: String? = null) {
        val account = _discovery.value.selectedAccount ?: return
        lastImportWasDemo = false
        viewModelScope.launch { repository.importFromAccount(account, manualPassword) }
    }

    fun importDemo(manualPassword: String? = null) {
        lastImportWasDemo = true
        viewModelScope.launch { repository.importDemo(manualPassword) }
    }

    fun retryWithPassword(password: String) {
        if (lastImportWasDemo) importDemo(password) else importSelected(password)
    }

    fun clearArchive() {
        viewModelScope.launch { repository.clearArchive() }
    }

    fun resetImportState() {
        repository.resetImportState()
    }

    fun saveMediaServerConfig(config: MediaServerConfig) {
        viewModelScope.launch { preferences.saveMediaServerConfig(config) }
    }

    fun testMediaServer(config: MediaServerConfig) {
        mediaTestJob?.cancel()
        _mediaServerTest.value = MediaServerTestState.Testing
        mediaTestJob = viewModelScope.launch {
            val result = RemoteMediaUploader.testConnection(config)
            _mediaServerTest.value = result.fold(
                onSuccess = { MediaServerTestState.Success(it) },
                onFailure = { error ->
                    MediaServerTestState.Failure(
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "无法连接服务器，请检查地址、网络与防火墙设置",
                    )
                },
            )
        }
    }

    fun resetMediaServerTest() {
        mediaTestJob?.cancel()
        _mediaServerTest.value = MediaServerTestState.Idle
    }
}
