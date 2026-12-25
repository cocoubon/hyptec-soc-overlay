package com.hyptec.overlay

import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class MapsNotificationListener : NotificationListenerService() {

    private val distanceRegex = Regex("""(\d+(?:\.\d+)?)\s*(?:กม\.|km)""", RegexOption.IGNORE_CASE)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.google.android.apps.maps") return

        val extras = sbn.notification.extras
        val combined = listOfNotNull(
            extras.getCharSequence("android.title")?.toString(),
            extras.getCharSequence("android.text")?.toString(),
            extras.getCharSequence("android.subText")?.toString(),
            extras.getCharSequence("android.bigText")?.toString()
        ).joinToString(" ")

        val match = distanceRegex.find(combined) ?: return
        val remainingKm = match.groupValues[1].toDoubleOrNull() ?: return

        sendBroadcast(Intent(OverlayService.ACTION_UPDATE_ROUTE).apply {
            setPackage(packageName)
            putExtra(OverlayService.EXTRA_REMAINING_KM, remainingKm)
        })
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == "com.google.android.apps.maps") {
            sendBroadcast(Intent(OverlayService.ACTION_CLEAR_ROUTE).apply {
                setPackage(packageName)
            })
        }
    }
}
