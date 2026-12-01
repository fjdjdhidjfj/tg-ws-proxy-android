package com.flowseal.tgwsproxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class ProxyService : Service() {

    private val executor = Executors.newSingleThreadExecutor()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val lastNetworkResetMs = AtomicLong(0L)
    @Volatile private var hasActiveNetwork = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                logEvent("INFO", "Service received ACTION_STOP")
                unregisterNetworkCallback()
                executor.execute {
                    runCatching {
                        ensurePython(applicationContext)
                        Python.getInstance().getModule("android_runner").callAttr("stop_proxy")
                    }.onFailure { e ->
                        Log.e(TAG, "stop_proxy failed", e)
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(startId)
                }
                return START_NOT_STICKY
            }

            ACTION_START, null -> {
                val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                val isStickyRestart = intent == null
                val port = intent?.getIntExtra(EXTRA_PORT, prefs.getInt(KEY_PORT, 1443))
                    ?: prefs.getInt(KEY_PORT, 1443)
                val secret = intent?.getStringExtra(EXTRA_SECRET)
                    ?: prefs.getString(KEY_SECRET, "").orEmpty()
                val dcIps = intent?.getStringExtra(EXTRA_DC_IPS)
                    ?: prefs.getString(KEY_DC_IPS, "2:149.154.167.220,4:149.154.167.220")
                    ?: "2:149.154.167.220,4:149.154.167.220"
                val fakeTlsDomain = intent?.getStringExtra(EXTRA_FAKE_TLS)
                    ?: prefs.getString(KEY_FAKE_TLS, "").orEmpty()

                startAsForeground("Starting proxy on 127.0.0.1:$port...")
                registerNetworkCallback()

                executor.execute {
                    try {
                        prefs.edit().remove(KEY_LAST_ERROR).apply()
                        ensurePython(applicationContext)
                        val runner = Python.getInstance().getModule("android_runner")
                        runner.callAttr("set_logging_enabled", prefs.getBoolean(KEY_LOGS_ENABLED, true))
                        logEvent(
                            "INFO",
                            if (isStickyRestart) "Service restarted by system (START_STICKY) on port $port"
                            else "Service starting proxy on 127.0.0.1:$port"
                        )
                        val activeSecret = runner.callAttr(
                            "start_proxy",
                            "127.0.0.1",
                            port,
                            secret,
                            dcIps,
                            fakeTlsDomain,
                        ).toString()

                        prefs.edit()
                            .putInt(KEY_PORT, port)
                            .putString(KEY_SECRET, activeSecret)
                            .putString(KEY_DC_IPS, dcIps)
                            .putString(KEY_FAKE_TLS, fakeTlsDomain)
                            .apply()

                        updateNotification("Running on 127.0.0.1:$port")
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to start proxy", e)
                        logEvent("ERROR", "Failed to start proxy: ${e.message}")
                        prefs.edit()
                            .putString(KEY_LAST_ERROR, e.message ?: "Failed to start proxy")
                            .apply()
                        unregisterNetworkCallback()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelfResult(startId)
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Log.i(TAG, "ProxyService onDestroy")
        unregisterNetworkCallback()
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        hasActiveNetwork = cm.activeNetwork != null
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val wasConnected = hasActiveNetwork
                hasActiveNetwork = true
                triggerNetworkReset(if (wasConnected) "network_switch" else "network_available")
            }

            override fun onLost(network: Network) {
                hasActiveNetwork = false
                logEvent("WARNING", "Android network lost")
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (validated && !hasActiveNetwork) {
                    hasActiveNetwork = true
                    triggerNetworkReset("network_validated")
                }
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
            Log.d(TAG, "Registered ConnectivityManager.NetworkCallback")
        }.onFailure { e ->
            Log.w(TAG, "Failed to register NetworkCallback", e)
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun triggerNetworkReset(reason: String) {
        val now = System.currentTimeMillis()
        val prev = lastNetworkResetMs.get()
        if (now - prev < 1500L) return
        if (!lastNetworkResetMs.compareAndSet(prev, now)) return

        executor.execute {
            runCatching {
                ensurePython(applicationContext)
                val runner = Python.getInstance().getModule("android_runner")
                if (runner.callAttr("is_running").toBoolean()) {
                    runner.callAttr("on_network_change", reason)
                }
            }.onFailure { e ->
                Log.w(TAG, "on_network_change failed", e)
            }
        }
    }

    private fun logEvent(level: String, message: String) {
        if (!getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_LOGS_ENABLED, true)) {
            return
        }
        when (level) {
            "ERROR" -> Log.e(TAG, message)
            "WARNING" -> Log.w(TAG, message)
            "DEBUG" -> Log.d(TAG, message)
            else -> Log.i(TAG, message)
        }
        runCatching {
            if (Python.isStarted()) {
                Python.getInstance().getModule("android_runner")
                    .callAttr("append_native_log", level, message)
            }
        }
    }

    private fun startAsForeground(text: String) {
        ensureChannel()
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ProxyService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TG WS Proxy")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_proxy)
            .setLargeIcon(renderLauncherBitmap())
            .setColor(Color.parseColor("#0D9488"))
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
            .build()
    }

    private fun renderLauncherBitmap(): Bitmap? {
        val drawable = ContextCompat.getDrawable(this, R.mipmap.ic_launcher) ?: return null
        val size = (48 * resources.displayMetrics.density).toInt().coerceAtLeast(96)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        return bitmap
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Proxy Service",
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    companion object {
        private const val TAG = "TgWsProxy"
        const val ACTION_START = "com.flowseal.tgwsproxy.START"
        const val ACTION_STOP = "com.flowseal.tgwsproxy.STOP"
        const val EXTRA_PORT = "port"
        const val EXTRA_SECRET = "secret"
        const val EXTRA_DC_IPS = "dc_ips"
        const val EXTRA_FAKE_TLS = "fake_tls_domain"
        const val PREFS_NAME = "tg_ws_proxy_prefs"
        const val KEY_PORT = "port"
        const val KEY_SECRET = "secret"
        const val KEY_DC_IPS = "dc_ips"
        const val KEY_FAKE_TLS = "fake_tls_domain"
        const val KEY_LAST_ERROR = "last_error"
        const val KEY_LOGS_ENABLED = "logs_enabled"

        private const val CHANNEL_ID = "tg_ws_proxy_channel"
        private const val NOTIF_ID = 1001

        @Synchronized
        fun ensurePython(context: Context) {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(context.applicationContext))
            }
        }
    }
}
