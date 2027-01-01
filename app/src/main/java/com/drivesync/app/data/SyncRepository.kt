package com.drivesync.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SyncRepository(private val db: DriveSyncDatabase) {

    private val _tasks = MutableStateFlow(db.getAllTasks())
    val tasks: StateFlow<List<SyncTask>> = _tasks.asStateFlow()

    private val _logs = MutableStateFlow(db.getRecentLogs())
    val logs: StateFlow<List<SyncLogEntry>> = _logs.asStateFlow()

    private val _activeProgress = MutableStateFlow<SyncProgress?>(null)
    val activeProgress: StateFlow<SyncProgress?> = _activeProgress.asStateFlow()

    fun refresh() {
        _tasks.value = db.getAllTasks()
        _logs.value = db.getRecentLogs()
    }

    fun getAllTasksNow(): List<SyncTask> = db.getAllTasks()

    fun getTaskById(taskId: String): SyncTask? = db.getTaskById(taskId)

    fun saveTask(task: SyncTask) {
        val existing = db.getTaskById(task.id)
        if (existing != null && (existing.localPath != task.localPath || existing.remoteId != task.remoteId)) {
            db.clearSyncedEntries(task.id)
        }
        db.upsertTask(task)
        _tasks.value = db.getAllTasks()
    }

    fun deleteTask(taskId: String) {
        db.deleteTask(taskId)
        _tasks.value = db.getAllTasks()
    }

    fun setTaskEnabled(taskId: String, enabled: Boolean) {
        val task = db.getTaskById(taskId) ?: return
        db.upsertTask(task.copy(enabled = enabled))
        _tasks.value = db.getAllTasks()
    }

    fun updateTaskSyncResult(taskId: String, lastSyncAtMs: Long, status: String, summary: String) {
        db.updateTaskSyncResult(taskId, lastSyncAtMs, status, summary)
        _tasks.value = db.getAllTasks()
    }

    fun getSyncedEntries(taskId: String): Map<String, SyncedEntry> = db.getSyncedEntries(taskId)

    fun upsertSyncedEntry(entry: SyncedEntry) = db.upsertSyncedEntry(entry)

    fun deleteSyncedEntry(taskId: String, relativePath: String) = db.deleteSyncedEntry(taskId, relativePath)

    fun addLog(log: SyncLogEntry) {
        db.insertLog(log)
        _logs.value = db.getRecentLogs()
    }

    fun clearLogs() {
        db.clearLogs()
        _logs.value = emptyList()
    }

    fun setActiveProgress(progress: SyncProgress?) {
        _activeProgress.value = progress
    }
}
