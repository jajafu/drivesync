package com.drivesync.app.data

import java.util.UUID

enum class SyncDirection(val labelZh: String, val shortLabelZh: String) {
    TWO_WAY("雙向同步（手機 ↔ 雲端）", "雙向"),
    UPLOAD_ONLY("僅上傳（手機 → 雲端）", "僅上傳"),
    DOWNLOAD_ONLY("僅下載（雲端 → 手機）", "僅下載")
}

enum class ConflictPolicy(val labelZh: String, val descriptionZh: String) {
    NEWER_WINS("較新檔案覆蓋較舊檔案", "依修改時間判斷，保留最新版本"),
    KEEP_BOTH("保留兩份", "衝突檔案自動加上時間戳記後綴"),
    LOCAL_WINS("以手機端為主", "衝突時永遠上傳手機版本覆蓋雲端"),
    REMOTE_WINS("以雲端為主", "衝突時永遠下載雲端版本覆蓋手機")
}

enum class TargetType(val labelZh: String) {
    FOLDER("資料夾"),
    FILE("單一檔案")
}

data class SyncTask(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val targetType: TargetType = TargetType.FOLDER,
    val localPath: String,
    val remoteId: String,
    val remotePathDisplay: String,
    val direction: SyncDirection = SyncDirection.TWO_WAY,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.NEWER_WINS,
    val intervalMinutes: Int = 5,
    val enabled: Boolean = true,
    val wifiOnly: Boolean = false,
    val syncDeletions: Boolean = false,
    val lastSyncAtMs: Long = 0L,
    val lastSyncStatus: String = "",
    val lastSyncSummary: String = ""
)

data class SyncedEntry(
    val taskId: String,
    val relativePath: String,
    val isFolder: Boolean,
    val remoteFileId: String,
    val lastLocalModifiedMs: Long,
    val lastLocalSize: Long,
    val lastRemoteModifiedMs: Long,
    val lastRemoteMd5: String?,
    val lastSyncedAtMs: Long
)

data class SyncLogEntry(
    val id: Long = 0L,
    val taskId: String,
    val taskName: String,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val status: String, // SUCCESS, PARTIAL, ERROR, SKIPPED
    val uploadedCount: Int = 0,
    val downloadedCount: Int = 0,
    val deletedCount: Int = 0,
    val conflictCount: Int = 0,
    val message: String = "",
    val details: String = ""
)

data class DriveAccountInfo(
    val email: String,
    val displayName: String,
    val usedBytes: Long,
    val limitBytes: Long
)

data class DriveFileItem(
    val id: String,
    val name: String,
    val mimeType: String,
    val modifiedTimeMs: Long,
    val size: Long,
    val md5Checksum: String?,
    val parentId: String?,
    val trashed: Boolean = false
) {
    val isFolder: Boolean
        get() = mimeType == FOLDER_MIME_TYPE

    val isGoogleWorkspaceNative: Boolean
        get() = mimeType.startsWith("application/vnd.google-apps.") && !isFolder

    companion object {
        const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
    }
}

data class SyncProgress(
    val taskId: String,
    val taskName: String,
    val phase: String,
    val completedItems: Int,
    val totalItems: Int
)
