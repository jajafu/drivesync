package com.drivesync.app.debug

import android.content.Context
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

data class WirelessDebugState(
    val enabled: Boolean = false,
    val isRunning: Boolean = false,
    val progressText: String = "",
    val lastRunAtMs: Long = 0L,
    val lastStatusText: String = "尚未執行"
)

data class PortScanOutcome(
    val ports: List<Int>,
    val attemptsUsed: Int,
    val wroteFile: Boolean,
    val writeError: String? = null
)

/**
 * Pure, testable core for sequential loopback port scanning with retry and file-preservation semantics.
 */
object PortScanCore {
    const val HOST = "127.0.0.1"
    const val START_PORT = 30000
    const val END_PORT = 49999
    const val CONNECT_TIMEOUT_MS = 30
    const val OUTPUT_FILE_NAME = "x60-port.txt"
    const val MAX_RETRIES = 3

    fun probeTcpPort(host: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun scanRangeSequentially(
        startPort: Int = START_PORT,
        endPort: Int = END_PORT,
        probe: (Int) -> Boolean = { port -> probeTcpPort(HOST, port, CONNECT_TIMEOUT_MS) }
    ): List<Int> {
        val openPorts = mutableListOf<Int>()
        for (port in startPort..endPort) {
            if (probe(port)) {
                openPorts += port
            }
        }
        return openPorts
    }

    suspend fun scanWithRetryAndWrite(
        targetDirs: List<File>,
        startPort: Int = START_PORT,
        endPort: Int = END_PORT,
        maxRetries: Int = MAX_RETRIES,
        retryDelayMs: Long = 10_000L,
        onAttemptStart: (attemptIndex: Int, totalAttempts: Int) -> Unit = { _, _ -> },
        delayFn: suspend (Long) -> Unit = { delay(it) },
        scanner: () -> List<Int> = { scanRangeSequentially(startPort, endPort) }
    ): PortScanOutcome {
        val totalAttempts = maxRetries + 1
        var foundPorts: List<Int> = emptyList()
        var attemptsUsed = 0

        for (attempt in 0..maxRetries) {
            attemptsUsed = attempt + 1
            onAttemptStart(attemptsUsed, totalAttempts)
            foundPorts = scanner()
            if (foundPorts.isNotEmpty()) {
                break
            }
            if (attempt < maxRetries) {
                delayFn(retryDelayMs)
            }
        }

        if (foundPorts.isEmpty()) {
            // Do NOT overwrite existing x60-port.txt when no open ports were found
            return PortScanOutcome(
                ports = emptyList(),
                attemptsUsed = attemptsUsed,
                wroteFile = false
            )
        }

        if (targetDirs.isEmpty()) {
            return PortScanOutcome(
                ports = foundPorts,
                attemptsUsed = attemptsUsed,
                wroteFile = false,
                writeError = "尚未設定同步資料夾"
            )
        }

        val content = foundPorts.joinToString("\n") + "\n"
        var wroteAny = false
        var lastErr: String? = null

        for (dir in targetDirs.distinctBy { it.absolutePath }) {
            try {
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                val outFile = File(dir, OUTPUT_FILE_NAME)
                outFile.writeText(content, Charsets.UTF_8)
                wroteAny = true
            } catch (e: Throwable) {
                lastErr = e.localizedMessage ?: e.javaClass.simpleName
            }
        }

        return PortScanOutcome(
            ports = foundPorts,
            attemptsUsed = attemptsUsed,
            wroteFile = wroteAny,
            writeError = lastErr
        )
    }
}

class WirelessDebugPortRecorder(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val runMutex = Mutex()

    private val _state = MutableStateFlow(
        WirelessDebugState(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            lastRunAtMs = prefs.getLong(KEY_LAST_RUN_AT, 0L),
            lastStatusText = prefs.getString(KEY_LAST_STATUS, "尚未執行") ?: "尚未執行"
        )
    )
    val state: StateFlow<WirelessDebugState> = _state.asStateFlow()

    fun isEnabled(): Boolean = _state.value.enabled

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        _state.value = _state.value.copy(enabled = enabled)
    }

    /**
     * Executes the 3-step sequence on [Dispatchers.IO]:
     * 1. Enable Android wireless debugging via Settings.Global.putInt("adb_wifi_enabled", 1)
     * 2. Wait 10 seconds
     * 3. Scan 127.0.0.1 ports 30000..49999 sequentially (30ms timeout) with up to 3 retries
     *    and write found ports (one per line) to x60-port.txt in [targetDirs].
     *
     * Never throws; errors are logged and persisted to status so sync is never interrupted.
     */
    suspend fun execute(
        targetDirs: List<File>,
        onPhaseUpdate: (String) -> Unit = {}
    ): String = runMutex.withLock {
        withContext(Dispatchers.IO) {
            _state.value = _state.value.copy(
                isRunning = true,
                progressText = "正在開啟無線偵錯..."
            )
            try {
                // Step 1: Enable wireless debugging (requires ADB-granted WRITE_SECURE_SETTINGS)
                onPhaseUpdate("正在開啟無線偵錯...")
                val enableError = enableWirelessDebugging()

                // Step 2: Wait 10 seconds for wireless debugging to finish starting
                val waitMsg = "已觸發無線偵錯，等待 10 秒啟動..."
                _state.value = _state.value.copy(progressText = waitMsg)
                onPhaseUpdate(waitMsg)
                delay(STARTUP_WAIT_MS)

                // Step 3: Scan 127.0.0.1 ports 30000..49999 sequentially with up to 3 retries
                val outcome = PortScanCore.scanWithRetryAndWrite(
                    targetDirs = targetDirs,
                    startPort = PortScanCore.START_PORT,
                    endPort = PortScanCore.END_PORT,
                    maxRetries = PortScanCore.MAX_RETRIES,
                    retryDelayMs = RETRY_WAIT_MS,
                    onAttemptStart = { attempt, total ->
                        val msg = if (attempt == 1) {
                            "正在掃描連線埠 (30000–49999)..."
                        } else {
                            "重試掃描連線埠（第 ${attempt - 1}/${total - 1} 次重試）..."
                        }
                        _state.value = _state.value.copy(progressText = msg)
                        onPhaseUpdate(msg)
                    }
                )

                val summary = buildStatusSummary(enableError, outcome)
                saveResult(summary)
                Log.i(TAG, "WirelessDebugPortRecorder finished: $summary")
                summary
            } catch (e: Throwable) {
                val errMsg = "執行失敗：${e.localizedMessage ?: e.javaClass.simpleName}"
                Log.e(TAG, errMsg, e)
                saveResult(errMsg)
                errMsg
            } finally {
                _state.value = _state.value.copy(
                    isRunning = false,
                    progressText = ""
                )
            }
        }
    }

    private fun enableWirelessDebugging(): String? {
        return try {
            val ok = Settings.Global.putInt(context.contentResolver, ADB_WIFI_ENABLED_KEY, 1)
            if (ok) {
                Log.i(TAG, "Settings.Global.putInt($ADB_WIFI_ENABLED_KEY, 1) succeeded")
                null
            } else {
                Log.w(TAG, "Settings.Global.putInt($ADB_WIFI_ENABLED_KEY, 1) returned false")
                "開啟無線偵錯回傳失敗"
            }
        } catch (e: Throwable) {
            val msg = e.localizedMessage ?: e.javaClass.simpleName
            Log.w(TAG, "Failed to enable wireless debugging ($ADB_WIFI_ENABLED_KEY): $msg", e)
            "開啟無線偵錯失敗（未授權 WRITE_SECURE_SETTINGS 或系統拒絕）"
        }
    }

    private fun buildStatusSummary(enableError: String?, outcome: PortScanOutcome): String {
        val scanText = when {
            outcome.ports.isEmpty() -> {
                "未掃到開啟的 port（已重試 ${PortScanCore.MAX_RETRIES} 次），保留舊檔"
            }

            outcome.wroteFile && outcome.writeError == null -> {
                "成功寫入 ${outcome.ports.size} 個 port（${outcome.ports.joinToString(", ")}）"
            }

            outcome.wroteFile && outcome.writeError != null -> {
                "部分寫入 ${outcome.ports.size} 個 port，寫入錯誤：${outcome.writeError}"
            }

            else -> {
                "掃到 ${outcome.ports.size} 個 port（${outcome.ports.joinToString(", ")}），但未寫入：${outcome.writeError ?: "未知原因"}"
            }
        }

        return if (enableError != null) {
            "$enableError；$scanText"
        } else {
            scanText
        }
    }

    private fun saveResult(statusText: String) {
        val now = System.currentTimeMillis()
        prefs.edit()
            .putLong(KEY_LAST_RUN_AT, now)
            .putString(KEY_LAST_STATUS, statusText)
            .apply()
        _state.value = _state.value.copy(
            lastRunAtMs = now,
            lastStatusText = statusText
        )
    }

    companion object {
        private const val TAG = "WirelessDebugRecorder"
        private const val PREFS_NAME = "drivesync_wireless_debug"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_LAST_RUN_AT = "last_run_at_ms"
        private const val KEY_LAST_STATUS = "last_status_text"
        private const val ADB_WIFI_ENABLED_KEY = "adb_wifi_enabled"
        private const val STARTUP_WAIT_MS = 10_000L
        private const val RETRY_WAIT_MS = 10_000L
    }
}
