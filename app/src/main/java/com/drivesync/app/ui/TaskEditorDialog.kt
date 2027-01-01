package com.drivesync.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.drivesync.app.data.ConflictPolicy
import com.drivesync.app.data.SyncDirection
import com.drivesync.app.data.SyncTask
import com.drivesync.app.data.TargetType
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskEditorDialog(
    viewModel: MainViewModel,
    initialTask: SyncTask?,
    isSignedIn: Boolean,
    ignoreHiddenFiles: Boolean = true,
    onDismiss: () -> Unit,
    onSave: (SyncTask) -> Unit
) {
    var name by remember { mutableStateOf(initialTask?.name ?: "") }
    var targetType by remember { mutableStateOf(initialTask?.targetType ?: TargetType.FOLDER) }
    var localPath by remember { mutableStateOf(initialTask?.localPath ?: "/storage/emulated/0/Documents") }
    var remoteId by remember { mutableStateOf(initialTask?.remoteId ?: "root") }
    var remotePathDisplay by remember { mutableStateOf(initialTask?.remotePathDisplay ?: "我的雲端硬碟") }
    var direction by remember { mutableStateOf(initialTask?.direction ?: SyncDirection.TWO_WAY) }
    var conflictPolicy by remember { mutableStateOf(initialTask?.conflictPolicy ?: ConflictPolicy.NEWER_WINS) }
    var intervalSlider by remember { mutableFloatStateOf((initialTask?.intervalMinutes ?: 5).toFloat()) }
    var wifiOnly by remember { mutableStateOf(initialTask?.wifiOnly ?: false) }
    var syncDeletions by remember { mutableStateOf(initialTask?.syncDeletions ?: false) }

    var showLocalPicker by remember { mutableStateOf(false) }
    var showDrivePicker by remember { mutableStateOf(false) }

    val intervalMinutes = intervalSlider.roundToInt().coerceIn(1, 60)
    val presetIntervals = listOf(1, 2, 3, 5, 10, 15, 30, 60)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (initialTask == null) "新增同步任務" else "編輯同步任務")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("任務名稱") },
                    placeholder = { Text("例如：工作筆記、相片備份") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("同步類型", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TargetType.entries.forEach { type ->
                        FilterChip(
                            selected = targetType == type,
                            onClick = { targetType = type },
                            label = { Text(type.labelZh) }
                        )
                    }
                }

                // Local path picker
                OutlinedTextField(
                    value = localPath,
                    onValueChange = { localPath = it },
                    label = { Text(if (targetType == TargetType.FOLDER) "手機資料夾路徑" else "手機檔案路徑") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = { showLocalPicker = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (targetType == TargetType.FOLDER) "瀏覽手機資料夾" else "瀏覽手機檔案")
                }

                // Remote path picker
                OutlinedTextField(
                    value = remotePathDisplay,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Google Drive 目標位置") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        if (isSignedIn) {
                            showDrivePicker = true
                        } else {
                            viewModel.showMessage("請先至「設定與帳號」登入 Google 帳號")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("瀏覽 Google Drive")
                }

                HorizontalDivider()

                Text("同步方向", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SyncDirection.entries.forEach { dir ->
                        FilterChip(
                            selected = direction == dir,
                            onClick = { direction = dir },
                            label = { Text(dir.labelZh) }
                        )
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("同步頻率", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = "每 $intervalMinutes 分鐘",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    presetIntervals.forEach { preset ->
                        FilterChip(
                            selected = intervalMinutes == preset,
                            onClick = { intervalSlider = preset.toFloat() },
                            label = { Text("${preset}分") }
                        )
                    }
                }

                Slider(
                    value = intervalSlider,
                    onValueChange = { intervalSlider = it },
                    valueRange = 1f..60f,
                    steps = 58
                )

                Text(
                    text = if (intervalMinutes < 15) {
                        "高頻模式（<15 分鐘）：自動啟用前景服務通知，確保 Android 背景穩定執行"
                    } else {
                        "省電模式（≥15 分鐘）：使用 Android WorkManager 背景排程，無需常駐通知"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (intervalMinutes < 15) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                )

                if (direction == SyncDirection.TWO_WAY) {
                    HorizontalDivider()
                    Text("檔案衝突處理方式", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ConflictPolicy.entries.forEach { policy ->
                            FilterChip(
                                selected = conflictPolicy == policy,
                                onClick = { conflictPolicy = policy },
                                label = { Text(policy.labelZh) }
                            )
                        }
                    }
                    Text(
                        text = conflictPolicy.descriptionZh,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("僅在 Wi-Fi 下同步", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "避免消耗行動數據流量",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = wifiOnly, onCheckedChange = { wifiOnly = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("同步刪除操作", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "一端刪除檔案時同步刪除另一端（雲端會移至垃圾桶）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = syncDeletions, onCheckedChange = { syncDeletions = it })
                }

                Spacer(Modifier.height(4.dp))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmedLocal = localPath.trim()
                    if (trimmedLocal.isEmpty()) {
                        viewModel.showMessage("請選擇手機端路徑")
                        return@TextButton
                    }
                    val finalName = name.trim().ifEmpty {
                        File(trimmedLocal).name.ifEmpty { "同步任務" }
                    }
                    val saved = (initialTask ?: SyncTask(
                        name = finalName,
                        localPath = trimmedLocal,
                        remoteId = remoteId,
                        remotePathDisplay = remotePathDisplay
                    )).copy(
                        name = finalName,
                        targetType = targetType,
                        localPath = trimmedLocal,
                        remoteId = remoteId,
                        remotePathDisplay = remotePathDisplay,
                        direction = direction,
                        conflictPolicy = conflictPolicy,
                        intervalMinutes = intervalMinutes,
                        wifiOnly = wifiOnly,
                        syncDeletions = syncDeletions
                    )
                    onSave(saved)
                }
            ) {
                Text("儲存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )

    if (showLocalPicker) {
        LocalPathPickerDialog(
            targetType = targetType,
            initialPath = localPath,
            ignoreHiddenFiles = ignoreHiddenFiles,
            onDismiss = { showLocalPicker = false },
            onSelected = { path ->
                localPath = path
                if (name.isBlank()) {
                    name = File(path).name
                }
                showLocalPicker = false
            }
        )
    }

    if (showDrivePicker) {
        GoogleDrivePickerDialog(
            viewModel = viewModel,
            targetType = targetType,
            onDismiss = { showDrivePicker = false },
            onSelected = { id, display ->
                remoteId = id
                remotePathDisplay = display
                showDrivePicker = false
            }
        )
    }
}
