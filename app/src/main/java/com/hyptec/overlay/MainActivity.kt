package com.hyptec.overlay

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val ok = grants.values.all { it }
        if (ok) {
            openInAppBluetoothPicker()
        } else {
            Toast.makeText(this, "ต้องอนุญาตสิทธิ์ Bluetooth เพื่อสแกน OBD", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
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

        root.addView(btnScanBt)
        root.addView(btnNotif)
        root.addView(btnOverlayPerm)
        root.addView(btnStart)
        root.addView(btnStop)
        setContentView(root)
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
