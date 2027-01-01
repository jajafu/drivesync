package com.drivesync.app.ui

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.drivesync.app.data.DriveAccountInfo
import com.drivesync.app.data.SyncLogEntry
import com.drivesync.app.data.SyncProgress
import com.drivesync.app.data.SyncTask
import com.drivesync.app.debug.WirelessDebugState
import com.drivesync.app.scheduler.SchedulerMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PermissionStatusState(
    val hasAllFilesAccess: Boolean,
    val hasNotificationPermission: Boolean,
    val isIgnoringBatteryOptimization: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveSyncRootScreen(
    viewModel: MainViewModel,
    permissionStatus: PermissionStatusState,
    onRequestAllFilesAccess: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestIgnoreBatteryOptimization: () -> Unit
) {
    val tasks by viewModel.tasks.collectAsState()
    val logs by viewModel.logs.collectAsState()
    val activeProgress by viewModel.activeProgress.collectAsState()
    val schedulerMode by viewModel.schedulerMode.collectAsState()
    val isSignedIn by viewModel.isSignedIn.collectAsState()
    val accountInfo by viewModel.accountInfo.collectAsState()
    val isAuthBusy by viewModel.isAuthBusy.collectAsState()
    val updateState by viewModel.updateState.collectAsState()
    val wirelessDebugState by viewModel.wirelessDebugState.collectAsState()
    val ignoreHiddenFiles by viewModel.ignoreHiddenFiles.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by remember { mutableIntStateOf(0) }
    var editingTask by remember { mutableStateOf<SyncTask?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.snackbarMessage.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when (selectedTab) {
                            0 -> "DriveSync 同步任務"
                            1 -> "同步紀錄"
                            else -> "帳號與系統設定"
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    if (selectedTab == 0 && tasks.any { it.enabled }) {
                        IconButton(
                            onClick = { viewModel.syncAllNow() },
                            enabled = activeProgress == null
                        ) {
                            Icon(Icons.Default.Sync, contentDescription = "全部立即同步")
                        }
                    } else if (selectedTab == 1 && logs.isNotEmpty()) {
                        IconButton(onClick = { viewModel.clearLogs() }) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "清除紀錄")
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (selectedTab == 0) {
                FloatingActionButton(onClick = { showCreateDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = "新增同步任務")
                }
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Sync, contentDescription = null) },
                    label = { Text("同步任務") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.History, contentDescription = null) },
                    label = { Text("同步紀錄") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("設定") }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> TasksTab(
                    tasks = tasks,
                    activeProgress = activeProgress,
                    schedulerMode = schedulerMode,
                    isSignedIn = isSignedIn,
                    accountInfo = accountInfo,
                    permissionStatus = permissionStatus,
                    updateState = updateState,
                    onOpenUpdateDialog = { viewModel.openUpdateDialog() },
                    onGoToSettings = { selectedTab = 2 },
                    onRequestAllFilesAccess = onRequestAllFilesAccess,
                    onSyncAll = { viewModel.syncAllNow() },
                    onSyncOne = { viewModel.syncTaskNow(it) },
                    onToggleEnabled = { id, enabled -> viewModel.setTaskEnabled(id, enabled) },
                    onEditTask = { editingTask = it },
                    onDeleteTask = { viewModel.deleteTask(it) }
                )

                1 -> LogsTab(logs = logs)

                else -> SettingsTab(
                    viewModel = viewModel,
                    isSignedIn = isSignedIn,
                    isAuthBusy = isAuthBusy,
                    accountInfo = accountInfo,
                    permissionStatus = permissionStatus,
                    updateState = updateState,
                    wirelessDebugState = wirelessDebugState,
                    ignoreHiddenFiles = ignoreHiddenFiles,
                    onRequestAllFilesAccess = onRequestAllFilesAccess,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestIgnoreBatteryOptimization = onRequestIgnoreBatteryOptimization
                )
            }
        }
    }

    if (showCreateDialog) {
        TaskEditorDialog(
            viewModel = viewModel,
            initialTask = null,
            isSignedIn = isSignedIn,
            ignoreHiddenFiles = ignoreHiddenFiles,
            onDismiss = { showCreateDialog = false },
            onSave = { task ->
                viewModel.saveTask(task)
                showCreateDialog = false
            }
        )
    }

    editingTask?.let { task ->
        TaskEditorDialog(
            viewModel = viewModel,
            initialTask = task,
            isSignedIn = isSignedIn,
            ignoreHiddenFiles = ignoreHiddenFiles,
            onDismiss = { editingTask = null },
            onSave = { updated ->
                viewModel.saveTask(updated)
                editingTask = null
            }
        )
    }

    if (updateState.showDialog && updateState.availableRelease != null) {
        AppUpdateDialog(
            updateState = updateState,
            onDismiss = { viewModel.dismissUpdateDialog() },
            onDownloadAndInstall = { viewModel.downloadAndInstallUpdate() }
        )
    }
}

@Composable
private fun AppUpdateDialog(
    updateState: UpdateUiState,
    onDismiss: () -> Unit,
    onDownloadAndInstall: () -> Unit
) {
    val release = updateState.availableRelease ?: return
    AlertDialog(
        onDismissRequest = { if (!updateState.isDownloading) onDismiss() },
        icon = { Icon(Icons.Default.SystemUpdate, contentDescription = null) },
        title = { Text("發現新版本 ${release.tagName}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "目前版本：v${updateState.currentVersion}  →  最新版本：v${release.versionName}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                if (release.apkSizeBytes > 0L) {
                    Text(
                        text = "安裝檔大小：${formatFileSize(release.apkSizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                HorizontalDivider()
                Text(
                    text = release.releaseNotes,
                    style = MaterialTheme.typography.bodySmall
                )
                if (updateState.isDownloading) {
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { updateState.downloadProgress },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "下載中 ${(updateState.downloadProgress * 100).toInt()}%...",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDownloadAndInstall,
                enabled = !updateState.isDownloading
            ) {
                Text(if (updateState.isDownloading) "下載中..." else "立即下載並更新")
            }
        },
        dismissButton = {
            if (!updateState.isDownloading) {
                TextButton(onClick = onDismiss) { Text("稍後再說") }
            }
        }
    )
}

@Composable
private fun TasksTab(
    tasks: List<SyncTask>,
    activeProgress: SyncProgress?,
    schedulerMode: SchedulerMode,
    isSignedIn: Boolean,
    accountInfo: DriveAccountInfo?,
    permissionStatus: PermissionStatusState,
    updateState: UpdateUiState,
    onOpenUpdateDialog: () -> Unit,
    onGoToSettings: () -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onSyncAll: () -> Unit,
    onSyncOne: (String) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onEditTask: (SyncTask) -> Unit,
    onDeleteTask: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // New version available banner
        if (updateState.availableRelease != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.SystemUpdate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "發現新版本 ${updateState.availableRelease.tagName}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "點擊即可下載並安裝最新版本",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        TextButton(onClick = onOpenUpdateDialog) { Text("查看更新") }
                    }
                }
            }
        }
        // Overview status card
        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (isSignedIn) Icons.Default.CloudDone else Icons.Default.CloudOff,
                            contentDescription = null,
                            tint = if (isSignedIn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isSignedIn) {
                                    accountInfo?.email ?: "已連結 Google Drive"
                                } else {
                                    "尚未連結 Google Drive"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = schedulerMode.labelZh,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!isSignedIn) {
                            TextButton(onClick = onGoToSettings) { Text("前往登入") }
                        } else if (tasks.any { it.enabled }) {
                            Button(
                                onClick = onSyncAll,
                                enabled = activeProgress == null
                            ) {
                                Text("全部同步")
                            }
                        }
                    }
                }
            }
        }

        // Permission banner if missing All Files Access
        if (!permissionStatus.hasAllFilesAccess) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("需要「所有檔案存取權」", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "開啟後才能讀寫手機內的資料夾與檔案進行同步",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        TextButton(onClick = onRequestAllFilesAccess) { Text("去開啟") }
                    }
                }
            }
        }

        // Live sync progress
        if (activeProgress != null) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "正在同步：${activeProgress.taskName}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = activeProgress.phase,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (activeProgress.totalItems > 0) {
                            LinearProgressIndicator(
                                progress = {
                                    (activeProgress.completedItems.toFloat() / activeProgress.totalItems.toFloat())
                                        .coerceIn(0f, 1f)
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }

        if (tasks.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Cloud,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text("尚未建立任何同步任務", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "點擊右下角「+」新增手機與 Google Drive 的檔案或資料夾配對，即可每隔幾分鐘自動同步。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(tasks, key = { it.id }) { task ->
                SyncTaskCard(
                    task = task,
                    isBusy = activeProgress != null,
                    onSyncNow = { onSyncOne(task.id) },
                    onToggleEnabled = { onToggleEnabled(task.id, it) },
                    onEdit = { onEditTask(task) },
                    onDelete = { onDeleteTask(task.id) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncTaskCard(
    task: SyncTask,
    isBusy: Boolean,
    onSyncNow: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "手機：${task.localPath}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "雲端：${task.remotePathDisplay}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = task.enabled,
                    onCheckedChange = onToggleEnabled
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AssistChip(onClick = {}, label = { Text(task.targetType.labelZh) })
                AssistChip(onClick = {}, label = { Text(task.direction.shortLabelZh) })
                AssistChip(onClick = {}, label = { Text("每 ${task.intervalMinutes} 分鐘") })
                if (task.wifiOnly) {
                    AssistChip(onClick = {}, label = { Text("僅 Wi-Fi") })
                }
                if (task.syncDeletions) {
                    AssistChip(onClick = {}, label = { Text("同步刪除") })
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val timeStr = if (task.lastSyncAtMs > 0L) formatDateTime(task.lastSyncAtMs) else "尚未同步"
                    Text(
                        text = "上次同步：$timeStr",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (task.lastSyncSummary.isNotBlank()) {
                        Text(
                            text = task.lastSyncSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (task.lastSyncStatus == "ERROR") {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.secondary
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(onClick = onSyncNow, enabled = !isBusy) {
                    Icon(Icons.Default.Sync, contentDescription = "立即同步")
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "編輯")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "刪除")
                }
            }
        }
    }
}

@Composable
private fun LogsTab(logs: List<SyncLogEntry>) {
    if (logs.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "目前尚無同步紀錄",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(logs, key = { it.id }) { log ->
            var expanded by remember { mutableStateOf(false) }
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { if (log.details.isNotBlank()) expanded = !expanded }
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val (icon, tint) = when (log.status) {
                            "SUCCESS" -> Icons.Default.CheckCircle to MaterialTheme.colorScheme.secondary
                            "ERROR" -> Icons.Default.Error to MaterialTheme.colorScheme.error
                            else -> Icons.Default.Warning to MaterialTheme.colorScheme.tertiary
                        }
                        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = log.taskName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = formatDateTime(log.finishedAtMs),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = log.message.ifBlank { log.status },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (log.status == "ERROR") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    )
                    if (log.details.isNotBlank()) {
                        Text(
                            text = if (expanded) "點此收合明細" else "點此查看檔案明細",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        AnimatedVisibility(visible = expanded) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp)
                            ) {
                                Text(
                                    text = log.details,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    viewModel: MainViewModel,
    isSignedIn: Boolean,
    isAuthBusy: Boolean,
    accountInfo: DriveAccountInfo?,
    permissionStatus: PermissionStatusState,
    updateState: UpdateUiState,
    wirelessDebugState: WirelessDebugState,
    ignoreHiddenFiles: Boolean,
    onRequestAllFilesAccess: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestIgnoreBatteryOptimization: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Google Account card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Google Drive 帳號", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (isSignedIn) {
                    Text(
                        text = accountInfo?.displayName ?: "已連結 Google 帳號",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    if (!accountInfo?.email.isNullOrBlank()) {
                        Text(
                            text = accountInfo!!.email,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (accountInfo != null && accountInfo.limitBytes > 0L) {
                        val ratio = (accountInfo.usedBytes.toFloat() / accountInfo.limitBytes.toFloat()).coerceIn(0f, 1f)
                        LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                        Text(
                            text = "已使用 ${formatFileSize(accountInfo.usedBytes)} / ${formatFileSize(accountInfo.limitBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { viewModel.startGoogleSignIn() }, enabled = !isAuthBusy) {
                            Text("重新授權")
                        }
                        OutlinedButton(onClick = { viewModel.signOut() }, enabled = !isAuthBusy) {
                            Text("登出")
                        }
                    }
                } else {
                    Text(
                        text = "登入您的 Google 帳號並授權 Google Drive 存取權，即可自動同步手機與雲端檔案。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { viewModel.startGoogleSignIn() },
                        enabled = !isAuthBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isAuthBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text("使用 Google 帳號登入")
                    }
                }
            }
        }

        // 2. Permissions & background stability checklist
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("系統權限與背景穩定度", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                PermissionCheckRow(
                    title = "所有檔案存取權",
                    subtitle = "讀寫手機儲存空間的資料夾與檔案",
                    granted = permissionStatus.hasAllFilesAccess,
                    actionLabel = "開啟",
                    onAction = onRequestAllFilesAccess
                )
                HorizontalDivider()
                PermissionCheckRow(
                    title = "通知權限",
                    subtitle = "顯示高頻同步前景服務常駐通知（<15 分鐘必需）",
                    granted = permissionStatus.hasNotificationPermission,
                    actionLabel = "允許",
                    onAction = onRequestNotificationPermission
                )
                HorizontalDivider()
                PermissionCheckRow(
                    title = "忽略電池最佳化",
                    subtitle = "避免手機進入休眠後中斷每數分鐘的自動同步",
                    granted = permissionStatus.isIgnoringBatteryOptimization,
                    actionLabel = "設定",
                    onAction = onRequestIgnoreBatteryOptimization
                )
            }
        }

        // 2.2 Sync preferences card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("同步選項", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "忽略隱藏檔案與資料夾",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "自動略過以點（.）開頭的隱藏資料夾與檔案，不進行上傳或下載",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = ignoreHiddenFiles,
                        onCheckedChange = { viewModel.setIgnoreHiddenFiles(it) }
                    )
                }
            }
        }

        // 2.5 Pre-sync wireless debugging & port recorder card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "同步前自動開啟無線偵錯並記錄連線埠",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "定時同步上傳前自動開啟無線偵錯、等待 10 秒並掃描本機 30000–49999 連線埠寫入 x60-port.txt",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = wirelessDebugState.enabled,
                        onCheckedChange = { viewModel.setWirelessDebugEnabled(it) }
                    )
                }

                val lastTimePrefix = if (wirelessDebugState.lastRunAtMs > 0L) {
                    "上次執行：${formatDateTime(wirelessDebugState.lastRunAtMs)} · "
                } else {
                    "上次執行："
                }
                Text(
                    text = "$lastTimePrefix${wirelessDebugState.lastStatusText}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (wirelessDebugState.isRunning) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    if (wirelessDebugState.progressText.isNotBlank()) {
                        Text(
                            text = wirelessDebugState.progressText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                OutlinedButton(
                    onClick = { viewModel.runWirelessDebugNow() },
                    enabled = !wirelessDebugState.isRunning
                ) {
                    if (wirelessDebugState.isRunning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("執行中...")
                    } else {
                        Text("立即執行一次")
                    }
                }
            }
        }

        // 3. App version & private/public GitHub Releases auto-update card
        var showUpdateConfigDialog by remember { mutableStateOf(false) }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("應用程式更新", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "目前版本：v${updateState.currentVersion} · ${if (updateState.isPrivateChannel) "私人更新通道" else "公開更新通道"}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = updateState.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (updateState.isDownloading) {
                    LinearProgressIndicator(
                        progress = { updateState.downloadProgress },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.checkForUpdates(silent = false) },
                        enabled = !updateState.isChecking && !updateState.isDownloading
                    ) {
                        if (updateState.isChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text("檢查更新")
                    }
                    if (updateState.availableRelease != null) {
                        Button(
                            onClick = { viewModel.openUpdateDialog() },
                            enabled = !updateState.isDownloading
                        ) {
                            Text("安裝 ${updateState.availableRelease.tagName}")
                        }
                    } else {
                        TextButton(onClick = { showUpdateConfigDialog = true }) {
                            Text("更新通道設定")
                        }
                    }
                }
            }
        }

        if (showUpdateConfigDialog) {
            UpdateChannelConfigDialog(
                onDismiss = { showUpdateConfigDialog = false },
                onSave = { repo, token ->
                    viewModel.saveCustomUpdateConfig(repo, token)
                    showUpdateConfigDialog = false
                },
                onReset = {
                    viewModel.resetCustomUpdateConfig()
                    showUpdateConfigDialog = false
                }
            )
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun UpdateChannelConfigDialog(
    onDismiss: () -> Unit,
    onSave: (repo: String, token: String) -> Unit,
    onReset: () -> Unit
) {
    var repoInput by remember { mutableStateOf("") }
    var tokenInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("私人更新通道設定") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "若由 GitHub Actions 建置私人發佈版本，已自動內建唯讀更新通道；僅需在權杖過期更換或切換私人儲存庫時重新輸入。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = repoInput,
                    onValueChange = { repoInput = it },
                    label = { Text("私人儲存庫（留空維持預設）") },
                    placeholder = { Text("owner/private-releases") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    label = { Text("唯讀 Fine-Grained Token（留空維持預設）") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(repoInput, tokenInput) }) {
                Text("儲存")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onReset) { Text("還原預設") }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

@Composable
private fun PermissionCheckRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = null,
            tint = if (granted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (granted) {
            Text(
                "已開啟",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary
            )
        } else {
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

private fun formatDateTime(epochMs: Long): String {
    val fmt = SimpleDateFormat("MM/dd HH:mm:ss", Locale.getDefault())
    return fmt.format(Date(epochMs))
}
