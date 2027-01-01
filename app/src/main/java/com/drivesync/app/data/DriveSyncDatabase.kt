package com.drivesync.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class DriveSyncDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE sync_tasks (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                target_type TEXT NOT NULL,
                local_path TEXT NOT NULL,
                remote_id TEXT NOT NULL,
                remote_path_display TEXT NOT NULL,
                direction TEXT NOT NULL,
                conflict_policy TEXT NOT NULL,
                interval_minutes INTEGER NOT NULL,
                enabled INTEGER NOT NULL,
                wifi_only INTEGER NOT NULL,
                sync_deletions INTEGER NOT NULL,
                last_sync_at_ms INTEGER NOT NULL,
                last_sync_status TEXT NOT NULL,
                last_sync_summary TEXT NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE synced_entries (
                task_id TEXT NOT NULL,
                relative_path TEXT NOT NULL,
                is_folder INTEGER NOT NULL,
                remote_file_id TEXT NOT NULL,
                last_local_modified_ms INTEGER NOT NULL,
                last_local_size INTEGER NOT NULL,
                last_remote_modified_ms INTEGER NOT NULL,
                last_remote_md5 TEXT,
                last_synced_at_ms INTEGER NOT NULL,
                PRIMARY KEY (task_id, relative_path)
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE sync_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                task_id TEXT NOT NULL,
                task_name TEXT NOT NULL,
                started_at_ms INTEGER NOT NULL,
                finished_at_ms INTEGER NOT NULL,
                status TEXT NOT NULL,
                uploaded_count INTEGER NOT NULL,
                downloaded_count INTEGER NOT NULL,
                deleted_count INTEGER NOT NULL,
                conflict_count INTEGER NOT NULL,
                message TEXT NOT NULL,
                details TEXT NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL("CREATE INDEX idx_synced_entries_task ON synced_entries(task_id)")
        db.execSQL("CREATE INDEX idx_sync_logs_finished ON sync_logs(finished_at_ms DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Future migrations go here
    }

    @Synchronized
    fun getAllTasks(): List<SyncTask> {
        val list = mutableListOf<SyncTask>()
        readableDatabase.query("sync_tasks", null, null, null, null, null, "name ASC").use { c ->
            while (c.moveToNext()) {
                list += SyncTask(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    name = c.getString(c.getColumnIndexOrThrow("name")),
                    targetType = runCatching {
                        TargetType.valueOf(c.getString(c.getColumnIndexOrThrow("target_type")))
                    }.getOrDefault(TargetType.FOLDER),
                    localPath = c.getString(c.getColumnIndexOrThrow("local_path")),
                    remoteId = c.getString(c.getColumnIndexOrThrow("remote_id")),
                    remotePathDisplay = c.getString(c.getColumnIndexOrThrow("remote_path_display")),
                    direction = runCatching {
                        SyncDirection.valueOf(c.getString(c.getColumnIndexOrThrow("direction")))
                    }.getOrDefault(SyncDirection.TWO_WAY),
                    conflictPolicy = runCatching {
                        ConflictPolicy.valueOf(c.getString(c.getColumnIndexOrThrow("conflict_policy")))
                    }.getOrDefault(ConflictPolicy.NEWER_WINS),
                    intervalMinutes = c.getInt(c.getColumnIndexOrThrow("interval_minutes")).coerceIn(1, 60),
                    enabled = c.getInt(c.getColumnIndexOrThrow("enabled")) != 0,
                    wifiOnly = c.getInt(c.getColumnIndexOrThrow("wifi_only")) != 0,
                    syncDeletions = c.getInt(c.getColumnIndexOrThrow("sync_deletions")) != 0,
                    lastSyncAtMs = c.getLong(c.getColumnIndexOrThrow("last_sync_at_ms")),
                    lastSyncStatus = c.getString(c.getColumnIndexOrThrow("last_sync_status")),
                    lastSyncSummary = c.getString(c.getColumnIndexOrThrow("last_sync_summary"))
                )
            }
        }
        return list
    }

    @Synchronized
    fun getTaskById(taskId: String): SyncTask? {
        return getAllTasks().firstOrNull { it.id == taskId }
    }

    @Synchronized
    fun upsertTask(task: SyncTask) {
        val values = ContentValues().apply {
            put("id", task.id)
            put("name", task.name)
            put("target_type", task.targetType.name)
            put("local_path", task.localPath)
            put("remote_id", task.remoteId)
            put("remote_path_display", task.remotePathDisplay)
            put("direction", task.direction.name)
            put("conflict_policy", task.conflictPolicy.name)
            put("interval_minutes", task.intervalMinutes.coerceIn(1, 60))
            put("enabled", if (task.enabled) 1 else 0)
            put("wifi_only", if (task.wifiOnly) 1 else 0)
            put("sync_deletions", if (task.syncDeletions) 1 else 0)
            put("last_sync_at_ms", task.lastSyncAtMs)
            put("last_sync_status", task.lastSyncStatus)
            put("last_sync_summary", task.lastSyncSummary)
        }
        writableDatabase.insertWithOnConflict("sync_tasks", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun deleteTask(taskId: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("sync_tasks", "id = ?", arrayOf(taskId))
            db.delete("synced_entries", "task_id = ?", arrayOf(taskId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun updateTaskSyncResult(taskId: String, lastSyncAtMs: Long, status: String, summary: String) {
        val values = ContentValues().apply {
            put("last_sync_at_ms", lastSyncAtMs)
            put("last_sync_status", status)
            put("last_sync_summary", summary)
        }
        writableDatabase.update("sync_tasks", values, "id = ?", arrayOf(taskId))
    }

    @Synchronized
    fun getSyncedEntries(taskId: String): Map<String, SyncedEntry> {
        val map = mutableMapOf<String, SyncedEntry>()
        readableDatabase.query(
            "synced_entries",
            null,
            "task_id = ?",
            arrayOf(taskId),
            null,
            null,
            null
        ).use { c ->
            while (c.moveToNext()) {
                val entry = SyncedEntry(
                    taskId = c.getString(c.getColumnIndexOrThrow("task_id")),
                    relativePath = c.getString(c.getColumnIndexOrThrow("relative_path")),
                    isFolder = c.getInt(c.getColumnIndexOrThrow("is_folder")) != 0,
                    remoteFileId = c.getString(c.getColumnIndexOrThrow("remote_file_id")),
                    lastLocalModifiedMs = c.getLong(c.getColumnIndexOrThrow("last_local_modified_ms")),
                    lastLocalSize = c.getLong(c.getColumnIndexOrThrow("last_local_size")),
                    lastRemoteModifiedMs = c.getLong(c.getColumnIndexOrThrow("last_remote_modified_ms")),
                    lastRemoteMd5 = c.getString(c.getColumnIndexOrThrow("last_remote_md5")),
                    lastSyncedAtMs = c.getLong(c.getColumnIndexOrThrow("last_synced_at_ms"))
                )
                map[entry.relativePath] = entry
            }
        }
        return map
    }

    @Synchronized
    fun upsertSyncedEntry(entry: SyncedEntry) {
        val values = ContentValues().apply {
            put("task_id", entry.taskId)
            put("relative_path", entry.relativePath)
            put("is_folder", if (entry.isFolder) 1 else 0)
            put("remote_file_id", entry.remoteFileId)
            put("last_local_modified_ms", entry.lastLocalModifiedMs)
            put("last_local_size", entry.lastLocalSize)
            put("last_remote_modified_ms", entry.lastRemoteModifiedMs)
            put("last_remote_md5", entry.lastRemoteMd5)
            put("last_synced_at_ms", entry.lastSyncedAtMs)
        }
        writableDatabase.insertWithOnConflict(
            "synced_entries",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun deleteSyncedEntry(taskId: String, relativePath: String) {
        writableDatabase.delete(
            "synced_entries",
            "task_id = ? AND relative_path = ?",
            arrayOf(taskId, relativePath)
        )
    }

    @Synchronized
    fun clearSyncedEntries(taskId: String) {
        writableDatabase.delete("synced_entries", "task_id = ?", arrayOf(taskId))
    }

    @Synchronized
    fun insertLog(log: SyncLogEntry): Long {
        val values = ContentValues().apply {
            put("task_id", log.taskId)
            put("task_name", log.taskName)
            put("started_at_ms", log.startedAtMs)
            put("finished_at_ms", log.finishedAtMs)
            put("status", log.status)
            put("uploaded_count", log.uploadedCount)
            put("downloaded_count", log.downloadedCount)
            put("deleted_count", log.deletedCount)
            put("conflict_count", log.conflictCount)
            put("message", log.message)
            put("details", log.details)
        }
        val id = writableDatabase.insert("sync_logs", null, values)
        // Keep only the latest 300 logs to prevent unbounded growth
        writableDatabase.execSQL(
            """
            DELETE FROM sync_logs WHERE id NOT IN (
                SELECT id FROM sync_logs ORDER BY finished_at_ms DESC LIMIT 300
            )
            """.trimIndent()
        )
        return id
    }

    @Synchronized
    fun getRecentLogs(limit: Int = 100): List<SyncLogEntry> {
        val list = mutableListOf<SyncLogEntry>()
        readableDatabase.query(
            "sync_logs",
            null,
            null,
            null,
            null,
            null,
            "finished_at_ms DESC",
            limit.toString()
        ).use { c ->
            while (c.moveToNext()) {
                list += SyncLogEntry(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    taskId = c.getString(c.getColumnIndexOrThrow("task_id")),
                    taskName = c.getString(c.getColumnIndexOrThrow("task_name")),
                    startedAtMs = c.getLong(c.getColumnIndexOrThrow("started_at_ms")),
                    finishedAtMs = c.getLong(c.getColumnIndexOrThrow("finished_at_ms")),
                    status = c.getString(c.getColumnIndexOrThrow("status")),
                    uploadedCount = c.getInt(c.getColumnIndexOrThrow("uploaded_count")),
                    downloadedCount = c.getInt(c.getColumnIndexOrThrow("downloaded_count")),
                    deletedCount = c.getInt(c.getColumnIndexOrThrow("deleted_count")),
                    conflictCount = c.getInt(c.getColumnIndexOrThrow("conflict_count")),
                    message = c.getString(c.getColumnIndexOrThrow("message")),
                    details = c.getString(c.getColumnIndexOrThrow("details"))
                )
            }
        }
        return list
    }

    @Synchronized
    fun clearLogs() {
        writableDatabase.delete("sync_logs", null, null)
    }

    companion object {
        private const val DB_NAME = "drivesync.db"
        private const val DB_VERSION = 1
    }
}
