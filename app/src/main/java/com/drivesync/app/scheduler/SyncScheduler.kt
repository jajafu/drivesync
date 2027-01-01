package com.drivesync.app.scheduler

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.drivesync.app.data.SyncRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

enum class SchedulerMode(val labelZh: String) {
    STOPPED("未啟用自動同步"),
    FOREGROUND_SERVICE("高頻前景常駐同步中（<15 分鐘）"),
    WORK_MANAGER("省電背景排程同步中（≥15 分鐘）")
}

class SyncScheduler(
    private val context: Context,
    private val repository: SyncRepository
) {
    private val _mode = MutableStateFlow(SchedulerMode.STOPPED)
    val mode: StateFlow<SchedulerMode> = _mode.asStateFlow()

    fun reconcile() {
        val enabledTasks = repository.getAllTasksNow().filter { it.enabled }
        val wm = WorkManager.getInstance(context)

        if (enabledTasks.isEmpty()) {
            wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
            stopForegroundService()
            _mode.value = SchedulerMode.STOPPED
            return
        }

        val minInterval = enabledTasks.minOf { it.intervalMinutes }.coerceIn(1, 60)
        val allWifiOnly = enabledTasks.all { it.wifiOnly }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (allWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()

        if (minInterval < 15) {
            // High-frequency mode (<15 min): start Foreground Service + 15-min WorkManager watchdog
            startForegroundService()
            val watchdogReq = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                watchdogReq
            )
            _mode.value = SchedulerMode.FOREGROUND_SERVICE
        } else {
            // Battery-efficient mode (>=15 min): stop Foreground Service, rely on WorkManager
            stopForegroundService()
            val periodicReq = PeriodicWorkRequestBuilder<SyncWorker>(minInterval.toLong(), TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                periodicReq
            )
            _mode.value = SchedulerMode.WORK_MANAGER
        }
    }

    private fun startForegroundService() {
        val intent = Intent(context, SyncForegroundService::class.java).apply {
            action = SyncForegroundService.ACTION_START_OR_UPDATE
        }
        runCatching {
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private fun stopForegroundService() {
        val intent = Intent(context, SyncForegroundService::class.java)
        runCatching {
            context.stopService(intent)
        }
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK = "drivesync_periodic_sync"
    }
}
