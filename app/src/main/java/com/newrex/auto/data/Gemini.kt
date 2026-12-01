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
 * Yapay zekâ asistanı: kullanıcının kendi ücretsiz Google Gemini anahtarıyla soru sorulur. Anahtar sadece
 * telefonda saklanır. Sadece sorulan soru (ve son birkaç soru-cevap) Google'a gider; konum, kayıtlar vb. gitmez.
 */
object Gemini {
    const val KEY_URL = "https://aistudio.google.com/apikey"
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    /** Denenecek modeller (Google adlarını değiştirebiliyor; çalışan hatırlanır). */
    // Arabada hız önemli: önce hafif (yaklaşık 1 sn'de cevap veren) modeller
    private val MODELS = listOf("gemini-flash-lite-latest", "gemini-3.5-flash-lite", "gemini-flash-latest", "gemini-3.8-flash")

    private val http by lazy {
        // Yoğun model bazen hiç cevap vermeden bekletiyor: 9 sn'de cevap yoksa sıradaki modele geçilir
        OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(9, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
    }

    val configured get() = Prefs.geminiKey.isNotBlank()

    fun clean(k: String) = k.trim().filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }

    /** Anahtar çalışıyor mu: true çalışıyor, false hatalı, null internet yok. */
    fun test(key: String): Boolean? = runCatching {
        http.newCall(Request.Builder().url("$BASE/models?pageSize=1").header("x-goog-api-key", key).build()).execute().use { it.isSuccessful }
    }.getOrNull()

    /** Son konuşma (devam soruları anlaşılsın diye; uygulama kapanınca unutulur). */
    private val history = ArrayList<Pair<String, String>>()

    class Answer(val text: String?, val error: String?)

    /** Soruyu sorar (arka planda çağrılmalı). */
    fun ask(question: String): Answer {
        val a = askOnce(question)
        // Telefon ağı bazen ilk istekte takılıyor (ağ değişimi, uyanma): bir kez daha denenir
        if (a.error != "net") return a
        Thread.sleep(800)
        return askOnce(question)
    }

    private fun askOnce(question: String): Answer {
        val key = Prefs.geminiKey
        if (key.isBlank()) return Answer(null, "no-key")
        val order = (listOf(Prefs.geminiModel).filter { it.isNotBlank() } + MODELS).distinct()
        var last: String? = null
        for (model in order) {
            // Hafif modeller "düşünme" ayarını tanımıyor: boşuna bir deneme yapılmasın
            for (thinkingOff in if ("lite" in model) listOf(false) else listOf(true, false)) {
                val r = try { call(key, model, question, thinkingOff) }
                    catch (e: Exception) {                                                        // bağlantı/zaman aşımı: sıradaki model
                        android.util.Log.w("NewREX-AI", "Gemini $model: ${e.javaClass.simpleName}: ${e.message}")
                        if (last == null || last == "net") last = "net"; null
                    }
                    ?: break
                when {
                    r.first == 200 -> {
                        val text = parse(r.second)
                        if (text.isNullOrBlank()) { last = "empty"; continue }
                        Prefs.geminiModel = model
                        synchronized(history) {
                            history += question to text
                            while (history.size > 6) history.removeAt(0)
                        }
                        return Answer(text, null)
                    }
                    r.first == 400 && thinkingOff -> continue          // bu model "düşünme" ayarını tanımıyor: ayarsız dene
                    r.first == 401 || r.first == 403 -> return Answer(null, "key")
                    r.first == 429 -> { last = "limit"; break }               // bu modelin sınırı doldu: sıradaki model
                    else -> { last = "http${r.first}"; break }          // model yok vb.: sıradaki model
                }
            }
        }
        return Answer(null, last ?: "fail")
    }

    private fun call(key: String, model: String, question: String, thinkingOff: Boolean): Pair<Int, String> {
        val lang = com.newrex.auto.I18n.locale()
        val now = java.text.SimpleDateFormat("d MMMM yyyy EEEE HH:mm", lang).format(java.util.Date())
        val system = "Sen NewREX adlı araç uygulamasının sesli asistanısın. Kullanıcı arabada, büyük ihtimalle araç kullanıyor. " +
            "Cevapların sesli okunacak: kısa ve net konuş (en fazla 2-3 cümle), madde işareti, yıldız, başlık ya da emoji kullanma. " +
            "Kullanıcının dilinde (${lang.displayLanguage}) cevap ver. Şu an: $now. Bilmediğin güncel bilgiyi uydurma, bilmediğini söyle." +
            "Kullanıcının sözleri telefonun ses tanımasıyla yazıya çevriliyor; bazı kelimeler yanlış duyulmuş olabilir. " +
            "Cümle tuhafsa, araba ve günlük konuşma bağlamında kastedileni tahmin edip ona cevap ver; yanlış duyulmuş kelimeyi düzeltmek için soru sorma, sadece hiç anlaşılmıyorsa kısaca tekrar söylemesini iste. " +
            "Parantez içinde başka olası duyuşlar verilirse en anlamlısını seç." +
            "NewREX hakkında soru gelirse bu bilgiyle cevap ver: NewREX, Android Auto için ücretsiz ve açık kaynak bir araç uygulamasıdır; geliştiricisi NewREX'tir. " +
            "Müzik ve radyo, Spotify ve YouTube'u araç ekranında açma, navigasyon ve trafik, sesli komut ve yapay zekâ asistanı, telefonla arama, " +
            "telefon uygulamalarını araç ekranında açma, ekran yansıtma, park yeri kaydı ve OBD adaptörüyle motor paneli (canlı motor verileri, arıza kodları; sadece okur, araçta hiçbir şeyi değiştirmez) sunar. " +
            "Örnek komutlar: 'Spotify'da Tarkan çal', 'babamı ara', 'motor paneli', 'sahibinden'de C-HR ara'. " +
            "Nasıl indirileceği sorulursa: GitHub'da NewREX1337 kullanıcısının NewREX-Android-Auto sayfasına gitmesini, sayfanın sağındaki Hakkında (About) kısmında indirme bağlantısı olduğunu söyle. Linki harf harf okuma."
        val contents = JSONArray()
        synchronized(history) {
            for ((q, a) in history) {
                contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", q))))
                contents.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", a))))
            }
        }
        contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", question))))
        val gen = JSONObject().put("maxOutputTokens", 400).put("temperature", 0.6)
        if (thinkingOff) gen.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("generationConfig", gen)
        val req = Request.Builder().url("$BASE/models/$model:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { return it.code to (it.body?.string() ?: "") }
    }

    /**
     * Sesli komutu anlamlandırır: yanlış duyulmuş cümleyi uygulamanın anladığı kısa komuta çevirir
     * ("anıt tepe inşaat" → "haritada Anıttepe işaretle"). Sohbet/soru ise "SOHBET" döner. Hata olursa null.
     */
    fun intent(heard: List<String>, lastPlace: String): String? {
        val key = Prefs.geminiKey
        if (key.isBlank()) return null
        val system = "Arabada telefonun ses tanımasından gelen Türkçe cümleyi tek satırlık komuta çevir. Kelimeler yanlış duyulmuş olabilir; kastedileni tahmin et. " +
            "Sadece şu biçimlerden birini yaz, başka hiçbir şey yazma:\n" +
            "haritada X işaretle | X yol tarifi | tv X aç | radyo X aç | spotify X çal | X ara (telefonla arama) | youtube X ara | sahibinden X ara | " +
            "motor paneli | araç | hava durumu | ayarlar | ana sayfa | yansıtma | telefon uygulamaları | durdur | devam | sonraki | önceki | geri | SOHBET\n" +
            "Kurallar: Yer işaretleme/gösterme isteği → 'haritada X işaretle'. Yol tarifi, rota, oraya git, götür → 'X yol tarifi'; yer söylenmediyse X = '" + lastPlace.ifBlank { "?" } + "'. " +
            "Televizyon kanalı (ATV, Show, Now, TRT 1, Kanal D, Fox, Star, TV8, NTV, Habertürk vb.) → 'tv KANALADI aç' (kanal adını doğru yaz, örn. 'a tv' → 'atv'). " +
            "Soru, sohbet ya da bilgi isteği → SOHBET."
        val user = heard.mapIndexed { i, h -> if (i == 0) h else "(başka duyuş: $h)" }.joinToString(" ")
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user)))))
            .put("generationConfig", JSONObject().put("maxOutputTokens", 40).put("temperature", 0.0))
        val model = "gemini-flash-lite-latest"
        return runCatching {
            val fast = http.newBuilder().callTimeout(4, TimeUnit.SECONDS).build()
            val req = Request.Builder().url("$BASE/models/$model:generateContent").header("x-goog-api-key", key)
                .post(body.toString().toRequestBody("application/json".toMediaType())).build()
            fast.newCall(req).execute().use { if (it.isSuccessful) parse(it.body?.string() ?: "") else null }
        }.getOrNull()?.lines()?.firstOrNull { it.isNotBlank() }?.trim()?.trim('"', '\'', '.')
            .also { android.util.Log.i("NewREX-Ses", "niyet: $heard -> $it") }
    }

    private fun parse(json: String): String? = runCatching {
        val parts = JSONObject(json).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        (0 until parts.length()).mapNotNull { parts.getJSONObject(it).optString("text").takeIf { t -> t.isNotBlank() } }
            .joinToString(" ")
            .replace(Regex("""[*#_`]+"""), "")
            .trim()
    }.getOrNull()
}
