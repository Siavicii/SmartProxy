package com.smart.proxy

import android.Manifest
import android.app.UiModeManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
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
    private lateinit var rowLocation: View
    private lateinit var tvCountryFlag: TextView
    private lateinit var tvLocationTitle: TextView
    private lateinit var tvLocationSub: TextView
    private lateinit var btnConnectPill: LinearLayout
    private lateinit var tvConnectLabel: TextView
    private lateinit var btnCopyPac: TextView
    private lateinit var btnShowQr: LinearLayout
    private lateinit var ivShowQr: ImageView
    private lateinit var tvShowQr: TextView
    private lateinit var tvDownSpeed: TextView
    private lateinit var tvDownSession: TextView
    private lateinit var tvUpSpeed: TextView
    private lateinit var tvUpSession: TextView
    private lateinit var btnQuickLang: TextView
    private lateinit var tvDevicesHeader: TextView
    private lateinit var layoutDevicesList: LinearLayout
    private lateinit var tvNoDevices: TextView
    private var tvRefreshIcon: TextView? = null

    private lateinit var tabViews: List<View>
    private lateinit var navContainers: List<FrameLayout>
    private lateinit var navIcons: List<ImageView>
    private var navLabels: List<TextView?> = emptyList()

    private lateinit var etDirectDomain: EditText
    private lateinit var btnAddDirect: Button
    private lateinit var etNlRule: EditText
    private lateinit var btnAiClassifyDomains: Button
    private lateinit var tvActiveRulesSummary: TextView
    private lateinit var tvDirectBypassHeader: TextView
    private lateinit var chipGroupDirect: ChipGroup
    private lateinit var chipGroupProxy: ChipGroup
    private lateinit var layoutLiveLog: LinearLayout
    private lateinit var tvLiveLogEmpty: TextView

    private lateinit var tvAnomalyStatus: TextView
    private lateinit var switchKillSwitch: MaterialSwitch
    private lateinit var switchDirectSocket: MaterialSwitch
    private lateinit var switchSmartFailover: MaterialSwitch
    private lateinit var switchDataSaver: MaterialSwitch
    private lateinit var switchThreatGuard: MaterialSwitch
    private lateinit var switchAuth: MaterialSwitch
    private lateinit var etUsername: EditText
    private lateinit var etPassword: EditText
    private lateinit var btnRunDoctor: Button
    private lateinit var tvDoctorOutput: TextView

    private lateinit var btnStyleWave3d: TextView
    private lateinit var btnStyleClassic: TextView
    private lateinit var btnStyleStatic: TextView
    private lateinit var accentSwatches: List<Pair<TextView, String>>

    private lateinit var switchAutoBoot: MaterialSwitch
    private lateinit var etPort: EditText
    private lateinit var etSpeedLimit: EditText
    private lateinit var etAnomalyThreshold: EditText
    private lateinit var etGeminiKey: EditText
    private lateinit var btnTestAi: Button
    private lateinit var tvAiTestResult: TextView
    private lateinit var btnSaveSettings: Button
    private lateinit var btnCheckUpdate: Button
    private lateinit var tvUpstreamGuide: TextView
    private lateinit var switchUpstream: MaterialSwitch
    private lateinit var btnUpstreamSocks: TextView
    private lateinit var btnUpstreamHttp: TextView
    private lateinit var etUpstreamHost: EditText
    private lateinit var etUpstreamPort: EditText
    private lateinit var etUpstreamUser: EditText
    private lateinit var etUpstreamPass: EditText
    private lateinit var btnUpstreamArman: Button
    private lateinit var btnUpstreamTest: Button
    private lateinit var tvUpstreamStatus: TextView
    private var upstreamType: UpstreamProxy.Type = UpstreamProxy.Type.SOCKS5

    private val bgExecutor = Executors.newFixedThreadPool(3)
    private val handler = Handler(Looper.getMainLooper())
    private val decelInterpolator = DecelerateInterpolator(1.8f)
    private val overshootInterpolator = OvershootInterpolator(1.35f)

    private var accentColor: Int = Color.parseColor(ProxyConfig.ACCENT_LIME)
    private var lastTileOnlineState: Boolean? = null
    private var lastRenderedCountryCode: String = ""
    private var lastDevicesRenderKey: String = ""
    private var lastLogRevision: Long = -1L
    private var lastAiTestSuccess: Boolean? = null
    private var currentTab = 0
    private var isFirstTabSetup = true
    private var isSyncingUiFromConfig = false

    private val uiTicker = object : Runnable {
        override fun run() {
            if (!isFinishing && !isDestroyed) {
                updateUi()
                handler.postDelayed(this, 1000)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        dotMatrixView = findViewById(R.id.dotMatrixView)
        layoutStatusTiles = findViewById(R.id.layoutStatusTiles)
        rowLocation = findViewById(R.id.rowLocation)
        tvCountryFlag = findViewById(R.id.tvCountryFlag)
        tvLocationTitle = findViewById(R.id.tvLocationTitle)
        tvLocationSub = findViewById(R.id.tvLocationSub)
        tvLocationSub.setTextIsSelectable(true)
        tvLocationSub.setOnClickListener {
            val ip = ProxyConfig.getLocalHotspotIp()
            if (ip != null) {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("SmartProxy", "$ip:${ProxyConfig.getPort(this)}"))
                android.widget.Toast.makeText(this, "$ip:${ProxyConfig.getPort(this)}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        btnConnectPill = findViewById(R.id.btnConnectPill)
        tvConnectLabel = findViewById(R.id.tvConnectLabel)
        btnCopyPac = findViewById(R.id.btnCopyPac)
        btnShowQr = findViewById(R.id.btnShowQr)
        ivShowQr = findViewById(R.id.ivShowQr)
        tvShowQr = findViewById(R.id.tvShowQr)
        tvDownSpeed = findViewById(R.id.tvDownSpeed)
        tvDownSession = findViewById(R.id.tvDownSession)
        tvUpSpeed = findViewById(R.id.tvUpSpeed)
        tvUpSession = findViewById(R.id.tvUpSession)
        btnQuickLang = findViewById(R.id.btnQuickLang)
        tvDevicesHeader = findViewById(R.id.tvDevicesHeader)
        layoutDevicesList = findViewById(R.id.layoutDevicesList)
        tvNoDevices = findViewById(R.id.tvNoDevices)
        tvRefreshIcon = findViewById(R.id.tvRefreshIcon)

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
        navLabels = listOf(
            findViewById(R.id.tvNavHome),
            findViewById(R.id.tvNavRules),
            findViewById(R.id.tvNavSecurity),
            findViewById(R.id.tvNavSettings)
        )

        etDirectDomain = findViewById(R.id.etDirectDomain)
        btnAddDirect = findViewById(R.id.btnAddDirect)
        etNlRule = findViewById(R.id.etNlRule)
        btnAiClassifyDomains = findViewById(R.id.btnAiClassifyDomains)
        tvActiveRulesSummary = findViewById(R.id.tvActiveRulesSummary)
        tvDirectBypassHeader = findViewById(R.id.tvDirectBypassHeader)
        chipGroupDirect = findViewById(R.id.chipGroupDirect)
        chipGroupProxy = findViewById(R.id.chipGroupProxy)
        layoutLiveLog = findViewById(R.id.layoutLiveLog)
        tvLiveLogEmpty = findViewById(R.id.tvLiveLogEmpty)

        tvAnomalyStatus = findViewById(R.id.tvAnomalyStatus)
        switchKillSwitch = findViewById(R.id.switchKillSwitch)
        switchDirectSocket = findViewById(R.id.switchDirectSocket)
        switchSmartFailover = findViewById(R.id.switchSmartFailover)
        switchDataSaver = findViewById(R.id.switchDataSaver)
        switchThreatGuard = findViewById(R.id.switchThreatGuard)
        switchAuth = findViewById(R.id.switchAuth)
        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        btnRunDoctor = findViewById(R.id.btnRunDoctor)
        tvDoctorOutput = findViewById(R.id.tvDoctorOutput)

        btnStyleWave3d = findViewById(R.id.btnStyleWave3d)
        btnStyleClassic = findViewById(R.id.btnStyleClassic)
        btnStyleStatic = findViewById(R.id.btnStyleStatic)
        accentSwatches = listOf(
            findViewById<TextView>(R.id.swatchLime) to ProxyConfig.ACCENT_LIME,
            findViewById<TextView>(R.id.swatchCyan) to ProxyConfig.ACCENT_CYAN,
            findViewById<TextView>(R.id.swatchPurple) to ProxyConfig.ACCENT_PURPLE,
            findViewById<TextView>(R.id.swatchAmber) to ProxyConfig.ACCENT_AMBER,
            findViewById<TextView>(R.id.swatchRed) to ProxyConfig.ACCENT_RED
        )

        switchAutoBoot = findViewById(R.id.switchAutoBoot)
        etPort = findViewById(R.id.etPort)
        etSpeedLimit = findViewById(R.id.etSpeedLimit)
        etAnomalyThreshold = findViewById(R.id.etAnomalyThreshold)
        etGeminiKey = findViewById(R.id.etGeminiKey)
        btnTestAi = findViewById(R.id.btnTestAi)
        tvAiTestResult = findViewById(R.id.tvAiTestResult)
        btnSaveSettings = findViewById(R.id.btnSaveSettings)
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate)
        tvUpstreamGuide = findViewById(R.id.tvUpstreamGuide)
        switchUpstream = findViewById(R.id.switchUpstream)
        btnUpstreamSocks = findViewById(R.id.btnUpstreamSocks)
        btnUpstreamHttp = findViewById(R.id.btnUpstreamHttp)
        etUpstreamHost = findViewById(R.id.etUpstreamHost)
        etUpstreamPort = findViewById(R.id.etUpstreamPort)
        etUpstreamUser = findViewById(R.id.etUpstreamUser)
        etUpstreamPass = findViewById(R.id.etUpstreamPass)
        btnUpstreamArman = findViewById(R.id.btnUpstreamArman)
        btnUpstreamTest = findViewById(R.id.btnUpstreamTest)
        tvUpstreamStatus = findViewById(R.id.tvUpstreamStatus)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }

        setupNavigation()
        setupAppearancePickers()
        setupTvRemoteEnhancements()
        loadSettings()
        applyAccentTheme()
        updateQuickLangBadge()
        selectTab(0, animated = false)
        isFirstTabSetup = false

        val btnInfo = findViewById<View>(R.id.btnInfo)
        val btnCopyProxy = findViewById<View>(R.id.btnCopyProxy)
        val btnCopySetup = findViewById<View>(R.id.btnCopySetup)

        listOf(btnConnectPill, rowLocation, btnCopyProxy, btnCopyPac, btnCopySetup, btnShowQr, btnQuickLang, btnInfo)
            .forEach { applyTvFocusEffect(it) }

        playEntranceAnimation()

        btnInfo.setOnClickListener {
            animateButtonTap(it)
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.info_dialog_title))
                .setMessage(getString(R.string.info_dialog_body))
                .setPositiveButton("OK", null)
                .show()
        }

        btnQuickLang.setOnClickListener {
            animateButtonTap(it)
            setAppLanguage(if (isCurrentLangPersian()) "en" else "fa")
        }

        findViewById<Button>(R.id.btnLangEn).setOnClickListener { setAppLanguage("en") }
        findViewById<Button>(R.id.btnLangFa).setOnClickListener { setAppLanguage("fa") }

        rowLocation.setOnClickListener {
            animateButtonTap(it)
            tvLocationTitle.text = getString(R.string.location_detecting)
            refreshGeoLocation()
        }

        btnConnectPill.setOnClickListener {
            animateButtonTap(it)
            toggleProxyService()
        }

        btnCopyProxy.setOnClickListener {
            animateButtonTap(it)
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

        btnCopyPac.setOnClickListener {
            animateButtonTap(it)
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

        btnCopySetup.setOnClickListener {
            animateButtonTap(it)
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
        btnShowQr.setOnClickListener {
            animateButtonTap(it)
            showQrCodeDialog()
        }


        btnAddDirect.setOnClickListener {
            val raw = etDirectDomain.text.toString().trim()
            val added = SmartAiEngine.addDirectEntry(this, raw)
            if (added != null) {
                etDirectDomain.setText("")
                refreshRuleChips()
                Toast.makeText(this, getString(R.string.direct_added, added), Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnApplyNlRule).setOnClickListener { btn ->
            val ruleText = etNlRule.text.toString().trim()
            if (ruleText.isEmpty()) return@setOnClickListener
            btn.isEnabled = false
            bgExecutor.execute {
                val result = SmartAiEngine.parseAndApplyNaturalLanguageRule(this, ruleText)
                safeUi {
                    btn.isEnabled = true
                    tvActiveRulesSummary.text = result.summary
                    syncSwitchesAndLimitsFromConfig()
                    refreshRuleChips()
                    renderConnectedDevices(force = true)
                }
            }
        }

        btnAiClassifyDomains.setOnClickListener { btn ->
            animateButtonTap(btn)
            btn.isEnabled = false
            bgExecutor.execute {
                val summary = SmartAiEngine.classifyUnknownDomains(this)
                safeUi {
                    btn.isEnabled = true
                    tvActiveRulesSummary.text = summary
                    refreshRuleChips()
                }
            }
        }

        findViewById<Button>(R.id.btnResetLearning).setOnClickListener {
            SmartAiEngine.clearLearning(this)
            etNlRule.setText("")
            tvActiveRulesSummary.text = ""
            refreshRuleChips()
            renderConnectedDevices(force = true)
        }

        btnRunDoctor.setOnClickListener { btn ->
            btn.isEnabled = false
            bgExecutor.execute {
                val report = SmartAiEngine.runNetworkDoctor(this)
                safeUi {
                    btn.isEnabled = true
                    tvDoctorOutput.text = report
                }
            }
        }

        btnTestAi.setOnClickListener { btn ->
            val key = etGeminiKey.text.toString().trim()
            if (key.isEmpty()) {
                lastAiTestSuccess = null
                tvAiTestResult.visibility = View.VISIBLE
                tvAiTestResult.setTextColor(Color.parseColor("#FFB300"))
                tvAiTestResult.text = getString(R.string.ai_test_empty)
                return@setOnClickListener
            }
            btn.isEnabled = false
            lastAiTestSuccess = null
            tvAiTestResult.visibility = View.VISIBLE
            tvAiTestResult.setTextColor(Color.parseColor("#CCCCCC"))
            tvAiTestResult.text = getString(R.string.ai_testing)

            bgExecutor.execute {
                val res = SmartAiEngine.testGeminiConnection(this, key)
                safeUi {
                    if (res.success) saveAllSettings(silent = true)
                    lastAiTestSuccess = res.success
                    btn.isEnabled = true
                    tvAiTestResult.setTextColor(if (res.success) accentColor else Color.parseColor("#FF5252"))
                    tvAiTestResult.text = res.message
                }
            }
        }

        btnCheckUpdate.setOnClickListener {
            UpdateChecker.check(this, force = true, manual = true)
        }
        btnSaveSettings.setOnClickListener {
            animateButtonTap(it)
            saveAllSettings()
        }
        val onSwitchChanged = { _: Any?, _: Boolean ->
            if (!isSyncingUiFromConfig) saveAllSettings(silent = true)
        }
        switchKillSwitch.setOnCheckedChangeListener(onSwitchChanged)
        switchDirectSocket.setOnCheckedChangeListener(onSwitchChanged)
        switchSmartFailover.setOnCheckedChangeListener(onSwitchChanged)
        switchDataSaver.setOnCheckedChangeListener(onSwitchChanged)
        switchThreatGuard.setOnCheckedChangeListener(onSwitchChanged)
        switchAuth.setOnCheckedChangeListener(onSwitchChanged)
        switchAutoBoot.setOnCheckedChangeListener(onSwitchChanged)
        switchUpstream.setOnCheckedChangeListener(onSwitchChanged)
        btnUpstreamSocks.setOnClickListener {
            upstreamType = UpstreamProxy.Type.SOCKS5
            refreshUpstreamTypeUi()
            if (!isSyncingUiFromConfig) saveAllSettings(silent = true)
        }
        btnUpstreamHttp.setOnClickListener {
            upstreamType = UpstreamProxy.Type.HTTP
            refreshUpstreamTypeUi()
            if (!isSyncingUiFromConfig) saveAllSettings(silent = true)
        }
        btnUpstreamTest.setOnClickListener { testUpstreamProxy(autoDetect = false) }
        btnUpstreamArman.setOnClickListener {
            val lanIp = ProxyConfig.getLocalHotspotIp() ?: "192.168.1.6"
            etUpstreamHost.setText(lanIp)
            etUpstreamPort.setText("10810")
            switchUpstream.isChecked = true
            saveAllSettings(silent = true)
            testUpstreamProxy(autoDetect = true)
        }

        val saveCredsOnBlur = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveAllSettings(silent = true)
        }
        etUsername.onFocusChangeListener = saveCredsOnBlur
        etPassword.onFocusChangeListener = saveCredsOnBlur
        etUpstreamHost.onFocusChangeListener = saveCredsOnBlur
        etUpstreamPort.onFocusChangeListener = saveCredsOnBlur
        etUpstreamUser.onFocusChangeListener = saveCredsOnBlur
        etUpstreamPass.onFocusChangeListener = saveCredsOnBlur

        if (isTvOrLandscape()) {
            btnConnectPill.post { btnConnectPill.requestFocus() }
        }
    }

    // ==================== APPEARANCE: FLAG STYLE & ACCENT THEME ENGINE ====================

    private fun setupAppearancePickers() {
        val styleItems = listOf(
            btnStyleWave3d to ProxyConfig.FLAG_STYLE_WAVE3D,
            btnStyleClassic to ProxyConfig.FLAG_STYLE_CLASSIC,
            btnStyleStatic to ProxyConfig.FLAG_STYLE_STATIC
        )
        for ((btn, styleKey) in styleItems) {
            applyTvFocusEffect(btn)
            btn.setOnClickListener {
                animateButtonTap(btn)
                ProxyConfig.setFlagStyle(this, styleKey)
                dotMatrixView.setFlagStyle(styleKey)
                refreshStyleSelectorUi()
            }
        }

        for ((swatch, hex) in accentSwatches) {
            applyTvFocusEffect(swatch)
            swatch.setOnClickListener {
                animateButtonTap(swatch)
                ProxyConfig.setAccentColorHex(this, hex)
                applyAccentTheme()
            }
        }
    }

    private fun applyAccentTheme() {
        accentColor = ProxyConfig.getAccentColorInt(this)
        val accentTintList = ColorStateList.valueOf(accentColor)
        val darkAccentBg = UiDrawables.darkTintOf(accentColor, 0.18f)

        // Update DotMatrixView & Flag style
        dotMatrixView.setAccentColor(accentColor)
        dotMatrixView.setFlagStyle(ProxyConfig.getFlagStyle(this))

        // Update primary action buttons
        btnAddDirect.backgroundTintList = accentTintList
        btnRunDoctor.backgroundTintList = accentTintList
        btnSaveSettings.backgroundTintList = accentTintList
        btnTestAi.setTextColor(accentColor)
        btnAiClassifyDomains.setTextColor(accentColor)

        // Update key text accents
        btnCopyPac.setTextColor(accentColor)
        tvShowQr.setTextColor(accentColor)
        ivShowQr.setColorFilter(accentColor)
        tvDirectBypassHeader.setTextColor(accentColor)
        tvActiveRulesSummary.setTextColor(accentColor)
        tvRefreshIcon?.setTextColor(accentColor)
        if (lastAiTestSuccess == true) {
            tvAiTestResult.setTextColor(accentColor)
        }

        // Update focusable cards & switches
        val switchTrackColors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(accentColor, Color.parseColor("#2A2A2E"))
        )
        val switchThumbColors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(Color.BLACK, Color.parseColor("#AAAAAA"))
        )
        listOf(
            switchKillSwitch, switchDirectSocket, switchSmartFailover,
            switchDataSaver, switchThreatGuard, switchAuth, switchAutoBoot
        ).forEach { sw ->
            sw.trackTintList = switchTrackColors
            sw.thumbTintList = switchThumbColors
            setBackgroundKeepPadding(
                sw,
                UiDrawables.makeFocusRingDrawable(resources.displayMetrics.density, 
                    fillNormal = Color.parseColor("#0A0A0A"),
                    strokeNormal = Color.parseColor("#1F1F1F"),
                    fillFocused = darkAccentBg,
                    strokeFocused = accentColor,
                    radiusDp = 14f
                )
            )
        }

        // Update quick action cards focus ring
        listOf(rowLocation, findViewById<View>(R.id.btnCopyProxy), btnCopyPac, findViewById<View>(R.id.btnCopySetup), btnShowQr).forEach { v ->
            setBackgroundKeepPadding(
                v,
                UiDrawables.makeFocusRingDrawable(resources.displayMetrics.density, 
                    fillNormal = Color.parseColor("#0A0A0A"),
                    strokeNormal = Color.parseColor("#1F1F1F"),
                    fillFocused = darkAccentBg,
                    strokeFocused = accentColor,
                    radiusDp = 16f
                )
            )
        }

        // Update circle header/rail buttons & text inputs with dynamic accent focus ring
        listOf(btnQuickLang, findViewById<View>(R.id.btnInfo)).forEach { v ->
            setBackgroundKeepPadding(
                v,
                UiDrawables.makeFocusRingDrawable(resources.displayMetrics.density, 
                    fillNormal = Color.parseColor("#121212"),
                    strokeNormal = Color.parseColor("#242424"),
                    fillFocused = darkAccentBg,
                    strokeFocused = accentColor,
                    radiusDp = 20f
                )
            )
        }

        listOf(etDirectDomain, etNlRule, etUsername, etPassword, etPort, etSpeedLimit, etAnomalyThreshold, etGeminiKey).forEach { et ->
            setBackgroundKeepPadding(
                et,
                UiDrawables.makeFocusRingDrawable(resources.displayMetrics.density, 
                    fillNormal = Color.parseColor("#141414"),
                    strokeNormal = Color.parseColor("#282828"),
                    fillFocused = UiDrawables.darkTintOf(accentColor, 0.14f),
                    strokeFocused = accentColor,
                    radiusDp = 12f,
                    strokeFocusedDp = 2f
                )
            )
        }

        // Update navigation pills with active accent focus ring
        refreshNavVisuals(animated = false)

        // Refresh style buttons, color swatches, status tiles, chips & logs
        refreshStyleSelectorUi()
        refreshSwatchSelectorUi()

        // Force re-render status tiles, chips, devices & logs with new accent color
        lastTileOnlineState = null
        refreshRuleChips()
        renderLiveLogs(force = true)
        renderConnectedDevices(force = true)
        updateUi()
    }

    private fun setBackgroundKeepPadding(view: View, drawable: android.graphics.drawable.Drawable) =
        AppearanceUi.setBackgroundKeepPadding(view, drawable)

    private fun refreshStyleSelectorUi() {
        AppearanceUi.refreshStyleSelectorUi(
            this, resources.displayMetrics.density, accentColor,
            listOf(
                btnStyleWave3d to ProxyConfig.FLAG_STYLE_WAVE3D,
                btnStyleClassic to ProxyConfig.FLAG_STYLE_CLASSIC,
                btnStyleStatic to ProxyConfig.FLAG_STYLE_STATIC
            )
        )
    }

    private fun refreshSwatchSelectorUi() {
        AppearanceUi.refreshSwatchSelectorUi(this, resources.displayMetrics.density, accentSwatches)
    }
    private fun safeUi(action: () -> Unit) {
        if (!isFinishing && !isDestroyed) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) action()
            }
        }
    }

    private fun isCurrentLangPersian(): Boolean = ProxyConfig.isPersianLocale(this)

    private fun isTvOrLandscape(): Boolean {
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val isTv = uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return isTv || isLand
    }

    private fun playEntranceAnimation() {
        val density = resources.displayMetrics.density
        val targets = listOf(dotMatrixView, layoutStatusTiles, rowLocation, btnConnectPill)
        targets.forEachIndexed { idx, v ->
            v.alpha = 0f
            v.translationY = 18f * density
            v.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(idx * 55L)
                .setDuration(280L)
                .setInterpolator(decelInterpolator)
                .start()
        }
    }

    private fun animateButtonTap(view: View) {
        view.animate().cancel()
        view.animate()
            .scaleX(0.95f)
            .scaleY(0.95f)
            .setDuration(75L)
            .withEndAction {
                view.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(160L)
                    .setInterpolator(overshootInterpolator)
                    .start()
            }
            .start()
    }

    private fun setupTvRemoteEnhancements() {
        val buttons = listOf(
            R.id.btnAddDirect, R.id.btnApplyNlRule, R.id.btnAiClassifyDomains, R.id.btnResetLearning,
            R.id.btnRunDoctor, R.id.btnLangEn, R.id.btnLangFa, R.id.btnTestAi, R.id.btnSaveSettings
        )
        for (id in buttons) {
            findViewById<View>(id)?.let { applyTvFocusEffect(it) }
        }
    }

    private fun applyTvFocusEffect(view: View) {
        view.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) 1.04f else 1.0f
            v.animate().scaleX(scale).scaleY(scale).setDuration(110).start()
        }
    }

    private fun toggleProxyService() {
        val serviceIntent = Intent(this, ProxyService::class.java)
        if (ProxyService.isRunning) {
            stopService(serviceIntent)
        } else {
            ContextCompat.startForegroundService(this, serviceIntent)
            if (!ProxyConfig.isAuthEnabled(this)) {
                Toast.makeText(this, if (isCurrentLangPersian()) "هشدار: پروکسی بدون رمز روی شبکه محلی باز است" else "Warning: proxy is open on the local network without a password", Toast.LENGTH_LONG).show()
            }
            refreshGeoLocation()
        }
        handler.postDelayed({
            if (!isFinishing && !isDestroyed) updateUi()
        }, 280)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            toggleProxyService()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && currentTab != 0) {
            selectTab(0, animated = true)
            btnConnectPill.post { btnConnectPill.requestFocus() }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun setupNavigation() {
        navContainers.forEachIndexed { index, container ->
            applyTvFocusEffect(container)
            container.setOnClickListener { selectTab(index, animated = true) }
        }
    }

    private fun refreshNavVisuals(animated: Boolean) {
        val darkAccentBg = UiDrawables.darkTintOf(accentColor, 0.20f)
        navContainers.forEachIndexed { i, container ->
            if (i == currentTab) {
                container.background = UiDrawables.makeFocusRingDrawable(resources.displayMetrics.density, 
                    fillNormal = Color.WHITE,
                    strokeNormal = Color.TRANSPARENT,
                    fillFocused = Color.WHITE,
                    strokeFocused = accentColor,
                    radiusDp = 26f,
                    strokeFocusedDp = 3f
                )
                navIcons[i].setColorFilter(Color.BLACK)
                navLabels.getOrNull(i)?.setTextColor(Color.BLACK)
                if (animated && !isFirstTabSetup) {
                    container.scaleX = 0.90f
                    container.scaleY = 0.90f
                    container.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(220L)
                        .setInterpolator(overshootInterpolator)
                        .start()
                }
            } else {
                container.background = UiDrawables.makeFocusRingDrawable(resources.displayMetrics.density, 
                    fillNormal = Color.TRANSPARENT,
                    strokeNormal = Color.TRANSPARENT,
                    fillFocused = darkAccentBg,
                    strokeFocused = accentColor,
                    radiusDp = 26f
                )
                navIcons[i].setColorFilter(Color.parseColor("#8E8E93"))
                navLabels.getOrNull(i)?.setTextColor(Color.parseColor("#8E8E93"))
            }
        }
    }

    private fun selectTab(index: Int, animated: Boolean = true) {
        val prevTab = currentTab
        if (prevTab == index && !isFirstTabSetup) return
        currentTab = index

        val density = resources.displayMetrics.density
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val isRtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val forward = index > prevTab
        val slideDist = 36f * density

        if (!animated || isFirstTabSetup) {
            tabViews.forEachIndexed { i, v ->
                v.animate().cancel()
                v.alpha = 1f
                v.translationX = 0f
                v.translationY = 0f
                v.scaleX = 1f
                v.scaleY = 1f
                v.visibility = if (i == index) View.VISIBLE else View.GONE
            }
        } else {
            val outView = tabViews[prevTab]
            val inView = tabViews[index]

            tabViews.forEachIndexed { i, v ->
                if (i != prevTab && i != index) {
                    v.animate().cancel()
                    v.visibility = View.GONE
                }
            }

            outView.animate().cancel()
            val outAnim = outView.animate()
                .alpha(0f)
                .scaleX(0.97f)
                .scaleY(0.97f)
                .setDuration(160L)
                .setInterpolator(decelInterpolator)
            if (isLand) {
                outAnim.translationY(if (forward) -slideDist * 0.6f else slideDist * 0.6f)
            } else {
                val dir = if (isRtl) -1f else 1f
                outAnim.translationX(if (forward) -slideDist * 0.6f * dir else slideDist * 0.6f * dir)
            }
            outAnim.withEndAction {
                outView.visibility = View.GONE
                outView.alpha = 1f
                outView.translationX = 0f
                outView.translationY = 0f
                outView.scaleX = 1f
                outView.scaleY = 1f
            }.start()

            inView.animate().cancel()
            inView.visibility = View.VISIBLE
            inView.alpha = 0f
            inView.scaleX = 0.97f
            inView.scaleY = 0.97f
            if (isLand) {
                inView.translationX = 0f
                inView.translationY = if (forward) slideDist else -slideDist
            } else {
                val dir = if (isRtl) -1f else 1f
                inView.translationY = 0f
                inView.translationX = if (forward) slideDist * dir else -slideDist * dir
            }
            inView.animate()
                .alpha(1f)
                .translationX(0f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(240L)
                .setInterpolator(decelInterpolator)
                .start()
        }

        refreshNavVisuals(animated)

        if (prevTab == 2 && !isFirstTabSetup) {
            saveAllSettings(silent = true)
        }
        if (index == 0) renderConnectedDevices(force = true)
        if (index == 1) {
            refreshRuleChips()
            renderLiveLogs(force = true)
        }
    }

    private fun setAppLanguage(langTag: String) {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(langTag))
    }

    private fun updateQuickLangBadge() {
        btnQuickLang.text = if (isCurrentLangPersian()) "EN" else "FA"
    }

    private fun syncSwitchesAndLimitsFromConfig() {
        isSyncingUiFromConfig = true
        try {
            switchKillSwitch.isChecked = ProxyConfig.isKillSwitchEnabled(this)
            switchDirectSocket.isChecked = ProxyConfig.isDirectSocketBypassEnabled(this)
            switchSmartFailover.isChecked = ProxyConfig.isSmartFailoverEnabled(this)
            switchDataSaver.isChecked = ProxyConfig.isDataSaverEnabled(this)
            switchThreatGuard.isChecked = ProxyConfig.isThreatGuardEnabled(this)
            etSpeedLimit.setText(ProxyConfig.getSpeedLimitKb(this).toString())
        } finally {
            isSyncingUiFromConfig = false
        }
    }

    private fun saveAllSettings(silent: Boolean = false) {
        val newPort = (etPort.text.toString().toIntOrNull() ?: 8080).coerceIn(1024, 65534)
        val newSpeedLimit = (etSpeedLimit.text.toString().toIntOrNull() ?: 0).coerceAtLeast(0)
        val newAnomalyKb = (etAnomalyThreshold.text.toString().toIntOrNull() ?: 2048).coerceIn(128, 100000)
        val oldPort = ProxyConfig.getPort(this)
        ProxyConfig.save(
            context = this,
            port = newPort,
            speedLimitKb = newSpeedLimit,
            autoBoot = switchAutoBoot.isChecked,
            killSwitch = switchKillSwitch.isChecked,
            directSocketBypass = switchDirectSocket.isChecked,
            authEnabled = switchAuth.isChecked,
            username = etUsername.text.toString().trim(),
            password = etPassword.text.toString(),
            anomalyThresholdKb = newAnomalyKb,
            geminiApiKey = etGeminiKey.text.toString(),
            smartFailover = switchSmartFailover.isChecked,
            dataSaver = switchDataSaver.isChecked,
            threatGuard = switchThreatGuard.isChecked
        )
        val upstreamConfig = UpstreamProxy.Config(
            enabled = switchUpstream.isChecked,
            type = upstreamType,
            host = etUpstreamHost.text.toString().trim(),
            port = etUpstreamPort.text.toString().trim().toIntOrNull() ?: 0,
            username = etUpstreamUser.text.toString().trim(),
            password = etUpstreamPass.text.toString()
        )
        ProxyConfig.saveUpstreamProxy(this, upstreamConfig)
        refreshUpstreamGuide()
        if (!silent) {
            val upstreamError = UpstreamProxy.validationError(upstreamConfig)
            if (upstreamError != null) {
                tvUpstreamStatus.visibility = View.VISIBLE
                tvUpstreamStatus.setTextColor(Color.parseColor("#FF5252"))
                tvUpstreamStatus.text = getString(R.string.upstream_invalid, upstreamError)
            }
            etPort.setText(newPort.toString())
            etSpeedLimit.setText(newSpeedLimit.toString())
            etAnomalyThreshold.setText(newAnomalyKb.toString())
        }
        if (ProxyService.isRunning && newPort != oldPort) {
            ContextCompat.startForegroundService(this, Intent(this, ProxyService::class.java))
        }
        if (!silent) {
            Toast.makeText(this, getString(R.string.settings_saved), Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadSettings() {
        isSyncingUiFromConfig = true
        try {
            switchAutoBoot.isChecked = ProxyConfig.isAutoStartOnBoot(this)
            switchKillSwitch.isChecked = ProxyConfig.isKillSwitchEnabled(this)
            switchDirectSocket.isChecked = ProxyConfig.isDirectSocketBypassEnabled(this)
            switchSmartFailover.isChecked = ProxyConfig.isSmartFailoverEnabled(this)
            switchDataSaver.isChecked = ProxyConfig.isDataSaverEnabled(this)
            switchThreatGuard.isChecked = ProxyConfig.isThreatGuardEnabled(this)
            switchAuth.isChecked = ProxyConfig.isAuthEnabled(this)
            etUsername.setText(ProxyConfig.getUsername(this))
            etPassword.setText(ProxyConfig.getPassword(this))
            etPort.setText(ProxyConfig.getPort(this).toString())
            etSpeedLimit.setText(ProxyConfig.getSpeedLimitKb(this).toString())
            etAnomalyThreshold.setText(ProxyConfig.getAnomalyThresholdKb(this).toString())
            etGeminiKey.setText(ProxyConfig.getGeminiApiKey(this))
            etNlRule.setText(ProxyConfig.getLastNlRule(this))
            val upstream = ProxyConfig.getUpstreamProxy(this)
            switchUpstream.isChecked = upstream.enabled
            upstreamType = upstream.type
            etUpstreamHost.setText(upstream.host.ifEmpty { ProxyConfig.getLocalHotspotIp() ?: "192.168.1.6" })
            etUpstreamPort.setText(upstream.port.toString())
            etUpstreamUser.setText(upstream.username)
            etUpstreamPass.setText(upstream.password)
        } finally {
            isSyncingUiFromConfig = false
        }
        refreshUpstreamTypeUi()
        refreshUpstreamGuide()
        refreshRuleChips()
    }

    private fun refreshUpstreamGuide() {
        val lanIp = ProxyConfig.getLocalHotspotIp() ?: "192.168.1.6"
        tvUpstreamGuide.text = getString(R.string.upstream_guide, lanIp)
    }

    private fun refreshUpstreamTypeUi() {
        val density = resources.displayMetrics.density
        for ((btn, type) in listOf(
            btnUpstreamSocks to UpstreamProxy.Type.SOCKS5,
            btnUpstreamHttp to UpstreamProxy.Type.HTTP
        )) {
            val selected = upstreamType == type
            btn.background = UiDrawables.makeFocusRingDrawable(
                density,
                fillNormal = if (selected) accentColor else Color.parseColor("#181818"),
                strokeNormal = if (selected) accentColor else Color.parseColor("#2E2E2E"),
                fillFocused = if (selected) accentColor else UiDrawables.darkTintOf(accentColor, 0.18f),
                strokeFocused = accentColor,
                radiusDp = 12f
            )
            btn.setTextColor(if (selected) Color.BLACK else Color.WHITE)
        }
    }

    private fun testUpstreamProxy(autoDetect: Boolean) {
        saveAllSettings(silent = true)
        val base = ProxyConfig.getUpstreamProxy(this).copy(enabled = true)
        val candidates = if (autoDetect) {
            listOf(
                base.copy(type = UpstreamProxy.Type.SOCKS5),
                base.copy(type = UpstreamProxy.Type.HTTP)
            )
        } else listOf(base)
        btnUpstreamTest.isEnabled = false
        btnUpstreamArman.isEnabled = false
        tvUpstreamStatus.visibility = View.VISIBLE
        tvUpstreamStatus.setTextColor(Color.parseColor("#CCCCCC"))
        tvUpstreamStatus.text = getString(R.string.upstream_testing)
        bgExecutor.execute {
            var lastError: Exception? = null
            var okConfig: UpstreamProxy.Config? = null
            for (candidate in candidates) {
                try {
                    UpstreamProxy.connect(candidate, "example.com", 80, 8000).use { }
                    okConfig = candidate
                    break
                } catch (e: Exception) {
                    lastError = e
                }
            }
            safeUi {
                btnUpstreamTest.isEnabled = true
                btnUpstreamArman.isEnabled = true
                if (okConfig != null) {
                    upstreamType = okConfig.type
                    switchUpstream.isChecked = true
                    ProxyConfig.saveUpstreamProxy(this, okConfig)
                    refreshUpstreamTypeUi()
                    tvUpstreamStatus.setTextColor(accentColor)
                    tvUpstreamStatus.text = getString(R.string.upstream_test_ok, okConfig.label())
                } else {
                    tvUpstreamStatus.setTextColor(Color.parseColor("#FF5252"))
                    tvUpstreamStatus.text = getString(
                        R.string.upstream_test_fail,
                        lastError?.message ?: "unknown error"
                    )
                }
                renderConnectedDevices(force = true)
            }
        }
    }

    private fun confirmRemoveRule(domain: String, isDirect: Boolean) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.remove_rule_title))
            .setMessage(getString(R.string.remove_rule_msg, domain))
            .setPositiveButton(getString(R.string.btn_remove)) { _, _ ->
                if (isDirect) ProxyConfig.removeDirectDomain(this, domain)
                else ProxyConfig.removeProxyDomain(this, domain)
                refreshRuleChips()
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun createRemoteFriendlyChip(domain: String, isDirect: Boolean): Chip {
        return Chip(this).apply {
            text = domain
            isCloseIconVisible = true
            isFocusable = true
            isClickable = true
            setTextColor(if (isDirect) accentColor else Color.WHITE)
            chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#181818"))
            chipStrokeColor = ColorStateList.valueOf(Color.parseColor("#2E2E2E"))
            chipStrokeWidth = 2f
            closeIconTint = ColorStateList.valueOf(Color.parseColor("#8E8E93"))
            setOnFocusChangeListener { _, hasFocus ->
                chipStrokeColor = ColorStateList.valueOf(
                    if (hasFocus) accentColor else Color.parseColor("#2E2E2E")
                )
                chipStrokeWidth = if (hasFocus) 4f else 2f
            }
            setOnClickListener { confirmRemoveRule(domain, isDirect) }
            setOnCloseIconClickListener {
                if (isDirect) ProxyConfig.removeDirectDomain(this@MainActivity, domain)
                else ProxyConfig.removeProxyDomain(this@MainActivity, domain)
                refreshRuleChips()
            }
        }
    }

    private fun refreshRuleChips() {
        chipGroupDirect.removeAllViews()
        for (domain in ProxyConfig.getDirectDomains(this).sorted()) {
            chipGroupDirect.addView(createRemoteFriendlyChip(domain, isDirect = true))
        }

        chipGroupProxy.removeAllViews()
        for (domain in ProxyConfig.getProxyDomains(this).sorted()) {
            chipGroupProxy.addView(createRemoteFriendlyChip(domain, isDirect = false))
        }
    }

    private fun renderLiveLogs(force: Boolean = false) {
        val currentRev = RequestLogTracker.revision.get()
        if (!force && currentRev == lastLogRevision) return
        lastLogRevision = currentRev

        val entries = RequestLogTracker.getSnapshot(18)
        if (entries.isEmpty()) {
            tvLiveLogEmpty.visibility = View.VISIBLE
            layoutLiveLog.removeAllViews()
            return
        }

        val focusedHost = (currentFocus?.tag as? String)?.takeIf { it.startsWith("log:") }
        tvLiveLogEmpty.visibility = View.GONE
        layoutLiveLog.removeAllViews()
        val density = resources.displayMetrics.density
        val darkAccentBg = UiDrawables.darkTintOf(accentColor, 0.18f)

        for (entry in entries) {
            val rowTag = "log:${entry.host}"
            val row = LinearLayout(this).apply {
                tag = rowTag
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isClickable = true
                background = UiDrawables.makeFocusRingDrawable(resources.displayMetrics.density, 
                    fillNormal = Color.parseColor("#0A0A0A"),
                    strokeNormal = Color.parseColor("#1F1F1F"),
                    fillFocused = darkAccentBg,
                    strokeFocused = accentColor,
                    radiusDp = 12f
                )
                setPadding((8 * density).toInt(), (7 * density).toInt(), (8 * density).toInt(), (7 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (4 * density).toInt() }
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
                        RequestLogTracker.RouteType.PROXY -> accentColor
                        RequestLogTracker.RouteType.HEALED -> Color.parseColor("#00E5FF")
                        RequestLogTracker.RouteType.SAVED -> Color.parseColor("#FFB300")
                        RequestLogTracker.RouteType.BLOCKED -> Color.parseColor("#FF5252")
                    }
                )
                layoutParams = LinearLayout.LayoutParams((58 * density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            }

            val hostTv = TextView(this).apply {
                text = entry.host
                textSize = 12f
                setTextColor(Color.WHITE)
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tagSuffix = if (entry.tag.isNotEmpty()) " [${entry.tag}]" else ""
            val metaTv = TextView(this).apply {
                text = "${entry.protocol}$tagSuffix • ${entry.timeText}"
                textSize = 10f
                setTextColor(Color.parseColor("#9A9AA0"))
            }

            row.addView(badge)
            row.addView(hostTv)
            row.addView(metaTv)
            layoutLiveLog.addView(row)

            if (focusedHost == rowTag) {
                row.requestFocus()
            }
        }
    }

    private fun refreshGeoLocation() {
        bgExecutor.execute {
            GeoIpDetector.detect(this@MainActivity)
            safeUi { updateUi() }
        }
    }

    private fun renderStatusTiles(online: Boolean) {
        val firstBuild = (lastTileOnlineState == null)
        if (lastTileOnlineState == online) return
        lastTileOnlineState = online

        layoutStatusTiles.removeAllViews()
        val word = if (online) "ONLINE" else "OFFLINE"
        val density = resources.displayMetrics.density
        val tileW = (34 * density).toInt()
        val tileH = (40 * density).toInt()
        val margin = (3 * density).toInt()

        word.forEachIndexed { idx, ch ->
            val tv = TextView(this).apply {
                text = ch.toString()
                gravity = Gravity.CENTER
                textSize = 16f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(if (online) accentColor else Color.parseColor("#9A9AA0"))
                setBackgroundResource(R.drawable.bg_status_tile)
                cameraDistance = 6000f * density
                layoutParams = LinearLayout.LayoutParams(tileW, tileH).apply {
                    setMargins(margin, 0, margin, 0)
                }
            }
            layoutStatusTiles.addView(tv)

            if (!firstBuild) {
                tv.rotationX = -90f
                tv.alpha = 0f
                tv.animate()
                    .rotationX(0f)
                    .alpha(1f)
                    .setStartDelay(idx * 45L)
                    .setDuration(260L)
                    .setInterpolator(overshootInterpolator)
                    .start()
            }
        }
    }

    private fun renderConnectedDevices(force: Boolean = false) {
        val devices = ConnectedDevicesTracker.getDevicesSnapshot()
        val renderKey = buildString {
            append(ConnectedDevicesTracker.revision.get()); append(ProxyService.lastInboundAttempt)
            append(ProxyService.httpListenerStatus); append(ProxyService.socksListenerStatus)
            append(ProxyService.listenerBindError); append(ProxyService.lastUpstreamError)
            append(ProxyService.httpListenerAlive); append(ProxyService.socksListenerAlive)
            append(ProxyConfig.isKillSwitchEnabled(this@MainActivity))
            append(ProxyConfig.getTetherIp()); append(ProxyConfig.vpnMode(this@MainActivity))
            append(ProxyConfig.getUpstreamProxy(this@MainActivity).let { "${it.enabled}:${it.label()}" })
            append('|')
            for (d in devices) {
                append(d.ip).append(':').append(ProxyConfig.formatBytes(d.totalBytes.get())).append(';')
            }
        }
        if (!force && renderKey == lastDevicesRenderKey) return
        lastDevicesRenderKey = renderKey

        tvDevicesHeader.text = getString(R.string.connected_devices_title, devices.size)

        // Diagnostics are ALWAYS visible in this card (ALIVE/DEAD, Last
        // inbound, last upstream/Kill Switch error), not only when the
        // device list is empty: a fake/real device row must never hide them.
        run {
            val ip = ProxyConfig.getLocalHotspotIp() ?: "-"
            val port = ProxyConfig.getPort(this)
            val last = ProxyService.lastInboundAttempt.ifEmpty { "-" }
            val lastError = ProxyService.lastUpstreamError.ifEmpty { "-" }
            val mode = ProxyConfig.vpnMode(this)
            val tetherIp = ProxyConfig.getTetherIp()
            val extra = buildString {
                if (tetherIp != null) append("\n" + getString(R.string.tether_line, tetherIp, port))
                if (ProxyConfig.needsTetherWorkaround(mode, ProxyService.listenerBindError)) {
                    append("\n" + getString(R.string.windbro_guide))
                } else if (mode == ProxyConfig.VpnMode.EXCLUDED_FROM_VPN) {
                    val upstream = ProxyConfig.getUpstreamProxy(this@MainActivity)
                    if (upstream.enabled) {
                        append("\n" + getString(R.string.upstream_status_line, upstream.label()))
                    } else {
                        append("\n" + getString(
                            R.string.excluded_upstream_guide,
                            ProxyConfig.getLocalHotspotIp() ?: "192.168.1.6"
                        ))
                    }
                }
                val upstreamNow = ProxyConfig.getUpstreamProxy(this@MainActivity)
                if (upstreamNow.enabled && mode != ProxyConfig.VpnMode.EXCLUDED_FROM_VPN) {
                    append("\n" + getString(R.string.upstream_status_line, upstreamNow.label()))
                }
                if (ProxyConfig.isKillSwitchEnabled(this@MainActivity) &&
                    !ProxyConfig.isVpnActive(this@MainActivity) &&
                    !ProxyConfig.getUpstreamProxy(this@MainActivity).enabled) {
                    append("\n⚠️ Kill Switch is ON and no VPN is connected: external requests are blocked (503). Turn Kill Switch off or connect a VPN.")
                }
            }
            tvNoDevices.text = "LAN: $ip:$port (HTTP) • SOCKS5: ${ProxyConfig.getSocksPort(this)}\n" +
                "${ProxyService.httpListenerStatus} [${if (ProxyService.httpListenerAlive) "ALIVE" else "DEAD"}]\n" +
                "${ProxyService.socksListenerStatus} [${if (ProxyService.socksListenerAlive) "ALIVE" else "DEAD"}]\n" +
                "Last inbound: $last\n" +
                "Last error: $lastError\n" +
                "Windows test: ping $ip  |  Test-NetConnection $ip -Port $port" + extra
            tvNoDevices.setTextIsSelectable(true)
            tvNoDevices.visibility = View.VISIBLE
        }
        if (devices.isEmpty()) {
            layoutDevicesList.removeAllViews()
            return
        }

        val focusedIp = (currentFocus?.tag as? String)?.takeIf { it.startsWith("dev:") }
        layoutDevicesList.removeAllViews()
        val density = resources.displayMetrics.density
        val darkAccentBg = UiDrawables.darkTintOf(accentColor, 0.20f)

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
            ConnectedDevicesTracker.getDeviceSpeedLimitKb(dev.ip)?.let { customKb ->
                subParts.add("≤${customKb}KB/s")
            }
            if (blocked && dev.quarantineReason.isNotEmpty()) {
                subParts.add("🛡️ ${dev.quarantineReason}")
            }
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

            val devTag = "dev:${dev.ip}"
            val blockBtn = TextView(this).apply {
                tag = devTag
                text = if (blocked) getString(R.string.btn_unblock) else getString(R.string.btn_block)
                textSize = 11f
                isFocusable = true
                isClickable = true
                setTextColor(if (blocked) accentColor else Color.parseColor("#FF5252"))
                background = UiDrawables.makeFocusRingDrawable(resources.displayMetrics.density, 
                    fillNormal = Color.parseColor("#111111"),
                    strokeNormal = Color.parseColor("#222222"),
                    fillFocused = darkAccentBg,
                    strokeFocused = accentColor,
                    radiusDp = 8f
                )
                setPadding((10 * density).toInt(), (6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt())
                setOnClickListener {
                    ConnectedDevicesTracker.toggleBlock(dev.ip)
                    renderConnectedDevices(force = true)
                }
            }

            row.addView(iconTv)
            row.addView(textCol)
            row.addView(blockBtn)
            layoutDevicesList.addView(row)

            if (focusedIp == devTag) {
                blockBtn.requestFocus()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (ProxyService.isRunning && GeoIpDetector.lastDetected == null && !GeoIpDetector.isDetecting) {
            refreshGeoLocation()
        }
        handler.post(uiTicker)
        UpdateChecker.check(this)
    }

    override fun onPause() {
        if (currentTab == 2) {
            saveAllSettings(silent = true)
        }
        handler.removeCallbacks(uiTicker)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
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
        val totalSpeed = ProxyService.downloadSpeedBps + ProxyService.uploadSpeedBps

        dotMatrixView.setState(running, geo?.countryCode, totalSpeed)
        renderStatusTiles(running)

        if (running) {
            btnConnectPill.background = UiDrawables.makeFocusRingDrawable(resources.displayMetrics.density, 
                fillNormal = accentColor,
                strokeNormal = Color.TRANSPARENT,
                fillFocused = accentColor,
                strokeFocused = Color.WHITE,
                radiusDp = 32f,
                strokeFocusedDp = 3f
            )
            tvConnectLabel.text = getString(R.string.btn_disconnect)
            if (geo != null) {
                tvCountryFlag.text = geo.flag
                tvLocationTitle.text = if (geo.city.isNotEmpty()) "${geo.country} • ${geo.city}" else geo.country
                tvLocationSub.text = getString(R.string.exit_label, geo.ip, httpPort, socksPort)
                if (geo.countryCode != lastRenderedCountryCode) {
                    lastRenderedCountryCode = geo.countryCode
                    tvCountryFlag.scaleX = 0.5f
                    tvCountryFlag.scaleY = 0.5f
                    tvCountryFlag.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(350L)
                        .setInterpolator(overshootInterpolator)
                        .start()
                }
            } else {
                tvCountryFlag.text = if (vpnActive) "🛡️" else "🌐"
                tvLocationTitle.text = if (GeoIpDetector.isDetecting) {
                    getString(R.string.location_detecting)
                } else {
                    if (vpnActive) "VPN Active • Tap to refresh" else "Online • Tap to refresh"
                }
                val vpnLabel = when (ProxyConfig.vpnMode(this)) {
                    ProxyConfig.VpnMode.NO_VPN -> getString(R.string.vpn_mode_off)
                    ProxyConfig.VpnMode.INSIDE_TUN -> getString(R.string.vpn_mode_tun)
                    ProxyConfig.VpnMode.EXCLUDED_FROM_VPN ->
                        if (ProxyConfig.getUpstreamProxy(this).enabled) {
                            getString(R.string.vpn_mode_excluded_upstream)
                        } else getString(R.string.vpn_mode_excluded)
                }
                tvLocationSub.text = "HTTP: ${localIp ?: "---"}:$httpPort • SOCKS5: $socksPort • VPN: $vpnLabel"
            }
        } else {
            lastRenderedCountryCode = ""
            btnConnectPill.background = UiDrawables.makeFocusRingDrawable(resources.displayMetrics.density, 
                fillNormal = Color.WHITE,
                strokeNormal = Color.TRANSPARENT,
                fillFocused = Color.WHITE,
                strokeFocused = accentColor,
                radiusDp = 32f,
                strokeFocusedDp = 3f
            )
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
                else -> accentColor
            }
        )
    }

    private fun showQrCodeDialog() {
        QrDialog.show(this, accentColor, overshootInterpolator, ::applyTvFocusEffect, ::animateButtonTap, ::isTvOrLandscape, ::copyToClipboard)
    }
    private fun copyToClipboard(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}
