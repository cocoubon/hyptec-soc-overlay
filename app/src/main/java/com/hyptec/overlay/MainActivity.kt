package com.hyptec.overlay

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var diagText: TextView
    private lateinit var socInput: EditText
    private lateinit var whInput: EditText
    private lateinit var manualCheck: CheckBox
    private lateinit var headerInput: EditText
    private lateinit var pidInput: EditText

    private val diagHandler = Handler(Looper.getMainLooper())
    private val diagRunnable = object : Runnable {
        override fun run() {
            refreshDiagText()
            diagHandler.postDelayed(this, 1500L)
        }
    }

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) {
            openInAppBluetoothPicker()
        } else {
            Toast.makeText(this, "ต้องอนุญาตสิทธิ์ Bluetooth เพื่อสแกน OBD", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 56, 40, 48)
        }
        scroll.addView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left + 32, bars.top + 24, bars.right + 32, bars.bottom + 32)
            insets
        }

        val btnScanBt = Button(this).apply {
            text = "สแกนและเลือกช่อง BLUETOOTH (ในแอป)"
            setOnClickListener { ensureBtPermissionsAndPick() }
        }

        val btnNotif = Button(this).apply {
            text = "เปิดสิทธิ์ NOTIFICATION ACCESS"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        val btnOverlayPerm = Button(this).apply {
            text = "เปิดสิทธิ์ OVERLAY (ทับหน้าจอ)"
            setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        }

        val btnStart = Button(this).apply {
            text = "เริ่ม OVERLAY + เชื่อมต่อ OBD (READ-ONLY)"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "กรุณาเปิดสิทธิ์ Overlay ก่อน", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val intent = Intent(this@MainActivity, OverlayService::class.java).apply {
                    putExtra(OverlayService.EXTRA_AUTO_STARTED, false)
                }
                ContextCompat.startForegroundService(this@MainActivity, intent)
            }
        }

        val btnStop = Button(this).apply {
            text = "หยุด OVERLAY"
            setOnClickListener {
                stopService(Intent(this@MainActivity, OverlayService::class.java))
            }
        }

        val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
        val savedSoc = prefs.getFloat("current_soc", 52.0f)
        val savedWh = prefs.getFloat("wh_per_km", 145.0f)
        val savedManualEnabled = prefs.getBoolean("manual_override_enabled", false)

        val lblManual = TextView(this).apply {
            text = "ตั้งค่า SOC / Wh/km (ถ้าไม่เปิดใช้ จะเข้าโหมด Probe ATSH + PID)"
            setPadding(0, 28, 0, 8)
        }

        socInput = EditText(this).apply {
            hint = "SOC เริ่มต้น (%) เช่น 61.0"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(String.format(Locale.US, "%.1f", savedSoc))
        }

        whInput = EditText(this).apply {
            hint = "Wh/km เช่น 207 (จาก 20.7 kWh/100km)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(String.format(Locale.US, "%.0f", savedWh))
        }

        manualCheck = CheckBox(this).apply {
            text = "ล็อกใช้ค่าที่กรอกเอง (ไม่ให้ OBD Probe ทับ)"
            isChecked = savedManualEnabled
        }

        val btnSaveManual = Button(this).apply {
            text = "บันทึก SOC / Wh/km และอัปเดต Overlay"
            setOnClickListener { saveManualTelemetry() }
        }

        val lblProbe = TextView(this).apply {
            text = "ทดสอบส่ง ATSH + PID เอง (โหมด Probe)"
            setPadding(0, 24, 0, 8)
        }

        headerInput = EditText(this).apply {
            hint = "Header (เช่น 7E3, 7DF, 7E4)"
            setText(prefs.getString("custom_probe_header", "7E3"))
        }

        pidInput = EditText(this).apply {
            hint = "PID / UDS (เช่น 220101, 015B)"
            setText(prefs.getString("custom_probe_pid", "220101"))
        }

        val btnSendProbe = Button(this).apply {
            text = "ส่ง ATSH + PID ทดสอบ"
            setOnClickListener { triggerCustomProbe() }
        }

        diagText = TextView(this).apply {
            setPadding(0, 20, 0, 0)
            text = "OBD Diag: รอข้อมูล..."
        }

        root.addView(btnScanBt)
        root.addView(btnNotif)
        root.addView(btnOverlayPerm)
        root.addView(btnStart)
        root.addView(btnStop)
        root.addView(lblManual)
        root.addView(socInput)
        root.addView(whInput)
        root.addView(manualCheck)
        root.addView(btnSaveManual)
        root.addView(lblProbe)
        root.addView(headerInput)
        root.addView(pidInput)
        root.addView(btnSendProbe)
        root.addView(diagText)

        setContentView(scroll)
        refreshDiagText()
    }

    override fun onResume() {
        super.onResume()
        diagHandler.post(diagRunnable)
    }

    override fun onPause() {
        diagHandler.removeCallbacks(diagRunnable)
        super.onPause()
    }

    private fun saveManualTelemetry() {
        val soc = socInput.text.toString().toDoubleOrNull()
        val wh = whInput.text.toString().toDoubleOrNull()
        if (soc == null || soc !in 0.0..100.0) {
            Toast.makeText(this, "กรอก SOC ให้ถูกต้อง (0-100)", Toast.LENGTH_SHORT).show()
            return
        }
        if (wh == null || wh !in 30.0..800.0) {
            Toast.makeText(this, "กรอก Wh/km ให้ถูกต้อง (30-800)", Toast.LENGTH_SHORT).show()
            return
        }

        getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
            .edit()
            .putFloat("current_soc", soc.toFloat())
            .putFloat("wh_per_km", wh.toFloat())
            .putBoolean("manual_override_enabled", manualCheck.isChecked)
            .apply()

        if (Settings.canDrawOverlays(this)) {
            val intent = Intent(this, OverlayService::class.java).apply {
                putExtra(OverlayService.EXTRA_AUTO_STARTED, true)
            }
            ContextCompat.startForegroundService(this, intent)
        }
        Toast.makeText(this, "บันทึก SOC ${soc}% · ${wh.toInt()} Wh/km แล้ว", Toast.LENGTH_SHORT).show()
    }

    private fun triggerCustomProbe() {
        val header = headerInput.text.toString().trim().uppercase()
        val pid = pidInput.text.toString().trim().uppercase()
        if (header.isEmpty() || pid.isEmpty()) {
            Toast.makeText(this, "กรอก Header และ PID ก่อน", Toast.LENGTH_SHORT).show()
            return
        }

        getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("custom_probe_header", header)
            .putString("custom_probe_pid", pid)
            .putBoolean("manual_override_enabled", false)
            .apply()
        manualCheck.isChecked = false

        val intent = Intent(this, OverlayService::class.java).apply {
            putExtra(OverlayService.EXTRA_PROBE_HEADER, header)
            putExtra(OverlayService.EXTRA_PROBE_PID, pid)
        }
        ContextCompat.startForegroundService(this, intent)
        Toast.makeText(this, "ส่ง Probe AT SH $header / $pid แล้ว", Toast.LENGTH_SHORT).show()
    }

    private fun refreshDiagText() {
        val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
        val status = prefs.getString("last_obd_status", "-") ?: "-"
        val raw = prefs.getString("last_obd_raw", "-") ?: "-"
        val mode = if (prefs.getBoolean("manual_override_enabled", false)) "MANUAL" else "ATSH+PID PROBE"
        diagText.text = "Mode: $mode | Last: $status\nRaw: $raw"
    }

    private fun ensureBtPermissionsAndPick() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            openInAppBluetoothPicker()
        } else {
            btPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun openInAppBluetoothPicker() {
        BleDevicePickerDialog.show(this) { picked ->
            getSharedPreferences("hyptec_prefs", MODE_PRIVATE)
                .edit()
                .putString("selected_obd_address", picked.device.address)
                .putBoolean("selected_obd_is_ble", picked.isBle)
                .apply()

            val intent = Intent(this, OverlayService::class.java).apply {
                putExtra(OverlayService.EXTRA_TARGET_ADDRESS, picked.device.address)
                putExtra(OverlayService.EXTRA_TARGET_IS_BLE, picked.isBle)
            }
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(this, "เลือก ${picked.label}", Toast.LENGTH_SHORT).show()
        }
    }
}
