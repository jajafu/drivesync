package com.drivesync.app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.drivesync.app.auth.GoogleDriveAuthManager
import com.drivesync.app.data.AppPreferences
import com.drivesync.app.data.DriveFileItem
import com.drivesync.app.data.SyncLogEntry
import com.drivesync.app.data.SyncProgress
import com.drivesync.app.data.SyncRepository
import com.drivesync.app.data.SyncTask
import com.drivesync.app.data.SyncedEntry
import com.drivesync.app.data.TargetType
import com.drivesync.app.debug.WirelessDebugPortRecorder
import com.drivesync.app.drive.GoogleDriveClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

data class SyncRunResult(
    val status: String,
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val deleted: Int = 0,
    val conflicts: Int = 0,
    val summary: String = ""
)

class SyncEngine(
    private val context: Context,
    private val repository: SyncRepository,
    private val authManager: GoogleDriveAuthManager,
    private val driveClient: GoogleDriveClient,
    private val wirelessDebugRecorder: WirelessDebugPortRecorder? = null,
    private val appPreferences: AppPreferences? = null
) {
    private val syncMutex = Mutex()

    suspend fun syncAllEnabled(dueOnly: Boolean = false): List<SyncRunResult> {
        val now = System.currentTimeMillis()
        val tasks = repository.getAllTasksNow().filter { task ->
            task.enabled && (!dueOnly || isTaskDue(task, now))
        }
        val results = mutableListOf<SyncRunResult>()
        for (task in tasks) {
            results += syncTask(task.id)
        }
        return results
    }

    fun isTaskDue(task: SyncTask, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!task.enabled) return false
        if (task.lastSyncAtMs <= 0L) return true
        val intervalMs = task.intervalMinutes.coerceIn(1, 60) * 60_000L
        return (nowMs - task.lastSyncAtMs) >= intervalMs
    }

    suspend fun syncTask(taskId: String): SyncRunResult = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            val task = repository.getTaskById(taskId)
                ?: return@withContext SyncRunResult("ERROR", summary = "找不到同步任務")

            val startedAt = System.currentTimeMillis()
            val detailLines = mutableListOf<String>()

            if (!hasInternetConnection()) {
                return@withContext finishSkipped(task, startedAt, "無網路連線，已略過")
            }
            if (task.wifiOnly && !isOnWifi()) {
                return@withContext finishSkipped(task, startedAt, "目前非 Wi-Fi 網路，已略過")
            }

            try {
                if (wirelessDebugRecorder?.isEnabled() == true) {
                    val targetDir = when (task.targetType) {
                        TargetType.FOLDER -> File(task.localPath)
                        TargetType.FILE -> File(task.localPath).parentFile
                    }
                    val preSyncSummary = runCatching {
                        wirelessDebugRecorder.execute(
                            targetDirs = listOfNotNull(targetDir),
                            onPhaseUpdate = { phase ->
                                repository.setActiveProgress(
                                    SyncProgress(task.id, task.name, phase, 0, 0)
                                )
                            }
                        )
                    }.getOrElse { e ->
                        "前置無線偵錯記錄失敗：${e.localizedMessage ?: e.javaClass.simpleName}"
                    }
                    detailLines += "無線偵錯記錄：$preSyncSummary"
                }

                repository.setActiveProgress(
                    SyncProgress(task.id, task.name, "正在驗證 Google 帳號...", 0, 0)
                )
                val token = authManager.getAccessTokenSilently()

                val runResult = when (task.targetType) {
                    TargetType.FOLDER -> syncFolderTask(task, token, detailLines)
                    TargetType.FILE -> syncSingleFileTask(task, token, detailLines)
                }

                val finishedAt = System.currentTimeMillis()
                repository.updateTaskSyncResult(task.id, finishedAt, runResult.status, runResult.summary)
                repository.addLog(
                    SyncLogEntry(
                        taskId = task.id,
                        taskName = task.name,
                        startedAtMs = startedAt,
                        finishedAtMs = finishedAt,
                        status = runResult.status,
                        uploadedCount = runResult.uploaded,
                        downloadedCount = runResult.downloaded,
                        deletedCount = runResult.deleted,
                        conflictCount = runResult.conflicts,
                        message = runResult.summary,
                        details = detailLines.joinToString("\n")
                    )
                )
                runResult
            } catch (e: Exception) {
                val finishedAt = System.currentTimeMillis()
                val errMsg = e.localizedMessage ?: e.javaClass.simpleName
                detailLines += "錯誤: $errMsg"
                repository.updateTaskSyncResult(task.id, finishedAt, "ERROR", errMsg)
                repository.addLog(
                    SyncLogEntry(
                        taskId = task.id,
                        taskName = task.name,
                        startedAtMs = startedAt,
                        finishedAtMs = finishedAt,
                        status = "ERROR",
                        message = errMsg,
                        details = detailLines.joinToString("\n")
                    )
                )
                SyncRunResult("ERROR", summary = errMsg)
            } finally {
                repository.setActiveProgress(null)
            }
        }
    }

    private fun syncFolderTask(
        task: SyncTask,
        token: String,
        details: MutableList<String>
    ): SyncRunResult {
        val localRoot = File(task.localPath)
        if (!localRoot.exists() && !localRoot.mkdirs()) {
            throw IllegalStateException("無法存取或建立手機資料夾：${task.localPath}（請確認已開啟所有檔案存取權）")
        }
        if (!localRoot.isDirectory) {
            throw IllegalStateException("本地路徑不是資料夾：${task.localPath}")
        }

        val ignoreHidden = appPreferences?.isIgnoreHiddenFiles() ?: true

        repository.setActiveProgress(SyncProgress(task.id, task.name, "掃描手機檔案中...", 0, 0))
        val localMap = scanLocalFolder(localRoot, ignoreHidden)

        repository.setActiveProgress(SyncProgress(task.id, task.name, "掃描 Google Drive 中...", 0, 0))
        val remoteTree = driveClient.listTreeRecursive(token, task.remoteId, ignoreHidden)
        val remoteFolders = remoteTree.folders.toMutableMap()
        if (remoteTree.skippedGoogleDocs.isNotEmpty()) {
            details += "已略過 ${remoteTree.skippedGoogleDocs.size} 個 Google 線上文件 (Docs/Sheets/Slides)"
        }

        val remoteMap = remoteTree.files.mapValues { (relPath, item) ->
            RemoteFileSnapshot(
                relativePath = relPath,
                fileId = item.id,
                size = item.size,
                modifiedMs = item.modifiedTimeMs,
                md5 = item.md5Checksum
            )
        }

        val prevEntries = repository.getSyncedEntries(task.id)
        val actions = SyncPlanner.plan(
            direction = task.direction,
            conflictPolicy = task.conflictPolicy,
            syncDeletions = task.syncDeletions,
            localFiles = localMap,
            remoteFiles = remoteMap,
            previousEntries = prevEntries
        )

        val uploaded = AtomicInteger(0)
        val downloaded = AtomicInteger(0)
        val deleted = AtomicInteger(0)
        val conflicts = AtomicInteger(0)
        val errors = AtomicInteger(0)

        val recordOnlyActions = actions.filterIsInstance<SyncAction.RecordAlreadySynced>()
        val activeActions = actions.filterNot { it is SyncAction.RecordAlreadySynced }
        val totalWork = activeActions.size
        val completedWork = AtomicInteger(0)
        val threadSafeDetails = Collections.synchronizedList(mutableListOf<String>())
        val dbLock = Any()

        for (action in recordOnlyActions) {
            try {
                repository.upsertSyncedEntry(
                    SyncedEntry(
                        taskId = task.id,
                        relativePath = action.relativePath,
                        isFolder = false,
                        remoteFileId = action.remoteFileId,
                        lastLocalModifiedMs = action.localModifiedMs,
                        lastLocalSize = action.localSize,
                        lastRemoteModifiedMs = action.remoteModifiedMs,
                        lastRemoteMd5 = action.remoteMd5,
                        lastSyncedAtMs = System.currentTimeMillis()
                    )
                )
            } catch (e: Exception) {
                errors.incrementAndGet()
                threadSafeDetails += "! 失敗 (${action.relativePath}): ${e.localizedMessage ?: e.javaClass.simpleName}"
            }
        }

        // Pre-create remote parent folders sequentially before parallel uploads
        // to avoid race conditions that create duplicate folders on Google Drive.
        val resolvedParentIds = mutableMapOf<String, String>()
        for (action in activeActions) {
            if (action is SyncAction.UploadNew || action is SyncAction.ResolveConflictKeepBoth) {
                val localFile = File(localRoot, action.relativePath)
                if (action is SyncAction.ResolveConflictKeepBoth && !localFile.exists()) {
                    continue
                }
                try {
                    val parentId = ensureRemoteParentFolder(
                        token = token,
                        rootFolderId = task.remoteId,
                        relativePath = action.relativePath,
                        folderCache = remoteFolders
                    )
                    resolvedParentIds[action.relativePath] = parentId
                } catch (e: Exception) {
                    // Fallback: worker will report error if parent is missing
                    threadSafeDetails += "! 建立雲端資料夾失敗 (${action.relativePath}): ${e.localizedMessage ?: e.javaClass.simpleName}"
                }
            }
        }

        fun runAction(action: SyncAction) {
            try {
                when (action) {
                    is SyncAction.RecordAlreadySynced -> Unit

                    is SyncAction.UploadNew -> {
                        val done = completedWork.incrementAndGet()
                        repository.setActiveProgress(
                            SyncProgress(task.id, task.name, "上傳 ${action.relativePath}", done, totalWork)
                        )
                        val localFile = File(localRoot, action.relativePath)
                        val parentId = resolvedParentIds[action.relativePath] ?: synchronized(remoteFolders) {
                            ensureRemoteParentFolder(
                                token = token,
                                rootFolderId = task.remoteId,
                                relativePath = action.relativePath,
                                folderCache = remoteFolders
                            )
                        }
                        val uploadedItem = driveClient.uploadFile(
                            accessToken = token,
                            localFile = localFile,
                            remoteName = localFile.name,
                            parentId = parentId,
                            existingFileId = null
                        )
                        synchronized(dbLock) {
                            recordSynced(task.id, action.relativePath, localFile, uploadedItem)
                        }
                        uploaded.incrementAndGet()
                        threadSafeDetails += "↑ 上傳新增: ${action.relativePath}"
                    }

                    is SyncAction.UploadUpdate -> {
                        val done = completedWork.incrementAndGet()
                        repository.setActiveProgress(
                            SyncProgress(task.id, task.name, "更新雲端 ${action.relativePath}", done, totalWork)
                        )
                        val localFile = File(localRoot, action.relativePath)
                        val uploadedItem = driveClient.uploadFile(
                            accessToken = token,
                            localFile = localFile,
                            remoteName = localFile.name,
                            parentId = null,
                            existingFileId = action.remoteFileId
                        )
                        synchronized(dbLock) {
                            recordSynced(task.id, action.relativePath, localFile, uploadedItem)
                        }
                        uploaded.incrementAndGet()
                        threadSafeDetails += "↑ 上傳更新: ${action.relativePath}"
                    }

                    is SyncAction.DownloadNew -> {
                        val done = completedWork.incrementAndGet()
                        repository.setActiveProgress(
                            SyncProgress(task.id, task.name, "下載 ${action.relativePath}", done, totalWork)
                        )
                        val destFile = File(localRoot, action.relativePath)
                        driveClient.downloadFile(token, action.remoteFileId, destFile, action.remoteModifiedMs)
                        val remoteItem = remoteTree.files[action.relativePath]
                        if (remoteItem != null) {
                            synchronized(dbLock) {
                                recordSynced(task.id, action.relativePath, destFile, remoteItem)
                            }
                        }
                        downloaded.incrementAndGet()
                        threadSafeDetails += "↓ 下載新增: ${action.relativePath}"
                    }

                    is SyncAction.DownloadUpdate -> {
                        val done = completedWork.incrementAndGet()
                        repository.setActiveProgress(
                            SyncProgress(task.id, task.name, "更新手機 ${action.relativePath}", done, totalWork)
                        )
                        val destFile = File(localRoot, action.relativePath)
                        driveClient.downloadFile(token, action.remoteFileId, destFile, action.remoteModifiedMs)
                        val remoteItem = remoteTree.files[action.relativePath]
                        if (remoteItem != null) {
                            synchronized(dbLock) {
                                recordSynced(task.id, action.relativePath, destFile, remoteItem)
                            }
                        }
                        downloaded.incrementAndGet()
                        threadSafeDetails += "↓ 下載覆蓋: ${action.relativePath}"
                    }

                    is SyncAction.DeleteLocal -> {
                        val done = completedWork.incrementAndGet()
                        repository.setActiveProgress(
                            SyncProgress(task.id, task.name, "刪除本地 ${action.relativePath}", done, totalWork)
                        )
                        val localFile = File(localRoot, action.relativePath)
                        if (!localFile.exists() || localFile.delete()) {
                            synchronized(dbLock) {
                                repository.deleteSyncedEntry(task.id, action.relativePath)
                            }
                            deleted.incrementAndGet()
                            threadSafeDetails += "✕ 刪除本地: ${action.relativePath}"
                        }
                    }

                    is SyncAction.TrashRemote -> {
                        val done = completedWork.incrementAndGet()
                        repository.setActiveProgress(
                            SyncProgress(task.id, task.name, "移至雲端垃圾桶 ${action.relativePath}", done, totalWork)
                        )
                        driveClient.trashFile(token, action.remoteFileId)
                        synchronized(dbLock) {
                            repository.deleteSyncedEntry(task.id, action.relativePath)
                        }
                        deleted.incrementAndGet()
                        threadSafeDetails += "✕ 雲端移至垃圾桶: ${action.relativePath}"
                    }

                    is SyncAction.ResolveConflictKeepBoth -> {
                        val done = completedWork.incrementAndGet()
                        repository.setActiveProgress(
                            SyncProgress(task.id, task.name, "處理衝突 ${action.relativePath}", done, totalWork)
                        )
                        val localFile = File(localRoot, action.relativePath)
                        val conflictFile = buildConflictCopyFile(localFile)
                        if (localFile.exists()) {
                            localFile.copyTo(conflictFile, overwrite = true)
                            val parentId = resolvedParentIds[action.relativePath] ?: synchronized(remoteFolders) {
                                ensureRemoteParentFolder(
                                    token = token,
                                    rootFolderId = task.remoteId,
                                    relativePath = action.relativePath,
                                    folderCache = remoteFolders
                                )
                            }
                            val uploadedConflict = driveClient.uploadFile(
                                accessToken = token,
                                localFile = conflictFile,
                                remoteName = conflictFile.name,
                                parentId = parentId,
                                existingFileId = null
                            )
                            val conflictRelPath = conflictFile.relativeTo(localRoot).path.replace('\\', '/')
                            synchronized(dbLock) {
                                recordSynced(task.id, conflictRelPath, conflictFile, uploadedConflict)
                            }
                            uploaded.incrementAndGet()
                        }
                        driveClient.downloadFile(token, action.remoteFileId, localFile, action.remoteModifiedMs)
                        val remoteItem = remoteTree.files[action.relativePath]
                        if (remoteItem != null) {
                            synchronized(dbLock) {
                                recordSynced(task.id, action.relativePath, localFile, remoteItem)
                            }
                        }
                        downloaded.incrementAndGet()
                        conflicts.incrementAndGet()
                        threadSafeDetails += "⚠ 衝突保留兩份: ${action.relativePath} → ${conflictFile.name}"
                    }
                }
            } catch (e: Exception) {
                errors.incrementAndGet()
                threadSafeDetails += "! 失敗 (${action.relativePath}): ${e.localizedMessage ?: e.javaClass.simpleName}"
            }
        }

        if (activeActions.size <= 1) {
            activeActions.forEach { runAction(it) }
        } else {
            val workerCount = minOf(TRANSFER_CONCURRENCY, activeActions.size)
            val executor = Executors.newFixedThreadPool(workerCount)
            try {
                val futures: List<Future<*>> = activeActions.map { action ->
                    executor.submit { runAction(action) }
                }
                for (future in futures) {
                    future.get()
                }
            } finally {
                executor.shutdownNow()
            }
        }

        synchronized(threadSafeDetails) {
            details += threadSafeDetails
        }

        // Clean up stale entries that no longer exist on either side
        val currentKeys = localMap.keys + remoteMap.keys
        for (oldPath in prevEntries.keys) {
            if (oldPath !in currentKeys) {
                repository.deleteSyncedEntry(task.id, oldPath)
            }
        }

        val finalUploaded = uploaded.get()
        val finalDownloaded = downloaded.get()
        val finalDeleted = deleted.get()
        val finalConflicts = conflicts.get()
        val finalErrors = errors.get()
        val status = if (finalErrors == 0) "SUCCESS" else "PARTIAL"
        val summary = buildSummary(finalUploaded, finalDownloaded, finalDeleted, finalConflicts, finalErrors)
        return SyncRunResult(status, finalUploaded, finalDownloaded, finalDeleted, finalConflicts, summary)
    }

    private fun syncSingleFileTask(
        task: SyncTask,
        token: String,
        details: MutableList<String>
    ): SyncRunResult {
        val localFile = File(task.localPath)
        val fileName = localFile.name
        if (fileName.isBlank()) {
            throw IllegalStateException("本地檔案路徑無效：${task.localPath}")
        }

        repository.setActiveProgress(SyncProgress(task.id, task.name, "檢查檔案狀態中...", 0, 1))
        val remoteTarget = driveClient.getFileMetadata(token, task.remoteId)
        val remoteParentId: String
        val remoteFileItem: DriveFileItem?

        if (remoteTarget != null && remoteTarget.isFolder) {
            // Remote ID points to a Drive folder -> match a file with the same name inside it
            remoteParentId = remoteTarget.id
            remoteFileItem = driveClient.listChildren(token, remoteParentId)
                .firstOrNull { !it.isFolder && !it.isGoogleWorkspaceNative && it.name == fileName }
        } else {
            remoteParentId = remoteTarget?.parentId ?: "root"
            remoteFileItem = remoteTarget?.takeIf { !it.trashed && !it.isGoogleWorkspaceNative }
        }

        val localMap = if (localFile.exists() && localFile.isFile) {
            mapOf(
                fileName to LocalFileSnapshot(
                    relativePath = fileName,
                    size = localFile.length(),
                    modifiedMs = localFile.lastModified(),
                    md5Provider = { computeMd5(localFile) }
                )
            )
        } else emptyMap()

        val remoteMap = if (remoteFileItem != null) {
            mapOf(
                fileName to RemoteFileSnapshot(
                    relativePath = fileName,
                    fileId = remoteFileItem.id,
                    size = remoteFileItem.size,
                    modifiedMs = remoteFileItem.modifiedTimeMs,
                    md5 = remoteFileItem.md5Checksum
                )
            )
        } else emptyMap()

        val prevEntries = repository.getSyncedEntries(task.id)
        val actions = SyncPlanner.plan(
            direction = task.direction,
            conflictPolicy = task.conflictPolicy,
            syncDeletions = task.syncDeletions,
            localFiles = localMap,
            remoteFiles = remoteMap,
            previousEntries = prevEntries
        )

        var uploaded = 0
        var downloaded = 0
        var deleted = 0
        var conflicts = 0

        for (action in actions) {
            when (action) {
                is SyncAction.RecordAlreadySynced -> {
                    repository.upsertSyncedEntry(
                        SyncedEntry(
                            taskId = task.id,
                            relativePath = fileName,
                            isFolder = false,
                            remoteFileId = action.remoteFileId,
                            lastLocalModifiedMs = action.localModifiedMs,
                            lastLocalSize = action.localSize,
                            lastRemoteModifiedMs = action.remoteModifiedMs,
                            lastRemoteMd5 = action.remoteMd5,
                            lastSyncedAtMs = System.currentTimeMillis()
                        )
                    )
                }

                is SyncAction.UploadNew -> {
                    repository.setActiveProgress(SyncProgress(task.id, task.name, "上傳 $fileName", 1, 1))
                    val item = driveClient.uploadFile(token, localFile, fileName, remoteParentId, null)
                    recordSynced(task.id, fileName, localFile, item)
                    uploaded++
                    details += "↑ 上傳單檔: $fileName"
                }

                is SyncAction.UploadUpdate -> {
                    repository.setActiveProgress(SyncProgress(task.id, task.name, "更新雲端 $fileName", 1, 1))
                    val item = driveClient.uploadFile(token, localFile, fileName, null, action.remoteFileId)
                    recordSynced(task.id, fileName, localFile, item)
                    uploaded++
                    details += "↑ 更新單檔: $fileName"
                }

                is SyncAction.DownloadNew, is SyncAction.DownloadUpdate -> {
                    val fileId = when (action) {
                        is SyncAction.DownloadNew -> action.remoteFileId
                        is SyncAction.DownloadUpdate -> action.remoteFileId
                        else -> ""
                    }
                    val modMs = when (action) {
                        is SyncAction.DownloadNew -> action.remoteModifiedMs
                        is SyncAction.DownloadUpdate -> action.remoteModifiedMs
                        else -> 0L
                    }
                    repository.setActiveProgress(SyncProgress(task.id, task.name, "下載 $fileName", 1, 1))
                    driveClient.downloadFile(token, fileId, localFile, modMs)
                    if (remoteFileItem != null) {
                        recordSynced(task.id, fileName, localFile, remoteFileItem)
                    }
                    downloaded++
                    details += "↓ 下載單檔: $fileName"
                }

                is SyncAction.DeleteLocal -> {
                    if (!localFile.exists() || localFile.delete()) {
                        repository.deleteSyncedEntry(task.id, fileName)
                        deleted++
                        details += "✕ 刪除本地單檔: $fileName"
                    }
                }

                is SyncAction.TrashRemote -> {
                    driveClient.trashFile(token, action.remoteFileId)
                    repository.deleteSyncedEntry(task.id, fileName)
                    deleted++
                    details += "✕ 雲端單檔移至垃圾桶: $fileName"
                }

                is SyncAction.ResolveConflictKeepBoth -> {
                    val conflictFile = buildConflictCopyFile(localFile)
                    if (localFile.exists()) {
                        localFile.copyTo(conflictFile, overwrite = true)
                        driveClient.uploadFile(token, conflictFile, conflictFile.name, remoteParentId, null)
                        uploaded++
                    }
                    driveClient.downloadFile(token, action.remoteFileId, localFile, action.remoteModifiedMs)
                    if (remoteFileItem != null) {
                        recordSynced(task.id, fileName, localFile, remoteFileItem)
                    }
                    downloaded++
                    conflicts++
                    details += "⚠ 單檔衝突保留兩份: ${conflictFile.name}"
                }
            }
        }

        val summary = buildSummary(uploaded, downloaded, deleted, conflicts, 0)
        return SyncRunResult("SUCCESS", uploaded, downloaded, deleted, conflicts, summary)
    }

    private fun ensureRemoteParentFolder(
        token: String,
        rootFolderId: String,
        relativePath: String,
        folderCache: MutableMap<String, DriveFileItem>
    ): String {
        val slashIdx = relativePath.lastIndexOf('/')
        if (slashIdx < 0) return rootFolderId
        val folderPath = relativePath.substring(0, slashIdx)
        folderCache[folderPath]?.let { return it.id }

        val parts = folderPath.split('/')
        var currentParentId = rootFolderId
        var currentRel = ""
        for (part in parts) {
            currentRel = if (currentRel.isEmpty()) part else "$currentRel/$part"
            val existing = folderCache[currentRel]
            currentParentId = if (existing != null) {
                existing.id
            } else {
                val created = driveClient.createFolder(token, part, currentParentId)
                folderCache[currentRel] = created
                created.id
            }
        }
        return currentParentId
    }

    private fun recordSynced(
        taskId: String,
        relativePath: String,
        localFile: File,
        remoteItem: DriveFileItem
    ) {
        repository.upsertSyncedEntry(
            SyncedEntry(
                taskId = taskId,
                relativePath = relativePath,
                isFolder = false,
                remoteFileId = remoteItem.id,
                lastLocalModifiedMs = localFile.lastModified(),
                lastLocalSize = localFile.length(),
                lastRemoteModifiedMs = remoteItem.modifiedTimeMs,
                lastRemoteMd5 = remoteItem.md5Checksum,
                lastSyncedAtMs = System.currentTimeMillis()
            )
        )
    }

    private fun scanLocalFolder(root: File, ignoreHidden: Boolean): Map<String, LocalFileSnapshot> {
        return collectLocalFolderFiles(root, ignoreHidden) { file ->
            LocalFileSnapshot(
                relativePath = file.relativeTo(root).path.replace('\\', '/'),
                size = file.length(),
                modifiedMs = file.lastModified(),
                md5Provider = { computeMd5(file) }
            )
        }
    }

    private fun buildConflictCopyFile(original: File): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = original.name
        val dot = name.lastIndexOf('.')
        val conflictName = if (dot > 0) {
            "${name.substring(0, dot)}_conflict_$stamp${name.substring(dot)}"
        } else {
            "${name}_conflict_$stamp"
        }
        return File(original.parentFile, conflictName)
    }

    private fun computeMd5(file: File): String? {
        return runCatching {
            val md = MessageDigest.getInstance("MD5")
            FileInputStream(file).use { fis ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = fis.read(buffer)
                    if (read <= 0) break
                    md.update(buffer, 0, read)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    private fun finishSkipped(task: SyncTask, startedAt: Long, reason: String): SyncRunResult {
        val finishedAt = System.currentTimeMillis()
        repository.addLog(
            SyncLogEntry(
                taskId = task.id,
                taskName = task.name,
                startedAtMs = startedAt,
                finishedAtMs = finishedAt,
                status = "SKIPPED",
                message = reason
            )
        )
        return SyncRunResult("SKIPPED", summary = reason)
    }

    private fun buildSummary(
        uploaded: Int,
        downloaded: Int,
        deleted: Int,
        conflicts: Int,
        errors: Int
    ): String {
        val parts = mutableListOf<String>()
        if (uploaded > 0) parts += "上傳 $uploaded"
        if (downloaded > 0) parts += "下載 $downloaded"
        if (deleted > 0) parts += "刪除 $deleted"
        if (conflicts > 0) parts += "衝突 $conflicts"
        if (errors > 0) parts += "失敗 $errors"
        return if (parts.isEmpty()) "已是最新狀態" else parts.joinToString(" · ")
    }

    private fun hasInternetConnection(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    companion object {
        private const val TRANSFER_CONCURRENCY = 4
    }
}
