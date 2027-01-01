package com.drivesync.app.ui

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.drivesync.app.BuildConfig
import com.drivesync.app.DriveSyncApp
import com.drivesync.app.auth.AuthFlowResult
import com.drivesync.app.data.DriveFileItem
import com.drivesync.app.data.SyncTask
import com.drivesync.app.data.TargetType
import com.drivesync.app.update.AppReleaseInfo
import com.drivesync.app.update.UpdateCheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class DriveBrowserState(
    val isLoading: Boolean = false,
    val items: List<DriveFileItem> = emptyList(),
    val error: String? = null
)

data class UpdateUiState(
    val currentVersion: String = BuildConfig.VERSION_NAME,
    val isPrivateChannel: Boolean = false,
    val isChecking: Boolean = false,
    val availableRelease: AppReleaseInfo? = null,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedApk: File? = null,
    val statusText: String = "尚未檢查更新",
    val showDialog: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DriveSyncApp

    val tasks = app.repository.tasks
    val logs = app.repository.logs
    val activeProgress = app.repository.activeProgress
    val schedulerMode = app.scheduler.mode
    val isSignedIn = app.authManager.isSignedIn
    val accountInfo = app.authManager.accountInfo
    val wirelessDebugState = app.wirelessDebugRecorder.state
    val ignoreHiddenFiles = app.preferences.ignoreHiddenFiles

    private val _consentPendingIntent = MutableSharedFlow<PendingIntent>(extraBufferCapacity = 1)
    val consentPendingIntent: SharedFlow<PendingIntent> = _consentPendingIntent.asSharedFlow()

    private val _snackbarMessage = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarMessage: SharedFlow<String> = _snackbarMessage.asSharedFlow()

    private val _isAuthBusy = MutableStateFlow(false)
    val isAuthBusy: StateFlow<Boolean> = _isAuthBusy.asStateFlow()

    private val _driveBrowser = MutableStateFlow(DriveBrowserState())
    val driveBrowser: StateFlow<DriveBrowserState> = _driveBrowser.asStateFlow()

    private val _updateState = MutableStateFlow(
        UpdateUiState(isPrivateChannel = app.updateManager.isPrivateChannelConfigured())
    )
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    private val _installApkEvent = MutableSharedFlow<File>(extraBufferCapacity = 1)
    val installApkEvent: SharedFlow<File> = _installApkEvent.asSharedFlow()

    init {
        app.repository.refresh()
        app.scheduler.reconcile()
        if (app.authManager.isSignedIn.value) {
            viewModelScope.launch {
                app.authManager.refreshAccountInfo()
            }
        }
        checkForUpdates(silent = true)
    }

    fun startGoogleSignIn() {
        viewModelScope.launch {
            _isAuthBusy.value = true
            try {
                when (val result = app.authManager.requestInteractiveAuthorization()) {
                    is AuthFlowResult.Authorized -> {
                        _snackbarMessage.emit("已登入 Google 帳號：${result.accountInfo?.email ?: "成功"}")
                    }

                    is AuthFlowResult.NeedsUserConsent -> {
                        _consentPendingIntent.emit(result.pendingIntent)
                    }

                    is AuthFlowResult.Error -> {
                        _snackbarMessage.emit(result.message)
                    }
                }
            } finally {
                _isAuthBusy.value = false
            }
        }
    }

    fun onGoogleConsentResult(data: Intent?) {
        viewModelScope.launch {
            _isAuthBusy.value = true
            try {
                when (val result = app.authManager.handleConsentIntent(data)) {
                    is AuthFlowResult.Authorized -> {
                        _snackbarMessage.emit("Google Drive 授權成功！${result.accountInfo?.email ?: ""}")
                    }

                    is AuthFlowResult.Error -> {
                        _snackbarMessage.emit(result.message)
                    }

                    is AuthFlowResult.NeedsUserConsent -> {
                        _snackbarMessage.emit("仍需要使用者同意權限")
                    }
                }
            } finally {
                _isAuthBusy.value = false
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            app.authManager.signOut()
            _snackbarMessage.emit("已登出 Google 帳號")
        }
    }

    fun saveTask(task: SyncTask) {
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.saveTask(task)
            app.scheduler.reconcile()
            _snackbarMessage.emit("已儲存同步任務「${task.name}」")
        }
    }

    fun deleteTask(taskId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.deleteTask(taskId)
            app.scheduler.reconcile()
            _snackbarMessage.emit("已刪除同步任務")
        }
    }

    fun setTaskEnabled(taskId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.setTaskEnabled(taskId, enabled)
            app.scheduler.reconcile()
        }
    }

    fun syncTaskNow(taskId: String) {
        viewModelScope.launch {
            val result = app.syncEngine.syncTask(taskId)
            _snackbarMessage.emit("同步完成：${result.summary}")
        }
    }

    fun syncAllNow() {
        viewModelScope.launch {
            val results = app.syncEngine.syncAllEnabled(dueOnly = false)
            if (results.isEmpty()) {
                _snackbarMessage.emit("沒有已啟用的同步任務")
            } else {
                val ok = results.count { it.status == "SUCCESS" }
                _snackbarMessage.emit("全部同步完成：$ok / ${results.size} 成功")
            }
        }
    }

    fun clearLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            app.repository.clearLogs()
            _snackbarMessage.emit("已清除同步紀錄")
        }
    }

    fun loadDriveFolder(folderId: String) {
        viewModelScope.launch {
            _driveBrowser.value = DriveBrowserState(isLoading = true)
            try {
                val items = withContext(Dispatchers.IO) {
                    val token = app.authManager.getAccessTokenSilently()
                    app.driveClient.listChildren(token, folderId)
                }
                _driveBrowser.value = DriveBrowserState(isLoading = false, items = items)
            } catch (e: Exception) {
                _driveBrowser.value = DriveBrowserState(
                    isLoading = false,
                    error = e.localizedMessage ?: "無法讀取 Google Drive 資料夾"
                )
            }
        }
    }

    fun createDriveFolder(parentId: String, folderName: String, onCreated: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val token = app.authManager.getAccessTokenSilently()
                    app.driveClient.createFolder(token, folderName.trim(), parentId)
                }
                loadDriveFolder(parentId)
                onCreated()
            } catch (e: Exception) {
                _snackbarMessage.emit("建立資料夾失敗：${e.localizedMessage ?: e.javaClass.simpleName}")
            }
        }
    }

    fun showMessage(msg: String) {
        viewModelScope.launch { _snackbarMessage.emit(msg) }
    }

    fun checkForUpdates(silent: Boolean = false) {
        if (_updateState.value.isChecking || _updateState.value.isDownloading) return
        viewModelScope.launch {
            _updateState.value = _updateState.value.copy(
                isChecking = true,
                statusText = "正在從 GitHub 檢查最新版本..."
            )
            when (val result = app.updateManager.checkForUpdate()) {
                is UpdateCheckResult.UpdateAvailable -> {
                    _updateState.value = _updateState.value.copy(
                        isChecking = false,
                        availableRelease = result.release,
                        statusText = "發現新版本 ${result.release.tagName}",
                        showDialog = true
                    )
                }

                is UpdateCheckResult.UpToDate -> {
                    _updateState.value = _updateState.value.copy(
                        isChecking = false,
                        availableRelease = null,
                        statusText = "目前已是最新版本（v${result.currentVersion}）"
                    )
                    if (!silent) _snackbarMessage.emit("目前已是最新版本（v${result.currentVersion}）")
                }

                is UpdateCheckResult.NoReleasesYet -> {
                    _updateState.value = _updateState.value.copy(
                        isChecking = false,
                        availableRelease = null,
                        statusText = "GitHub 尚無發佈版本"
                    )
                    if (!silent) _snackbarMessage.emit("GitHub 專案尚無 Release 版本")
                }

                is UpdateCheckResult.Error -> {
                    _updateState.value = _updateState.value.copy(
                        isChecking = false,
                        statusText = if (silent) "自動檢查略過" else result.message
                    )
                    if (!silent) _snackbarMessage.emit(result.message)
                }
            }
        }
    }

    fun dismissUpdateDialog() {
        _updateState.value = _updateState.value.copy(showDialog = false)
    }

    fun openUpdateDialog() {
        if (_updateState.value.availableRelease != null) {
            _updateState.value = _updateState.value.copy(showDialog = true)
        }
    }

    fun downloadAndInstallUpdate() {
        val release = _updateState.value.availableRelease ?: return
        if (_updateState.value.isDownloading) return

        viewModelScope.launch {
            _updateState.value = _updateState.value.copy(
                isDownloading = true,
                downloadProgress = 0f,
                statusText = "正在下載 ${release.apkFileName}..."
            )
            try {
                val apkFile = app.updateManager.downloadApk(release) { downloaded, total ->
                    val progress = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    _updateState.value = _updateState.value.copy(downloadProgress = progress)
                }
                _updateState.value = _updateState.value.copy(
                    isDownloading = false,
                    downloadProgress = 1f,
                    downloadedApk = apkFile,
                    statusText = "下載完成，準備安裝 ${release.tagName}"
                )
                _installApkEvent.emit(apkFile)
            } catch (e: Exception) {
                val msg = e.localizedMessage ?: "下載更新失敗"
                _updateState.value = _updateState.value.copy(
                    isDownloading = false,
                    statusText = msg
                )
                _snackbarMessage.emit(msg)
            }
        }
    }

    fun buildInstallIntent(apkFile: File): Intent = app.updateManager.buildInstallIntent(apkFile)

    fun saveCustomUpdateConfig(repo: String, token: String) {
        app.updateManager.saveCustomUpdateConfig(repo, token)
        _updateState.value = _updateState.value.copy(
            isPrivateChannel = app.updateManager.isPrivateChannelConfigured(),
            statusText = "已更新來源設定"
        )
        showMessage("已儲存更新通道設定")
    }

    fun resetCustomUpdateConfig() {
        app.updateManager.clearCustomUpdateConfig()
        _updateState.value = _updateState.value.copy(
            isPrivateChannel = app.updateManager.isPrivateChannelConfigured(),
            statusText = "已重設為預設通道"
        )
        showMessage("已還原預設更新通道")
    }

    fun setIgnoreHiddenFiles(ignore: Boolean) {
        app.preferences.setIgnoreHiddenFiles(ignore)
    }

    fun setWirelessDebugEnabled(enabled: Boolean) {
        app.wirelessDebugRecorder.setEnabled(enabled)
    }

    fun runWirelessDebugNow() {
        if (app.wirelessDebugRecorder.state.value.isRunning) return
        viewModelScope.launch {
            val targetDirs = withContext(Dispatchers.IO) {
                val allTasks = app.repository.getAllTasksNow()
                val enabledFolderDirs = allTasks
                    .filter { it.enabled && it.targetType == TargetType.FOLDER }
                    .map { File(it.localPath) }
                when {
                    enabledFolderDirs.isNotEmpty() -> enabledFolderDirs
                    else -> {
                        val anyFolderDirs = allTasks
                            .filter { it.targetType == TargetType.FOLDER }
                            .map { File(it.localPath) }
                        if (anyFolderDirs.isNotEmpty()) {
                            anyFolderDirs
                        } else {
                            allTasks.mapNotNull { File(it.localPath).parentFile }
                        }
                    }
                }
            }
            val result = app.wirelessDebugRecorder.execute(targetDirs)
            _snackbarMessage.emit("無線偵錯記錄完成：$result")
        }
    }
}
