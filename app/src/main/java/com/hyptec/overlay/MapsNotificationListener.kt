package com.hyptec.overlay

import android.app.Notification
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat

class MapsNotificationListener : NotificationListenerService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastRemainingKm: Double? = null
    private var overlayAutoStarted = false

    private val stopOverlayRunnable = Runnable {
        if (hasActiveMapsNavigation()) return@Runnable
        lastRemainingKm = null
        overlayAutoStarted = false
        sendBroadcast(Intent(OverlayService.ACTION_CLEAR_ROUTE).setPackage(packageName))
        runCatching {
            stopService(Intent(this, OverlayService::class.java))
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        syncWithCurrentNotifications()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName != GOOGLE_MAPS_PACKAGE) return
        handleMapsNotification(sbn.notification)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName != GOOGLE_MAPS_PACKAGE) return
        scheduleStopCheck()
    }

    private fun syncWithCurrentNotifications() {
        val activeMaps = runCatching { activeNotifications }
            .getOrNull()
            ?.firstOrNull { it.packageName == GOOGLE_MAPS_PACKAGE }

        if (activeMaps != null) {
            handleMapsNotification(activeMaps.notification)
        } else {
            scheduleStopCheck()
        }
    }

    private fun hasActiveMapsNavigation(): Boolean {
        val activeMaps = runCatching { activeNotifications }
            .getOrNull()
            ?.firstOrNull { it.packageName == GOOGLE_MAPS_PACKAGE }
            ?: return false

        val extras = activeMaps.notification.extras
        val combinedText = listOfNotNull(
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        ).joinToString(" ")

        return extractRemainingKm(combinedText) != null ||
            activeMaps.notification.category == Notification.CATEGORY_NAVIGATION
    }

    private fun handleMapsNotification(notification: Notification) {
        val extras = notification.extras
        val combinedText = listOfNotNull(
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        ).joinToString(" ")

        val km = extractRemainingKm(combinedText)
        val isNavigation = km != null || notification.category == Notification.CATEGORY_NAVIGATION

        if (!isNavigation) {
            scheduleStopCheck()
            return
        }

        mainHandler.removeCallbacks(stopOverlayRunnable)
        ensureOverlayStarted()

        if (km != null) {
            lastRemainingKm = km
            val updateIntent = Intent(OverlayService.ACTION_UPDATE_ROUTE)
                .setPackage(packageName)
                .putExtra(OverlayService.EXTRA_REMAINING_KM, km)
            sendBroadcast(updateIntent)
        }
    }

    private fun ensureOverlayStarted() {
        if (!Settings.canDrawOverlays(this)) return
        val intent = Intent(this, OverlayService::class.java)
            .putExtra(OverlayService.EXTRA_AUTO_STARTED, true)
        if (!overlayAutoStarted) {
            runCatching {
                ContextCompat.startForegroundService(this, intent)
                overlayAutoStarted = true
            }
        }
    }

    private fun scheduleStopCheck() {
        mainHandler.removeCallbacks(stopOverlayRunnable)
        mainHandler.postDelayed(stopOverlayRunnable, STOP_DEBOUNCE_MS)
    }

    private fun extractRemainingKm(text: String): Double? {
        if (text.isBlank()) return null
        val normalized = text.replace(",", "")

        val kmMatch = Regex("""(\d+(?:\.\d+)?)\s*(?:กม\.?|km\b)""", RegexOption.IGNORE_CASE)
            .find(normalized)
        if (kmMatch != null) {
            return kmMatch.groupValues[1].toDoubleOrNull()
        }

        val mMatch = Regex("""(\d+(?:\.\d+)?)\s*(?:ม\.?|m\b)""", RegexOption.IGNORE_CASE)
            .find(normalized)
        if (mMatch != null) {
            val meters = mMatch.groupValues[1].toDoubleOrNull() ?: return null
            return meters / 1000.0
        }

        return null
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(stopOverlayRunnable)
        super.onDestroy()
    }

    companion object {
        private const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"
        private const val STOP_DEBOUNCE_MS = 5000L
    }
}
