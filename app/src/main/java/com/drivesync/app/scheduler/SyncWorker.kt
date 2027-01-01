package com.drivesync.app.scheduler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.drivesync.app.DriveSyncApp

class SyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as DriveSyncApp
        val enabledTasks = app.repository.getAllTasksNow().filter { it.enabled }
        if (enabledTasks.isEmpty()) {
            return Result.success()
        }

        // If any task needs < 15 min interval, ensure Foreground Service is alive
        if (enabledTasks.any { it.intervalMinutes < 15 }) {
            app.scheduler.reconcile()
        }

        return try {
            app.syncEngine.syncAllEnabled(dueOnly = true)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}
