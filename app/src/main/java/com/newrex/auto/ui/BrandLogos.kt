// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * TV sayfasındaki servislerin gerçek logoları. Uygulamaya gömülmez: her servisin kendi sitesinin uygulama
 * simgesi ilk açılışta indirilir ve telefonda saklanır. İnmezse [BrandArt]'ın çizdiği logo görünür.
 */
object BrandLogos {
    /** anahtar → (adres, simge şeffaf mı: şeffafsa koyu zemin üstüne biraz küçük çizilir) */
    private val SOURCES = mapOf(
        // Netflix'in sitesindeki simge küçük (64 px); Google Play'deki resmi uygulama simgesi 512 px
        "netflix" to ("https://play-lh.googleusercontent.com/fXVS45nukV1x9PYVSKHkCQK0QGCOishIvAOxIZS3sgRem8HS7l9l94_Ggj-WZPrTLePRdNYN4pp4SPAQL7oS0PU=s512" to false),
        "disney" to ("https://static-assets.bamgrid.com/product/disneyplus/favicons/disPlus-favicon-180x180.7d56f648dc95f591721935193bc827cb.png" to false),
        "prime" to ("https://m.media-amazon.com/images/G/01/digital/video/DVUI/favicons/apple-touch-icon-152x152.png" to false),
        "tvplus" to ("https://tvplus.com.tr/images/pwa/icon-512x512.png" to false),
    )

    val version = MutableStateFlow(0)
    private val cache = HashMap<String, Bitmap>()
    private var dir: File? = null
    private var started = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun transparent(key: String) = SOURCES[key]?.second ?: false

    /** İndirilmiş logo (yoksa null). */
    fun get(key: String): Bitmap? = synchronized(cache) { cache[key] }

    /** Telefonda olanları yükler, olmayanları indirir (bir kez). */
    fun init(context: Context) {
        if (started) return
        started = true
        val d = File(context.applicationContext.filesDir, "brand").apply { mkdirs() }
        dir = d
        scope.launch {
            val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
            for ((key, src) in SOURCES) {
                // Adres değişince (daha iyi logo) yenisi insin
                val f = File(d, "$key-${Integer.toHexString(src.first.hashCode())}.png")
                if (!f.exists()) runCatching {
                    http.newCall(Request.Builder().url(src.first).header("User-Agent", "Mozilla/5.0").build()).execute().use { r ->
                        val bytes = r.body?.bytes()
                        if (r.isSuccessful && bytes != null && BitmapFactory.decodeByteArray(bytes, 0, bytes.size) != null) {
                            val tmp = File(d, "$key.tmp"); tmp.writeBytes(bytes); tmp.renameTo(f)
                        }
                    }
                }
                // Büyük logo kartta çok küçülüyor: önceden küçültülmüş kopyalarla (mipmap) çizilsin ki kenarlar
                // tırtıklı/kare kare görünmesin
                val bmp = runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull()?.also { it.setHasMipMap(true); it.prepareToDraw() } ?: continue
                synchronized(cache) { cache[key] = bmp }
                version.value++
            }
            // İnmeyenler bir dahaki açılışta tekrar denensin
            if (SOURCES.keys.any { get(it) == null }) started = false
        }
    }
}
