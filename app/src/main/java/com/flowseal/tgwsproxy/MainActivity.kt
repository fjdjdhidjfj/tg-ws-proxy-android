package com.flowseal.tgwsproxy

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import com.chaquo.python.Python
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private lateinit var versionBadge: TextView
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusView: TextView
    private lateinit var errorBanner: TextView
    private lateinit var updateBanner: TextView

    private lateinit var toggleButton: MaterialButton
    private lateinit var connectButton: MaterialButton
    private lateinit var copyLinkButton: MaterialButton
    private lateinit var batteryButton: MaterialButton

    private lateinit var hostInput: EditText
    private lateinit var portInput: EditText
    private lateinit var secretInput: EditText
    private lateinit var regenerateSecretButton: MaterialButton
    private lateinit var dcInput: EditText
    private lateinit var fakeTlsInput: EditText

    private lateinit var cfProxyHeader: LinearLayout
    private lateinit var cfProxySummary: TextView
    private lateinit var cfProxyChevron: TextView
    private lateinit var cfProxyContent: LinearLayout
    private lateinit var cfProxySwitch: MaterialSwitch
    private lateinit var testCfProxyButton: MaterialButton
    private lateinit var cfH2MediaSwitch: MaterialSwitch
    private lateinit var cfUserDomainCheck: MaterialCheckBox
    private lateinit var cfUserDomainsInput: EditText
    private lateinit var cfProxyTestResult: TextView

    private lateinit var cfWorkerHeader: LinearLayout
    private lateinit var cfWorkerSummary: TextView
    private lateinit var cfWorkerChevron: TextView
    private lateinit var cfWorkerContent: LinearLayout
    private lateinit var cfWorkerSwitch: MaterialSwitch
    private lateinit var testCfWorkerButton: MaterialButton
    private lateinit var cfWorkerInput: EditText
    private lateinit var cfWorkerTestResult: TextView

    private lateinit var perfHeader: LinearLayout
    private lateinit var perfSummary: TextView
    private lateinit var perfChevron: TextView
    private lateinit var perfContent: LinearLayout
    private lateinit var verboseSwitch: MaterialSwitch
    private lateinit var disableSecureSwitch: MaterialSwitch
    private lateinit var bufKbInput: EditText
    private lateinit var poolSizeInput: EditText
    private lateinit var logMaxMbInput: EditText

    private lateinit var uiUpdatesHeader: LinearLayout
    private lateinit var uiUpdatesSummary: TextView
    private lateinit var uiUpdatesChevron: TextView
    private lateinit var uiUpdatesContent: LinearLayout
    private lateinit var languageButton: MaterialButton
    private lateinit var themeButton: MaterialButton
    private lateinit var checkUpdatesSwitch: MaterialSwitch
    private lateinit var updateStatusView: TextView
    private lateinit var checkUpdatesButton: MaterialButton
    private lateinit var openReleasesButton: MaterialButton

    private lateinit var toggleLogsButton: MaterialButton
    private lateinit var copyLogsButton: MaterialButton
    private lateinit var clearLogsButton: MaterialButton
    private lateinit var logsView: TextView

    private lateinit var prefs: SharedPreferences
    private lateinit var appVersion: String

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val networkExecutor = Executors.newCachedThreadPool()
    private val handler = Handler(Looper.getMainLooper())
    private var pulseAnim: ObjectAnimator? = null

    @Volatile private var hasInitialState = false
    @Volatile private var lastRunningState = false
    @Volatile private var logsEnabled = true
    @Volatile private var isTestingCfProxy = false
    @Volatile private var isTestingCfWorker = false
    @Volatile private var isCheckingUpdates = false
    private val isDownloadingUpdate = AtomicBoolean(false)
    private var pendingInstallApkFile: File? = null
    private val refreshInFlight = AtomicBoolean(false)

    private val installPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val pending = pendingInstallApkFile
            pendingInstallApkFile = null
            if (pending == null || !pending.exists()) return@registerForActivityResult
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                launchApkInstaller(pending)
            } else {
                Toast.makeText(this, getString(R.string.toast_install_permission_denied), Toast.LENGTH_SHORT).show()
            }
        }

    private val refreshTask = object : Runnable {
        override fun run() {
            refreshStateAsync()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(ProxyService.PREFS_NAME, MODE_PRIVATE)
        appVersion = resolveAppVersion()

        bindViews()
        loadSavedSettings()
        setupCollapsibles()
        setupListeners()
        updateSummaries()
        updateDependentControls()
        applyCachedUpdateBanner()

        val initialVerbose = verboseSwitch.isChecked
        bgExecutor.execute {
            runCatching {
                ProxyService.ensurePython(applicationContext)
                val runner = Python.getInstance().getModule("android_runner")
                runner.callAttr("set_logging_enabled", logsEnabled)
                runner.callAttr("set_verbose", initialVerbose)
            }.onFailure {
                Log.w("TgWsProxy", "Failed to initialize Python logging state", it)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }

        if (prefs.getBoolean(ProxyService.KEY_CHECK_UPDATES, true) &&
            hasRunStartupUpdateCheck.compareAndSet(false, true)
        ) {
            runUpdateCheck(manual = false)
        }
    }

    private fun resolveAppVersion(): String {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).versionName
            }
        }.getOrNull().orEmpty().ifBlank { "1.0.3" }
    }

    private fun bindViews() {
        versionBadge = findViewById(R.id.versionBadge)
        statusDot = findViewById(R.id.statusDot)
        statusTitle = findViewById(R.id.statusTitle)
        statusView = findViewById(R.id.statusView)
        errorBanner = findViewById(R.id.errorBanner)
        updateBanner = findViewById(R.id.updateBanner)

        toggleButton = findViewById(R.id.toggleButton)
        connectButton = findViewById(R.id.connectButton)
        copyLinkButton = findViewById(R.id.copyLinkButton)
        batteryButton = findViewById(R.id.batteryButton)

        hostInput = findViewById(R.id.hostInput)
        portInput = findViewById(R.id.portInput)
        secretInput = findViewById(R.id.secretInput)
        regenerateSecretButton = findViewById(R.id.regenerateSecretButton)
        dcInput = findViewById(R.id.dcInput)
        fakeTlsInput = findViewById(R.id.fakeTlsInput)

        cfProxyHeader = findViewById(R.id.cfProxyHeader)
        cfProxySummary = findViewById(R.id.cfProxySummary)
        cfProxyChevron = findViewById(R.id.cfProxyChevron)
        cfProxyContent = findViewById(R.id.cfProxyContent)
        cfProxySwitch = findViewById(R.id.cfProxySwitch)
        testCfProxyButton = findViewById(R.id.testCfProxyButton)
        cfH2MediaSwitch = findViewById(R.id.cfH2MediaSwitch)
        cfUserDomainCheck = findViewById(R.id.cfUserDomainCheck)
        cfUserDomainsInput = findViewById(R.id.cfUserDomainsInput)
        cfProxyTestResult = findViewById(R.id.cfProxyTestResult)

        cfWorkerHeader = findViewById(R.id.cfWorkerHeader)
        cfWorkerSummary = findViewById(R.id.cfWorkerSummary)
        cfWorkerChevron = findViewById(R.id.cfWorkerChevron)
        cfWorkerContent = findViewById(R.id.cfWorkerContent)
        cfWorkerSwitch = findViewById(R.id.cfWorkerSwitch)
        testCfWorkerButton = findViewById(R.id.testCfWorkerButton)
        cfWorkerInput = findViewById(R.id.cfWorkerInput)
        cfWorkerTestResult = findViewById(R.id.cfWorkerTestResult)

        perfHeader = findViewById(R.id.perfHeader)
        perfSummary = findViewById(R.id.perfSummary)
        perfChevron = findViewById(R.id.perfChevron)
        perfContent = findViewById(R.id.perfContent)
        verboseSwitch = findViewById(R.id.verboseSwitch)
        disableSecureSwitch = findViewById(R.id.disableSecureSwitch)
        bufKbInput = findViewById(R.id.bufKbInput)
        poolSizeInput = findViewById(R.id.poolSizeInput)
        logMaxMbInput = findViewById(R.id.logMaxMbInput)

        uiUpdatesHeader = findViewById(R.id.uiUpdatesHeader)
        uiUpdatesSummary = findViewById(R.id.uiUpdatesSummary)
        uiUpdatesChevron = findViewById(R.id.uiUpdatesChevron)
        uiUpdatesContent = findViewById(R.id.uiUpdatesContent)
        languageButton = findViewById(R.id.languageButton)
        themeButton = findViewById(R.id.themeButton)
        checkUpdatesSwitch = findViewById(R.id.checkUpdatesSwitch)
        updateStatusView = findViewById(R.id.updateStatusView)
        checkUpdatesButton = findViewById(R.id.checkUpdatesButton)
        openReleasesButton = findViewById(R.id.openReleasesButton)

        toggleLogsButton = findViewById(R.id.toggleLogsButton)
        copyLogsButton = findViewById(R.id.copyLogsButton)
        clearLogsButton = findViewById(R.id.clearLogsButton)
        logsView = findViewById(R.id.logsView)

        versionBadge.text = "v$appVersion"
    }

    private fun loadSavedSettings() {
        val host = prefs.getString(ProxyService.KEY_HOST, "127.0.0.1").orEmpty().ifBlank { "127.0.0.1" }
        val port = prefs.getInt(ProxyService.KEY_PORT, 1443)
        val secret = prefs.getString(ProxyService.KEY_SECRET, "").orEmpty()
        val dcIps = prefs.getString(ProxyService.KEY_DC_IPS, ProxyService.DEFAULT_DC_IPS)
            ?: ProxyService.DEFAULT_DC_IPS
        val fakeTls = prefs.getString(ProxyService.KEY_FAKE_TLS, "").orEmpty()
        val cfWorker = prefs.getString(ProxyService.KEY_CF_WORKER, "").orEmpty()

        val cfProxy = prefs.getBoolean(ProxyService.KEY_CF_PROXY, true)
        val cfH2Media = prefs.getBoolean(ProxyService.KEY_CF_H2_MEDIA, true)
        val cfUserDomainEnabled = prefs.getBoolean(ProxyService.KEY_CF_USER_DOMAIN_ENABLED, false)
        val cfUserDomains = prefs.getString(ProxyService.KEY_CF_USER_DOMAINS, "").orEmpty()
        val cfWorkerEnabled = if (prefs.contains(ProxyService.KEY_CF_WORKER_ENABLED)) {
            prefs.getBoolean(ProxyService.KEY_CF_WORKER_ENABLED, false)
        } else {
            !cfWorker.isBlank()
        }

        val verbose = prefs.getBoolean(ProxyService.KEY_VERBOSE, false)
        val disableSecure = prefs.getBoolean(ProxyService.KEY_DISABLE_SECURE, false)
        val bufKb = prefs.getInt(ProxyService.KEY_BUF_KB, 256)
        val poolSize = prefs.getInt(ProxyService.KEY_POOL_SIZE, 4)
        val logMaxMb = prefs.getFloat(ProxyService.KEY_LOG_MAX_MB, 5.0f)

        hostInput.setText(host)
        portInput.setText(port.toString())
        secretInput.setText(secret)
        dcInput.setText(dcIps)
        fakeTlsInput.setText(fakeTls)
        statusView.text = "$host:$port"

        cfProxySwitch.isChecked = cfProxy
        cfH2MediaSwitch.isChecked = cfH2Media
        cfUserDomainCheck.isChecked = cfUserDomainEnabled
        cfUserDomainsInput.setText(cfUserDomains)

        cfWorkerSwitch.isChecked = cfWorkerEnabled
        cfWorkerInput.setText(cfWorker)

        verboseSwitch.isChecked = verbose
        disableSecureSwitch.isChecked = disableSecure
        bufKbInput.setText(bufKb.toString())
        poolSizeInput.setText(poolSize.toString())
        logMaxMbInput.setText(logMaxMb.toString())

        checkUpdatesSwitch.isChecked = prefs.getBoolean(ProxyService.KEY_CHECK_UPDATES, true)
        updateStatusView.text = getString(R.string.update_status_idle, appVersion)
        refreshPickerButtons()

        logsEnabled = prefs.getBoolean(ProxyService.KEY_LOGS_ENABLED, true)
        applyLogsToggleUi()
    }

    private fun setupCollapsibles() {
        bindCollapsible(cfProxyHeader, cfProxyContent, cfProxyChevron)
        bindCollapsible(cfWorkerHeader, cfWorkerContent, cfWorkerChevron)
        bindCollapsible(perfHeader, perfContent, perfChevron)
        bindCollapsible(uiUpdatesHeader, uiUpdatesContent, uiUpdatesChevron)
    }

    private fun bindCollapsible(header: View, content: View, chevron: TextView) {
        header.setOnClickListener {
            val expand = content.visibility != View.VISIBLE
            content.visibility = if (expand) View.VISIBLE else View.GONE
            chevron.text = if (expand) "▾" else "▸"
        }
    }

    private fun setupListeners() {
        batteryButton.setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }

        regenerateSecretButton.setOnClickListener {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            val hex = bytes.joinToString("") { "%02x".format(it) }
            secretInput.setText(hex)
        }

        updateBanner.setOnClickListener {
            handleUpdateBannerTap()
        }

        toggleButton.setOnClickListener {
            if (lastRunningState) {
                startService(Intent(this, ProxyService::class.java).apply {
                    action = ProxyService.ACTION_STOP
                })
            } else {
                startProxyFromInputs()
            }
            handler.postDelayed({ refreshStateAsync() }, 300L)
        }

        connectButton.setOnClickListener {
            buildProxyLink { link ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
                } catch (_: Exception) {
                    Toast.makeText(this, getString(R.string.toast_tg_not_found), Toast.LENGTH_SHORT).show()
                }
            }
        }

        copyLinkButton.setOnClickListener {
            buildProxyLink { link ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("TG Proxy", link))
                Toast.makeText(this, getString(R.string.toast_link_copied), Toast.LENGTH_SHORT).show()
            }
        }

        cfProxySwitch.setOnCheckedChangeListener { _, _ ->
            updateDependentControls()
            updateSummaries()
        }
        cfH2MediaSwitch.setOnCheckedChangeListener { _, _ -> updateSummaries() }
        cfUserDomainCheck.setOnCheckedChangeListener { _, _ ->
            updateDependentControls()
            updateSummaries()
        }
        disableSecureSwitch.setOnCheckedChangeListener { _, _ ->
            updateDependentControls()
        }

        cfWorkerSwitch.setOnCheckedChangeListener { _, _ ->
            updateDependentControls()
            updateSummaries()
        }

        val simpleWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                updateDependentControls()
                updateSummaries()
            }
        }
        cfWorkerInput.addTextChangedListener(simpleWatcher)
        bufKbInput.addTextChangedListener(simpleWatcher)
        poolSizeInput.addTextChangedListener(simpleWatcher)

        verboseSwitch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(ProxyService.KEY_VERBOSE, isChecked).apply()
            bgExecutor.execute {
                runCatching {
                    ProxyService.ensurePython(applicationContext)
                    Python.getInstance().getModule("android_runner").callAttr("set_verbose", isChecked)
                }.onFailure {
                    Log.w("TgWsProxy", "Failed to set verbose logging", it)
                }
            }
        }

        checkUpdatesSwitch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(ProxyService.KEY_CHECK_UPDATES, isChecked).apply()
        }

        testCfProxyButton.setOnClickListener { runCfProxyTest() }
        testCfWorkerButton.setOnClickListener { runCfWorkerTest() }

        languageButton.setOnClickListener { showLanguagePicker() }
        themeButton.setOnClickListener { showThemePicker() }
        checkUpdatesButton.setOnClickListener { runUpdateCheck(manual = true) }
        openReleasesButton.setOnClickListener {
            bgExecutor.execute {
                val url = runCatching {
                    ProxyService.ensurePython(applicationContext)
                    Python.getInstance().getModule("android_runner").callAttr("get_releases_page_url").toString()
                }.onFailure {
                    Log.w("TgWsProxy", "Failed to resolve releases page URL", it)
                }.getOrNull()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (!url.isNullOrBlank()) {
                        openUrl(url)
                    } else {
                        Toast.makeText(this, getString(R.string.toast_browser_error), Toast.LENGTH_SHORT).show()
                    }
                }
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
                }.onFailure {
                    Log.w("TgWsProxy", "Failed to toggle logging", it)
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
            Toast.makeText(this, getString(R.string.toast_logs_copied), Toast.LENGTH_SHORT).show()
        }

        clearLogsButton.setOnClickListener {
            bgExecutor.execute {
                runCatching {
                    ProxyService.ensurePython(applicationContext)
                    Python.getInstance().getModule("android_runner").callAttr("clear_logs")
                }.onFailure {
                    Log.w("TgWsProxy", "Failed to clear logs", it)
                }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        logsView.text = getString(R.string.logs_cleared)
                    }
                }
            }
        }
    }

    private fun startProxyFromInputs() {
        val validation = ProxySettingsValidator.validateAll(
            hostRaw = hostInput.text.toString(),
            portRaw = portInput.text.toString(),
            secretRaw = secretInput.text.toString(),
            dcIpsRaw = dcInput.text.toString(),
            bufKbRaw = bufKbInput.text.toString(),
            poolSizeRaw = poolSizeInput.text.toString(),
            logMaxMbRaw = logMaxMbInput.text.toString(),
        )
        val settings = when (validation) {
            is ProxySettingsValidator.ValidationResult.Ok -> validation.value
            is ProxySettingsValidator.ValidationResult.Err -> {
                Toast.makeText(this, formatValidationError(validation.error), Toast.LENGTH_SHORT).show()
                return
            }
        }

        val fakeTls = fakeTlsInput.text.toString().trim()
        val cfWorker = cfWorkerInput.text.toString().trim()
        val cfProxy = cfProxySwitch.isChecked
        val cfH2Media = cfH2MediaSwitch.isChecked
        val cfUserDomainEnabled = cfUserDomainCheck.isChecked
        val cfUserDomains = cfUserDomainsInput.text.toString().trim()
        val cfWorkerEnabled = cfWorkerSwitch.isChecked
        val disableSecure = disableSecureSwitch.isChecked
        val verbose = verboseSwitch.isChecked

        hostInput.setText(settings.host)
        bufKbInput.setText(settings.bufKb.toString())
        poolSizeInput.setText(settings.poolSize.toString())
        logMaxMbInput.setText(settings.logMaxMb.toString())

        prefs.edit()
            .putString(ProxyService.KEY_HOST, settings.host)
            .putInt(ProxyService.KEY_PORT, settings.port)
            .putString(ProxyService.KEY_SECRET, settings.secret)
            .putString(ProxyService.KEY_DC_IPS, settings.dcIps)
            .putString(ProxyService.KEY_FAKE_TLS, fakeTls)
            .putString(ProxyService.KEY_CF_WORKER, cfWorker)
            .putBoolean(ProxyService.KEY_CF_PROXY, cfProxy)
            .putBoolean(ProxyService.KEY_CF_H2_MEDIA, cfH2Media)
            .putBoolean(ProxyService.KEY_CF_USER_DOMAIN_ENABLED, cfUserDomainEnabled)
            .putString(ProxyService.KEY_CF_USER_DOMAINS, cfUserDomains)
            .putBoolean(ProxyService.KEY_CF_WORKER_ENABLED, cfWorkerEnabled)
            .putBoolean(ProxyService.KEY_DISABLE_SECURE, disableSecure)
            .putInt(ProxyService.KEY_BUF_KB, settings.bufKb)
            .putInt(ProxyService.KEY_POOL_SIZE, settings.poolSize)
            .putFloat(ProxyService.KEY_LOG_MAX_MB, settings.logMaxMb)
            .putBoolean(ProxyService.KEY_VERBOSE, verbose)
            .remove(ProxyService.KEY_LAST_ERROR)
            .apply()

        val intent = Intent(this, ProxyService::class.java).apply {
            action = ProxyService.ACTION_START
            putExtra(ProxyService.EXTRA_HOST, settings.host)
            putExtra(ProxyService.EXTRA_PORT, settings.port)
            putExtra(ProxyService.EXTRA_SECRET, settings.secret)
            putExtra(ProxyService.EXTRA_DC_IPS, settings.dcIps)
            putExtra(ProxyService.EXTRA_FAKE_TLS, fakeTls)
            putExtra(ProxyService.EXTRA_CF_WORKER, cfWorker)
            putExtra(ProxyService.EXTRA_CF_PROXY, cfProxy)
            putExtra(ProxyService.EXTRA_CF_H2_MEDIA, cfH2Media)
            putExtra(ProxyService.EXTRA_CF_USER_DOMAIN_ENABLED, cfUserDomainEnabled)
            putExtra(ProxyService.EXTRA_CF_USER_DOMAINS, cfUserDomains)
            putExtra(ProxyService.EXTRA_CF_WORKER_ENABLED, cfWorkerEnabled)
            putExtra(ProxyService.EXTRA_DISABLE_SECURE, disableSecure)
            putExtra(ProxyService.EXTRA_BUF_KB, settings.bufKb)
            putExtra(ProxyService.EXTRA_POOL_SIZE, settings.poolSize)
            putExtra(ProxyService.EXTRA_LOG_MAX_MB, settings.logMaxMb)
            putExtra(ProxyService.EXTRA_VERBOSE, verbose)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun formatValidationError(error: ProxySettingsValidator.ValidationError): String {
        return when (error) {
            ProxySettingsValidator.ValidationError.InvalidHost -> getString(R.string.err_invalid_host)
            ProxySettingsValidator.ValidationError.InvalidPort -> getString(R.string.err_invalid_port)
            ProxySettingsValidator.ValidationError.InvalidSecret -> getString(R.string.err_invalid_secret)
            is ProxySettingsValidator.ValidationError.InvalidDcIp -> getString(R.string.err_invalid_dc_ip, error.entry)
            ProxySettingsValidator.ValidationError.InvalidBufKb -> getString(R.string.err_invalid_buf_kb)
            ProxySettingsValidator.ValidationError.InvalidPoolSize -> getString(R.string.err_invalid_pool_size)
            ProxySettingsValidator.ValidationError.InvalidLogMaxMb -> getString(R.string.err_invalid_log_max_mb)
        }
    }

    private fun runCfProxyTest() {
        val useUserDomains = cfUserDomainCheck.isChecked
        val userDomains = cfUserDomainsInput.text.toString().trim()
        if (useUserDomains && userDomains.isEmpty()) {
            cfProxyTestResult.text = getString(R.string.test_no_domains)
            cfProxyTestResult.visibility = View.VISIBLE
            return
        }
        val disableSecure = disableSecureSwitch.isChecked
        runConnectivityTest(cfProxyTestResult, { isTestingCfProxy = it }) {
            Python.getInstance().getModule("android_runner").callAttr(
                "test_cfproxy",
                userDomains,
                useUserDomains,
                disableSecure,
            ).toString()
        }
    }

    private fun runCfWorkerTest() {
        val workerDomains = cfWorkerInput.text.toString().trim()
        if (workerDomains.isEmpty()) {
            cfWorkerTestResult.text = getString(R.string.test_no_domains)
            cfWorkerTestResult.visibility = View.VISIBLE
            return
        }
        val disableSecure = disableSecureSwitch.isChecked
        runConnectivityTest(cfWorkerTestResult, { isTestingCfWorker = it }) {
            Python.getInstance().getModule("android_runner").callAttr(
                "test_cfworker",
                workerDomains,
                disableSecure,
            ).toString()
        }
    }

    private fun runConnectivityTest(
        resultView: TextView,
        setTesting: (Boolean) -> Unit,
        pythonCall: () -> String,
    ) {
        setTesting(true)
        updateDependentControls()
        resultView.text = getString(R.string.btn_testing)
        resultView.visibility = View.VISIBLE

        networkExecutor.execute {
            val formatted = runCatching {
                ProxyService.ensurePython(applicationContext)
                formatConnectivityTestJson(pythonCall())
            }.getOrElse { e ->
                getString(R.string.test_failed, e.message ?: "error")
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setTesting(false)
                resultView.text = formatted
                resultView.visibility = View.VISIBLE
                updateDependentControls()
            }
        }
    }

    private fun formatConnectivityTestJson(rawJson: String): String {
        val obj = JSONObject(rawJson)
        val mode = obj.optString("mode", "auto")
        val total = obj.optInt("total", 6)

        if (mode == "auto") {
            val domain = obj.optString("domain", "").ifBlank { "-" }
            val okCount = obj.optInt("ok_count", 0)
            val dcs = obj.optJSONArray("dcs")
            val details = formatDcArray(dcs)
            return getString(R.string.test_summary_auto, domain, okCount, total, details)
        }

        val domains = obj.optJSONArray("domains") ?: return getString(R.string.test_no_domains)
        if (domains.length() == 0) return getString(R.string.test_no_domains)
        val lines = mutableListOf<String>()
        for (i in 0 until domains.length()) {
            val entry = domains.getJSONObject(i)
            val domain = entry.optString("domain", "-")
            val okCount = entry.optInt("ok_count", 0)
            val details = formatDcArray(entry.optJSONArray("dcs"))
            lines.add(getString(R.string.test_summary_multi_line, domain, okCount, total, details))
        }
        return lines.joinToString("\n")
    }

    private fun formatDcArray(dcs: org.json.JSONArray?): String {
        if (dcs == null) return ""
        val parts = mutableListOf<String>()
        for (i in 0 until dcs.length()) {
            val item = dcs.getJSONObject(i)
            val dc = item.optInt("dc", 0)
            val ok = item.optBoolean("ok", false)
            if (ok) {
                parts.add(getString(R.string.test_dc_ok, dc))
            } else {
                val err = item.optString("error").ifBlank { item.optString("error_code", "err") }
                parts.add(getString(R.string.test_dc_fail, dc, err))
            }
        }
        return parts.joinToString(", ")
    }

    private fun runUpdateCheck(manual: Boolean) {
        if (isCheckingUpdates) return
        isCheckingUpdates = true
        checkUpdatesButton.isEnabled = false
        checkUpdatesButton.text = getString(R.string.btn_checking_updates)
        if (manual) {
            updateStatusView.text = getString(R.string.update_status_checking)
        }

        networkExecutor.execute {
            val abis = Build.SUPPORTED_ABIS.joinToString(",")
            val resultJson = runCatching {
                ProxyService.ensurePython(applicationContext)
                Python.getInstance().getModule("android_runner")
                    .callAttr("check_github_update", appVersion, 12.0, abis)
                    .toString()
            }.getOrNull()

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isCheckingUpdates = false
                checkUpdatesButton.isEnabled = true
                checkUpdatesButton.text = getString(R.string.btn_check_updates)

                if (resultJson == null) {
                    if (manual) {
                        updateStatusView.text = getString(R.string.update_status_error, "error")
                    }
                    return@runOnUiThread
                }

                val obj = runCatching { JSONObject(resultJson) }.getOrNull() ?: return@runOnUiThread
                val checked = obj.optBoolean("checked", false)
                val latest = obj.optString("latest", "")
                val hasUpdate = obj.optBoolean("has_update", false)
                val ahead = obj.optBoolean("ahead_of_release", false)
                val htmlUrl = obj.optString("html_url", "")
                val apkUrl = obj.optString("apk_url", "")
                val apkName = obj.optString("apk_name", "")
                val apkSize = obj.optLong("apk_size", 0L)
                val error = obj.optString("error", "")

                when {
                    !checked -> {
                        if (manual) {
                            updateStatusView.text = getString(R.string.update_status_error, error.ifBlank { "error" })
                        }
                    }
                    hasUpdate -> {
                        cachedUpdateLatest = latest
                        cachedUpdateUrl = htmlUrl
                        cachedUpdateApkUrl = apkUrl
                        cachedUpdateApkName = apkName
                        cachedUpdateApkSize = apkSize
                        applyCachedUpdateBanner()
                        updateStatusView.text = getString(R.string.update_status_available, latest)
                    }
                    ahead -> {
                        clearCachedUpdateInfo()
                        applyCachedUpdateBanner()
                        updateStatusView.text = getString(R.string.update_status_ahead, appVersion, latest)
                        bgExecutor.execute {
                            runCatching { ApkUpdateManager.pruneStaleUpdates(applicationContext) }
                        }
                    }
                    else -> {
                        clearCachedUpdateInfo()
                        applyCachedUpdateBanner()
                        updateStatusView.text = getString(R.string.update_status_up_to_date, appVersion)
                        bgExecutor.execute {
                            runCatching { ApkUpdateManager.pruneStaleUpdates(applicationContext) }
                        }
                    }
                }
            }
        }
    }

    private fun clearCachedUpdateInfo() {
        cachedUpdateLatest = null
        cachedUpdateUrl = null
        cachedUpdateApkUrl = null
        cachedUpdateApkName = null
        cachedUpdateApkSize = 0L
    }

    private fun handleUpdateBannerTap() {
        if (isDownloadingUpdate.get()) return
        val apkUrl = cachedUpdateApkUrl
        if (apkUrl.isNullOrBlank()) {
            val url = cachedUpdateUrl ?: return
            openUrl(url)
            return
        }
        val latest = cachedUpdateLatest.orEmpty().ifBlank { "latest" }
        val apkName = cachedUpdateApkName.orEmpty().ifBlank { "tg-ws-proxy-$latest.apk" }
        val apkSize = cachedUpdateApkSize
        startApkDownload(latest, apkUrl, apkName, apkSize)
    }

    private fun startApkDownload(latest: String, apkUrl: String, apkName: String, expectedSize: Long) {
        if (!isDownloadingUpdate.compareAndSet(false, true)) return
        updateBanner.text = getString(R.string.update_banner_downloading_indeterminate)
        updateStatusView.text = getString(R.string.update_status_downloading_indeterminate, latest)

        networkExecutor.execute {
            val result = runCatching {
                ApkUpdateManager.downloadApk(applicationContext, apkUrl, apkName, expectedSize) { percent ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed || !isDownloadingUpdate.get()) return@runOnUiThread
                        if (percent >= 0) {
                            updateBanner.text = getString(R.string.update_banner_downloading, percent)
                            updateStatusView.text = getString(R.string.update_status_downloading, latest, percent)
                        } else {
                            updateBanner.text = getString(R.string.update_banner_downloading_indeterminate)
                            updateStatusView.text = getString(R.string.update_status_downloading_indeterminate, latest)
                        }
                    }
                }
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isDownloadingUpdate.set(false)
                applyCachedUpdateBanner()

                result.onSuccess { apkFile ->
                    updateStatusView.text = getString(R.string.update_status_ready, latest)
                    installOrRequestPermission(apkFile)
                }.onFailure { err ->
                    val msg = err.message?.takeIf { it.isNotBlank() } ?: "error"
                    updateStatusView.text = getString(R.string.update_download_failed, msg)
                    Toast.makeText(this, getString(R.string.toast_download_failed, msg), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun installOrRequestPermission(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingInstallApkFile = apkFile
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_install_permission_title)
                .setMessage(R.string.dialog_install_permission_message)
                .setPositiveButton(R.string.dialog_install_permission_settings) { _, _ ->
                    runCatching {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName"),
                        )
                        installPermissionLauncher.launch(intent)
                    }.onFailure {
                        pendingInstallApkFile = null
                        Toast.makeText(this, getString(R.string.toast_install_error), Toast.LENGTH_SHORT).show()
                        cachedUpdateUrl?.takeIf { url -> url.isNotBlank() }?.let { openUrl(it) }
                    }
                }
                .setNegativeButton(android.R.string.cancel) { _, _ ->
                    pendingInstallApkFile = null
                }
                .show()
            return
        }
        launchApkInstaller(apkFile)
    }

    private fun launchApkInstaller(apkFile: File) {
        runCatching {
            val intent = ApkUpdateManager.buildInstallIntent(this, apkFile)
            startActivity(intent)
        }.onFailure {
            Toast.makeText(this, getString(R.string.toast_install_error), Toast.LENGTH_SHORT).show()
            updateStatusView.text = getString(R.string.update_install_failed)
            cachedUpdateUrl?.takeIf { url -> url.isNotBlank() }?.let { openUrl(it) }
        }
    }

    private fun applyCachedUpdateBanner() {
        val latest = cachedUpdateLatest
        if (!latest.isNullOrBlank() && !cachedUpdateUrl.isNullOrBlank()) {
            if (!isDownloadingUpdate.get()) {
                updateBanner.text = getString(R.string.update_banner_available, latest)
            }
            updateBanner.visibility = View.VISIBLE
        } else {
            updateBanner.visibility = View.GONE
        }
    }

    private fun showLanguagePicker() {
        val codes = arrayOf("auto", "en", "ru")
        val labels = arrayOf(
            getString(R.string.lang_auto),
            getString(R.string.lang_en),
            getString(R.string.lang_ru),
        )
        val current = prefs.getString(ProxyService.KEY_LANGUAGE, "auto").orEmpty()
        val checkedIdx = codes.indexOf(current).coerceAtLeast(0)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_language_title)
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                val chosen = codes[which]
                prefs.edit().putString(ProxyService.KEY_LANGUAGE, chosen).apply()
                val locales = if (chosen == "auto") {
                    LocaleListCompat.getEmptyLocaleList()
                } else {
                    LocaleListCompat.forLanguageTags(chosen)
                }
                saveDraftSettings()
                AppCompatDelegate.setApplicationLocales(locales)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showThemePicker() {
        val modes = arrayOf("auto", "dark", "light")
        val labels = arrayOf(
            getString(R.string.theme_auto),
            getString(R.string.theme_dark),
            getString(R.string.theme_light),
        )
        val current = prefs.getString(ProxyService.KEY_THEME, "auto").orEmpty()
        val checkedIdx = modes.indexOf(current).coerceAtLeast(0)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_theme_title)
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                val chosen = modes[which]
                prefs.edit().putString(ProxyService.KEY_THEME, chosen).apply()
                saveDraftSettings()
                TgWsApp.applyThemeMode(chosen)
                refreshPickerButtons()
                updateSummaries()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshPickerButtons() {
        val langCode = prefs.getString(ProxyService.KEY_LANGUAGE, "auto").orEmpty()
        val langLabel = when (langCode) {
            "en" -> getString(R.string.lang_en)
            "ru" -> getString(R.string.lang_ru)
            else -> getString(R.string.lang_auto)
        }
        languageButton.text = "${getString(R.string.label_language)}: $langLabel"

        val themeMode = prefs.getString(ProxyService.KEY_THEME, "auto").orEmpty()
        val themeLabel = when (themeMode) {
            "dark" -> getString(R.string.theme_dark)
            "light" -> getString(R.string.theme_light)
            else -> getString(R.string.theme_auto)
        }
        themeButton.text = "${getString(R.string.label_theme)}: $themeLabel"
    }

    private fun openUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(this, getString(R.string.toast_browser_error), Toast.LENGTH_SHORT).show()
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
        stopPulse()
        saveDraftSettings()
        super.onPause()
    }

    /**
     * Persist unstarted form edits so Activity recreation (locale/theme change, backgrounding)
     * does not discard valid user input. Invalid numeric/formatted fields are skipped to preserve
     * previously saved valid values.
     */
    private fun saveDraftSettings() {
        if (!hasInitialState || lastRunningState) return
        val editor = prefs.edit()

        (ProxySettingsValidator.validateHost(hostInput.text.toString()) as? ProxySettingsValidator.ValidationResult.Ok)
            ?.let { editor.putString(ProxyService.KEY_HOST, it.value) }
        (ProxySettingsValidator.validatePort(portInput.text.toString()) as? ProxySettingsValidator.ValidationResult.Ok)
            ?.let { editor.putInt(ProxyService.KEY_PORT, it.value) }
        (ProxySettingsValidator.validateSecret(secretInput.text.toString()) as? ProxySettingsValidator.ValidationResult.Ok)
            ?.let { editor.putString(ProxyService.KEY_SECRET, it.value) }
        (ProxySettingsValidator.validateDcIps(dcInput.text.toString()) as? ProxySettingsValidator.ValidationResult.Ok)
            ?.let { editor.putString(ProxyService.KEY_DC_IPS, it.value) }
        (ProxySettingsValidator.validateBufKb(bufKbInput.text.toString()) as? ProxySettingsValidator.ValidationResult.Ok)
            ?.let { editor.putInt(ProxyService.KEY_BUF_KB, it.value) }
        (ProxySettingsValidator.validatePoolSize(poolSizeInput.text.toString()) as? ProxySettingsValidator.ValidationResult.Ok)
            ?.let { editor.putInt(ProxyService.KEY_POOL_SIZE, it.value) }
        (ProxySettingsValidator.validateLogMaxMb(logMaxMbInput.text.toString()) as? ProxySettingsValidator.ValidationResult.Ok)
            ?.let { editor.putFloat(ProxyService.KEY_LOG_MAX_MB, it.value) }

        editor
            .putString(ProxyService.KEY_FAKE_TLS, fakeTlsInput.text.toString().trim())
            .putBoolean(ProxyService.KEY_CF_PROXY, cfProxySwitch.isChecked)
            .putBoolean(ProxyService.KEY_CF_H2_MEDIA, cfH2MediaSwitch.isChecked)
            .putBoolean(ProxyService.KEY_CF_USER_DOMAIN_ENABLED, cfUserDomainCheck.isChecked)
            .putString(ProxyService.KEY_CF_USER_DOMAINS, cfUserDomainsInput.text.toString().trim())
            .putBoolean(ProxyService.KEY_CF_WORKER_ENABLED, cfWorkerSwitch.isChecked)
            .putString(ProxyService.KEY_CF_WORKER, cfWorkerInput.text.toString().trim())
            .putBoolean(ProxyService.KEY_DISABLE_SECURE, disableSecureSwitch.isChecked)
            .putBoolean(ProxyService.KEY_VERBOSE, verboseSwitch.isChecked)
            .putBoolean(ProxyService.KEY_CHECK_UPDATES, checkUpdatesSwitch.isChecked)
            .apply()
    }

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        networkExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun buildProxyLink(onReady: (String) -> Unit) {
        val host = if (lastRunningState) {
            prefs.getString(ProxyService.KEY_HOST, "127.0.0.1").orEmpty().ifBlank { "127.0.0.1" }
        } else {
            when (val r = ProxySettingsValidator.validateHost(hostInput.text.toString())) {
                is ProxySettingsValidator.ValidationResult.Ok -> r.value
                is ProxySettingsValidator.ValidationResult.Err -> "127.0.0.1"
            }
        }
        val port = if (lastRunningState) {
            prefs.getInt(ProxyService.KEY_PORT, 1443)
        } else {
            portInput.text.toString().trim().toIntOrNull() ?: 1443
        }
        val secret = if (lastRunningState) {
            prefs.getString(ProxyService.KEY_SECRET, "").orEmpty()
                .ifEmpty { secretInput.text.toString().trim() }
        } else {
            secretInput.text.toString().trim()
                .ifEmpty { prefs.getString(ProxyService.KEY_SECRET, "").orEmpty() }
        }
        val fakeTls = if (lastRunningState) {
            prefs.getString(ProxyService.KEY_FAKE_TLS, "").orEmpty()
        } else {
            fakeTlsInput.text.toString().trim()
        }

        if (!secret.matches(Regex("^[0-9a-fA-F]{32}$"))) {
            Toast.makeText(this, getString(R.string.toast_secret_missing), Toast.LENGTH_SHORT).show()
            return
        }

        bgExecutor.execute {
            val link = runCatching {
                ProxyService.ensurePython(applicationContext)
                Python.getInstance().getModule("android_runner").callAttr(
                    "build_tg_link",
                    host,
                    port,
                    secret,
                    fakeTls,
                ).toString()
            }.onFailure {
                Log.w("TgWsProxy", "Failed to build proxy link", it)
            }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!link.isNullOrBlank()) {
                    onReady(link)
                } else {
                    Toast.makeText(this, getString(R.string.toast_link_error), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun refreshStateAsync() {
        if (!refreshInFlight.compareAndSet(false, true)) return
        bgExecutor.execute {
            try {
                val snapshot = runCatching {
                    ProxyService.ensurePython(applicationContext)
                    val runner = Python.getInstance().getModule("android_runner")
                    val running = runner.callAttr("is_running").toBoolean()
                    val status = runner.callAttr("get_status").toString()
                    val logs = if (logsEnabled) runner.callAttr("get_logs").toString() else ""
                    Triple(running, status, logs)
                }.onFailure {
                    Log.w("TgWsProxy", "refreshStateAsync failed", it)
                }.getOrNull() ?: return@execute

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val (running, status, logs) = snapshot
                    lastRunningState = running
                    applyUiState(running, status, logs)
                }
            } finally {
                refreshInFlight.set(false)
            }
        }
    }

    private fun applyUiState(running: Boolean, status: String, logs: String) {
        hasInitialState = true
        val savedError = prefs.getString(ProxyService.KEY_LAST_ERROR, null)
        val host = prefs.getString(ProxyService.KEY_HOST, "127.0.0.1").orEmpty().ifBlank { "127.0.0.1" }
        val port = prefs.getInt(ProxyService.KEY_PORT, 1443)

        if (!savedError.isNullOrBlank() && !running) {
            errorBanner.text = savedError
            errorBanner.visibility = View.VISIBLE
        } else {
            errorBanner.visibility = View.GONE
        }

        updateDependentControls()

        if (running) {
            statusTitle.text = getString(R.string.status_running_on, host, port)
            statusView.text = status
            statusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.dot_running))
            startPulse()
            toggleButton.text = getString(R.string.btn_stop_proxy)
            toggleButton.setTextColor(ContextCompat.getColor(this, R.color.btn_stop_text))
            toggleButton.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.btn_stop_bg))
        } else {
            statusTitle.text = getString(R.string.status_stopped)
            statusView.text = "$host:$port"
            statusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.dot_stopped))
            stopPulse()
            toggleButton.text = getString(R.string.btn_start_proxy)
            toggleButton.setTextColor(ContextCompat.getColor(this, R.color.btn_start_text))
            toggleButton.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_teal))
        }

        if (logsEnabled) {
            logsView.text = logs.ifEmpty { getString(R.string.logs_waiting) }
        }

        if (running && secretInput.text.isNullOrBlank()) {
            val savedSecret = prefs.getString(ProxyService.KEY_SECRET, "")
            if (!savedSecret.isNullOrBlank()) {
                secretInput.setText(savedSecret)
            }
        }
    }

    private fun updateDependentControls() {
        val idle = !lastRunningState
        hostInput.isEnabled = idle
        portInput.isEnabled = idle
        secretInput.isEnabled = idle
        regenerateSecretButton.isEnabled = idle
        dcInput.isEnabled = idle
        fakeTlsInput.isEnabled = idle

        cfProxySwitch.isEnabled = idle
        cfH2MediaSwitch.isEnabled = idle && cfProxySwitch.isChecked && !disableSecureSwitch.isChecked
        cfUserDomainCheck.isEnabled = idle
        cfUserDomainsInput.isEnabled = idle && cfUserDomainCheck.isChecked
        testCfProxyButton.isEnabled = idle && !isTestingCfProxy && cfProxySwitch.isChecked
        testCfProxyButton.text = getString(if (isTestingCfProxy) R.string.btn_testing else R.string.btn_test)

        cfWorkerSwitch.isEnabled = idle
        cfWorkerInput.isEnabled = idle
        testCfWorkerButton.isEnabled = idle && !isTestingCfWorker &&
            cfWorkerSwitch.isChecked && cfWorkerInput.text.toString().isNotBlank()
        testCfWorkerButton.text = getString(if (isTestingCfWorker) R.string.btn_testing else R.string.btn_test)

        disableSecureSwitch.isEnabled = idle
        bufKbInput.isEnabled = idle
        poolSizeInput.isEnabled = idle
        logMaxMbInput.isEnabled = idle
    }

    private fun updateSummaries() {
        cfProxySummary.text = if (cfProxySwitch.isChecked) {
            val suffix = buildString {
                if (cfH2MediaSwitch.isChecked && !disableSecureSwitch.isChecked) {
                    append(getString(R.string.summary_cf_proxy_h2))
                }
                if (cfUserDomainCheck.isChecked) {
                    append(getString(R.string.summary_cf_proxy_custom))
                }
            }
            getString(R.string.summary_cf_proxy_on, suffix)
        } else {
            getString(R.string.summary_off)
        }

        val workerCount = cfWorkerInput.text.toString()
            .replace(',', ' ')
            .split(Regex("\\s+"))
            .count { it.isNotBlank() }
        cfWorkerSummary.text = if (cfWorkerSwitch.isChecked) {
            getString(R.string.summary_cf_worker_count, workerCount)
        } else {
            getString(R.string.summary_off)
        }

        val buf = bufKbInput.text.toString().trim().toIntOrNull() ?: 256
        val pool = poolSizeInput.text.toString().trim().toIntOrNull() ?: 4
        perfSummary.text = getString(R.string.summary_perf, buf, pool)

        val themeMode = prefs.getString(ProxyService.KEY_THEME, "auto").orEmpty()
        val themeLabel = when (themeMode) {
            "dark" -> getString(R.string.theme_dark)
            "light" -> getString(R.string.theme_light)
            else -> getString(R.string.theme_auto)
        }
        uiUpdatesSummary.text = "v$appVersion · $themeLabel"
    }

    private fun applyLogsToggleUi() {
        toggleLogsButton.text = getString(if (logsEnabled) R.string.logs_on else R.string.logs_off)
        val colorRes = if (logsEnabled) R.color.accent_teal_text else R.color.text_muted
        toggleLogsButton.setTextColor(ContextCompat.getColor(this, colorRes))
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

    companion object {
        private val hasRunStartupUpdateCheck = AtomicBoolean(false)
        @Volatile private var cachedUpdateLatest: String? = null
        @Volatile private var cachedUpdateUrl: String? = null
        @Volatile private var cachedUpdateApkUrl: String? = null
        @Volatile private var cachedUpdateApkName: String? = null
        @Volatile private var cachedUpdateApkSize: Long = 0L
    }
}
