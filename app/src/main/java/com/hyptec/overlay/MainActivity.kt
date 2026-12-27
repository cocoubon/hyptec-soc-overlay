package com.hyptec.overlay

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var etSoc: EditText
    private lateinit var etWhPerKm: EditText
    private lateinit var cbLockManual: CheckBox
    private lateinit var tvDiagStatus: TextView

    private var loginDialog: Dialog? = null

    private val allowedHosts = setOf(
        "gac-international.com",
        "gac-api.com",
        "mygac.com"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etSoc = findViewById(R.id.etSoc)
        etWhPerKm = findViewById(R.id.etWhPerKm)
        cbLockManual = findViewById(R.id.cbLockManual)
        tvDiagStatus = findViewById(R.id.tvDiagStatus)

        loadSavedTelemetryToUi()

        findViewById<Button>(R.id.btnSaveManual).setOnClickListener {
            saveManualAndUpdateOverlay()
        }

        findViewById<Button>(R.id.btnOpenCloudWebLogin).setOnClickListener {
            openCloudLoginWebView()
        }

        findViewById<Button>(R.id.btnClearCloudSession).setOnClickListener {
            clearWebViewSessionAndDisableCloud()
        }
    }

    private fun loadSavedTelemetryToUi() {
        val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
        val soc = prefs.getFloat("current_soc", 57.9f)
        val wh = prefs.getFloat("wh_per_km", 173f)
        val locked = prefs.getBoolean("manual_override_enabled", true)
        val cloudActive = prefs.getBoolean("cloud_active", false)

        etSoc.setText(soc.toString())
        etWhPerKm.setText(wh.toInt().toString())
        cbLockManual.isChecked = locked
        tvDiagStatus.text = if (cloudActive) {
            "Mode: WEB_SESSION_ACTIVE (no raw token stored)"
        } else {
            "Mode: MANUAL_SAFE"
        }
    }

    private fun saveManualAndUpdateOverlay() {
        val soc = etSoc.text.toString().toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: 57.9
        val wh = etWhPerKm.text.toString().toDoubleOrNull()?.coerceIn(30.0, 800.0) ?: 173.0
        val lockManual = cbLockManual.isChecked

        getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
            .edit()
            .putFloat("current_soc", soc.toFloat())
            .putFloat("wh_per_km", wh.toFloat())
            .putBoolean("manual_override_enabled", lockManual)
            .remove("cloud_token")
            .remove("cloud_refresh_token")
            .remove("cloud_main_token")
            .remove("cloud_main_refresh_token")
            .remove("cloud_backup_json")
            .apply()

        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_UPDATE_CLOUD_TELEMETRY
            putExtra(OverlayService.EXTRA_CLOUD_SOC, soc)
            putExtra(OverlayService.EXTRA_CLOUD_WH_PER_KM, wh)
        }
        ContextCompat.startForegroundService(this, intent)
        tvDiagStatus.text = "Saved MANUAL: SOC $soc% · ${wh.toInt()} Wh/km"
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openCloudLoginWebView() {
        loginDialog?.dismiss()

        val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        val webView = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

            // ไม่เปิดเผย/ดึง token ดิบผ่าน JS bridge เพื่อลดความเสี่ยงการรั่วไหล
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val host = request?.url?.host?.lowercase().orEmpty()
                    val allowed = allowedHosts.any { host == it || host.endsWith(".$it") }
                    return !allowed
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (url?.contains("home", ignoreCase = true) == true ||
                        url?.contains("vehicle", ignoreCase = true) == true
                    ) {
                        markWebSessionReady()
                    }
                }
            }

            // ปรับ URL ให้ตรงกับพอร์ทัลล็อกอินทางการของภูมิภาคที่ใช้งาน
            loadUrl("https://mygac.com/")
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, false)
        }

        dialog.setContentView(webView)
        dialog.setOnDismissListener {
            webView.stopLoading()
            webView.destroy()
        }
        loginDialog = dialog
        dialog.show()
    }

    private fun markWebSessionReady() {
        getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("cloud_active", true)
            .putBoolean("manual_override_enabled", false)
            .apply()

        tvDiagStatus.text = "WebView login detected (cookie-managed, no raw token saved)"
        loginDialog?.dismiss()
    }

    private fun clearWebViewSessionAndDisableCloud() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()

        getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("cloud_active", false)
            .putBoolean("manual_override_enabled", true)
            .remove("cloud_token")
            .remove("cloud_refresh_token")
            .remove("cloud_main_token")
            .remove("cloud_main_refresh_token")
            .remove("cloud_backup_json")
            .apply()

        tvDiagStatus.text = "Session cleared · Back to MANUAL"
    }

    override fun onDestroy() {
        loginDialog?.dismiss()
        loginDialog = null
        super.onDestroy()
    }
}
