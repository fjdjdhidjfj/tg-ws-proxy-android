package com.flowseal.tgwsproxy

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.chaquo.python.Python
import com.google.android.material.button.MaterialButton
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var portInput: EditText
    private lateinit var secretInput: EditText
    private lateinit var dcInput: EditText
    private lateinit var fakeTlsInput: EditText
    private lateinit var toggleButton: MaterialButton
    private lateinit var connectButton: MaterialButton
    private lateinit var copyLinkButton: MaterialButton
    private lateinit var batteryButton: MaterialButton
    private lateinit var toggleLogsButton: MaterialButton
    private lateinit var copyLogsButton: MaterialButton
    private lateinit var clearLogsButton: MaterialButton
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusView: TextView
    private lateinit var errorBanner: TextView
    private lateinit var logsView: TextView

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var pulseAnim: ObjectAnimator? = null
    @Volatile private var lastRunningState = false
    @Volatile private var logsEnabled = true

    private val refreshTask = object : Runnable {
        override fun run() {
            refreshStateAsync()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        portInput = findViewById(R.id.portInput)
        secretInput = findViewById(R.id.secretInput)
        dcInput = findViewById(R.id.dcInput)
        fakeTlsInput = findViewById(R.id.fakeTlsInput)
        toggleButton = findViewById(R.id.toggleButton)
        connectButton = findViewById(R.id.connectButton)
        copyLinkButton = findViewById(R.id.copyLinkButton)
        batteryButton = findViewById(R.id.batteryButton)
        toggleLogsButton = findViewById(R.id.toggleLogsButton)
        copyLogsButton = findViewById(R.id.copyLogsButton)
        clearLogsButton = findViewById(R.id.clearLogsButton)
        statusDot = findViewById(R.id.statusDot)
        statusTitle = findViewById(R.id.statusTitle)
        statusView = findViewById(R.id.statusView)
        errorBanner = findViewById(R.id.errorBanner)
        logsView = findViewById(R.id.logsView)

        val prefs = getSharedPreferences(ProxyService.PREFS_NAME, MODE_PRIVATE)
        portInput.setText(prefs.getInt(ProxyService.KEY_PORT, 1443).toString())
        secretInput.setText(prefs.getString(ProxyService.KEY_SECRET, ""))
        dcInput.setText(prefs.getString(ProxyService.KEY_DC_IPS, "2:149.154.167.220,4:149.154.167.220"))
        fakeTlsInput.setText(prefs.getString(ProxyService.KEY_FAKE_TLS, ""))
        logsEnabled = prefs.getBoolean(ProxyService.KEY_LOGS_ENABLED, true)
        applyLogsToggleUi()
        bgExecutor.execute {
            runCatching {
                ProxyService.ensurePython(applicationContext)
                Python.getInstance().getModule("android_runner").callAttr("set_logging_enabled", logsEnabled)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }

        batteryButton.setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }

        toggleButton.setOnClickListener {
            if (lastRunningState) {
                startService(Intent(this, ProxyService::class.java).apply {
                    action = ProxyService.ACTION_STOP
                })
            } else {
                val port = portInput.text.toString().trim().toIntOrNull()
                if (port == null || port !in 1..65535) {
                    Toast.makeText(this, "Invalid port (1-65535)", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val secret = secretInput.text.toString().trim()
                if (secret.isNotEmpty() && !secret.matches(Regex("^[0-9a-fA-F]{32}$"))) {
                    Toast.makeText(this, "Secret must be 32 hex chars or empty", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val dcIps = dcInput.text.toString().trim()
                val fakeTls = fakeTlsInput.text.toString().trim()

                prefs.edit()
                    .putInt(ProxyService.KEY_PORT, port)
                    .putString(ProxyService.KEY_SECRET, secret)
                    .putString(ProxyService.KEY_DC_IPS, dcIps)
                    .putString(ProxyService.KEY_FAKE_TLS, fakeTls)
                    .remove(ProxyService.KEY_LAST_ERROR)
                    .apply()

                val intent = Intent(this, ProxyService::class.java).apply {
                    action = ProxyService.ACTION_START
                    putExtra(ProxyService.EXTRA_PORT, port)
                    putExtra(ProxyService.EXTRA_SECRET, secret)
                    putExtra(ProxyService.EXTRA_DC_IPS, dcIps)
                    putExtra(ProxyService.EXTRA_FAKE_TLS, fakeTls)
                }
                ContextCompat.startForegroundService(this, intent)
            }
            handler.postDelayed({ refreshStateAsync() }, 300L)
        }

        connectButton.setOnClickListener {
            buildProxyLink { link ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
                } catch (_: Exception) {
                    Toast.makeText(this, "Telegram app not found", Toast.LENGTH_SHORT).show()
                }
            }
        }

        copyLinkButton.setOnClickListener {
            buildProxyLink { link ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("TG Proxy", link))
                Toast.makeText(this, "Proxy link copied", Toast.LENGTH_SHORT).show()
            }
        }

        toggleLogsButton.setOnClickListener {
            logsEnabled = !logsEnabled
            prefs.edit().putBoolean(ProxyService.KEY_LOGS_ENABLED, logsEnabled).apply()
            applyLogsToggleUi()
            bgExecutor.execute {
                runCatching {
                    ProxyService.ensurePython(applicationContext)
                    Python.getInstance().getModule("android_runner").callAttr("set_logging_enabled", logsEnabled)
                }
            }
            if (logsEnabled) {
                refreshStateAsync()
            }
        }

        copyLogsButton.setOnClickListener {
            val text = logsView.text?.toString().orEmpty()
            val cm = getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("TG WS Proxy Logs", text))
            Toast.makeText(this, "Logs copied", Toast.LENGTH_SHORT).show()
        }

        clearLogsButton.setOnClickListener {
            bgExecutor.execute {
                runCatching {
                    ProxyService.ensurePython(applicationContext)
                    Python.getInstance().getModule("android_runner").callAttr("clear_logs")
                }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) logsView.text = "Logs cleared."
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val pm = getSystemService(PowerManager::class.java)
        batteryButton.visibility = if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
            View.VISIBLE
        } else {
            View.GONE
        }
        handler.post(refreshTask)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshTask)
        pulseAnim?.cancel()
        super.onPause()
    }

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun buildProxyLink(onReady: (String) -> Unit) {
        val prefs = getSharedPreferences(ProxyService.PREFS_NAME, MODE_PRIVATE)
        val port = if (lastRunningState) {
            prefs.getInt(ProxyService.KEY_PORT, 1443)
        } else {
            portInput.text.toString().trim().toIntOrNull() ?: 1443
        }
        val secret = prefs.getString(ProxyService.KEY_SECRET, "").orEmpty()
            .ifEmpty { secretInput.text.toString().trim() }
        val fakeTls = if (lastRunningState) {
            prefs.getString(ProxyService.KEY_FAKE_TLS, "").orEmpty()
        } else {
            fakeTlsInput.text.toString().trim()
        }

        if (secret.length != 32) {
            Toast.makeText(this, "Start the proxy first to generate a secret", Toast.LENGTH_SHORT).show()
            return
        }

        bgExecutor.execute {
            val link = runCatching {
                ProxyService.ensurePython(applicationContext)
                Python.getInstance().getModule("android_runner").callAttr(
                    "build_tg_link",
                    "127.0.0.1",
                    port,
                    secret,
                    fakeTls,
                ).toString()
            }.getOrNull()
            if (link != null) {
                runOnUiThread { if (!isFinishing && !isDestroyed) onReady(link) }
            }
        }
    }

    private fun refreshStateAsync() {
        bgExecutor.execute {
            val snapshot = runCatching {
                ProxyService.ensurePython(applicationContext)
                val runner = Python.getInstance().getModule("android_runner")
                val running = runner.callAttr("is_running").toBoolean()
                val status = runner.callAttr("get_status").toString()
                val logs = if (logsEnabled) runner.callAttr("get_logs").toString() else ""
                Triple(running, status, logs)
            }.getOrNull() ?: return@execute

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val (running, status, logs) = snapshot
                lastRunningState = running
                applyUiState(running, status, logs)
            }
        }
    }

    private fun applyUiState(running: Boolean, status: String, logs: String) {
        val prefs = getSharedPreferences(ProxyService.PREFS_NAME, MODE_PRIVATE)
        val savedError = prefs.getString(ProxyService.KEY_LAST_ERROR, null)
        val port = prefs.getInt(ProxyService.KEY_PORT, 1443)

        if (!savedError.isNullOrBlank() && !running) {
            errorBanner.text = savedError
            errorBanner.visibility = View.VISIBLE
        } else {
            errorBanner.visibility = View.GONE
        }

        val inputsEnabled = !running
        portInput.isEnabled = inputsEnabled
        secretInput.isEnabled = inputsEnabled
        dcInput.isEnabled = inputsEnabled
        fakeTlsInput.isEnabled = inputsEnabled

        if (running) {
            statusTitle.text = "Running on 127.0.0.1:$port"
            statusView.text = status
            statusDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#14B8A6"))
            startPulse()
            toggleButton.text = "Stop Proxy"
            toggleButton.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#27272A"))
        } else {
            statusTitle.text = "Stopped"
            statusView.text = "127.0.0.1:$port"
            statusDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#71717A"))
            stopPulse()
            toggleButton.text = "Start Proxy"
            toggleButton.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0D9488"))
        }

        if (logsEnabled) {
            logsView.text = logs.ifEmpty { "Waiting to start..." }
        }

        if (running && secretInput.text.isNullOrBlank()) {
            val savedSecret = prefs.getString(ProxyService.KEY_SECRET, "")
            if (!savedSecret.isNullOrBlank()) {
                secretInput.setText(savedSecret)
            }
        }
    }

    private fun applyLogsToggleUi() {
        toggleLogsButton.text = if (logsEnabled) "Logs: On" else "Logs: Off"
        toggleLogsButton.setTextColor(Color.parseColor(if (logsEnabled) "#14B8A6" else "#71717A"))
        val vis = if (logsEnabled) View.VISIBLE else View.GONE
        copyLogsButton.visibility = vis
        clearLogsButton.visibility = vis
        logsView.visibility = vis
    }

    private fun startPulse() {
        if (pulseAnim?.isRunning == true) return
        pulseAnim = ObjectAnimator.ofFloat(statusDot, View.ALPHA, 1f, 0.35f).apply {
            duration = 900L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun stopPulse() {
        pulseAnim?.cancel()
        pulseAnim = null
        statusDot.alpha = 1f
    }
}
