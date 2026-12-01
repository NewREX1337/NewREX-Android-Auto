// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.data

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Bundle
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Sesle Spotify'da çalma ("Spotify'da Sagopa aç"). Spotify'ın oynatma oturumuna (Android Auto'nun sesli komutta
 * kullandığı yol) "şunu ara ve çal" denir; Spotify'daki hesabın kullanılır, NewREX hiçbir hesap bilgisi görmez.
 * Oturuma bağlanmak için bildirim erişimi (NavListener) gerekir.
 */
object SpotifyVoice {
    const val PKG = "com.spotify.music"

    fun installed(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(PKG, 0); true }.getOrDefault(false)

    private fun controller(ctx: Context): MediaController? = runCatching {
        val msm = ctx.getSystemService(MediaSessionManager::class.java)
        msm.getActiveSessions(ComponentName(ctx, com.newrex.auto.NavListener::class.java)).firstOrNull { it.packageName == PKG }
    }.getOrNull()

    /** Sonuç: "ok", "noaccess" (bildirim erişimi yok), "nospotify", "fail". */
    suspend fun play(ctx: Context, query: String): String = withContext(Dispatchers.IO) {
        if (!installed(ctx)) return@withContext "nospotify"
        val access = runCatching {
            androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
        }.getOrDefault(false)
        if (!access) return@withContext "noaccess"
        var c = controller(ctx)
        if (c == null) {
            // Spotify kapalı: yardımcıyla arka planda başlatılır (aynı komut Spotify'a aramayı da iletir)
            val q = query.replace("'", " ")
            com.newrex.auto.DirectApps.execOwn("am start -a ${MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH} -p $PKG " +
                "-f 0x10000000 --es query '$q' --es android.intent.extra.focus 'vnd.android.cursor.item/*'")
            for (i in 0 until 30) { delay(250); c = controller(ctx); if (c != null) break }
        }
        val ctl = c ?: return@withContext "fail"
        val extras = Bundle().apply { putString(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*") }
        runCatching { ctl.transportControls.playFromSearch(query, extras) }.getOrElse { return@withContext "fail" }
        // Çalmaya başladı mı (Spotify hesap açık değilse ya da bulamazsa çalmaz)
        for (i in 0 until 24) {
            delay(250)
            val st = ctl.playbackState?.state
            if (st == android.media.session.PlaybackState.STATE_PLAYING || st == android.media.session.PlaybackState.STATE_BUFFERING) return@withContext "ok"
        }
        "fail"
    }
}
