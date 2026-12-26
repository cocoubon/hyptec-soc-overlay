package com.hyptec.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.package com.hyptec.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.IBinder
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var badgeView: TextView
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var bleClient: BleObdReadOnlyClient

    private var overlayAdded = false
    private var bleConnectAttempted = false

    private var currentSoc = 52.0
    private var whPerKm = 145.0
    private var remainingKm = 0.0
    private var bleConnected = false
    private var activeSource: TelemetrySource = TelemetrySource.MANUAL

    private val routeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_UPDATE_ROUTE -> {
                    remainingKm = intent.getDoubleExtra(EXTRA_REMAINING_KM, remainingKm)
                    refreshBadge()
                }
                ACTION_CLEAR_ROUTE -> {
                    remainingKm = 0.0
                    badgeView.text = "SOC ${formatSoc(currentSoc)}% · รอเริ่มนำทาง"
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun onCreate() {
        super.onCreate()
        startForeground(101, buildForegroundNotification())

        reloadPrefs()

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        badgeView = createThemedBadgeView(currentUiContext())

        // วางขอบล่างของกล่องให้อยู่เหนือแถบนำทางด้านล่างของ Google Maps
        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dpToPx(112)
        }

        runCatching {
            windowManager.addView(badgeView, layoutParams)
            overlayAdded = true
        }

        ContextCompat.registerReceiver(
            this,
            routeReceiver,
            IntentFilter().apply {
                addAction(ACTION_UPDATE_ROUTE)
                addAction(ACTION_CLEAR_ROUTE)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        bleClient = BleObdReadOnlyClient(this) { soc, wh, connected ->
            bleConnected = connected
            activeSource = if (connected) TelemetrySource.OBD else TelemetrySource.MANUAL
            var changed = false
            val prefsEditor = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE).edit()
            if (soc != null && soc in 0.0..100.0) {
                currentSoc = soc
                prefsEditor.putFloat("current_soc", soc.toFloat())
                changed = true
            }
            if (wh != null && wh in 50.0..500.0) {
                whPerKm = wh
                prefsEditor.putFloat("wh_per_km", wh.toFloat())
                changed = true
            }
            if (changed) prefsEditor.apply()
            refreshBadge()
        }

        connectSelectedObdIfNeeded()
        refreshBadge()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        reloadPrefs()
        val address = intent?.getStringExtra(EXTRA_TARGET_ADDRESS)
        if (!address.isNullOrBlank()) {
            bleConnectAttempted = false
            connectAddress(address)
        } else {
            connectSelectedObdIfNeeded()
        }
        refreshBadge()
        return START_STICKY
    }

    private fun reloadPrefs() {
        val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
        currentSoc = prefs.getFloat("current_soc", 52.0f).toDouble()
        whPerKm = prefs.getFloat("wh_per_km", 145.0f).toDouble()
    }

    @SuppressLint("MissingPermission")
    private fun connectSelectedObdIfNeeded() {
        if (bleConnected || bleConnectAttempted) return
        val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
        val savedAddr = prefs.getString("selected_obd_address", null)
        if (!savedAddr.isNullOrBlank()) {
            bleConnectAttempted = true
            connectAddress(savedAddr)
        } else {
            bleConnectAttempted = true
            bleClient.scanAndConnect()
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectAddress(address: String) {
        val btManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        val device = btManager.adapter?.getRemoteDevice(address)
        if (device != null) {
            bleClient.disconnect()
            bleClient.connect(device)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!overlayAdded) return
        val oldText = badgeView.text
        val themedCtx = createConfigurationContext(newConfig)
        val newBadge = createThemedBadgeView(themedCtx).apply { text = oldText }
        runCatching {
            windowManager.removeView(badgeView)
            badgeView = newBadge
            windowManager.addView(badgeView, layoutParams)
        }
    }

    private fun currentUiContext(): Context {
        val config = Configuration(resources.configuration)
        return createConfigurationContext(config)
    }

    private fun createThemedBadgeView(uiContext: Context): TextView {
        val textColor = ContextCompat.getColor(uiContext, R.color.overlay_text)
        val bgDrawable = ContextCompat.getDrawable(uiContext, R.drawable.bg_maps_overlay_pill)
        return TextView(uiContext).apply {
            background = bgDrawable
            setTextColor(textColor)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dpToPx(14), dpToPx(7), dpToPx(14), dpToPx(7))
            elevation = dpToPx(4).toFloat()
            text = "SOC --%"
        }
    }

    private fun refreshBadge() {
        val arrival = SocCalculator.estimateArrivalSoc(currentSoc, remainingKm, whPerKm)
        val sourceTag = when (activeSource) {
            TelemetrySource.OBD -> "[BLE]"
            TelemetrySource.CLOUD_RELAY -> "[CLOUD]"
            TelemetrySource.MANUAL -> "[MANUAL]"
        }
        val whInt = whPerKm.toInt()
        val line = if (remainingKm > 0.0) {
            "SOC ${formatSoc(currentSoc)}% · ถึง ~${formatSoc(arrival)}% · $whInt Wh/km $sourceTag"
        } else {
            "SOC ${formatSoc(currentSoc)}% · $whInt Wh/km $sourceTag"
        }
        badgeView.post {
            badgeView.text = line
        }
    }

    private fun formatSoc(value: Double): String {
        return String.format(Locale.US, "%.1f", value)
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun buildForegroundNotification(): Notification {
        val channelId = "hyptec_overlay_channel"
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        mgr.createNotificationChannel(
            NotificationChannel(channelId, "Hyptec Overlay", NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Hyptec SOC Overlay กำลังทำงาน")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(routeReceiver) }
        bleClient.disconnect()
        bleConnectAttempted = false
        if (overlayAdded) {
            runCatching { windowManager.removeView(badgeView) }
            overlayAdded = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_UPDATE_ROUTE = "com.hyptec.overlay.ACTION_UPDATE_ROUTE"
        const val ACTION_CLEAR_ROUTE = "com.hyptec.overlay.ACTION_CLEAR_ROUTE"
        const val EXTRA_REMAINING_KM = "extra_remaining_km"
        const val EXTRA_AUTO_STARTED = "extra_auto_started"
        const val EXTRA_TARGET_ADDRESS = "extra_target_address"
        const val EXTRA_TARGET_IS_BLE = "extra_target_is_ble"
    }
}
graphics.PixelFormat
import android.graphics.Typeface
import android.os.IBinder
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var badgeView: TextView
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var bleClient: BleObdReadOnlyClient

    private var overlayAdded = false
    private var bleConnectAttempted = false

    private var currentSoc = 52.0
    private var whPerKm = 175.0
    private var remainingKm = 0.0
    private var bleConnected = false
    private var activeSource: TelemetrySource = TelemetrySource.MANUAL

    private val routeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_UPDATE_ROUTE -> {
                    remainingKm = intent.getDoubleExtra(EXTRA_REMAINING_KM, remainingKm)
                    refreshBadge()
                }
                ACTION_CLEAR_ROUTE -> {
                    remainingKm = 0.0
                    badgeView.text = "รอเริ่มนำทาง"
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun onCreate() {
        super.onCreate()
        startForeground(101, buildForegroundNotification())

        reloadPrefs()

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        badgeView = createThemedBadgeView(currentUiContext())

        val previousOffsetPx = dpToPx(102) + 5
        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (previousOffsetPx * 0.2f).toInt()
        }

        runCatching {
            windowManager.addView(badgeView, layoutParams)
            overlayAdded = true
        }

        ContextCompat.registerReceiver(
            this,
            routeReceiver,
            IntentFilter().apply {
                addAction(ACTION_UPDATE_ROUTE)
                addAction(ACTION_CLEAR_ROUTE)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        bleClient = BleObdReadOnlyClient(this) { soc, wh, connected ->
            bleConnected = connected
            activeSource = if (connected) TelemetrySource.OBD else TelemetrySource.MANUAL
            if (soc != null) currentSoc = soc
            if (wh != null && wh > 0) whPerKm = wh
            refreshBadge()
        }

        connectSelectedObdIfNeeded()
        refreshBadge()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        reloadPrefs()
        val address = intent?.getStringExtra(EXTRA_TARGET_ADDRESS)
        if (!address.isNullOrBlank()) {
            bleConnectAttempted = false
            connectAddress(address)
        } else {
            connectSelectedObdIfNeeded()
        }
        refreshBadge()
        return START_STICKY
    }

    private fun reloadPrefs() {
        val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
        currentSoc = prefs.getFloat("current_soc", 52.0f).toDouble()
        whPerKm = prefs.getFloat("wh_per_km", 175.0f).toDouble()
    }

    @SuppressLint("MissingPermission")
    private fun connectSelectedObdIfNeeded() {
        if (bleConnected || bleConnectAttempted) return
        val prefs = getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
        val savedAddr = prefs.getString("selected_obd_address", null)
        if (!savedAddr.isNullOrBlank()) {
            bleConnectAttempted = true
            connectAddress(savedAddr)
        } else {
            bleConnectAttempted = true
            bleClient.scanAndConnect()
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectAddress(address: String) {
        val btManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        val device = btManager.adapter?.getRemoteDevice(address)
        if (device != null) {
            bleClient.disconnect()
            bleClient.connect(device)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!overlayAdded) return
        val oldText = badgeView.text
        val themedCtx = createConfigurationContext(newConfig)
        val newBadge = createThemedBadgeView(themedCtx).apply { text = oldText }
        runCatching {
            windowManager.removeView(badgeView)
            badgeView = newBadge
            windowManager.addView(badgeView, layoutParams)
        }
    }

    private fun currentUiContext(): Context {
        val config = Configuration(resources.configuration)
        return createConfigurationContext(config)
    }

    private fun createThemedBadgeView(uiContext: Context): TextView {
        val textColor = ContextCompat.getColor(uiContext, R.color.overlay_text)
        val bgDrawable = ContextCompat.getDrawable(uiContext, R.drawable.bg_maps_overlay_pill)
        return TextView(uiContext).apply {
            background = bgDrawable
            setTextColor(textColor)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dpToPx(16), dpToPx(8), dpToPx(16), dpToPx(8))
            elevation = dpToPx(4).toFloat()
            text = "รอข้อมูล SOC"
        }
    }

    private fun refreshBadge() {
        val arrival = SocCalculator.estimateArrivalSoc(currentSoc, remainingKm, whPerKm)
        val sourceTag = when (activeSource) {
            TelemetrySource.OBD -> "[BLE]"
            TelemetrySource.CLOUD_RELAY -> "[CLOUD]"
            TelemetrySource.MANUAL -> "[MANUAL]"
        }
        badgeView.post {
            badgeView.text = SocCalculator.formatArrivalSocWithWh(arrival, whPerKm, bleConnected) + " $sourceTag"
        }
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun buildForegroundNotification(): Notification {
        val channelId = "hyptec_overlay_channel"
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        mgr.createNotificationChannel(
            NotificationChannel(channelId, "Hyptec Overlay", NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Hyptec SOC Overlay กำลังทำงาน")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(routeReceiver) }
        bleClient.disconnect()
        bleConnectAttempted = false
        if (overlayAdded) {
            runCatching { windowManager.removeView(badgeView) }
            overlayAdded = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_UPDATE_ROUTE = "com.hyptec.overlay.ACTION_UPDATE_ROUTE"
        const val ACTION_CLEAR_ROUTE = "com.hyptec.overlay.ACTION_CLEAR_ROUTE"
        const val EXTRA_REMAINING_KM = "extra_remaining_km"
        const val EXTRA_AUTO_STARTED = "extra_auto_started"
        const val EXTRA_TARGET_ADDRESS = "extra_target_address"
        const val EXTRA_TARGET_IS_BLE = "extra_target_is_ble"
    }
}
