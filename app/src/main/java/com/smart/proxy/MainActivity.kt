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
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvVpnStatus: TextView
    private lateinit var tvIpInfo: TextView
    private lateinit var tvPacInfo: TextView
    private lateinit var tvLiveStats: TextView
    private lateinit var tvAnomalyStatus: TextView
    private lateinit var btnToggle: Button

    // AI Hub views
    private lateinit var etNlRule: EditText
    private lateinit var tvActiveRulesSummary: TextView
    private lateinit var tvLearnedDomains: TextView
    private lateinit var tvDoctorOutput: TextView

    // Settings views
    private lateinit var switchKillSwitch: MaterialSwitch
    private lateinit var etPort: EditText
    private lateinit var etAnomalyThreshold: EditText
    private lateinit var switchAuth: MaterialSwitch
    private lateinit var etUsername: EditText
    private lateinit var etPassword: EditText
    private lateinit var etGeminiKey: EditText

    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val uiTicker = object : Runnable {
        override fun run() {
            updateUi()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvVpnStatus = findViewById(R.id.tvVpnStatus)
        tvIpInfo = findViewById(R.id.tvIpInfo)
        tvPacInfo = findViewById(R.id.tvPacInfo)
        tvLiveStats = findViewById(R.id.tvLiveStats)
        tvAnomalyStatus = findViewById(R.id.tvAnomalyStatus)
        btnToggle = findViewById(R.id.btnToggle)

        val btnCopyProxy = findViewById<Button>(R.id.btnCopyProxy)
        val btnCopyPac = findViewById<Button>(R.id.btnCopyPac)

        // Collapsible AI Hub
        val tvAiHeader = findViewById<TextView>(R.id.tvAiHeader)
        val layoutAiContent = findViewById<LinearLayout>(R.id.layoutAiContent)
        etNlRule = findViewById(R.id.etNlRule)
        val btnApplyNlRule = findViewById<Button>(R.id.btnApplyNlRule)
        tvActiveRulesSummary = findViewById(R.id.tvActiveRulesSummary)
        tvLearnedDomains = findViewById(R.id.tvLearnedDomains)
        val btnResetLearning = findViewById<Button>(R.id.btnResetLearning)
        val btnRunDoctor = findViewById<Button>(R.id.btnRunDoctor)
        tvDoctorOutput = findViewById(R.id.tvDoctorOutput)

        // Collapsible Settings
        val tvSettingsHeader = findViewById<TextView>(R.id.tvSettingsHeader)
        val layoutSettingsContent = findViewById<LinearLayout>(R.id.layoutSettingsContent)
        switchKillSwitch = findViewById(R.id.switchKillSwitch)
        etPort = findViewById(R.id.etPort)
        etAnomalyThreshold = findViewById(R.id.etAnomalyThreshold)
        switchAuth = findViewById(R.id.switchAuth)
        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        etGeminiKey = findViewById(R.id.etGeminiKey)
        val btnSaveSettings = findViewById<Button>(R.id.btnSaveSettings)

        loadSettings()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }

        tvAiHeader.setOnClickListener {
            val isVisible = layoutAiContent.visibility == View.VISIBLE
            layoutAiContent.visibility = if (isVisible) View.GONE else View.VISIBLE
            tvAiHeader.text = if (isVisible) {
                "دستیار هوش مصنوعی (قوانین، Auto-PAC و عیب‌یاب) ▾"
            } else {
                "دستیار هوش مصنوعی (قوانین، Auto-PAC و عیب‌یاب) ▴"
            }
        }

        tvSettingsHeader.setOnClickListener {
            val isVisible = layoutSettingsContent.visibility == View.VISIBLE
            layoutSettingsContent.visibility = if (isVisible) View.GONE else View.VISIBLE
            tvSettingsHeader.text = if (isVisible) "تنظیمات پیشرفته ▾" else "تنظیمات پیشرفته ▴"
        }

        btnToggle.setOnClickListener {
            val serviceIntent = Intent(this, ProxyService::class.java)
            if (ProxyService.isRunning) {
                stopService(serviceIntent)
            } else {
                ContextCompat.startForegroundService(this, serviceIntent)
            }
            btnToggle.postDelayed({ updateUi() }, 300)
        }

        btnCopyProxy.setOnClickListener {
            val ip = ProxyConfig.getLocalHotspotIp()
            val port = ProxyConfig.getPort(this)
            if (ip != null) {
                copyToClipboard("SmartProxy", "$ip:$port")
                Toast.makeText(this, "کپی شد: $ip:$port", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "هات‌اسپات روشن نیست", Toast.LENGTH_SHORT).show()
            }
        }

        btnCopyPac.setOnClickListener {
            val ip = ProxyConfig.getLocalHotspotIp()
            val port = ProxyConfig.getPort(this)
            if (ip != null) {
                val url = "http://$ip:$port/proxy.pac"
                copyToClipboard("SmartProxyPAC", url)
                Toast.makeText(this, "لینک PAC کپی شد", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "هات‌اسپات روشن نیست", Toast.LENGTH_SHORT).show()
            }
        }

        btnApplyNlRule.setOnClickListener {
            val ruleText = etNlRule.text.toString().trim()
            if (ruleText.isEmpty()) {
                Toast.makeText(this, "لطفاً یک قانون وارد کنید", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnApplyNlRule.isEnabled = false
            tvActiveRulesSummary.text = "در حال تحلیل قانون..."
            aiExecutor.execute {
                val result = SmartAiEngine.parseAndApplyNaturalLanguageRule(this, ruleText)
                runOnUiThread {
                    btnApplyNlRule.isEnabled = true
                    tvActiveRulesSummary.text = result.summary
                    updateAiSummaries()
                    Toast.makeText(this, "قوانین هوشمند اعمال شد", Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnResetLearning.setOnClickListener {
            SmartAiEngine.clearLearning(this)
            etNlRule.setText("")
            tvActiveRulesSummary.text = "قوانین به حالت پیش‌فرض بازگشتند."
            updateAiSummaries()
            Toast.makeText(this, "حافظه یادگیری پاک شد", Toast.LENGTH_SHORT).show()
        }

        btnRunDoctor.setOnClickListener {
            btnRunDoctor.isEnabled = false
            tvDoctorOutput.text = "در حال بررسی لایه‌های شبکه و لاگ‌ها..."
            aiExecutor.execute {
                val diagnosis = SmartAiEngine.runNetworkDoctor(this)
                runOnUiThread {
                    btnRunDoctor.isEnabled = true
                    tvDoctorOutput.text = diagnosis
                }
            }
        }

        btnSaveSettings.setOnClickListener {
            val port = etPort.text.toString().toIntOrNull() ?: 8080
            val threshold = etAnomalyThreshold.text.toString().toIntOrNull() ?: 2048
            ProxyConfig.save(
                context = this,
                port = port,
                killSwitch = switchKillSwitch.isChecked,
                authEnabled = switchAuth.isChecked,
                username = etUsername.text.toString().trim(),
                password = etPassword.text.toString(),
                anomalyThresholdKb = threshold,
                geminiApiKey = etGeminiKey.text.toString()
            )
            Toast.makeText(this, "تنظیمات ذخیره شد", Toast.LENGTH_SHORT).show()
            updateUi()
        }
    }

    private fun loadSettings() {
        switchKillSwitch.isChecked = ProxyConfig.isKillSwitchEnabled(this)
        etPort.setText(ProxyConfig.getPort(this).toString())
        etAnomalyThreshold.setText(ProxyConfig.getAnomalyThresholdKb(this).toString())
        switchAuth.isChecked = ProxyConfig.isAuthEnabled(this)
        etUsername.setText(ProxyConfig.getUsername(this))
        etPassword.setText(ProxyConfig.getPassword(this))
        etGeminiKey.setText(ProxyConfig.getGeminiApiKey(this))
        etNlRule.setText(ProxyConfig.getLastNlRule(this))
        updateAiSummaries()
    }

    override fun onResume() {
        super.onResume()
        handler.post(uiTicker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(uiTicker)
    }

    override fun onDestroy() {
        aiExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun updateAiSummaries() {
        val directCount = ProxyConfig.getDirectDomains(this).size
        val proxyCount = ProxyConfig.getProxyDomains(this).size
        val stopHour = ProxyConfig.getAutoStopHour(this)
        val stopText = if (stopHour in 0..23) " | خاموشی خودکار: $stopHour:00" else ""
        tvLearnedDomains.text = "دامنه‌های فعال Auto-PAC: $directCount مستقیم | $proxyCount پروکسی$stopText"
    }

    private fun updateUi() {
        val vpnActive = ProxyConfig.isVpnActive(this)
        val ip = ProxyConfig.getLocalHotspotIp()
        val port = ProxyConfig.getPort(this)

        if (ProxyService.isRunning) {
            btnToggle.text = "توقف اشتراک‌گذاری"
            if (vpnActive && ip != null) {
                tvStatus.text = "وضعیت: فعال و آماده"
                tvStatus.setTextColor(Color.parseColor("#2E7D32"))
            } else {
                tvStatus.text = "وضعیت: فعال (نیاز به بررسی VPN یا هات‌اسپات)"
                tvStatus.setTextColor(Color.parseColor("#EF6C00"))
            }
        } else {
            btnToggle.text = "شروع اشتراک‌گذاری"
            tvStatus.text = "وضعیت: متوقف"
            tvStatus.setTextColor(Color.parseColor("#757575"))
        }

        tvVpnStatus.text = if (vpnActive) "وضعیت VPN: متصل ✓" else "وضعیت VPN: قطع ✗"
        tvIpInfo.text = if (ip != null) "آدرس پروکسی: $ip:$port" else "آدرس پروکسی: هات‌اسپات را روشن کنید"
        tvPacInfo.text = if (ip != null) "لینک هوشمند PAC: http://$ip:$port/proxy.pac" else "لینک هوشمند PAC: ---"

        val conns = ProxyService.activeConnections.get()
        val speed = ProxyConfig.formatBytes(ProxyService.currentSpeedBytesPerSec)
        val total = ProxyConfig.formatBytes(ProxyService.totalBytes.get())
        tvLiveStats.text = "اتصالات فعال: $conns | سرعت: $speed/s | کل مصرف: $total"

        val anomaly = SmartAiEngine.currentAnomaly
        tvAnomalyStatus.text = anomaly.message
        tvAnomalyStatus.setTextColor(
            when (anomaly.level) {
                2 -> Color.parseColor("#C62828")
                1 -> Color.parseColor("#EF6C00")
                else -> Color.parseColor("#2E7D32")
            }
        )
        updateAiSummaries()
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}
