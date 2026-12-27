package com.hyptec.overlay

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private var etSoc: EditText? = null
    private var etWhPerKm: EditText? = null
    private var cbLockManual: CheckBox? = null
    private var etCloudVin: EditText? = null
    private var etCloudJson: EditText? = null
    private var tvDiagStatus: TextView? = null

    private var loginDialog: Dialog? = null
    private var cloudClient: GacCloudClient? = null

    private val allowedHosts = setOf(
        "gac-international.com",
        "gac-api.com",
        "mygac.com"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layoutId = resources.getIdentifier("activity_main", "layout", packageName)
        if (layoutId != 0) {
            setContentView(layoutId)
            bindXmlViewsIfPresent()
        } else {
            setContentView(buildFallbackRootView())
        }

        ensureCloudControlsAttached()
        initCloudClient()
        loadSavedTelemetryToUi()
    }

    private fun idOf(name: String): Int = resources.getIdentifier(name, "id", packageName)

    private fun bindXmlViewsIfPresent() {
        etSoc = findViewById(idOf("etSoc"))
        etWhPerKm = findViewById(idOf("etWhPerKm"))
        cbLockManual = findViewById(idOf("cbLockManual"))
        etCloudVin = findViewById(idOf("etCloudVin"))
        etCloudJson = findViewById(idOf("etCloudJson"))
        tvDiagStatus = findViewById(idOf("tvDiagStatus"))

        findViewById<View?>(idOf("btnSaveManual"))?.setOnClickListener {
            saveManualAndUpdateOverlay()
        }
        findViewById<View?>(idOf("btnApplyCloudJson"))?.setOnClickListener {
            applyCloudJsonAndPoll()
        }
        findViewById<View?>(idOf("btnPollCloudNow"))?.setOnClickListener {
            pollCloudNow()
        }
        findViewById<View?>(idOf("btnClearCloudToken"))?.setOnClickListener {
            clearCloudTokenAndDisableCloud()
        }
    }

    private fun buildFallbackRootView(): View {
        val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 48, 36, 48)
        }

        val socInput = EditText(this).apply {
            hint = "SOC (%)"
            setText(prefs.getFloat("current_soc", 57.9f).toString())
        }
        val whInput = EditText(this).apply {
            hint = "Wh/km (สำรอง)"
            setText(prefs.getFloat("wh_per_km", 173f).toInt().toString())
        }
        val lockBox = CheckBox(this).apply {
            text = "ล็อกใช้ค่าที่กรอกเอง (ไม่ให้ Cloud/OBD ทับ)"
            isChecked = prefs.getBoolean("manual_override_enabled", false)
        }
        val saveBtn = Button(this).apply {
            text = "บันทึก SOC / Wh/km และอัปเดต Overlay"
            setOnClickListener { saveManualAndUpdateOverlay() }
        }
        val vinInput = EditText(this).apply {
            hint = "VIN (ถ้าใน JSON เป็น null)"
            setText(prefs.getString("cloud_vin", "").orEmpty())
        }
        val jsonInput = EditText(this).apply {
            hint = "วาง Backup JSON (token / refresh_token / region)"
            minLines = 3
            setText(prefs.getString("cloud_backup_json", "").orEmpty())
        }
        val applyJsonBtn = Button(this).apply {
            text = "ใช้ Token จาก JSON และเริ่มดึง Cloud"
            setOnClickListener { applyCloudJsonAndPoll() }
        }
        val pollBtn = Button(this).apply {
            text = "ดึงค่า Cloud เดี๋ยวนี้"
            setOnClickListener { pollCloudNow() }
        }
        val clearTokenBtn = Button(this).apply {
            text = "ล้าง Token / กลับเป็น MANUAL"
            setOnClickListener { clearCloudTokenAndDisableCloud() }
        }
        val statusView = TextView(this).apply {
            text = "Mode: READY"
        }

        etSoc = socInput
        etWhPerKm = whInput
        cbLockManual = lockBox
        etCloudVin = vinInput
        etCloudJson = jsonInput
        tvDiagStatus = statusView

        root.addView(socInput)
        root.addView(whInput)
        root.addView(lockBox)
        root.addView(saveBtn)
        root.addView(vinInput)
        root.addView(jsonInput)
        root.addView(applyJsonBtn)
        root.addView(pollBtn)
        root.addView(clearTokenBtn)
        root.addView(statusView)

        return ScrollView(this).apply { addView(root) }
    }

    private fun ensureCloudControlsAttached() {
        val openBtn = findViewById<Button?>(idOf("btnOpenCloudWebLogin"))
        val clearWebBtn = findViewById<Button?>(idOf("btnClearCloudSession"))

        openBtn?.setOnClickListener { openCloudLoginWebView() }
        clearWebBtn?.setOnClickListener { clearCloudTokenAndDisableCloud() }

        val content = findViewById<ViewGroup?>(android.R.id.content)?.getChildAt(0) as? ViewGroup
        val container = (content as? LinearLayout)
            ?: (content as? ScrollView)?.getChildAt(0) as? LinearLayout
            ?: return

        if (etCloudVin == null) {
            etCloudVin = EditText(this).apply {
                hint = "VIN (ถ้าใน JSON เป็น null)"
            }
            container.addView(etCloudVin)
        }
        if (etCloudJson == null) {
            etCloudJson = EditText(this).apply {
                hint = "วาง Backup JSON (token / refresh_token / region)"
                minLines = 3
            }
            container.addView(etCloudJson)
        }
        if (findViewById<View?>(idOf("btnApplyCloudJson")) == null) {
            container.addView(Button(this).apply {
                text = "ใช้ Token จาก JSON และเริ่มดึง Cloud"
                setOnClickListener { applyCloudJsonAndPoll() }
            })
        }
        if (findViewById<View?>(idOf("btnPollCloudNow")) == null) {
            container.addView(Button(this).apply {
                text = "ดึงค่า Cloud เดี๋ยวนี้"
                setOnClickListener { pollCloudNow() }
            })
        }
        if (openBtn == null) {
            container.addView(Button(this).apply {
                text = "เปิดหน้าล็อกอิน GAC (WebView)"
                setOnClickListener { openCloudLoginWebView() }
            })
        }
        if (clearWebBtn == null && findViewById<View?>(idOf("btnClearCloudToken")) == null) {
            container.addView(Button(this).apply {
                text = "ล้าง Token / กลับเป็น MANUAL"
                setOnClickListener { clearCloudTokenAndDisableCloud() }
            })
        }
    }

    private fun initCloudClient() {
        cloudClient = GacCloudClient(this) { status, soc, wh ->
            runOnUiThread {
                val whText = wh?.toInt()?.toString() ?: "--"
                val socText = soc?.let { String.format("%.1f", it) } ?: "--"
                tvDiagStatus?.text = "Cloud: $status · SOC $socText% · $whText Wh/km"

                if (soc != null && soc in 0.0..100.0) {
                    val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
                    val locked = prefs.getBoolean("manual_override_enabled", false)
                    if (!locked) {
                        etSoc?.setText(String.format("%.1f", soc))
                        val fallbackWh = prefs.getFloat("wh_per_km", 173f).toDouble()
                        val effectiveWh = wh ?: fallbackWh
                        pushTelemetryToOverlay(soc, effectiveWh)
                    }
                }
            }
        }
    }

    private fun loadSavedTelemetryToUi() {
        val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
        val soc = prefs.getFloat("current_soc", 57.9f)
        val wh = prefs.getFloat("wh_per_km", 173f)
        val locked = prefs.getBoolean("manual_override_enabled", false)
        val cloudActive = prefs.getBoolean("cloud_active", false)
        val hasToken = !prefs.getString("cloud_token", "").isNullOrBlank()

        etSoc?.setText(soc.toString())
        etWhPerKm?.setText(wh.toInt().toString())
        cbLockManual?.isChecked = locked
        etCloudVin?.setText(prefs.getString("cloud_vin", "").orEmpty())
        etCloudJson?.setText(prefs.getString("cloud_backup_json", "").orEmpty())

        tvDiagStatus?.text = when {
            cloudActive && hasToken -> "Mode: CLOUD_TOKEN_ACTIVE"
            locked -> "Mode: MANUAL_LOCKED"
            else -> "Mode: MANUAL_READY"
        }

        if (cloudActive && hasToken) {
            cloudClient?.startPolling(45L)
        }
    }

    private fun applyCloudJsonAndPoll() {
        val rawJson = etCloudJson?.text?.toString()?.trim().orEmpty()
        val manualVin = etCloudVin?.text?.toString()?.trim().orEmpty()

        val client = cloudClient ?: return
        val saved = if (rawJson.isNotEmpty()) {
            client.saveBackupJson(rawJson)
        } else {
            !getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
                .getString("cloud_token", "").isNullOrBlank()
        }

        if (!saved) {
            tvDiagStatus?.text = "JSON ไม่ถูกต้องหรือไม่มี token"
            return
        }

        val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putBoolean("cloud_active", true)
            .putBoolean("manual_override_enabled", false)
        if (manualVin.isNotBlank()) {
            editor.putString("cloud_vin", manualVin)
        } else {
            runCatching {
                val jsonVin = JSONObject(rawJson).optString("vin", "")
                if (jsonVin.isNotBlank() && jsonVin != "null") {
                    editor.putString("cloud_vin", jsonVin)
                }
            }
        }
        editor.apply()

        cbLockManual?.isChecked = false
        tvDiagStatus?.text = "Saved Cloud JSON · Polling every 45s..."
        client.startPolling(45L)
    }

    private fun pollCloudNow() {
        val manualVin = etCloudVin?.text?.toString()?.trim().orEmpty()
        if (manualVin.isNotBlank()) {
            getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("cloud_vin", manualVin)
                .apply()
        }
        tvDiagStatus?.text = "Polling Cloud..."
        cloudClient?.fetchOnce()
    }

    private fun saveManualAndUpdateOverlay() {
        val soc = etSoc?.text?.toString()?.toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: 57.9
        val wh = etWhPerKm?.text?.toString()?.toDoubleOrNull()?.coerceIn(30.0, 800.0) ?: 173.0
        val lockManual = cbLockManual?.isChecked ?: true

        getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
            .edit()
            .putFloat("current_soc", soc.toFloat())
            .putFloat("wh_per_km", wh.toFloat())
            .putBoolean("manual_override_enabled", lockManual)
            .apply()

        pushTelemetryToOverlay(soc, wh)
        tvDiagStatus?.text = "Saved MANUAL: SOC $soc% · ${wh.toInt()} Wh/km"
    }

    private fun pushTelemetryToOverlay(soc: Double, whPerKm: Double) {
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_UPDATE_CLOUD_TELEMETRY
            putExtra(OverlayService.EXTRA_CLOUD_SOC, soc)
            putExtra(OverlayService.EXTRA_CLOUD_WH_PER_KM, whPerKm)
        }
        ContextCompat.startForegroundService(this, intent)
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
            settings.databaseEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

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
                        getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
                            .edit()
                            .putBoolean("cloud_active", true)
                            .apply()
                        tvDiagStatus?.text = "WebView session active"
                        loginDialog?.dismiss()
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        val code = error?.errorCode ?: -1
                        val desc = error?.description?.toString().orEmpty()
                        tvDiagStatus?.text = "WebView error ($code): $desc · ใช้ JSON/Token หรือ MANUAL แทน"
                        loginDialog?.dismiss()
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    super.onReceivedHttpError(view, request, errorResponse)
                    if (request?.isForMainFrame == true) {
                        val status = errorResponse?.statusCode ?: 0
                        tvDiagStatus?.text = "WebView HTTP $status · ใช้ JSON/Token หรือ MANUAL แทน"
                    }
                }
            }
            clearCache(false)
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

    private fun clearCloudTokenAndDisableCloud() {
        cloudClient?.stopPolling()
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

        etCloudJson?.setText("")
        cbLockManual?.isChecked = true
        tvDiagStatus?.text = "Token cleared · Back to MANUAL"
    }

    override fun onDestroy() {
        cloudClient?.stopPolling()
        loginDialog?.dismiss()
        loginDialog = null
        super.onDestroy()
    }
}
