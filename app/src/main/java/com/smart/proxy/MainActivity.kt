package com.smart.proxy

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var dotMatrixView: DotMatrixView
    private lateinit var layoutStatusTiles: LinearLayout
    private lateinit var tvCountryFlag: TextView
    private lateinit var tvLocationTitle: TextView
    private lateinit var tvLocationSub: TextView
    private lateinit var btnConnectPill: LinearLayout
    private lateinit var tvConnectLabel: TextView
    private lateinit var tvDownSpeed: TextView
    private lateinit var tvDownSession: TextView
    private lateinit var tvUpSpeed: TextView
    private lateinit var tvUpSession: TextView
    private lateinit var btnQuickLang: TextView
    private lateinit var tvDevicesHeader: TextView
    private lateinit var layoutDevicesList: LinearLayout
    private lateinit var tvNoDevices: TextView

    private lateinit var tabViews: List<View>
    private lateinit var navContainers: List<FrameLayout>
    private lateinit var navIcons: List<ImageView>

    private lateinit var etDirectDomain: EditText
    private lateinit var etNlRule: EditText
    private lateinit var tvActiveRulesSummary: TextView
    private lateinit var chipGroupDirect: ChipGroup
    private lateinit var chipGroupProxy: ChipGroup
    private lateinit var layoutLiveLog: LinearLayout
    private lateinit var tvLiveLogEmpty: TextView

    private lateinit var tvAnomalyStatus: TextView
    private lateinit var switchKillSwitch: MaterialSwitch
    private lateinit var switchDirectSocket: MaterialSwitch
    private lateinit var switchAuth: MaterialSwitch
    private lateinit var etUsername: EditText
    private lateinit var etPassword: EditText
    private lateinit var tvDoctorOutput: TextView

    private lateinit var switchAutoBoot: MaterialSwitch
    private lateinit var etPort: EditText
    private lateinit var etSpeedLimit: EditText
    private lateinit var etAnomalyThreshold: EditText
    private lateinit var etGeminiKey: EditText
    private lateinit var tvAiTestResult: TextView

    private val bgExecutor = Executors.newCachedThreadPool()
    private val handler = Handler(Looper.getMainLooper())
    private var lastTileOnlineState: Boolean? = null
    private var currentTab = 0

    private val uiTicker = object : Runnable {
        override fun run() {
            updateUi()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        dotMatrixView = findViewById(R.id.dotMatrixView)
        layoutStatusTiles = findViewById(R.id.layoutStatusTiles)
        tvCountryFlag = findViewById(R.id.tvCountryFlag)
        tvLocationTitle = findViewById(R.id.tvLocationTitle)
        tvLocationSub = findViewById(R.id.tvLocationSub)
        btnConnectPill = findViewById(R.id.btnConnectPill)
        tvConnectLabel = findViewById(R.id.tvConnectLabel)
        tvDownSpeed = findViewById(R.id.tvDownSpeed)
        tvDownSession = findViewById(R.id.tvDownSession)
        tvUpSpeed = findViewById(R.id.tvUpSpeed)
        tvUpSession = findViewById(R.id.tvUpSession)
        btnQuickLang = findViewById(R.id.btnQuickLang)
        tvDevicesHeader = findViewById(R.id.tvDevicesHeader)
        layoutDevicesList = findViewById(R.id.layoutDevicesList)
        tvNoDevices = findViewById(R.id.tvNoDevices)

        tabViews = listOf(
            findViewById(R.id.tabHome),
            findViewById(R.id.tabRules),
            findViewById(R.id.tabSecurity),
            findViewById(R.id.tabSettings)
        )
        navContainers = listOf(
            findViewById(R.id.navHome),
            findViewById(R.id.navRules),
            findViewById(R.id.navSecurity),
            findViewById(R.id.navSettings)
        )
        navIcons = listOf(
            findViewById(R.id.ivNavHome),
            findViewById(R.id.ivNavRules),
            findViewById(R.id.ivNavSecurity),
            findViewById(R.id.ivNavSettings)
        )

        etDirectDomain = findViewById(R.id.etDirectDomain)
        etNlRule = findViewById(R.id.etNlRule)
        tvActiveRulesSummary = findViewById(R.id.tvActiveRulesSummary)
        chipGroupDirect = findViewById(R.id.chipGroupDirect)
        chipGroupProxy = findViewById(R.id.chipGroupProxy)
        layoutLiveLog = findViewById(R.id.layoutLiveLog)
        tvLiveLogEmpty = findViewById(R.id.tvLiveLogEmpty)

        tvAnomalyStatus = findViewById(R.id.tvAnomalyStatus)
        switchKillSwitch = findViewById(R.id.switchKillSwitch)
        switchDirectSocket = findViewById(R.id.switchDirectSocket)
        switchAuth = findViewById(R.id.switchAuth)
        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        tvDoctorOutput = findViewById(R.id.tvDoctorOutput)

        switchAutoBoot = findViewById(R.id.switchAutoBoot)
        etPort = findViewById(R.id.etPort)
        etSpeedLimit = findViewById(R.id.etSpeedLimit)
        etAnomalyThreshold = findViewById(R.id.etAnomalyThreshold)
        etGeminiKey = findViewById(R.id.etGeminiKey)
        tvAiTestResult = findViewById(R.id.tvAiTestResult)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }

        setupNavigation()
        loadSettings()
        updateQuickLangBadge()
        selectTab(0)

        findViewById<View>(R.id.btnInfo).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.info_dialog_title))
                .setMessage(getString(R.string.info_dialog_body))
                .setPositiveButton("OK", null)
                .show()
        }

        btnQuickLang.setOnClickListener {
            val isFa = Locale.getDefault().language == "fa"
            setAppLanguage(if (isFa) "en" else "fa")
        }

        findViewById<Button>(R.id.btnLangEn).setOnClickListener { setAppLanguage("en") }
        findViewById<Button>(R.id.btnLangFa).setOnClickListener { setAppLanguage("fa") }

        findViewById<View>(R.id.rowLocation).setOnClickListener {
            tvLocationTitle.text = getString(R.string.location_detecting)
            refreshGeoLocation()
        }

        btnConnectPill.setOnClickListener {
            val serviceIntent = Intent(this, ProxyService::class.java)
            if (ProxyService.isRunning) {
                stopService(serviceIntent)
            } else {
                ContextCompat.startForegroundService(this, serviceIntent)
                refreshGeoLocation()
            }
            btnConnectPill.postDelayed({ updateUi() }, 300)
        }

        findViewById<View>(R.id.btnCopyProxy).setOnClickListener {
            val ip = ProxyConfig.getLocalHotspotIp()
            val httpPort = ProxyConfig.getPort(this)
            val socksPort = ProxyConfig.getSocksPort(this)
            if (ip != null) {
                val text = "HTTP: $ip:$httpPort | SOCKS5: $ip:$socksPort"
                copyToClipboard("SmartProxy", "$ip:$httpPort")
                Toast.makeText(this, text, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, getString(R.string.hotspot_missing), Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnCopyPac).setOnClickListener {
            val ip = ProxyConfig.getLocalHotspotIp()
            val port = ProxyConfig.getPort(this)
            if (ip != null) {
                val pacUrl = "http://$ip:$port/proxy.pac"
                copyToClipboard("SmartProxyPAC", pacUrl)
                Toast.makeText(this, getString(R.string.copied_msg, pacUrl), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, getString(R.string.hotspot_missing), Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnCopySetup).setOnClickListener {
            val ip = ProxyConfig.getLocalHotspotIp()
            val port = ProxyConfig.getPort(this)
            if (ip != null) {
                val setupUrl = "http://$ip:$port/setup"
                copyToClipboard("SmartProxySetup", setupUrl)
                Toast.makeText(this, getString(R.string.copied_msg, setupUrl), Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, getString(R.string.hotspot_missing), Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnAddDirect).setOnClickListener {
            val raw = etDirectDomain.text.toString().trim()
            val added = SmartAiEngine.addDirectEntry(this, raw)
            if (added != null) {
                etDirectDomain.setText("")
                refreshRuleChips()
                Toast.makeText(this, "Direct: $added", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnApplyNlRule).setOnClickListener {
            val ruleText = etNlRule.text.toString().trim()
            if (ruleText.isEmpty()) return@setOnClickListener
            it.isEnabled = false
            bgExecutor.execute {
                val result = SmartAiEngine.parseAndApplyNaturalLanguageRule(this, ruleText)
                runOnUiThread {
                    it.isEnabled = true
                    tvActiveRulesSummary.text = result.summary
                    refreshRuleChips()
                }
            }
        }

        findViewById<Button>(R.id.btnResetLearning).setOnClickListener {
            SmartAiEngine.clearLearning(this)
            etNlRule.setText("")
            tvActiveRulesSummary.text = ""
            refreshRuleChips()
        }

        findViewById<Button>(R.id.btnRunDoctor).setOnClickListener { btn ->
            btn.isEnabled = false
            bgExecutor.execute {
                val report = SmartAiEngine.runNetworkDoctor(this)
                runOnUiThread {
                    btn.isEnabled = true
                    tvDoctorOutput.text = report
                }
            }
        }

        findViewById<Button>(R.id.btnTestAi).setOnClickListener { btn ->
            val key = etGeminiKey.text.toString().trim()
            if (key.isEmpty()) {
                tvAiTestResult.visibility = View.VISIBLE
                tvAiTestResult.setTextColor(Color.parseColor("#FFB300"))
                tvAiTestResult.text = getString(R.string.ai_test_empty)
                return@setOnClickListener
            }
            btn.isEnabled = false
            tvAiTestResult.visibility = View.VISIBLE
            tvAiTestResult.setTextColor(Color.parseColor("#CCCCCC"))
            tvAiTestResult.text = getString(R.string.ai_testing)

            bgExecutor.execute {
                val res = SmartAiEngine.testGeminiConnection(this, key)
                if (res.success) saveAllSettings(silent = true)
                runOnUiThread {
                    btn.isEnabled = true
                    tvAiTestResult.setTextColor(if (res.success) Color.parseColor("#C6FF00") else Color.parseColor("#FF5252"))
                    tvAiTestResult.text = res.message
                }
            }
        }

        findViewById<Button>(R.id.btnSaveSettings).setOnClickListener { saveAllSettings() }
        switchKillSwitch.setOnCheckedChangeListener { _, _ -> saveAllSettings(silent = true) }
        switchDirectSocket.setOnCheckedChangeListener { _, _ -> saveAllSettings(silent = true) }
        switchAuth.setOnCheckedChangeListener { _, _ -> saveAllSettings(silent = true) }
        switchAutoBoot.setOnCheckedChangeListener { _, _ -> saveAllSettings(silent = true) }
    }

    private fun setupNavigation() {
        navContainers.forEachIndexed { index, container ->
            container.setOnClickListener { selectTab(index) }
        }
    }

    private fun selectTab(index: Int) {
        currentTab = index
        tabViews.forEachIndexed { i, v -> v.visibility = if (i == index) View.VISIBLE else View.GONE }
        navContainers.forEachIndexed { i, container ->
            if (i == index) {
                container.setBackgroundResource(R.drawable.bg_nav_active_pill)
                navIcons[i].setColorFilter(Color.BLACK)
            } else {
                container.background = null
                navIcons[i].setColorFilter(Color.parseColor("#7E7E85"))
            }
        }
        if (index == 1) {
            refreshRuleChips()
            renderLiveLogs()
        }
    }

    private fun setAppLanguage(langTag: String) {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(langTag))
    }

    private fun updateQuickLangBadge() {
        val isFa = Locale.getDefault().language == "fa"
        btnQuickLang.text = if (isFa) "EN" else "FA"
    }

    private fun saveAllSettings(silent: Boolean = false) {
        ProxyConfig.save(
            context = this,
            port = etPort.text.toString().toIntOrNull() ?: 8080,
            speedLimitKb = etSpeedLimit.text.toString().toIntOrNull() ?: 0,
            autoBoot = switchAutoBoot.isChecked,
            killSwitch = switchKillSwitch.isChecked,
            directSocketBypass = switchDirectSocket.isChecked,
            authEnabled = switchAuth.isChecked,
            username = etUsername.text.toString().trim(),
            password = etPassword.text.toString(),
            anomalyThresholdKb = etAnomalyThreshold.text.toString().toIntOrNull() ?: 2048,
            geminiApiKey = etGeminiKey.text.toString()
        )
        if (!silent) {
            Toast.makeText(this, getString(R.string.settings_saved), Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadSettings() {
        switchAutoBoot.isChecked = ProxyConfig.isAutoStartOnBoot(this)
        switchKillSwitch.isChecked = ProxyConfig.isKillSwitchEnabled(this)
        switchDirectSocket.isChecked = ProxyConfig.isDirectSocketBypassEnabled(this)
        switchAuth.isChecked = ProxyConfig.isAuthEnabled(this)
        etUsername.setText(ProxyConfig.getUsername(this))
        etPassword.setText(ProxyConfig.getPassword(this))
        etPort.setText(ProxyConfig.getPort(this).toString())
        etSpeedLimit.setText(ProxyConfig.getSpeedLimitKb(this).toString())
        etAnomalyThreshold.setText(ProxyConfig.getAnomalyThresholdKb(this).toString())
        etGeminiKey.setText(ProxyConfig.getGeminiApiKey(this))
        etNlRule.setText(ProxyConfig.getLastNlRule(this))
        refreshRuleChips()
    }

    private fun refreshRuleChips() {
        chipGroupDirect.removeAllViews()
        for (domain in ProxyConfig.getDirectDomains(this).sorted()) {
            val chip = Chip(this).apply {
                text = domain
                isCloseIconVisible = true
                setTextColor(Color.parseColor("#C6FF00"))
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#181818"))
                chipStrokeColor = ColorStateList.valueOf(Color.parseColor("#2E2E2E"))
                chipStrokeWidth = 2f
                closeIconTint = ColorStateList.valueOf(Color.parseColor("#8E8E93"))
                setOnCloseIconClickListener {
                    ProxyConfig.removeDirectDomain(this@MainActivity, domain)
                    refreshRuleChips()
                }
            }
            chipGroupDirect.addView(chip)
        }

        chipGroupProxy.removeAllViews()
        for (domain in ProxyConfig.getProxyDomains(this).sorted()) {
            val chip = Chip(this).apply {
                text = domain
                isCloseIconVisible = true
                setTextColor(Color.WHITE)
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#181818"))
                chipStrokeColor = ColorStateList.valueOf(Color.parseColor("#2E2E2E"))
                chipStrokeWidth = 2f
                closeIconTint = ColorStateList.valueOf(Color.parseColor("#8E8E93"))
                setOnCloseIconClickListener {
                    ProxyConfig.removeProxyDomain(this@MainActivity, domain)
                    refreshRuleChips()
                }
            }
            chipGroupProxy.addView(chip)
        }
    }

    private fun renderLiveLogs() {
        val entries = RequestLogTracker.getSnapshot(18)
        if (entries.isEmpty()) {
            tvLiveLogEmpty.visibility = View.VISIBLE
            layoutLiveLog.removeAllViews()
            return
        }
        tvLiveLogEmpty.visibility = View.GONE
        layoutLiveLog.removeAllViews()
        val density = resources.displayMetrics.density

        for (entry in entries) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (5 * density).toInt(), 0, (5 * density).toInt())
                setOnClickListener {
                    val added = SmartAiEngine.addDirectEntry(this@MainActivity, entry.host)
                    if (added != null) {
                        refreshRuleChips()
                        Toast.makeText(this@MainActivity, "Direct Bypass: $added", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            val badge = TextView(this).apply {
                text = entry.route.name
                textSize = 10f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(
                    when (entry.route) {
                        RequestLogTracker.RouteType.DIRECT -> Color.parseColor("#4CAF50")
                        RequestLogTracker.RouteType.PROXY -> Color.parseColor("#C6FF00")
                        RequestLogTracker.RouteType.BLOCKED -> Color.parseColor("#FF5252")
                    }
                )
                layoutParams = LinearLayout.LayoutParams((56 * density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            }

            val hostTv = TextView(this).apply {
                text = entry.host
                textSize = 12f
                setTextColor(Color.WHITE)
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val metaTv = TextView(this).apply {
                text = "${entry.protocol} • ${entry.timeText}"
                textSize = 10f
                setTextColor(Color.parseColor("#6E6E73"))
            }

            row.addView(badge)
            row.addView(hostTv)
            row.addView(metaTv)
            layoutLiveLog.addView(row)
        }
    }

    private fun refreshGeoLocation() {
        bgExecutor.execute {
            GeoIpDetector.detect()
            runOnUiThread { updateUi() }
        }
    }

    private fun renderStatusTiles(online: Boolean) {
        if (lastTileOnlineState == online) return
        lastTileOnlineState = online
        layoutStatusTiles.removeAllViews()
        val word = if (online) "ONLINE" else "OFFLINE"
        val density = resources.displayMetrics.density
        val tileW = (34 * density).toInt()
        val tileH = (40 * density).toInt()
        val margin = (3 * density).toInt()

        for (ch in word) {
            val tv = TextView(this).apply {
                text = ch.toString()
                gravity = Gravity.CENTER
                textSize = 16f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(if (online) Color.parseColor("#C6FF00") else Color.parseColor("#6E6E73"))
                setBackgroundResource(R.drawable.bg_status_tile)
                layoutParams = LinearLayout.LayoutParams(tileW, tileH).apply {
                    setMargins(margin, 0, margin, 0)
                }
            }
            layoutStatusTiles.addView(tv)
        }
    }

    private fun renderConnectedDevices() {
        val devices = ConnectedDevicesTracker.getDevicesSnapshot()
        tvDevicesHeader.text = getString(R.string.connected_devices_title, devices.size)

        if (devices.isEmpty()) {
            tvNoDevices.visibility = View.VISIBLE
            layoutDevicesList.removeAllViews()
            return
        }

        tvNoDevices.visibility = View.GONE
        layoutDevicesList.removeAllViews()
        val density = resources.displayMetrics.density

        for (dev in devices) {
            val blocked = ConnectedDevicesTracker.isBlocked(dev.ip)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (6 * density).toInt(), 0, (6 * density).toInt())
            }

            val iconTv = TextView(this).apply {
                text = if (blocked) "🚫" else dev.icon
                textSize = 18f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_circle_btn)
                layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt())
            }

            val titleParts = mutableListOf<String>()
            if (dev.hostname.isNotEmpty()) titleParts.add(dev.hostname)
            if (dev.modelOrOs.isNotEmpty()) titleParts.add(dev.modelOrOs)
            val titleText = if (titleParts.isNotEmpty()) titleParts.joinToString(" • ") else dev.deviceType

            val subParts = mutableListOf(dev.ip)
            if (dev.appOrBrowser.isNotEmpty()) subParts.add(dev.appOrBrowser)
            subParts.add(ProxyConfig.formatBytes(dev.totalBytes.get()))
            val subText = subParts.joinToString(" • ")

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (10 * density).toInt()
                    marginEnd = (6 * density).toInt()
                }
            }

            val tvName = TextView(this).apply {
                text = titleText
                setTextColor(if (blocked) Color.parseColor("#FF5252") else Color.WHITE)
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val tvDetails = TextView(this).apply {
                text = subText
                setTextColor(Color.parseColor("#8E8E93"))
                textSize = 11f
            }
            textCol.addView(tvName)
            textCol.addView(tvDetails)

            val blockBtn = TextView(this).apply {
                text = if (blocked) getString(R.string.btn_unblock) else getString(R.string.btn_block)
                textSize = 11f
                setTextColor(if (blocked) Color.parseColor("#C6FF00") else Color.parseColor("#FF5252"))
                setBackgroundResource(R.drawable.bg_status_tile)
                setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
                setOnClickListener {
                    ConnectedDevicesTracker.toggleBlock(dev.ip)
                    renderConnectedDevices()
                }
            }

            row.addView(iconTv)
            row.addView(textCol)
            row.addView(blockBtn)
            layoutDevicesList.addView(row)
        }
    }

    override fun onResume() {
        super.onResume()
        if (ProxyService.isRunning && GeoIpDetector.lastDetected == null) {
            refreshGeoLocation()
        }
        handler.post(uiTicker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(uiTicker)
    }

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun updateUi() {
        val running = ProxyService.isRunning
        val vpnActive = ProxyConfig.isVpnActive(this)
        val localIp = ProxyConfig.getLocalHotspotIp()
        val httpPort = ProxyConfig.getPort(this)
        val socksPort = ProxyConfig.getSocksPort(this)
        val geo = GeoIpDetector.lastDetected

        dotMatrixView.setState(running, geo?.countryCode)
        renderStatusTiles(running)

        if (running) {
            btnConnectPill.setBackgroundResource(R.drawable.bg_connect_pill_active)
            tvConnectLabel.text = getString(R.string.btn_disconnect)
            if (geo != null) {
                tvCountryFlag.text = geo.flag
                tvLocationTitle.text = if (geo.city.isNotEmpty()) "${geo.country} • ${geo.city}" else geo.country
                tvLocationSub.text = "Exit: ${geo.ip} • HTTP:$httpPort • SOCKS5:$socksPort"
            } else {
                tvCountryFlag.text = if (vpnActive) "🛡️" else "🌐"
                tvLocationTitle.text = getString(R.string.location_detecting)
                tvLocationSub.text = "HTTP: ${localIp ?: "---"}:$httpPort • SOCKS5: $socksPort"
            }
        } else {
            btnConnectPill.setBackgroundResource(R.drawable.bg_connect_pill)
            tvConnectLabel.text = getString(R.string.btn_connect)
            tvCountryFlag.text = "🌐"
            tvLocationTitle.text = getString(R.string.location_offline_title)
            tvLocationSub.text = if (localIp != null) {
                "HTTP: $localIp:$httpPort • SOCKS5: $socksPort • VPN: ${if (vpnActive) "ON" else "OFF"}"
            } else {
                getString(R.string.hotspot_missing)
            }
        }

        tvDownSpeed.text = "${ProxyConfig.formatBytes(ProxyService.downloadSpeedBps)}/s"
        tvUpSpeed.text = "${ProxyConfig.formatBytes(ProxyService.uploadSpeedBps)}/s"
        tvDownSession.text = getString(R.string.this_session, ProxyConfig.formatBytes(ProxyService.downloadBytes.get()))
        tvUpSession.text = getString(R.string.this_session, ProxyConfig.formatBytes(ProxyService.uploadBytes.get()))

        if (currentTab == 0) renderConnectedDevices()
        if (currentTab == 1) renderLiveLogs()

        val anomaly = SmartAiEngine.currentAnomaly
        tvAnomalyStatus.text = anomaly.message
        tvAnomalyStatus.setTextColor(
            when (anomaly.level) {
                2 -> Color.parseColor("#FF5252")
                1 -> Color.parseColor("#FFB300")
                else -> Color.parseColor("#C6FF00")
            }
        )
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}
