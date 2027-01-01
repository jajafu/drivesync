package com.drivesync.app.ui

import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.drivesync.app.data.DriveFileItem
import com.drivesync.app.data.TargetType
import java.io.File

@Composable
fun LocalPathPickerDialog(
    targetType: TargetType,
    initialPath: String,
    ignoreHiddenFiles: Boolean = true,
    onDismiss: () -> Unit,
    onSelected: (String) -> Unit
) {
    val defaultRoot = remember {
        Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0"
    }
    var currentDir by remember {
        val candidate = File(initialPath)
        mutableStateOf(
            when {
                initialPath.isNotBlank() && candidate.isDirectory -> candidate
                initialPath.isNotBlank() && candidate.parentFile?.isDirectory == true -> candidate.parentFile!!
                else -> File(defaultRoot)
            }
        )
    }
    var refreshTrigger by remember { mutableStateOf(0) }
    var showCreateFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    val entries = remember(currentDir, refreshTrigger, ignoreHiddenFiles) {
        val children = currentDir.listFiles()?.toList().orEmpty()
        children
            .filter { !ignoreHiddenFiles || !it.name.startsWith(".") }
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (currentDir.parentFile != null && currentDir.absolutePath != "/") {
                    IconButton(onClick = { currentDir = currentDir.parentFile!! }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上一層")
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (targetType == TargetType.FOLDER) "選擇手機資料夾" else "選擇手機檔案",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = currentDir.absolutePath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { showCreateFolder = true }) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = "新增資料夾")
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (entries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "此資料夾為空或尚未授予所有檔案存取權",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                    ) {
                        items(entries, key = { it.absolutePath }) { item ->
                            val selectable = item.isDirectory || targetType == TargetType.FILE
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = selectable) {
                                        if (item.isDirectory) {
                                            currentDir = item
                                        } else if (targetType == TargetType.FILE) {
                                            onSelected(item.absolutePath)
                                        }
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (item.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                                    contentDescription = null,
                                    tint = if (item.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (!item.isDirectory) {
                                        Text(
                                            text = formatFileSize(item.length()),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (targetType == TargetType.FOLDER) {
                TextButton(onClick = { onSelected(currentDir.absolutePath) }) {
                    Text("選擇此資料夾")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )

    if (showCreateFolder) {
        AlertDialog(
            onDismissRequest = { showCreateFolder = false },
            title = { Text("在手機建立資料夾") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("資料夾名稱") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = newFolderName.trim()
                        if (trimmed.isNotEmpty()) {
                            val dir = File(currentDir, trimmed)
                            dir.mkdirs()
                            refreshTrigger++
                        }
                        newFolderName = ""
                        showCreateFolder = false
                    }
                ) { Text("建立") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolder = false }) { Text("取消") }
            }
        )
    }
}

private data class DriveBreadcrumb(val id: String, val name: String)

@Composable
fun GoogleDrivePickerDialog(
    viewModel: MainViewModel,
    targetType: TargetType,
    onDismiss: () -> Unit,
    onSelected: (remoteId: String, displayPath: String) -> Unit
) {
    val stack = remember {
        mutableStateListOf(DriveBreadcrumb("root", "我的雲端硬碟"))
    }
    val current = stack.last()
    val browserState by viewModel.driveBrowser.collectAsState()
    var showCreateFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    LaunchedEffect(current.id) {
        viewModel.loadDriveFolder(current.id)
    }

    val currentPathDisplay = stack.joinToString(" / ") { it.name }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (stack.size > 1) {
                    IconButton(onClick = { stack.removeAt(stack.lastIndex) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上一層")
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (targetType == TargetType.FOLDER) "選擇 Google Drive 資料夾" else "選擇雲端檔案或目標資料夾",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = currentPathDisplay,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { showCreateFolder = true }) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = "新增雲端資料夾")
                }
                IconButton(onClick = { viewModel.loadDriveFolder(current.id) }) {
                    Icon(Icons.Default.Refresh, contentDescription = "重新整理")
                }
            }
        },
        text = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 320.dp)
            ) {
                when {
                    browserState.isLoading -> {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }

                    browserState.error != null -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = browserState.error ?: "讀取錯誤",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            TextButton(onClick = { viewModel.loadDriveFolder(current.id) }) {
                                Text("重試")
                            }
                        }
                    }

                    browserState.items.isEmpty() -> {
                        Text(
                            text = "此雲端資料夾目前沒有項目",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    else -> {
                        LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            items(browserState.items, key = { it.id }) { item ->
                                DrivePickerRow(
                                    item = item,
                                    targetType = targetType,
                                    onClick = {
                                        if (item.isFolder) {
                                            stack.add(DriveBreadcrumb(item.id, item.name))
                                        } else if (targetType == TargetType.FILE && !item.isGoogleWorkspaceNative) {
                                            onSelected(item.id, "$currentPathDisplay / ${item.name}")
                                        }
                                    }
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSelected(current.id, currentPathDisplay) }) {
                Text(if (targetType == TargetType.FOLDER) "選擇此資料夾" else "同步至此資料夾")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )

    if (showCreateFolder) {
        AlertDialog(
            onDismissRequest = { showCreateFolder = false },
            title = { Text("在 Google Drive 建立資料夾") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("資料夾名稱") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = newFolderName.trim()
                        if (trimmed.isNotEmpty()) {
                            viewModel.createDriveFolder(current.id, trimmed)
                        }
                        newFolderName = ""
                        showCreateFolder = false
                    }
                ) { Text("建立") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolder = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun DrivePickerRow(
    item: DriveFileItem,
    targetType: TargetType,
    onClick: () -> Unit
) {
    val enabled = item.isFolder || (targetType == TargetType.FILE && !item.isGoogleWorkspaceNative)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (item.isFolder) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
            contentDescription = null,
            tint = if (item.isFolder) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (item.isGoogleWorkspaceNative) {
                Text(
                    text = "Google 線上文件（不支援二進位同步）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (!item.isFolder) {
                Text(
                    text = formatFileSize(item.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return if (idx == 0) "${bytes} B" else String.format("%.1f %s", value, units[idx])
}
