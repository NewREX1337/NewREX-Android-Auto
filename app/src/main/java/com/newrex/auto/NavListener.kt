// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Google Maps yol tarifi göstergede: Maps'in yol tarifi bildirimi okunur (sıradaki dönüş oku, mesafe, sokak,
 * varış süresi). Sadece Google Maps'in bildirimine bakılır; başka hiçbir bildirim okunmaz, hiçbir şey saklanmaz
 * ya da gönderilmez. Kullanıcı telefonda bir kez "bildirim erişimi" izni verir.
 */
class NavListener : NotificationListenerService() {

    data class Nav(val distance: String, val instruction: String, val eta: String, val arrow: Bitmap?)

    companion object {
        private val MAPS = setOf("com.google.android.apps.maps", "com.google.android.apps.mapslite")
        val nav = MutableStateFlow<Nav?>(null)

        fun enabled(c: Context): Boolean {
            val flat = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.split(':').any { ComponentName.unflattenFromString(it)?.let { cn -> cn.packageName == c.packageName } == true }
        }

        /** İzin ekranını açar (Android 11+ doğrudan NewREX'in satırı). */
        fun openSettings(c: Context) {
            val cn = ComponentName(c, NavListener::class.java)
            val detail = android.content.Intent("android.settings.NOTIFICATION_LISTENER_DETAIL_SETTINGS")
                .putExtra("android.provider.extra.NOTIFICATION_LISTENER_COMPONENT_NAME", cn.flattenToString())
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { c.startActivity(detail) }.onFailure {
                runCatching { c.startActivity(android.content.Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
    }

    override fun onListenerConnected() {
        runCatching { activeNotifications?.filter { it.packageName in MAPS }?.forEach { read(it) } }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName in MAPS) read(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName in MAPS && isNav(sbn.notification)) nav.value = null
    }

    override fun onListenerDisconnected() { nav.value = null }

    private fun iconBitmap(n: Notification): Bitmap? {
        return try {
            val icon = n.getLargeIcon() ?: return null
            val d = icon.loadDrawable(this) ?: return null
            val w = d.intrinsicWidth.coerceIn(1, 256)
            val h = d.intrinsicHeight.coerceIn(1, 256)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val cv = android.graphics.Canvas(bmp)
            d.setBounds(0, 0, w, h)
            d.draw(cv)
            bmp
        } catch (e: Exception) { null }
    }

    /** Yol tarifi bildirimi: sürekli (ongoing) ve navigasyon kategorisinde. */
    private fun isNav(n: Notification) =
        n.category == Notification.CATEGORY_NAVIGATION || (n.flags and Notification.FLAG_ONGOING_EVENT) != 0

    private fun read(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (!isNav(n)) return
        val e = n.extras ?: return
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val sub = e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty().trim()
        if (title.isBlank() && text.isBlank()) return
        val arrow = iconBitmap(n)
        nav.value = Nav(title, text, sub, arrow)
    }
}
