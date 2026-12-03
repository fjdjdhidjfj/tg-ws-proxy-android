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
    private val callbackLock = Any()
    private val logLock = Any()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val lastNetworkResetMs = AtomicLong(0L)
    @Volatile private var hasActiveNetwork = false
    @Volatile private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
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

                val savedHost = prefs.getString(KEY_HOST, "127.0.0.1").orEmpty().ifBlank { "127.0.0.1" }
                val savedPort = prefs.getInt(KEY_PORT, 1443)
                val savedSecret = prefs.getString(KEY_SECRET, "").orEmpty()
                val savedDcIps = prefs.getString(KEY_DC_IPS, DEFAULT_DC_IPS) ?: DEFAULT_DC_IPS
                val savedFakeTls = prefs.getString(KEY_FAKE_TLS, "").orEmpty()
                val savedCfWorker = prefs.getString(KEY_CF_WORKER, "").orEmpty()
                val savedCfProxy = prefs.getBoolean(KEY_CF_PROXY, true)
                val savedCfH2Media = prefs.getBoolean(KEY_CF_H2_MEDIA, true)
                val savedCfUserDomainEnabled = prefs.getBoolean(KEY_CF_USER_DOMAIN_ENABLED, false)
                val savedCfUserDomains = prefs.getString(KEY_CF_USER_DOMAINS, "").orEmpty()
                val defaultCfWorkerEnabled = if (prefs.contains(KEY_CF_WORKER_ENABLED)) {
                    prefs.getBoolean(KEY_CF_WORKER_ENABLED, false)
                } else {
                    !savedCfWorker.isBlank()
                }
                val savedDisableSecure = prefs.getBoolean(KEY_DISABLE_SECURE, false)
                val savedBufKb = prefs.getInt(KEY_BUF_KB, 256)
                val savedPoolSize = prefs.getInt(KEY_POOL_SIZE, 4)
                val savedLogMaxMb = prefs.getFloat(KEY_LOG_MAX_MB, 5.0f)
                val savedVerbose = prefs.getBoolean(KEY_VERBOSE, false)

                val host = (intent?.getStringExtra(EXTRA_HOST) ?: savedHost).ifBlank { "127.0.0.1" }
                val port = intent?.getIntExtra(EXTRA_PORT, savedPort) ?: savedPort
                val secret = intent?.getStringExtra(EXTRA_SECRET) ?: savedSecret
                val dcIps = intent?.getStringExtra(EXTRA_DC_IPS) ?: savedDcIps
                val fakeTlsDomain = intent?.getStringExtra(EXTRA_FAKE_TLS) ?: savedFakeTls
                val cfWorkerDomains = intent?.getStringExtra(EXTRA_CF_WORKER) ?: savedCfWorker
                val fallbackCfProxy = intent?.getBooleanExtra(EXTRA_CF_PROXY, savedCfProxy) ?: savedCfProxy
                val cfProxyH2Media = intent?.getBooleanExtra(EXTRA_CF_H2_MEDIA, savedCfH2Media) ?: savedCfH2Media
                val cfUserDomainEnabled = intent?.getBooleanExtra(EXTRA_CF_USER_DOMAIN_ENABLED, savedCfUserDomainEnabled)
                    ?: savedCfUserDomainEnabled
                val cfUserDomains = intent?.getStringExtra(EXTRA_CF_USER_DOMAINS) ?: savedCfUserDomains
                val cfWorkerEnabled = intent?.getBooleanExtra(EXTRA_CF_WORKER_ENABLED, defaultCfWorkerEnabled)
                    ?: defaultCfWorkerEnabled
                val disableSecure = intent?.getBooleanExtra(EXTRA_DISABLE_SECURE, savedDisableSecure)
                    ?: savedDisableSecure
                val bufKb = intent?.getIntExtra(EXTRA_BUF_KB, savedBufKb) ?: savedBufKb
                val poolSize = intent?.getIntExtra(EXTRA_POOL_SIZE, savedPoolSize) ?: savedPoolSize
                val logMaxMb = intent?.getFloatExtra(EXTRA_LOG_MAX_MB, savedLogMaxMb) ?: savedLogMaxMb
                val verbose = intent?.getBooleanExtra(EXTRA_VERBOSE, savedVerbose) ?: savedVerbose

                startAsForeground(getString(R.string.notif_starting, host, port))
                registerNetworkCallback()

                executor.execute {
                    try {
                        prefs.edit().remove(KEY_LAST_ERROR).apply()
                        ensurePython(applicationContext)
                        val runner = Python.getInstance().getModule("android_runner")
                        runner.callAttr("set_logging_enabled", prefs.getBoolean(KEY_LOGS_ENABLED, true))
                        runner.callAttr("set_verbose", verbose)
                        logEvent(
                            "INFO",
                            if (isStickyRestart) {
                                "Service restarted by system (START_STICKY) on $host:$port"
                            } else {
                                "Service starting proxy on $host:$port"
                            },
                        )
                        val activeSecret = runner.callAttr(
                            "start_proxy",
                            host,
                            port,
                            secret,
                            dcIps,
                            fakeTlsDomain,
                            cfWorkerDomains,
                            fallbackCfProxy,
                            cfProxyH2Media,
                            cfUserDomainEnabled,
                            cfUserDomains,
                            cfWorkerEnabled,
                            disableSecure,
                            bufKb,
                            poolSize,
                            logMaxMb.toDouble(),
                            verbose,
                        ).toString()

                        prefs.edit()
                            .putString(KEY_HOST, host)
                            .putInt(KEY_PORT, port)
                            .putString(KEY_SECRET, activeSecret)
                            .putString(KEY_DC_IPS, dcIps)
                            .putString(KEY_FAKE_TLS, fakeTlsDomain)
                            .putString(KEY_CF_WORKER, cfWorkerDomains)
                            .putBoolean(KEY_CF_PROXY, fallbackCfProxy)
                            .putBoolean(KEY_CF_H2_MEDIA, cfProxyH2Media)
                            .putBoolean(KEY_CF_USER_DOMAIN_ENABLED, cfUserDomainEnabled)
                            .putString(KEY_CF_USER_DOMAINS, cfUserDomains)
                            .putBoolean(KEY_CF_WORKER_ENABLED, cfWorkerEnabled)
                            .putBoolean(KEY_DISABLE_SECURE, disableSecure)
                            .putInt(KEY_BUF_KB, bufKb)
                            .putInt(KEY_POOL_SIZE, poolSize)
                            .putFloat(KEY_LOG_MAX_MB, logMaxMb)
                            .putBoolean(KEY_VERBOSE, verbose)
                            .apply()

                        updateNotification(getString(R.string.notif_running, host, port))
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to start proxy", e)
                        logEvent("ERROR", "Failed to start proxy: ${e.message}")
                        prefs.edit()
                            .putString(KEY_LAST_ERROR, e.message ?: "Failed to start proxy")
                            .apply()
                        if (startId == latestStartId) {
                            unregisterNetworkCallback()
                            stopForeground(STOP_FOREGROUND_REMOVE)
                        }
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
        synchronized(callbackLock) {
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
    }

    private fun unregisterNetworkCallback() {
        val cb: ConnectivityManager.NetworkCallback
        synchronized(callbackLock) {
            cb = networkCallback ?: return
            networkCallback = null
        }
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
            .onFailure { e -> Log.w(TAG, "Failed to unregister NetworkCallback", e) }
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
            synchronized(logLock) {
                if (Python.isStarted()) {
                    Python.getInstance().getModule("android_runner")
                        .callAttr("append_native_log", level, message)
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "append_native_log failed", e)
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
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_proxy)
            .setLargeIcon(renderLauncherBitmap())
            .setColor(ContextCompat.getColor(this, R.color.accent_teal))
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, getString(R.string.notif_stop), stopIntent)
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
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    companion object {
        private const val TAG = "TgWsProxy"
        const val DEFAULT_DC_IPS = "2:149.154.167.220,4:149.154.167.220"

        const val ACTION_START = "com.flowseal.tgwsproxy.START"
        const val ACTION_STOP = "com.flowseal.tgwsproxy.STOP"

        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_SECRET = "secret"
        const val EXTRA_DC_IPS = "dc_ips"
        const val EXTRA_FAKE_TLS = "fake_tls_domain"
        const val EXTRA_CF_WORKER = "cf_worker_domains"
        const val EXTRA_CF_PROXY = "fallback_cfproxy"
        const val EXTRA_CF_H2_MEDIA = "cfproxy_h2_media"
        const val EXTRA_CF_USER_DOMAIN_ENABLED = "cfproxy_user_domain_enabled"
        const val EXTRA_CF_USER_DOMAINS = "cfproxy_user_domains"
        const val EXTRA_CF_WORKER_ENABLED = "cfproxy_worker_enabled"
        const val EXTRA_DISABLE_SECURE = "disable_secure"
        const val EXTRA_BUF_KB = "buf_kb"
        const val EXTRA_POOL_SIZE = "pool_size"
        const val EXTRA_LOG_MAX_MB = "log_max_mb"
        const val EXTRA_VERBOSE = "verbose"

        const val PREFS_NAME = "tg_ws_proxy_prefs"
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val KEY_SECRET = "secret"
        const val KEY_DC_IPS = "dc_ips"
        const val KEY_FAKE_TLS = "fake_tls_domain"
        const val KEY_CF_WORKER = "cf_worker_domains"
        const val KEY_CF_PROXY = "fallback_cfproxy"
        const val KEY_CF_H2_MEDIA = "cfproxy_h2_media"
        const val KEY_CF_USER_DOMAIN_ENABLED = "cfproxy_user_domain_enabled"
        const val KEY_CF_USER_DOMAINS = "cfproxy_user_domains"
        const val KEY_CF_WORKER_ENABLED = "cfproxy_worker_enabled"
        const val KEY_VERBOSE = "verbose"
        const val KEY_DISABLE_SECURE = "disable_secure"
        const val KEY_BUF_KB = "buf_kb"
        const val KEY_POOL_SIZE = "pool_size"
        const val KEY_LOG_MAX_MB = "log_max_mb"
        const val KEY_LANGUAGE = "language"
        const val KEY_THEME = "appearance"
        const val KEY_CHECK_UPDATES = "check_updates"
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
