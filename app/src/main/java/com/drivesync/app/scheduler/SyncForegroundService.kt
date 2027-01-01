package com.drivesync.app.scheduler

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.drivesync.app.DriveSyncApp
import com.drivesync.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SyncForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as DriveSyncApp

        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_SYNC_NOW -> {
                promoteToForeground(buildNotification("正在立即執行同步..."))
                serviceScope.launch {
                    runWithWakeLock {
                        app.syncEngine.syncAllEnabled(dueOnly = false)
                    }
                    updateIdleNotification()
                }
                ensureLoopRunning()
                return START_STICKY
            }

            else -> {
                promoteToForeground(buildNotification(buildIdleStatusText()))
                ensureLoopRunning()
                return START_STICKY
            }
        }
    }

    private fun ensureLoopRunning() {
        if (loopJob?.isActive == true) return
        val app = application as DriveSyncApp

        loopJob = serviceScope.launch {
            while (isActive) {
                val enabledTasks = app.repository.getAllTasksNow().filter { it.enabled }
                val hasHighFreq = enabledTasks.any { it.intervalMinutes < 15 }
                if (!hasHighFreq) {
                    app.scheduler.reconcile()
                    stopSelf()
                    break
                }

                val now = System.currentTimeMillis()
                val dueTasks = enabledTasks.filter { app.syncEngine.isTaskDue(it, now) }
                if (dueTasks.isNotEmpty()) {
                    updateNotification("正在同步 ${dueTasks.size} 個任務...")
                    runWithWakeLock {
                        for (task in dueTasks) {
                            app.syncEngine.syncTask(task.id)
                        }
                    }
                    updateIdleNotification()
                } else {
                    updateIdleNotification()
                }

                delay(TICK_INTERVAL_MS)
            }
        }
    }

    private suspend fun runWithWakeLock(block: suspend () -> Unit) {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DriveSync::SyncWakeLock")
        wakeLock.acquire(5 * 60 * 1000L)
        try {
            block()
        } finally {
            if (wakeLock.isHeld) {
                wakeLock.release()
            }
        }
    }

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateIdleNotification() {
        updateNotification(buildIdleStatusText())
    }

    private fun updateNotification(contentText: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildIdleStatusText(): String {
        val app = application as DriveSyncApp
        val enabled = app.repository.getAllTasksNow().filter { it.enabled }
        if (enabled.isEmpty()) return "目前沒有啟用的同步任務"
        val minInterval = enabled.minOf { it.intervalMinutes }
        val latestSync = enabled.maxOf { it.lastSyncAtMs }
        val timeText = if (latestSync > 0L) {
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            " · 上次 ${fmt.format(Date(latestSync))}"
        } else ""
        return "監控 ${enabled.size} 個任務（最短每 $minInterval 分鐘）$timeText"
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val syncNowIntent = Intent(this, SyncForegroundService::class.java).apply {
            action = ACTION_SYNC_NOW
        }
        val syncNowPending = PendingIntent.getService(
            this,
            1,
            syncNowIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("DriveSync 自動同步執行中")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_popup_sync, "立即同步", syncNowPending)
            .build()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "DriveSync 背景同步服務",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "維持每數分鐘自動與 Google Drive 同步所需的常駐通知"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        loopJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START_OR_UPDATE = "com.drivesync.app.action.START_OR_UPDATE"
        const val ACTION_SYNC_NOW = "com.drivesync.app.action.SYNC_NOW"
        const val ACTION_STOP = "com.drivesync.app.action.STOP"
        private const val CHANNEL_ID = "drivesync_bg_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TICK_INTERVAL_MS = 15_000L
    }
}
