package com.serifpersia.dango

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class NodeService : Service() {

    companion object {
        const val TAG = "DangoNode"
        const val CHANNEL_ID = "dango_node"
        const val NOTIFICATION_ID = 1
        const val DANGO_PACKAGE = "@serifpersia/dango"
        const val ACTION_STOP = "com.serifpersia.dango.STOP"
        const val ACTION_RESTART = "com.serifpersia.dango.RESTART"

        private const val DEFAULT_PORT = 3000
        private const val SHUTDOWN_TIMEOUT_MS = 20_000L
        private const val MAX_LOG_LINES = 250

        @Volatile
        var isRunning = false
            private set

        @Volatile
        var isRestarting = false
            private set

        @Volatile
        var onStatusChange: ((Boolean) -> Unit)? = null

        @Volatile
        var onLogLine: ((String) -> Unit)? = null

        private val logLock = Any()
        private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)

        fun appendLog(line: String) {
            synchronized(logLock) {
                if (logBuffer.size >= MAX_LOG_LINES) {
                    logBuffer.removeFirst()
                }
                logBuffer.addLast(line)
            }
        }

        fun clearLogs() {
            synchronized(logLock) {
                logBuffer.clear()
            }
        }

        fun recentLogs(): List<String> = synchronized(logLock) { logBuffer.toList() }

        fun serverPort(context: Context): Int = runCatching {
            File(File(context.filesDir, "data"), ".local/share/dango/.env")
                .takeIf { it.isFile }
                ?.readLines()
                ?.lastOrNull { it.trimStart().startsWith("PORT=") }
                ?.substringAfter('=')
                ?.trim()
                ?.toIntOrNull()
                ?.takeIf { it in 1..65535 }
        }.getOrNull() ?: DEFAULT_PORT

        fun serverUrl(context: Context): String = "http://localhost:${serverPort(context)}"

        fun healthUrl(context: Context): String = "${serverUrl(context)}/api/health"

        fun isHealthy(url: String): Boolean {
            var conn: HttpURLConnection? = null
            return try {
                conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 2000
                conn.readTimeout = 2000
                conn.connect()
                if (conn.responseCode != 200) return false
                val body = try {
                    conn.inputStream.bufferedReader().readText()
                } catch (_: Exception) {
                    ""
                }
                body.contains("\"ready\":true") || body.contains("\"ready\": true")
            } catch (_: Exception) {
                false
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
            }
        }

        fun start(context: Context) {
            context.startForegroundService(Intent(context, NodeService::class.java))
        }

        fun restart(context: Context) {
            context.startForegroundService(Intent(context, NodeService::class.java).apply {
                action = ACTION_RESTART
            })
        }

        fun stop(context: Context) {
            try {
                context.startService(Intent(context, NodeService::class.java).apply {
                    action = ACTION_STOP
                })
            } catch (_: Exception) {
                try {
                    context.stopService(Intent(context, NodeService::class.java))
                } catch (_: Exception) {
                }
            }
        }
    }

    @Volatile
    private var nodeProcess: Process? = null
    private val processLock = Any()
    private var stopJob: Job? = null
    private var restartJob: Job? = null
    private var watchJob: Job? = null

    @Volatile
    private var expectedStop = false

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "dango:node_cpu_wakelock"
        ).apply {
            setReferenceCounted(false)
            acquire(24 * 60 * 60 * 1000L)
        }

        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wifiManager?.createWifiLock(wifiMode, "dango:node_wifi_lock")?.apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                expectedStop = true
                isRestarting = false
                restartJob?.cancel()
                restartJob = null
                watchJob?.cancel()
                watchJob = null
                if (stopJob?.isActive != true) {
                    Log.i(TAG, "Stop requested (startId=$startId)")
                    updateNotification("Stopping server...")
                    stopJob = scope.launch {
                        try {
                            withTimeoutOrNull(SHUTDOWN_TIMEOUT_MS) { requestShutdown() }
                        } finally {
                            stopNode()
                            releaseLocks()
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            getSystemService(NotificationManager::class.java)
                                .cancel(NOTIFICATION_ID)
                            isRunning = false
                            onStatusChange?.invoke(false)
                            stopSelfResult(startId)
                            Log.i(TAG, "Stopped, notification cleared")
                        }
                    }
                }
                return START_NOT_STICKY
            }

            ACTION_RESTART -> {
                if (restartJob?.isActive != true && stopJob?.isActive != true) {
                    Log.i(TAG, "Restart requested (startId=$startId)")
                    isRestarting = true
                    expectedStop = true
                    watchJob?.cancel()
                    watchJob = null
                    startForeground(NOTIFICATION_ID, buildNotification("Restarting server..."))
                    emitLog("[dango] Restarting server...")
                    restartJob = scope.launch {
                        try {
                            withTimeoutOrNull(SHUTDOWN_TIMEOUT_MS) { requestShutdown() }
                        } finally {
                            stopNode()
                        }
                        if (stopJob?.isActive == true || !isActive) {
                            isRestarting = false
                            return@launch
                        }
                        expectedStop = false
                        isRestarting = false
                        startDango()
                    }
                }
                return START_STICKY
            }

            else -> {
                expectedStop = false
                startForeground(NOTIFICATION_ID, buildNotification("Starting server..."))
                if (!isRunning && restartJob?.isActive != true) {
                    scope.launch { startDango() }
                }
            }
        }
        return START_STICKY
    }

    private fun emitLog(line: String) {
        appendLog(line)
        onLogLine?.invoke(line)
    }

    private suspend fun requestShutdown() {
        postShutdown()
        for (i in 1..20) {
            when (healthCode()) {
                null -> return
                503 -> {
                    awaitPortClosed(5000)
                    return
                }
            }
            delay(500)
        }
        awaitPortClosed(5000)
    }

    private fun postShutdown() {
        var conn: HttpURLConnection? = null
        try {
            conn = URL("${serverUrl(this)}/api/internal/shutdown").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.connect()
            try {
                conn.inputStream.use { it.readBytes() }
            } catch (_: Exception) {
            }
        } catch (_: Exception) {
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun healthCode(): Int? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(healthUrl(this)).openConnection() as HttpURLConnection
            conn.connectTimeout = 1500
            conn.readTimeout = 1500
            conn.connect()
            conn.responseCode
        } catch (_: Exception) {
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun awaitPortClosed(timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (healthCode() == null) return
            delay(500)
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        expectedStop = true
        isRestarting = false
        watchJob?.cancel()
        restartJob?.cancel()
        stopNode()
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        scope.cancel()
        super.onDestroy()
    }

    private fun startDango() {
        var localProcess: Process? = null
        try {
            val payloadDir = File(filesDir, "payload")
            val dataDir = File(filesDir, "data")
            dataDir.mkdirs()

            val nativeLibDir = applicationInfo.nativeLibraryDir
            val nodeBin = File(nativeLibDir, "libnode.so")
            val libDir = File(payloadDir, "lib")
            val dangoDir = File(payloadDir, "lib/node_modules/$DANGO_PACKAGE")

            if (!nodeBin.exists()) {
                val msg = "[dango] ERROR: node binary missing at ${nodeBin.absolutePath}"
                Log.e(TAG, msg)
                emitLog(msg)
                updateNotification("Server failed: node binary missing")
                return
            }

            if (!dangoDir.exists()) {
                val msg = "[dango] ERROR: dango not installed at ${dangoDir.absolutePath}"
                Log.e(TAG, msg)
                emitLog(msg)
                updateNotification("Server failed: dango not installed")
                return
            }

            val orchestrator = File(dangoDir, "orchestrator.js")
            val serverJs = File(dangoDir, "server/dist/server.js")
            val entryPoint = if (serverJs.exists()) serverJs else orchestrator

            if (!entryPoint.exists()) {
                val msg = "[dango] ERROR: entry point missing at ${entryPoint.absolutePath}"
                Log.e(TAG, msg)
                emitLog(msg)
                updateNotification("Server failed: entry point missing")
                return
            }

            val startMsg = "[dango] Starting ${entryPoint.name}..."
            Log.i(TAG, "Starting dango: ${entryPoint.absolutePath}")
            emitLog(startMsg)

            val args = mutableListOf(nodeBin.absolutePath, entryPoint.absolutePath)
            if (entryPoint.name == "orchestrator.js") {
                args.add("prod")
            }

            val pb = ProcessBuilder(args)
            pb.directory(dangoDir)
            pb.environment().apply {
                put("HOME", dataDir.absolutePath)
                put("PATH", "$nativeLibDir:${payloadDir.absolutePath}/bin:/system/bin")
                put("LD_LIBRARY_PATH", libDir.absolutePath)
                val certFile = File(payloadDir, "etc/tls/cert.pem").absolutePath
                put("OPENSSL_CONF", File(payloadDir, "etc/tls/openssl.cnf").absolutePath)
                put("SSL_CERT_FILE", certFile)
                put("NODE_EXTRA_CA_CERTS", certFile)
                put("PREFIX", payloadDir.absolutePath)
                put("npm_config_prefix", payloadDir.absolutePath)
                put("NODE_PATH", File(payloadDir, "lib/node_modules").absolutePath)
            }
            pb.redirectErrorStream(true)

            localProcess = pb.start()
            synchronized(processLock) {
                nodeProcess = localProcess
            }
            isRunning = true
            onStatusChange?.invoke(true)

            watchJob?.cancel()
            watchJob = scope.launch { watchReady() }

            BufferedReader(InputStreamReader(localProcess.inputStream)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    Log.i(TAG, line)
                    emitLog(line)
                }
            }

            val exitCode = localProcess.waitFor()
            Log.w(TAG, "Dango exited with code $exitCode")
            emitLog("[dango] Server exited with code $exitCode")
            if (!expectedStop && !isRestarting && exitCode != 0) {
                updateNotification("Server stopped unexpectedly (code $exitCode)")
            }
        } catch (e: Exception) {
            val msg = "[dango] Failed to start: ${e.message}"
            Log.e(TAG, msg, e)
            emitLog(msg)
            if (!expectedStop && !isRestarting) {
                updateNotification("Server failed to start")
            }
        } finally {
            watchJob?.cancel()
            watchJob = null
            val clearedCurrent = synchronized(processLock) {
                if (nodeProcess === localProcess) {
                    nodeProcess = null
                    true
                } else {
                    false
                }
            }
            if (clearedCurrent) {
                isRunning = false
                if (!isRestarting) {
                    onStatusChange?.invoke(false)
                }
            }
        }
    }

    private suspend fun watchReady() {
        for (i in 1..120) {
            if (!isRunning || expectedStop) return
            if (isHealthy(healthUrl(this))) {
                val port = serverPort(this)
                Log.i(TAG, "Server healthy on port $port")
                updateNotification("Running on port $port")
                return
            }
            delay(1000)
        }
    }

    private fun stopNode() {
        val proc = synchronized(processLock) {
            val current = nodeProcess
            nodeProcess = null
            current
        }
        if (proc != null) {
            try {
                proc.destroy()
                if (!proc.waitFor(5, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                }
            } catch (_: Exception) {
            }
        }
        isRunning = false
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "dango server",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "dango local server status and controls"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, NodeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val restartIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, NodeService::class.java).setAction(ACTION_RESTART),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("dango")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification_dango)
            .setColor(0xFF3DB4F2.toInt())
            .setContentIntent(contentIntent)
            .addAction(R.drawable.ic_action_restart, "Restart", restartIntent)
            .addAction(R.drawable.ic_action_stop, "Stop", stopIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Exception) {
        }
    }
}
