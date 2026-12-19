package com.smart.proxy

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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

    private lateinit var tabViews: List<View>
    private lateinit var navContainers: List<FrameLayout>
    private lateinit var navIcons: List<ImageView>

    private lateinit var etDirectDomain: EditText
    private lateinit var etNlRule: EditText
    private lateinit var tvActiveRulesSummary: TextView
    private lateinit var tvDirectList: TextView
    private lateinit var tvProxyList: TextView

    private lateinit var tvAnomalyStatus: TextView
    private lateinit var switchKillSwitch: MaterialSwitch
    private lateinit var switchDirectSocket: MaterialSwitch
    private lateinit var switchAuth: MaterialSwitch
    private lateinit var etUsername: EditText
    private lateinit var etPassword: EditText
    private lateinit var tvDoctorOutput: TextView

    private lateinit var etPort: EditText
    private lateinit var etAnomalyThreshold: EditText
    private lateinit var etGeminiKey: EditText

    private val bgExecutor = Executors.newCachedThreadPool()
    private val handler = Handler(Looper.getMainLooper())
    private var lastTileOnlineState: Boolean? = null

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
        tvDirectList = findViewById(R.id.tvDirectList)
        tvProxyList = findViewById(R.id.tvProxyList)

        tvAnomalyStatus = findViewById(R.id.tvAnomalyStatus)
        switchKillSwitch = findViewById(R.id.switchKillSwitch)
        switchDirectSocket = findViewById(R.id.switchDirectSocket)
        switchAuth = findViewById(R.id.switchAuth)
        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        tvDoctorOutput = findViewById(R.id.tvDoctorOutput)

        etPort = findViewById(R.id.etPort)
        etAnomalyThreshold = findViewById(R.id.etAnomalyThreshold)
        etGeminiKey = findViewById(R.id.etGeminiKey)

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
            val port = ProxyConfig.getPort(this)
            if (ip != null) {
                copyToClipboard("SmartProxy", "$ip:$port")
                Toast.makeText(this, getString(R.string.copied_msg, "$ip:$port"), Toast.LENGTH_SHORT).show()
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

        findViewById<Button>(R.id.btnAddDirect).setOnClickListener {
            val raw = etDirectDomain.text.toString().trim()
            val added = SmartAiEngine.addDirectEntry(this, raw)
            if (added != null) {
                etDirectDomain.setText("")
                refreshRuleLists()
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
                    refreshRuleLists()
                }
            }
        }

        findViewById<Button>(R.id.btnResetLearning).setOnClickListener {
            SmartAiEngine.clearLearning(this)
            etNlRule.setText("")
            tvActiveRulesSummary.text = ""
            refreshRuleLists()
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

        val saveAction = View.OnClickListener { saveAllSettings() }
        findViewById<Button>(R.id.btnSaveSettings).setOnClickListener(saveAction)
        switchKillSwitch.setOnCheckedChangeListener { _, _ -> saveAllSettings(silent = true) }
        switchDirectSocket.setOnCheckedChangeListener { _, _ -> saveAllSettings(silent = true) }
        switchAuth.setOnCheckedChangeListener { _, _ -> saveAllSettings(silent = true) }
    }

    private fun setupNavigation() {
        navContainers.forEachIndexed { index, container ->
            container.setOnClickListener { selectTab(index) }
        }
    }

    private fun selectTab(index: Int) {
        tabViews.forEachIndexed { i, v ->
            v.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        navContainers.forEachIndexed { i, container ->
            if (i == index) {
                container.setBackgroundResource(R.drawable.bg_nav_active_pill)
                navIcons[i].setColorFilter(Color.BLACK)
            } else {
                container.background = null
                navIcons[i].setColorFilter(Color.parseColor("#7E7E85"))
            }
        }
        if (index == 1) refreshRuleLists()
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
        switchKillSwitch.isChecked = ProxyConfig.isKillSwitchEnabled(this)
        switchDirectSocket.isChecked = ProxyConfig.isDirectSocketBypassEnabled(this)
        switchAuth.isChecked = ProxyConfig.isAuthEnabled(this)
        etUsername.setText(ProxyConfig.getUsername(this))
        etPassword.setText(ProxyConfig.getPassword(this))
        etPort.setText(ProxyConfig.getPort(this).toString())
        etAnomalyThreshold.setText(ProxyConfig.getAnomalyThresholdKb(this).toString())
        etGeminiKey.setText(ProxyConfig.getGeminiApiKey(this))
        etNlRule.setText(ProxyConfig.getLastNlRule(this))
        refreshRuleLists()
    }

    private fun refreshRuleLists() {
        val direct = ProxyConfig.getDirectDomains(this).sorted()
        val proxy = ProxyConfig.getProxyDomains(this).sorted()
        tvDirectList.text = if (direct.isEmpty()) "---" else direct.joinToString("  •  ")
        tvProxyList.text = if (proxy.isEmpty()) "---" else proxy.joinToString("  •  ")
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
        val port = ProxyConfig.getPort(this)

        dotMatrixView.setConnected(running)
        renderStatusTiles(running)

        if (running) {
            btnConnectPill.setBackgroundResource(R.drawable.bg_connect_pill_active)
            tvConnectLabel.text = getString(R.string.btn_disconnect)
            val geo = GeoIpDetector.lastDetected
            if (geo != null) {
                tvCountryFlag.text = geo.flag
                tvLocationTitle.text = if (geo.city.isNotEmpty()) "${geo.country} • ${geo.city}" else geo.country
                tvLocationSub.text = "Exit: ${geo.ip}  •  Proxy: ${localIp ?: "---"}:$port"
            } else {
                tvCountryFlag.text = if (vpnActive) "🛡️" else "🌐"
                tvLocationTitle.text = getString(R.string.location_detecting)
                tvLocationSub.text = "Proxy: ${localIp ?: "---"}:$port"
            }
        } else {
            btnConnectPill.setBackgroundResource(R.drawable.bg_connect_pill)
            tvConnectLabel.text = getString(R.string.btn_connect)
            tvCountryFlag.text = "🌐"
            tvLocationTitle.text = getString(R.string.location_offline_title)
            tvLocationSub.text = if (localIp != null) {
                "Proxy: $localIp:$port  •  VPN: ${if (vpnActive) "ON" else "OFF"}"
            } else {
                getString(R.string.hotspot_missing)
            }
        }

        tvDownSpeed.text = "${ProxyConfig.formatBytes(ProxyService.downloadSpeedBps)}/s"
        tvUpSpeed.text = "${ProxyConfig.formatBytes(ProxyService.uploadSpeedBps)}/s"
        tvDownSession.text = getString(R.string.this_session, ProxyConfig.formatBytes(ProxyService.downloadBytes.get()))
        tvUpSession.text = getString(R.string.this_session, ProxyConfig.formatBytes(ProxyService.uploadBytes.get()))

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
