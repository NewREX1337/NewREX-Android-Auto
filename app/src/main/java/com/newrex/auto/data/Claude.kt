// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.data

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason

/**
 * Yapay zekâ asistanı (Claude): kullanıcının kendi Anthropic API anahtarıyla. Anahtar sadece telefonda saklanır;
 * sadece sorulan soru (ve son birkaç soru-cevap) Anthropic'e gider; konum, kayıtlar vb. gitmez.
 * Ücretli: her soru birkaç kuruş tutar (kullanıcının Anthropic hesabından).
 */
object Claude {
    const val KEY_URL = "https://console.anthropic.com/settings/keys"
    private const val MODEL = "claude-opus-5-5"

    val configured get() = Prefs.claudeKey.isNotBlank()

    /** Anahtar Claude anahtarına benziyor mu (Gemini anahtarı "AIza" ile başlar). */
    fun looksLike(k: String) = k.trim().startsWith("sk-ant-")

    fun clean(k: String) = k.trim().filter { it.isLetterOrDigit() || it == '-' || it == '_' }

    @Volatile private var client: AnthropicClient? = null
    @Volatile private var clientKey = ""

    private fun client(key: String): AnthropicClient = synchronized(this) {
        client?.takeIf { clientKey == key } ?: AnthropicOkHttpClient.builder().apiKey(key)
            .timeout(java.time.Duration.ofSeconds(40))
            .maxRetries(1)
            .build().also { client = it; clientKey = key }
    }

    /** Son konuşma (devam soruları anlaşılsın diye; uygulama kapanınca unutulur). */
    private val history = ArrayList<Pair<String, String>>()

    /** Anahtar çalışıyor mu: true çalışıyor, false hatalı, null internet yok. Modeller listesi ücretsizdir. */
    fun test(key: String): Boolean? = try {
        client(key).models().retrieve(MODEL)
        true
    } catch (e: UnauthorizedException) { false
    } catch (e: PermissionDeniedException) { false
    } catch (e: AnthropicServiceException) { true      // anahtar geçerli ama başka bir sorun (ör. yoğunluk)
    } catch (e: Exception) { null }

    /** Soruyu sorar (arka planda çağrılmalı). Cevap Gemini.Answer biçiminde. */
    fun ask(question: String): Gemini.Answer {
        val key = Prefs.claudeKey
        if (key.isBlank()) return Gemini.Answer(null, "no-key")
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
        val b = MessageCreateParams.builder()
            .model(MODEL)
            .maxTokens(1024L)
            .system(system)
            // Arabada hızlı cevap: düşük çaba yeterli
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            // Güvenlik filtresi bir soruyu reddederse Anthropic uygun bir modele otomatik devreder
            .putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        synchronized(history) {
            for ((q, a) in history) { b.addUserMessage(q); b.addAssistantMessage(a) }
        }
        b.addUserMessage(question)
        return try {
            val r = client(key).messages().create(b.build())
            if (r.stopReason().orElse(null) == StopReason.REFUSAL) return Gemini.Answer(null, "refusal")
            val text = r.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString(" ")
                .replace(Regex("""[*#_`]+"""), "").trim()
            if (text.isBlank()) return Gemini.Answer(null, "empty")
            synchronized(history) {
                history += question to text
                while (history.size > 6) history.removeAt(0)
            }
            Gemini.Answer(text, null)
        } catch (e: UnauthorizedException) { Gemini.Answer(null, "key")
        } catch (e: PermissionDeniedException) { Gemini.Answer(null, "key")
        } catch (e: RateLimitException) { Gemini.Answer(null, "limit")
        } catch (e: AnthropicServiceException) {
            android.util.Log.w("NewREX-AI", "Claude http ${e.statusCode()}: ${e.message?.take(200)}")
            Gemini.Answer(null, "http${e.statusCode()}")
        } catch (e: Exception) {
            android.util.Log.w("NewREX-AI", "Claude: ${e.javaClass.simpleName}: ${e.message}")
            Gemini.Answer(null, "net")
        }
    }
}

/** Hangi yapay zekâ kullanılacak: Claude anahtarı varsa Claude, yoksa Gemini. */
object Assistant {
    val configured get() = Claude.configured || Gemini.configured
    fun ask(question: String): Gemini.Answer {
        if (!Claude.configured) return Gemini.ask(question)
        val a = Claude.ask(question)
        // Claude cevap veremezse (bağlantı, bakiye, yoğunluk) Gemini anahtarı varsa ona sorulur
        if (a.text != null || a.error == "refusal" || !Gemini.configured) return a
        return Gemini.ask(question)
    }
}
