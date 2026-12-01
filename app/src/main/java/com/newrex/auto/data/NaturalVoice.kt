// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * İnsan gibi konuşan ses: Google Gemini'nin ses modeli (kullanıcının kendi Gemini anahtarıyla). Sadece okunacak yazı
 * Google'a gider. Olmazsa (anahtar yok, sınır doldu, internet yok) telefonun kendi sesi kullanılır.
 */
object NaturalVoice {
    class Voice(val id: String, val label: String)

    /** İlk altısı Mola'daki sesler; kalanlar ek seçenekler. */
    val VOICES = listOf(
        Voice("Kore", "Kore · kadın, net"),
        Voice("Aoede", "Aoede · kadın, rahat"),
        Voice("Zephyr", "Zephyr · kadın, canlı"),
        Voice("Puck", "Puck · erkek, neşeli"),
        Voice("Charon", "Charon · erkek, bilgili"),
        Voice("Fenrir", "Fenrir · erkek, heyecanlı"),
        Voice("Sulafat", "Sulafat · kadın, sıcak"),
        Voice("Despina", "Despina · kadın, yumuşak"),
        Voice("Leda", "Leda · kadın, genç"),
        Voice("Achernar", "Achernar · kadın, sakin"),
        Voice("Achird", "Achird · erkek, samimi"),
        Voice("Iapetus", "Iapetus · erkek, açık"),
        Voice("Orus", "Orus · erkek, kararlı"),
        Voice("Algenib", "Algenib · erkek, kalın"),
    )

    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    private val MODELS = listOf("gemini-3.8-flash-lite-tts", "gemini-3.8-flash-tts", "gemini-2.5-flash-preview-tts")

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
    }

    /** Doğal ses açık ve kullanılabilir mi. */
    val enabled get() = Prefs.aiVoice.isNotBlank() && Prefs.geminiKey.isNotBlank()

    /** Ses verisi: 16 bit tek kanal PCM ve örnekleme hızı. */
    class Pcm(val data: ByteArray, val offset: Int, val length: Int, val rate: Int)

    /** Yazıyı sese çevirir (arka planda çağrılmalı); olmazsa null. */
    fun synth(text: String, voice: String = Prefs.aiVoice): Pcm? {
        val key = Prefs.geminiKey
        if (key.isBlank() || voice.isBlank() || text.isBlank()) return null
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text.take(1500))))))
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig",
                    JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice)))))
            .toString()
        for (model in MODELS) {
            val r = runCatching {
                http.newCall(Request.Builder().url("$BASE/models/$model:generateContent")
                    .header("x-goog-api-key", key)
                    .post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { it.code to (it.body?.string() ?: "") }
            }.getOrNull() ?: continue                            // zaman aşımı / bağlantı: sıradaki model
            if (r.first == 401 || r.first == 403) return null
            if (r.first != 200) continue                           // model yoğun / yok / sınır: sıradaki
            val pcm = runCatching { parse(r.second) }.getOrNull()
            if (pcm != null) return pcm
        }
        return null
    }

    private fun parse(json: String): Pcm? {
        val parts = JSONObject(json).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        for (i in 0 until parts.length()) {
            val inline = parts.getJSONObject(i).optJSONObject("inlineData") ?: continue
            val mime = inline.optString("mimeType")
            val bytes = android.util.Base64.decode(inline.getString("data"), android.util.Base64.DEFAULT)
            return if (bytes.size > 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") wav(bytes)
            else Pcm(bytes, 0, bytes.size, Regex("""rate=(\d+)""").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000)
        }
        return null
    }

    /** WAV dosyasından PCM verisini ve hızını çıkarır. */
    private fun wav(b: ByteArray): Pcm? {
        fun u32(i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or
            ((b[i + 2].toInt() and 0xFF) shl 16) or ((b[i + 3].toInt() and 0xFF) shl 24)
        var rate = 24000
        var p = 12
        while (p + 8 <= b.size) {
            val id = String(b, p, 4, Charsets.US_ASCII)
            val size = u32(p + 4)
            if (id == "fmt ") rate = u32(p + 12)
            if (id == "data") return Pcm(b, p + 8, minOf(size.takeIf { it > 0 } ?: Int.MAX_VALUE, b.size - p - 8), rate)
            p += 8 + size + (size and 1)
        }
        return null
    }
}
