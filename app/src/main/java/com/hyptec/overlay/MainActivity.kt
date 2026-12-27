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
import android.webkit.WebResourceRequest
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
            setOnClickListener {
