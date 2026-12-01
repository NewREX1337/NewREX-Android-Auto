// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.newrex.auto.data.Net
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Yeni sürüm var mı diye GitHub'daki son yayına bakar (en fazla birkaç saatte bir). Sadece herkese açık
 * yayın bilgisi okunur; telefondan hiçbir bilgi gönderilmez.
 */
object Updates {
    private const val API = "https://api.github.com/repos/NewREX1337/NewREX-Android-Auto/releases/latest"
    private const val PAGE = "https://github.com/NewREX1337/NewREX-Android-Auto/releases/latest"
    private const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000L

    data class Release(val version: String, val notes: String, val url: String, val apkUrl: String = "")

    /** Bu açılışta zaten gösterildiyse tekrar sorma. */
    private var shown = false

    suspend fun check(context: Context): Release? = withContext(Dispatchers.IO) {
        val sp = context.getSharedPreferences("newrex_update", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - sp.getLong("checked", 0) > CHECK_EVERY_MS) {
            runCatching {
                val j = JSONObject(Net.get(API))
                sp.edit()
                    .putLong("checked", System.currentTimeMillis())
                    .putString("version", j.optString("tag_name").removePrefix("v"))
                    .putString("notes", j.optString("body"))
                    .putString("url", j.optString("html_url").ifBlank { PAGE })
                    .putString("apk", j.optJSONArray("assets")?.let { a ->
                        (0 until a.length()).map { a.getJSONObject(it).optString("browser_download_url") }.firstOrNull { it.endsWith(".apk") }
                    }.orEmpty())
                    .apply()
            }
        }
        // Kişisel 360° sürüm herkese açık sürümle güncellenmez (360° araç kaybolmasın)
        if (com.newrex.auto.ui.CarVisual.FULL_SPIN) return@withContext null
        val version = sp.getString("version", null) ?: return@withContext null
        if (!newer(version, BuildConfig.VERSION_NAME)) return@withContext null
        Release(version, sp.getString("notes", "").orEmpty(), sp.getString("url", PAGE) ?: PAGE, sp.getString("apk", "").orEmpty())
    }

    fun show(activity: Activity, r: Release) {
        if (shown || activity.isFinishing) return
        shown = true
        val notes = r.notes.lines().map { it.trim().removePrefix("-").removePrefix("*").trim() }
            .filter { it.isNotEmpty() }.joinToString("\n") { "• $it" }
        AlertDialog.Builder(activity)
            .setTitle(t("Yeni sürüm: {0}", r.version))
            .setMessage((if (notes.isNotEmpty()) t("Yenilikler:\n{0}\n\n", notes) else "") +
                t("Şu an kullandığın: {0}", BuildConfig.VERSION_NAME))
            .setPositiveButton(t("Güncelle")) { _, _ -> install(activity, r) }
            .setNegativeButton(t("Sonra"), null)
            .show()
    }

    /**
     * Tek dokunuşla güncelleme: yeni sürüm indirilir ve Google'ın yükleyicisiyle kurulur (arabada görünür kalır).
     * Yükleyici yoksa ya da izin verilmemişse indirme sayfası açılır.
     */
    fun install(activity: Activity, r: Release) {
        val installer = SelfInstall.available(activity)
        if (r.apkUrl.isBlank() || installer == null) {
            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.url))) }
            return
        }
        if (!SelfInstall.canRequestInstalls(activity)) {
            android.widget.Toast.makeText(activity, t("Önce NewREX'e \"bilinmeyen uygulamaları yükleme\" izni ver, sonra tekrar bas."), android.widget.Toast.LENGTH_LONG).show()
            runCatching { activity.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))) }
            return
        }
        val msg = android.widget.TextView(activity).apply {
            text = t("İndiriliyor… %{0}", 0); textSize = 16f; setPadding(60, 40, 60, 20)
        }
        val dlg = AlertDialog.Builder(activity).setTitle(t("Yeni sürüm: {0}", r.version)).setView(msg).setCancelable(false).show()
        kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(activity.cacheDir, "self").apply { mkdirs() }
                    val out = java.io.File(dir, "NewREX-update.apk")
                    val req = okhttp3.Request.Builder().url(r.apkUrl).build()
                    okhttp3.OkHttpClient.Builder().followRedirects(true).build().newCall(req).execute().use { res ->
                        if (!res.isSuccessful) return@runCatching null
                        val body = res.body ?: return@runCatching null
                        val total = body.contentLength()
                        var done = 0L
                        var lastPct = -1
                        body.byteStream().use { input ->
                            out.outputStream().use { o ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buf); if (n < 0) break
                                    o.write(buf, 0, n); done += n
                                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                                    if (pct != lastPct) { lastPct = pct; activity.runOnUiThread { msg.text = t("İndiriliyor… %{0}", pct) } }
                                }
                            }
                        }
                    }
                    out
                }.getOrNull()
            }
            runCatching { dlg.dismiss() }
            if (file == null || !SelfInstall.installFile(activity, file, installer)) {
                android.widget.Toast.makeText(activity, t("İndirilemedi; indirme sayfası açılıyor."), android.widget.Toast.LENGTH_LONG).show()
                runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.url))) }
            }
        }
    }

    /** Araç ekranında sürüm başına bir kez: "yeni sürüm var, telefonda güncelle". */
    suspend fun carNotice(context: Context): String? {
        val r = check(context) ?: return null
        val sp = context.getSharedPreferences("newrex_update", Context.MODE_PRIVATE)
        if (sp.getString("carNotified", "") == r.version) return null
        sp.edit().putString("carNotified", r.version).apply()
        return t("NewREX {0} çıktı. Telefonda NewREX'i açıp “Güncelle”ye bas.", r.version)
    }

    /** "1.10.0" > "1.9.2" gibi sayı sayı karşılaştırır. */
    fun newer(a: String, b: String): Boolean {
        val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }
}
