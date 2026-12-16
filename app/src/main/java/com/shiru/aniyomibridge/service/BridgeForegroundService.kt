package com.shiru.aniyomibridge.service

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
import androidx.core.content.ContextCompat
import com.shiru.aniyomibridge.MainActivity
import com.shiru.aniyomibridge.R
import com.shiru.aniyomibridge.runtime.AniyomiExtensionManager
import com.shiru.aniyomibridge.runtime.BridgeLogger
import com.shiru.aniyomibridge.runtime.BridgePreferences
import com.shiru.aniyomibridge.server.BridgeHttpServer
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class BridgeForegroundService : Service() {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        val msg = "Bridge server error: ${throwable.message ?: throwable::class.java.simpleName}"
        BridgeLogger.error("Service", msg)
        _isRunning.value = false
        _lastError.value = msg
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private var serverJob: Job? = null
    private var httpServer: BridgeHttpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopBridge()
            stopSelf()
            return START_NOT_STICKY
        }

        val prefs = Injekt.get<BridgePreferences>()
        val extManager = Injekt.get<AniyomiExtensionManager>()
        val port = intent?.getIntExtra(EXTRA_PORT, prefs.port.value) ?: prefs.port.value

        val notification = buildNotification(port, extManager.getEnabledSources().size)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            startForeground(NOTIFICATION_ID, notification, serviceType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        acquireWakeLock()

        serverJob?.cancel()
        serverJob = serviceScope.launch {
            try {
                httpServer?.stop()
                val instance = BridgeHttpServer(extManager)
                httpServer = instance
                val actualPort = instance.startWithFallback(port)
                if (actualPort != port) {
                    prefs.setPort(actualPort)
                }
                _isRunning.value = true
                _activePort.value = actualPort
                _lastError.value = null
                val nm = getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIFICATION_ID, buildNotification(actualPort, extManager.getEnabledSources().size))
            } catch (e: Throwable) {
                val msg = "Failed to bind loopback port $port (${e.message ?: e::class.java.simpleName})"
                BridgeLogger.error("Service", msg)
                _isRunning.value = false
                _lastError.value = msg
                stopSelf()
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        stopBridge()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (wakeLock?.isHeld == true) return
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ShiruAniyomiBridge::ServerLock").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
            wakeLock = lock
        } catch (_: Throwable) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Throwable) {
        } finally {
            wakeLock = null
        }
    }

    private fun stopBridge() {
        serverJob?.cancel()
        serverJob = null
        val current = httpServer
        httpServer = null
        _isRunning.value = false
        releaseWakeLock()
        if (current != null) {
            Thread {
                try {
                    current.stop()
                } catch (_: Throwable) {
                }
            }.start()
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Aniyomi Bridge Server",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps the local loopback HTTP bridge active for Shiru"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(port: Int, activeSources: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, BridgeForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bridge)
            .setContentTitle("Shiru Aniyomi Bridge Running")
            .setContentText("http://localhost:$port • $activeSources anime source(s)")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "aniyomi_bridge_channel"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.shiru.aniyomibridge.STOP"
        private const val EXTRA_PORT = "extra_port"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _activePort = MutableStateFlow(BridgePreferences.DEFAULT_PORT)
        val activePort: StateFlow<Int> = _activePort.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()

        fun start(context: Context, port: Int) {
            val intent = Intent(context, BridgeForegroundService::class.java).apply {
                putExtra(EXTRA_PORT, port)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BridgeForegroundService::class.java))
        }
    }
}
