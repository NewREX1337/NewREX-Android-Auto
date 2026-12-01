// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.pages

import com.newrex.auto.I18n
import com.newrex.auto.Mirror
import com.newrex.auto.PlayerHub
import com.newrex.auto.VoiceCommand
import com.newrex.auto.data.FmPresets
import com.newrex.auto.data.Kind
import com.newrex.auto.data.MediaEntry
import com.newrex.auto.data.Playlists
import com.newrex.auto.data.Prefs
import com.newrex.auto.data.RadioApi
import com.newrex.auto.t
import com.newrex.auto.ui.CarUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder

private typealias Words = Map<String, List<String>>

/** Mikrofonla komut dinler: uygulamanın her bölümü, kanal/radyo, telefon uygulamaları, arama ve oynatma kontrolü. */
fun startVoice(ui: CarUi, greeted: Boolean = false) {
    // Telefon uygulaması araç ekranındayken NewREX'in yazıları görünmez: hata sesli de söylenir
    VoiceCommand.listen(ui.ctx, onError = {
        ui.toast(it)
        if (com.newrex.auto.DirectApps.active.value != null) com.newrex.auto.Speaker.speak(ui.ctx, it)
    }) { texts -> VoiceActions.handle(ui, texts) }
}

/**
 * Söylenen cümleyi işe çevirir. Her dil için anahtar sözcük listesi var; sözcük başı eşleşir
 * ("radyoyu", "Radios" gibi ekli halleri de tutar). Sıra: kontrol komutları → arama → bölüm aç →
 * kanal/radyo/telefon uygulaması adı. Tanıyıcının birkaç tahmini sırayla denenir.
 */
object VoiceActions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // ---- Sözcük listeleri (dil kodu → ifadeler; "*" her dilde geçerli) ----

    private val NEXT: Words = mapOf(
        "tr" to listOf("sonraki", "sıradaki", "bir sonraki", "diğer kanal", "ileri"), "en" to listOf("next", "skip"),
        "de" to listOf("nächste", "nächster", "weiter"), "fr" to listOf("suivant", "suivante"), "es" to listOf("siguiente"),
        "it" to listOf("successivo", "prossimo", "prossima"), "pt" to listOf("próximo", "próxima", "seguinte"),
        "nl" to listOf("volgende"), "pl" to listOf("następny", "następna", "następne", "dalej"),
        "ru" to listOf("следующ", "дальше"), "uk" to listOf("наступн", "далі"),
    )
    private val PREV: Words = mapOf(
        "tr" to listOf("önceki", "bir önceki"), "en" to listOf("previous"), "de" to listOf("vorherige", "vorheriger"),
        "fr" to listOf("précédent", "précédente"), "es" to listOf("anterior"), "it" to listOf("precedente"),
        "pt" to listOf("anterior"), "nl" to listOf("vorige"), "pl" to listOf("poprzedni", "poprzednia"),
        "ru" to listOf("предыдущ"), "uk" to listOf("попередн"),
    )
    private val PAUSE: Words = mapOf(
        "tr" to listOf("durdur", "duraklat", "sus", "kapat", "dur"), "en" to listOf("pause", "stop"),
        "de" to listOf("pause", "stopp", "stop", "anhalten"), "fr" to listOf("pause", "arrête", "stop"),
        "es" to listOf("pausa", "para", "detén", "detener"), "it" to listOf("pausa", "ferma", "stop"),
        "pt" to listOf("pausa", "pare", "parar"), "nl" to listOf("pauze", "stop", "stoppen"),
        "pl" to listOf("pauza", "zatrzymaj", "stop"), "ru" to listOf("пауза", "стоп", "останов"), "uk" to listOf("пауза", "стоп", "зупин"),
    )
    private val RESUME: Words = mapOf(
        "tr" to listOf("devam", "devam et", "oynat", "çal", "başlat"), "en" to listOf("resume", "play", "continue"),
        "de" to listOf("weiter", "fortsetzen", "abspielen"), "fr" to listOf("reprendre", "reprends", "lecture", "joue"),
        "es" to listOf("reanudar", "continúa", "continuar", "reproducir"), "it" to listOf("riprendi", "continua", "riproduci"),
        "pt" to listOf("retomar", "continuar", "continua", "tocar"), "nl" to listOf("hervat", "verder", "afspelen"),
        "pl" to listOf("wznów", "kontynuuj", "graj"), "ru" to listOf("продолж", "играй", "воспроизвед"), "uk" to listOf("продовж", "грай", "відтвор"),
    )
    private val VOLUME: Words = mapOf(
        "tr" to listOf("sesi aç", "sesi yükselt", "sesi artır", "sesi kıs", "sesi azalt", "sesi düşür", "ses seviyesi"),
        "en" to listOf("volume", "louder", "quieter"), "de" to listOf("lauter", "leiser", "lautstärke"),
        "fr" to listOf("volume", "plus fort", "moins fort"), "es" to listOf("volumen", "más alto", "más bajo"),
        "it" to listOf("volume", "alza", "abbassa"), "pt" to listOf("volume", "mais alto", "mais baixo"),
        "nl" to listOf("volume", "harder", "zachter"), "pl" to listOf("głośność", "głośniej", "ciszej"),
        "ru" to listOf("громкост", "громче", "тише"), "uk" to listOf("гучн", "тихіше"),
    )
    private val TIME: Words = mapOf(
        "tr" to listOf("saat kaç"), "en" to listOf("what time"), "de" to listOf("wie spät", "uhrzeit"),
        "fr" to listOf("quelle heure"), "es" to listOf("qué hora"), "it" to listOf("che ore", "che ora"),
        "pt" to listOf("que horas"), "nl" to listOf("hoe laat"), "pl" to listOf("która godzina", "która jest godzina"),
        "ru" to listOf("который час", "сколько времени"), "uk" to listOf("котра година", "скільки часу"),
    )
    private val HELP: Words = mapOf(
        "tr" to listOf("yardım", "neler yapabilirsin", "ne yapabilirsin", "komutlar"), "en" to listOf("help", "what can you do", "commands"),
        "de" to listOf("hilfe", "was kannst du"), "fr" to listOf("aide", "que peux-tu faire"), "es" to listOf("ayuda", "qué puedes hacer"),
        "it" to listOf("aiuto", "cosa puoi fare"), "pt" to listOf("ajuda", "o que você pode fazer"), "nl" to listOf("help", "wat kun je"),
        "pl" to listOf("pomoc", "co potrafisz"), "ru" to listOf("помощь", "что ты умеешь"), "uk" to listOf("допомога", "що ти вмієш"),
    )
    private val BACK: Words = mapOf(
        "tr" to listOf("geri dön", "geri git", "geri"), "en" to listOf("go back", "back"), "de" to listOf("zurück"),
        "fr" to listOf("retour", "reviens"), "es" to listOf("atrás", "volver"), "it" to listOf("indietro"),
        "pt" to listOf("voltar", "volta"), "nl" to listOf("terug"), "pl" to listOf("wstecz", "wróć"),
        "ru" to listOf("назад"), "uk" to listOf("назад"),
    )
    private val SEARCH: Words = mapOf(
        "tr" to listOf("ara", "arat", "bul", "araştır"), "en" to listOf("search for", "search", "look up", "find"),
        "de" to listOf("suche nach", "suche", "such", "finde"), "fr" to listOf("cherche", "recherche", "trouve"),
        "es" to listOf("busca", "buscar", "encuentra"), "it" to listOf("cerca", "trova"), "pt" to listOf("procura", "pesquisa", "busca"),
        "nl" to listOf("zoek naar", "zoek", "vind"), "pl" to listOf("szukaj", "wyszukaj", "znajdź"),
        "ru" to listOf("найди", "поиск", "ищи", "искать"), "uk" to listOf("знайди", "пошук", "шукай"),
    )

    /** Komutun başında/sonunda olup atılan fiil ve dolgu sözcükleri. */
    private val FILLER: Words = mapOf(
        "tr" to listOf("açar mısın", "açabilir misin", "açsana", "açalım", "aç", "açın", "aç bakalım", "koy", "koyar mısın", "başlat",
            "oynat", "çal", "çalar mısın", "dinle", "dinlet", "dinleyelim", "dinlemek istiyorum", "izle", "izlet", "izleyelim",
            "izlemek istiyorum", "geç", "git", "göster", "getir", "lütfen", "bana", "biraz", "şu", "şunu", "hadi", "bir",
            "kanalını", "kanalı", "kanalına", "kanal", "radyosunu", "radyosu", "radyosuna", "istasyonunu", "istasyonu",
            "uygulamasını", "uygulaması", "uygulamayı", "sayfasını", "sayfası", "ekranını", "ekranı", "programını"),
        "en" to listOf("can you", "could you", "please", "open up", "open", "start", "launch", "show me", "show", "play", "put on",
            "go to", "switch to", "turn on", "listen to", "watch", "i want to", "the", "app", "channel", "station", "page"),
        "de" to listOf("kannst du", "bitte", "öffne", "öffnen", "starte", "starten", "zeige", "zeig", "spiele", "spiel", "mach",
            "an", "geh zu", "wechsle zu", "hören", "schauen", "den", "die", "das", "sender", "app", "seite"),
        "fr" to listOf("peux-tu", "s'il te plaît", "s'il vous plaît", "ouvre", "ouvrir", "lance", "lancer", "montre", "affiche",
            "joue", "mets", "va sur", "passe sur", "écouter", "regarder", "le", "la", "les", "l'", "chaîne", "station", "application"),
        "es" to listOf("puedes", "por favor", "abre", "abrir", "pon", "poner", "muestra", "reproduce", "inicia", "ve a",
            "cambia a", "escuchar", "ver", "el", "la", "los", "las", "canal", "emisora", "aplicación"),
        "it" to listOf("puoi", "per favore", "apri", "aprire", "metti", "mostra", "riproduci", "avvia", "vai su", "passa a",
            "ascoltare", "guardare", "il", "la", "lo", "i", "le", "canale", "stazione", "app"),
        "pt" to listOf("pode", "por favor", "abre", "abrir", "coloca", "põe", "mostra", "toca", "inicia", "vai para", "muda para",
            "ouvir", "assistir", "o", "a", "os", "as", "canal", "estação", "aplicativo", "app"),
        "nl" to listOf("kun je", "alsjeblieft", "open", "openen", "start", "toon", "laat zien", "speel", "zet", "ga naar",
            "luisteren", "kijken", "de", "het", "zender", "app"),
        "pl" to listOf("możesz", "proszę", "otwórz", "włącz", "pokaż", "puść", "uruchom", "przejdź do", "przełącz na",
            "słuchać", "oglądać", "kanał", "stację", "stacja", "aplikację", "aplikacja"),
        "ru" to listOf("можешь", "пожалуйста", "открой", "включи", "покажи", "запусти", "поставь", "перейди", "переключи на",
            "слушать", "смотреть", "канал", "станцию", "приложение"),
        "uk" to listOf("можеш", "будь ласка", "відкрий", "увімкни", "покажи", "запусти", "постав", "перейди", "перемкни на",
            "слухати", "дивитися", "канал", "станцію", "застосунок", "додаток"),
    )

    /** Bölümler. [takesName]: sonrasında bir ad söylenirse (ör. "Kral FM radyosu") ada göre çalma denenir. */
    private class Section(val id: String, val words: Words, val takesName: Boolean = false)

    private val SECTIONS = listOf(
        Section("youtube", mapOf("*" to listOf("youtube", "you tube", "yutup", "yutub", "ютуб", "ютюб"))),
        Section("netflix", mapOf("*" to listOf("netflix", "netfliks", "нетфликс", "нетфлікс"))),
        Section("disney", mapOf("*" to listOf("disney", "disni", "дисней", "дісней"))),
        Section("prime", mapOf("*" to listOf("prime video", "amazon prime", "prime", "прайм"))),
        Section("tvplus", mapOf("*" to listOf("tv+", "tv plus", "tv artı", "tivi plus", "tiviplus", "tv bplus"))),
        Section("xtream", mapOf("*" to listOf("xtream", "extreme", "ekstrim"))),
        Section("iptv", mapOf("*" to listOf("iptv", "ip tv", "ipitivi", "listelerim"), "en" to listOf("my lists", "playlists"))),
        Section("fm", mapOf("*" to listOf("fm radyo", "fm radio", "fm tuner", "frekans"), "en" to listOf("frequency"), "de" to listOf("frequenz"))),
        Section("mirror", mapOf(
            "tr" to listOf("ekran yansıt", "yansıtma", "yansıt", "ekranı paylaş"), "en" to listOf("screen mirroring", "mirror", "cast screen"),
            "de" to listOf("bildschirm spiegeln", "spiegeln", "spiegelung"), "fr" to listOf("recopie d'écran", "dupliquer l'écran", "miroir"),
            "es" to listOf("duplicar pantalla", "espejo", "proyectar pantalla"), "it" to listOf("duplica schermo", "mirroring"),
            "pt" to listOf("espelhar tela", "espelhamento", "espelhar"), "nl" to listOf("scherm spiegelen", "spiegelen"),
            "pl" to listOf("odbicie ekranu", "kopia ekranu", "lustrzane"), "ru" to listOf("трансляция экрана", "зеркал"),
            "uk" to listOf("трансляція екрана", "дзеркал"))),
        Section("phoneapps", mapOf(
            "tr" to listOf("telefon uygulamaları", "telefondaki uygulamalar", "telefon uygulama"), "en" to listOf("phone apps"),
            "de" to listOf("handy apps", "telefon apps"), "fr" to listOf("applications du téléphone", "applis du téléphone"),
            "es" to listOf("aplicaciones del teléfono"), "it" to listOf("app del telefono"), "pt" to listOf("aplicativos do telefone"),
            "nl" to listOf("telefoon apps"), "pl" to listOf("aplikacje telefonu"), "ru" to listOf("приложения телефона"),
            "uk" to listOf("застосунки телефону"))),
        Section("allapps", mapOf(
            "tr" to listOf("tüm uygulamalar", "uygulamalar", "tümü"), "en" to listOf("all apps", "apps"), "de" to listOf("alle apps", "apps"),
            "fr" to listOf("toutes les applications", "applications"), "es" to listOf("todas las aplicaciones", "aplicaciones"),
            "it" to listOf("tutte le app", "applicazioni"), "pt" to listOf("todos os aplicativos", "aplicativos"),
            "nl" to listOf("alle apps", "apps"), "pl" to listOf("wszystkie aplikacje", "aplikacje"),
            "ru" to listOf("все приложения", "приложения"), "uk" to listOf("усі застосунки", "застосунки"))),
        Section("home", mapOf(
            "tr" to listOf("ana sayfa", "ana ekran", "anasayfa", "başlangıç"), "en" to listOf("home screen", "home"),
            "de" to listOf("startseite", "startbildschirm"), "fr" to listOf("accueil", "écran d'accueil"), "es" to listOf("inicio", "pantalla de inicio"),
            "it" to listOf("home", "schermata iniziale"), "pt" to listOf("início", "tela inicial"), "nl" to listOf("startscherm", "home"),
            "pl" to listOf("ekran główny", "strona główna"), "ru" to listOf("главн"), "uk" to listOf("головн"))),
        Section("weather", mapOf(
            "tr" to listOf("hava durumu", "hava nasıl", "hava"), "en" to listOf("weather", "forecast"), "de" to listOf("wetter"),
            "fr" to listOf("météo"), "es" to listOf("tiempo", "clima"), "it" to listOf("meteo", "tempo"), "pt" to listOf("previsão do tempo", "tempo", "clima"),
            "nl" to listOf("weer"), "pl" to listOf("pogod"), "ru" to listOf("погод"), "uk" to listOf("погод"))),
        Section("equalizer", mapOf(
            "*" to listOf("equalizer", "equaliser"), "tr" to listOf("ekolayzır", "ekolayzer", "ekualayzır", "ekolayzir"),
            "fr" to listOf("égaliseur"), "es" to listOf("ecualizador"), "it" to listOf("equalizzatore"), "pt" to listOf("equalizador"),
            "pl" to listOf("korektor"), "ru" to listOf("эквалайзер"), "uk" to listOf("еквалайзер"))),
        Section("settings", mapOf(
            "tr" to listOf("ayarlar", "ayar"), "en" to listOf("settings", "setting"), "de" to listOf("einstellung"),
            "fr" to listOf("réglages", "paramètres"), "es" to listOf("ajustes", "configuración"), "it" to listOf("impostazioni"),
            "pt" to listOf("configurações", "definições"), "nl" to listOf("instellingen"), "pl" to listOf("ustawienia"),
            "ru" to listOf("настройк"), "uk" to listOf("налаштуван"))),
        Section("obd", mapOf("*" to listOf("obd", "o b d"), "tr" to listOf("motor paneli", "motor verileri", "arıza kodları", "arıza kodu"),
            "en" to listOf("engine data", "fault codes"))),
        Section("vehicle", mapOf(
            "tr" to listOf("araç bilgi", "araç", "araba", "yakıt", "bakım", "kilometre", "yolculuk"), "en" to listOf("vehicle", "car info", "my car", "fuel", "trip"),
            "de" to listOf("fahrzeug", "mein auto", "tank", "fahrt"), "fr" to listOf("véhicule", "ma voiture", "voiture", "carburant"),
            "es" to listOf("vehículo", "mi coche", "coche", "combustible"), "it" to listOf("veicolo", "la mia auto", "carburante"),
            "pt" to listOf("veículo", "meu carro", "carro", "combustível"), "nl" to listOf("voertuig", "mijn auto", "brandstof"),
            "pl" to listOf("pojazd", "samochód", "paliwo"), "ru" to listOf("автомобил", "машин", "топлив"), "uk" to listOf("автомобіл", "машин", "пальн"))),
        Section("favorites", mapOf(
            "tr" to listOf("favoriler", "favori"), "en" to listOf("favorites", "favourites"), "de" to listOf("favoriten"),
            "fr" to listOf("favoris"), "es" to listOf("favoritos"), "it" to listOf("preferiti"), "pt" to listOf("favoritos"),
            "nl" to listOf("favorieten"), "pl" to listOf("ulubione"), "ru" to listOf("избранн"), "uk" to listOf("обран", "улюблен"))),
        Section("media", mapOf(
            "tr" to listOf("medya", "müziklerim", "videolarım", "telefondaki müzik", "müzik"), "en" to listOf("media", "my music", "music"),
            "de" to listOf("medien", "musik"), "fr" to listOf("médias", "musique"), "es" to listOf("medios", "música"),
            "it" to listOf("musica", "media"), "pt" to listOf("mídia", "música"), "nl" to listOf("media", "muziek"),
            "pl" to listOf("multimedia", "muzyk"), "ru" to listOf("медиа", "музык"), "uk" to listOf("медіа", "музик"))),
        Section("podcast", mapOf("*" to listOf("podcast", "podcast'", "подкаст", "pod cast")), takesName = true),
        Section("web", mapOf(
            "*" to listOf("internet", "web", "google"), "tr" to listOf("tarayıcı", "internet tarayıcı"), "en" to listOf("browser"),
            "de" to listOf("browser"), "fr" to listOf("navigateur"), "es" to listOf("navegador"), "it" to listOf("browser"),
            "pt" to listOf("navegador"), "nl" to listOf("browser"), "pl" to listOf("przeglądarka"), "ru" to listOf("браузер", "интернет"),
            "uk" to listOf("браузер", "інтернет"))),
        Section("radio", mapOf("*" to listOf("radio", "radyo", "rádio", "радио", "радіо")), takesName = true),
        Section("tv", mapOf(
            "*" to listOf("tv"), "tr" to listOf("televizyon", "kanallar", "tv kanalları", "tivi"), "en" to listOf("television", "channels"),
            "de" to listOf("fernsehen", "fernseher", "sender"), "fr" to listOf("télévision", "télé", "chaînes"),
            "es" to listOf("televisión", "tele", "canales"), "it" to listOf("televisione", "canali"), "pt" to listOf("televisão", "canais"),
            "nl" to listOf("televisie", "zenders"), "pl" to listOf("telewizja", "telewizor", "kanały"),
            "ru" to listOf("телевизор", "телевидение", "тв", "каналы"), "uk" to listOf("телевізор", "телебачення", "тб", "канали")), takesName = true),
    )

    private fun words(w: Words): List<String> =
        ((w["*"] ?: emptyList()) + (w[I18n.code] ?: emptyList()) + if (I18n.code != "en") (w["en"] ?: emptyList()) else emptyList())
            .sortedByDescending { it.length }

    // ---- Metin işleme ----

    /** Küçük harf, noktalama ve kesme işaretinden sonraki Türkçe ekler atılır ("show tv'yi" → "show tv"). */
    private fun normalize(s: String): String {
        var x = s.lowercase(I18n.locale()).replace('’', '\'').replace('`', '\'')
        if (I18n.code == "tr") x = x.replace(Regex("'\\p{L}+"), "")
        return x.replace(Regex("[.,!?;:\"«»„“”()]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    /** İfade, metinde sözcük başlarından eşleşiyor mu ("radyo" → "radyoyu" da sayılır)? Eşleşmenin yerini döndürür. */
    private fun find(text: String, phrase: String): IntRange? {
        val p = phrase.lowercase(I18n.locale())
        var from = 0
        while (true) {
            val i = text.indexOf(p, from)
            if (i < 0) return null
            val startOk = i == 0 || !text[i - 1].isLetterOrDigit()
            if (startOk) {
                // Sözcüğün geri kalanı ek olarak sayılır (en fazla 6 harf)
                var end = i + p.length
                var extra = 0
                while (end < text.length && text[end].isLetter() && extra < 6) { end++; extra++ }
                if (end >= text.length || !text[end].isLetterOrDigit()) return i until end
            }
            from = i + 1
        }
    }

    private fun has(text: String, w: Words) = words(w).any { find(text, it) != null }

    private fun remove(text: String, w: Words): String {
        var x = " $text "
        for (p in words(w)) {
            while (true) { val r = find(x, p) ?: break; x = x.removeRange(r).replace(Regex("\\s+"), " ") }
        }
        return x.trim()
    }

    /** Fiil/dolgu sözcükleri ve tek başına kalan Türkçe hal ekleri atılır. */
    private fun clean(text: String): String {
        var x = remove(text, FILLER)
        if (I18n.code == "tr") x = x.split(' ').filterNot { it in TR_SUFFIX }.joinToString(" ")
        return x.trim()
    }

    private val TR_SUFFIX = setOf("yi", "yı", "yu", "yü", "i", "ı", "u", "ü", "nu", "nü", "ni", "nı", "e", "a", "ye", "ya",
        "de", "da", "te", "ta", "mi", "mı", "mu", "mü", "misin", "mısın", "musun", "müsün")

    /** Sayıyla söylenen kanal numaraları ("trt bir" → "trt 1"). */
    private fun digits(s: String): String {
        val map = when (I18n.code) {
            "tr" -> listOf("bir", "iki", "üç", "dört", "beş", "altı", "yedi", "sekiz", "dokuz", "on")
            "en" -> listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
            "de" -> listOf("eins", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun", "zehn")
            else -> emptyList()
        }
        return s.split(' ').joinToString(" ") { w -> map.indexOf(w).takeIf { it >= 0 }?.let { "${it + 1}" } ?: w }
    }

    private fun compact(s: String) = s.lowercase(I18n.locale()).replace(Regex("[^\\p{L}\\p{N}]"), "")
        .replace('ı', 'i').replace('ş', 's').replace('ğ', 'g').replace('ü', 'u').replace('ö', 'o').replace('ç', 'c')

    /** 0..1 benzerlik (1 = aynı). */
    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        if (b.startsWith(a) || a.startsWith(b)) return 0.9 * minOf(a.length, b.length) / maxOf(a.length, b.length) + 0.1
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return 1.0 - dp[b.length].toDouble() / maxOf(a.length, b.length)
    }

    private fun <T> best(query: String, items: List<T>, name: (T) -> String, min: Double = 0.72): T? {
        val q = compact(query)
        if (q.length < 2) return null
        // Kanal adlarındaki kalite/ülke ekleri ("ATV HD", "Show TV FHD", "[TR] Kanal D") karşılaştırmayı bozmasın
        fun plain(n: String) = compact(n.replace(Regex("""(?i)\[[^\]]*\]|\([^)]*\)|\b(fhd|uhd|hd|sd|4k|hevc|tr|türkiye|turkey|canlı|live|yedek|backup)\b"""), " "))
        val scored = items.map { val n = plain(name(it)); it to maxOf(similarity(q, n), similarity(q, compact(name(it)))) }
        scored.filter { it.second >= min }.maxByOrNull { it.second }?.first?.let { return it }
        // Tam eşleşme yoksa: adı söylenenle başlayan en kısa ad ("atv" → "atv avrupa")
        if (q.length >= 3) items.filter { plain(name(it)).startsWith(q) }.minByOrNull { plain(name(it)).length }?.let { return it }
        return null
    }

    /** Söylenene benzeyen birden çok ad (en iyiden kötüye, en fazla [max]); her ad bir kez. */
    private fun <T> candidates(query: String, items: List<T>, name: (T) -> String, min: Double = 0.72, max: Int = 4): List<T> {
        val q = compact(query)
        if (q.length < 2) return emptyList()
        fun plain(n: String) = compact(n.replace(Regex("""(?i)\[[^\]]*\]|\([^)]*\)|\b(fhd|uhd|hd|sd|4k|hevc|tr|türkiye|turkey|canlı|live|yedek|backup)\b"""), " "))
        return items.map { val n = plain(name(it)); it to (if (q.length >= 3 && n.startsWith(q)) maxOf(0.8, similarity(q, n)) else maxOf(similarity(q, n), similarity(q, compact(name(it))))) }
            .filter { it.second >= min }.sortedByDescending { it.second }
            .distinctBy { compact(name(it.first)) }.take(max).map { it.first }
    }

    /** Benzer kanallar sorulduysa bekleyen seçenekler (sesle "birinci", "ATV Avrupa" denerek seçilir). */
    private var pick: Pair<List<MediaEntry>, List<MediaEntry>>? = null
    private var pickUntil = 0L
    private val ORDINALS = listOf(listOf("bir", "birinci", "ilk", "1"), listOf("iki", "ikinci", "2"), listOf("üç", "üçüncü", "3"), listOf("dört", "dördüncü", "son", "4"))

    private fun offer(ui: CarUi, found: List<MediaEntry>, all: List<MediaEntry>) {
        pick = found to all
        val list = found.mapIndexed { i, e -> "${i + 1}. ${shortName(e.title)}" }.joinToString("\n")
        ui.showAssistant(t("Benzer kanallar var, hangisi?") + "\n\n" + list, seconds = 25)
        // Liste ekranda; sesli olarak sadece kısa soru (uzun okuma beklenmeden hemen seçilebilsin)
        val spoken = t("{0} kanal var, hangisi?", found.size)
        pickUntil = android.os.SystemClock.uptimeMillis() + 40_000
        com.newrex.auto.Speaker.speak(ui.ctx, spoken) { listenPick(ui, retry = true) }
    }

    /** Seçim için dinler; duyamazsa bir kez daha sorar. Seçim 40 sn bekler: mikrofona basıp da söylenebilir. */
    private fun listenPick(ui: CarUi, retry: Boolean) {
        if (pick == null) return
        VoiceCommand.listen(ui.ctx, onError = {
            if (retry && pick != null) com.newrex.auto.Speaker.speak(ui.ctx, t("Duyamadım. Birinci, ikinci ya da kanalın adını söyle.")) { listenPick(ui, retry = false) }
            else ui.toast(t("Seçmek için mikrofona basıp birinci, ikinci de"), long = true)
        }) { texts -> handle(ui, texts) }
    }

    /** Ekranda gösterilecek kısa ad: "[TR] ATV HD 1080p (yedek)" → "ATV". */
    private fun shortName(n: String): String = n
        .replace(Regex("""\[[^\]]*\]|\([^)]*\)|\{[^}]*\}"""), " ")
        .replace(Regex("""(?i)\b(\d{3,4}p|fhd|uhd|hd|sd|4k|8k|hevc|h\.?26[45]|\d*fps|tr|türkiye|turkey|canlı|live|yedek|backup|vip|raw)\b"""), " ")
        .replace(Regex("""[|:_]+"""), " ").replace(Regex("""\s+"""), " ").trim().ifBlank { n }

    /** Bekleyen seçimi çözer; çözüldüyse true. */
    private fun resolvePick(ui: CarUi, all: List<String>): Boolean {
        val (found, list) = pick ?: return false
        if (android.os.SystemClock.uptimeMillis() > pickUntil) { pick = null; return false }
        android.util.Log.i("NewREX-Ses", "seçim: " + all.joinToString(" | "))
        for (text in all) {
            val words = text.split(' ')
            ORDINALS.forEachIndexed { i, o -> if (i < found.size && words.any { w -> o.any { w.startsWith(it) } }) { pick = null; ui.hideAssistant(); play(ui, found[i], list); return true } }
            best(text, found, { it.title }, 0.5)?.let { pick = null; ui.hideAssistant(); play(ui, it, list); return true }
        }
        pick = null
        if (all.any { w -> CHAT_END.any { w.startsWith(it) } || w.startsWith("hiçbir") || w.startsWith("vazgeç") || w.startsWith("iptal") }) { ui.hideAssistant(); return true }
        return false
    }

    // ---- İşleme ----

    /** Asistanla sohbet sürüyor mu (cevaptan sonra mikrofon kendiliğinden açılır, söylenen asistana gider). */
    @Volatile private var chatting = false

    private val CHAT_END = listOf("tamam", "teşekkür", "sağ ol", "sağol", "eyvallah", "yeter", "bitti",
        "kapat", "görüşürüz", "thanks", "thank you", "stop", "bye")
    private val ACTION_STEMS = listOf("aç", "çal", "oynat", "kapat", "ara", "durdur", "duraklat", "geç", "göster", "başlat",
        "dinlet", "koy", "sonraki", "önceki", "işaret", "harita", "götür", "open", "play", "call", "pause", "next")

    fun handle(ui: CarUi, texts: List<String>) {
        val all = texts.map { normalize(it) }.filter { it.isNotBlank() }
        android.util.Log.i("NewREX-Ses", "duyulan: " + texts.joinToString(" | "))
        if (pick != null && resolvePick(ui, all)) return
        if (all.isEmpty()) { chatting = false; return }
        if (chatting) {
            val first = all.first()
            val words = first.split(' ')
            // "Tamam, teşekkürler" sohbeti bitirir
            if (words.size <= 3 && CHAT_END.any { first.startsWith(it) }) {
                chatting = false; com.newrex.auto.Speaker.stop(); ui.hideAssistant(); return
            }
            // Sohbette açık bir komut fiili yoksa ("aç", "ara", "çal"…) cümle asistana sorulur; sayfa açılmaz
            val action = words.any { w -> ACTION_STEMS.any { w.startsWith(it) } }
            if (!action) { unknown(ui, texts.first(), texts); return }
            chatting = false
        }
        // Önce tanıyıcının tahminlerinden biri doğrudan bir komutsa onu yap
        for (text in all) if (quick(ui, text)) return
        // Değilse en olası tahminden ad araması
        // Uzun cümle ya da soru bir kanal/radyo adı değildir: kanal listesi ve internetten radyo araması
        // (birkaç saniye sürüyordu) atlanıp doğrudan yapay zekâya sorulur
        val first = all.first()
        val words = first.split(' ').count { it.isNotBlank() }
        val question = Regex("""\b(ne|neden|nasıl|kaç|kim|nerede|nereye|hangi|mı|mi|mu|mü|mısın|misin|musun|müsün|nedir|neler)\b""").containsMatchIn(first)
        // Doğrudan anlaşılmadı: yapay zekâ cümleyi uygulamanın komutuna çevirir (yanlış duyulan kelimeler düzelir)
        if (com.newrex.auto.data.Gemini.configured) {
            scope.launch {
                val cmd = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.newrex.auto.data.Gemini.intent(texts.take(3), lastPlace)
                }
                val n = cmd?.let { normalize(it) }.orEmpty()
                when {
                    n.isBlank() -> if (words > 4 || (question && words > 1) || !byName(ui, first, null)) unknown(ui, texts.first(), texts)
                    n.startsWith("sohbet") || n.contains("?") -> unknown(ui, texts.first(), texts)
                    quick(ui, n) -> {}
                    !byName(ui, n, null) -> unknown(ui, texts.first(), texts)
                }
            }
            return
        }
        if (words > 4 || (question && words > 1)) { unknown(ui, texts.first(), texts); return }
        scope.launch { if (!byName(ui, first, null)) unknown(ui, texts.first(), texts) }
    }

    /** Kontrol, arama ve bölüm komutları (internet gerekmeden hemen karar verilir). */
    private fun quick(ui: CarUi, text: String): Boolean {
        val ctx = ui.ctx
        if (has(text, HELP)) { help(ui); return true }
        if (has(text, TIME)) {
            ui.toast(t("Saat {0}", java.text.SimpleDateFormat("HH:mm", I18n.locale()).format(java.util.Date())), long = true); return true
        }
        if (has(text, VOLUME)) { ui.toast(t("Sesi aracın düğmesinden ayarla")); return true }

        // Telefonla arama: "babamı ara", "Ahmet'i arar mısın"
        callTarget(text)?.let { who -> scope.launch { call(ui, who, text) }; return true }

        // Spotify: "Spotify'da Sagopa aç", "Sagopa'nın bir şarkısını çal"
        spotifyQuery(text, ctx)?.let { q -> scope.launch { spotify(ui, q) }; return true }

        // Sahibinden: "sahibinden'de toyota ara", "sahibinden araba ilanları"
        if (text.contains("sahibinden") || text.contains("sahıbinden")) {
            var q = text.replace(Regex("sah[ıi]binden['’]?\\p{L}{0,4}"), " ")
            q = clean(remove(q, SEARCH))
            scope.launch { openSahibinden(ui, q) }
            return true
        }

        // Harita: "Anıttepe'yi işaretle", "Kızılay'a yol tarifi", "haritada Ankara Kalesi'ni göster"
        mapsQuery(text)?.let { (q, nav) -> scope.launch { openMaps(ui, q, nav) }; return true }

        // Yansıtmayı durdur ("yansıtmayı kapat") oynatmayı durdurmadan önce
        val mirror = SECTIONS.first { it.id == "mirror" }
        if (has(text, mirror.words) && has(text, PAUSE)) {
            Mirror.stop(ctx.applicationContext); ui.toast(t("Yansıtma durduruldu")); return true
        }

        // Arama: "YouTube'da X ara", "X'i Google'da ara", "radyo X ara"
        if (has(text, SEARCH)) {
            val target = SECTIONS.firstOrNull { it.id in setOf("youtube", "radio", "podcast", "tv") && has(text, it.words) }?.id
            val q = clean(remove(remove(text, SEARCH), target?.let { id -> SECTIONS.first { it.id == id }.words } ?: emptyMap()))
                .let { remove(it, mapOf("tr" to listOf("google'da", "googleda", "google", "internette", "youtube'da", "youtubeda"))) }
            if (q.isNotBlank()) {
                when (target) {
                    "youtube" -> openWeb(ui, WebPage.Mode.YOUTUBE, "https://m.youtube.com/results?search_query=" + enc(q))
                    "radio", "tv", "podcast" -> scope.launch { if (!byName(ui, q, target)) unknown(ui, q) }
                    else -> openWeb(ui, WebPage.Mode.WEB, "https://www.google.com/search?q=" + enc(q))
                }
                ui.toast(t("Aranıyor: {0}", q))
                return true
            }
        }

        val bare = clean(text)
        // Tek başına kontrol sözcükleri
        if (has(text, NEXT) && bare.length <= 3) { PlayerHub.next(); return true }
        if (has(text, PREV) && bare.length <= 3) { PlayerHub.prev(); return true }
        if (has(text, PAUSE) && clean(remove(text, PAUSE)).isBlank()) { if (PlayerHub.playing.value) PlayerHub.toggle(); return true }
        // "Televizyonu kapat", "şu an çalanı durdur", "müziği kapat": çalan durur (kanal aranmaz)
        if (has(text, PAUSE) && Regex("""\b(televizyon\p{L}*|tv\p{L}*|kanal\p{L}*|yayın\p{L}*|radyo\p{L}*|müzi\p{L}*|şarkı\p{L}*|çalan\p{L}*|ses\p{L}*|video\p{L}*)""").containsMatchIn(text)) {
            if (PlayerHub.playing.value) PlayerHub.toggle(); ui.toast(t("Durduruldu")); return true
        }
        if (has(text, RESUME) && clean(remove(text, RESUME)).isBlank()) { if (!PlayerHub.playing.value) resumeLast(ui); return true }
        if (has(text, BACK) && clean(remove(text, BACK)).isBlank()) { ui.back(); return true }

        // Web kısayolları kendi adlarıyla ("Sahibinden aç")
        best(bare, Prefs.webShortcuts, { it.name }, 0.8)?.let { s ->
            if (bare.isNotBlank()) { openWeb(ui, WebPage.Mode.WEB, s.url); ui.toast(t("{0} açılıyor", s.name)); return true }
        }

        // Bölüm adı geçiyor mu?
        for (sec in SECTIONS) {
            if (!has(text, sec.words)) continue
            val rest = clean(remove(text, sec.words))
            // "a tv'yi aç" gibi: tanıyıcı kanal adını bölüm adıyla karıştırıyor ("ATV" → "a tv").
            // Önce bütün cümle birleştirilip kanal adı olarak denenir; bulunamazsa bölüm açılır
            val joined = clean(text).split(' ').filter { it.isNotBlank() && it !in SUFFIX_TOKENS }.joinToString("")
                .replace(Regex("""['’].*$"""), "")
            if (sec.takesName && (rest.length >= 2 || joined.length >= 2)) {
                val kind = sec.id
                ui.toast(t("Aranıyor: {0}", rest.ifBlank { joined }))
                scope.launch {
                    val ok = (rest.length >= 2 && byName(ui, rest, kind)) || (joined.length >= 2 && joined != rest && byName(ui, joined, kind))
                    if (!ok) openSection(ui, kind)
                }
                return true
            }
            if (sec.id == "youtube" && rest.length >= 2) {
                openWeb(ui, WebPage.Mode.YOUTUBE, "https://m.youtube.com/results?search_query=" + enc(rest)); return true
            }
            openSection(ui, sec.id)
            return true
        }
        return false
    }

    /** Ayrı yazılmış ek parçaları ("tv yi", "show u"): kanal adı birleştirilirken atılır. */
    private val SUFFIX_TOKENS = setOf("yi", "yı", "yu", "yü", "i", "ı", "u", "ü", "nı", "ni", "nu", "nü", "aç", "açar", "açsana", "izle", "izlet", "koy", "kanal", "kanalı", "kanalını")

    private fun openSection(ui: CarUi, id: String) {
        when (id) {
            "youtube" -> ui.push(WebPage(ui, WebPage.Mode.YOUTUBE))
            "netflix" -> ui.push(WebPage(ui, WebPage.Mode.NETFLIX))
            "disney" -> ui.push(WebPage(ui, WebPage.Mode.DISNEY))
            "prime" -> ui.push(WebPage(ui, WebPage.Mode.PRIME))
            "tvplus" -> ui.push(WebPage(ui, WebPage.Mode.TVPLUS))
            "xtream" -> ui.push(XtreamHubPage(ui))
            "iptv" -> ui.push(TvPage(ui, TvPage.Source.MINE))
            "tv" -> ui.push(TvHubPage(ui))
            "radio" -> ui.push(RadioPage(ui))
            "fm" -> ui.push(FmTunerPage(ui))
            "podcast" -> ui.push(PodcastPage(ui))
            "mirror" -> ui.push(MirrorPage(ui))
            "phoneapps" -> ui.push(PhoneAppsPage(ui))
            "allapps" -> ui.push(AppsPage(ui))
            "home" -> ui.home()
            "weather" -> ui.push(WeatherPage(ui))
            "equalizer" -> ui.push(EqualizerPage(ui))
            "settings" -> ui.push(SettingsPage(ui))
            "vehicle" -> ui.push(VehiclePage(ui))
            "obd" -> ui.push(ObdPage(ui))
            "favorites" -> ui.push(FavoritesPage(ui))
            "media" -> ui.push(LocalMediaPage(ui))
            "web" -> ui.push(WebPage(ui, WebPage.Mode.WEB))
        }
    }

    private fun openWeb(ui: CarUi, mode: WebPage.Mode, url: String) = ui.push(WebPage(ui, mode, url))

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /**
     * Ada göre çal/aç: favori ve son çalınanlar → hazır FM istasyonları → TV kanal listesi →
     * telefon uygulamaları → radyo araması (internet). [kind]: "radio"/"tv"/"podcast" ipucu.
     */
    private suspend fun byName(ui: CarUi, said: String, kind: String?): Boolean {
        val name = digits(clean(said))
        if (name.length < 2) return false

        if (kind == "podcast") { ui.push(PodcastPage(ui)); ui.toast(t("Podcast'te ara: {0}", name)); return true }

        val wantTv = kind == null || kind == "tv"
        val wantRadio = kind == null || kind == "radio"
        val mine = (Prefs.favorites() + Prefs.recents()).distinctBy { it.url }
            .filter { (wantTv && it.kind == Kind.TV) || (wantRadio && it.kind == Kind.RADIO) }
        best(name, mine, { it.title })?.let { play(ui, it, mine); return true }

        if (wantRadio) {
            FmPresets.all().distinctBy { it.title }.let { presets ->
                best(name, presets, { it.title }, 0.8)?.let { p ->
                    FmPresets.resolve(p)?.let { e -> play(ui, e, listOf(e)); return true }
                }
            }
        }

        if (wantTv) {
            // Liste internetten yenileniyorsa uzun sürebilir: 6 sn'de gelmezse beklenmez
            val channels = kotlinx.coroutines.withTimeoutOrNull(6_000) { runCatching { Playlists.loadAll(ui.ctx).channels }.getOrNull() }.orEmpty()
            android.util.Log.i("NewREX-Ses", "kanal ara '$name': ${channels.size} kanal")
            val found = candidates(name, channels, { it.title }, 0.7)
            // Biri açıkça en iyiyse (tam aynı ad) doğrudan açılır; birden çok benzer varsa seçenek sunulur
            val exact = found.firstOrNull { compact(it.title) == compact(name) }
            when {
                exact != null -> { play(ui, exact, channels); return true }
                found.size > 1 -> { offer(ui, found, channels); return true }
                found.size == 1 -> { play(ui, found[0], channels); return true }
            }
        }

        if (kind == null) {
            val apps = withContext(Dispatchers.IO) { runCatching { phoneApps(ui.ctx) }.getOrDefault(emptyList()) }
            best(name, apps, { it.first }, 0.8)?.let { (label, pkg) -> openPhoneApp(ui, label, pkg); return true }
        }

        if (wantRadio) {
            val found = runCatching { RadioApi.search(name, limit = 20) }.getOrDefault(emptyList())
            (best(name, found, { it.title }, 0.6) ?: found.firstOrNull().takeIf { kind == "radio" })?.let { play(ui, it, found); return true }
        }
        return false
    }

    private val CALL_VERBS = setOf("ara", "arar", "arasana", "arayın", "arayin", "arayabilir", "arayabilir misin", "aramak", "ararmısın", "çağır")
    private val CALL_FILLER = setOf("telefonla", "telefondan", "telefon", "bir", "şimdi", "hemen", "bana", "lütfen", "mısın", "misin", "musun",
        "müsün", "benim", "için", "istiyorum", "acil")
    private val NOT_CALL = listOf("youtube", "google", "internet", "radyo", "podcast", "kanal", "spotify", "şarkı", "müzik", "haber", "web",
        "yol", "rota", "benzin", "adres", "yakın", "harita")

    /** "X'i ara" bir telefon araması mı; öyleyse aranacak kişi. */
    private fun callTarget(text: String): String? {
        if (I18n.code != "tr") return null
        val tokens = text.split(' ').filter { it.isNotBlank() }
        val vi = tokens.indexOfLast { it in CALL_VERBS || it.startsWith("arar") || it.startsWith("arayı") }
        if (vi < 1) return null
        // Fiilden sonra sadece "mısın/lütfen" gibi dolgu olabilir
        if (tokens.drop(vi + 1).any { it !in CALL_FILLER }) return null
        if (NOT_CALL.any { k -> tokens.any { it.startsWith(k) } }) return null
        val who = tokens.take(vi).filterNot { it in CALL_FILLER }
        if (who.isEmpty() || who.size > 3) return null
        return who.joinToString(" ")
    }

    private suspend fun call(ui: CarUi, who: String, text: String) {
        when (val r = withContext(Dispatchers.IO) { com.newrex.auto.data.Caller.call(who) }) {
            is com.newrex.auto.data.Caller.Result.Called -> ui.toast(t("{0} aranıyor", r.name))
            com.newrex.auto.data.Caller.Result.NoHelper ->
                ui.toast(t("Arama için telefon uygulamaları bağlantısı gerekli (telefonda NewREX → Telefon uygulamaları)."), long = true)
            com.newrex.auto.data.Caller.Result.NoMatch -> {
                // Rehberde yoksa eskisi gibi internette aranır ("pizza ara")
                if (who.split(' ').size == 1 && who.length < 12) ui.toast(t("Rehberde “{0}” bulunamadı", who), long = true)
                else { openWeb(ui, WebPage.Mode.WEB, "https://www.google.com/search?q=" + enc(who)); ui.toast(t("Aranıyor: {0}", who)) }
            }
        }
    }

    private val MUSIC_STEMS = listOf("şarkı", "müzi", "parça", "albüm", "playlist")
    private val PLAY_STEMS = listOf("aç", "çal", "oynat", "dinlet", "koy")
    private val SPOTIFY_FILLER = setOf("herhangi", "bir", "bana", "biraz", "tane", "istiyorum", "lütfen", "rastgele",
        "karışık", "en", "sevilen", "popüler", "güzel", "mısın", "misin", "musun", "müsün", "bakalım", "dinlemek", "dinle",
        "çalma", "listesi", "listesini", "ile", "ve")
    private fun stem(w: String, stems: List<String>) = stems.any { w.startsWith(it) }

    /** Komut Spotify'da çalma isteği mi; öyleyse aranacak şey (sanatçı/şarkı). */
    private fun spotifyQuery(text: String, ctx: android.content.Context): String? {
        val spotify = text.contains("spotify")
        if (I18n.code != "tr" && !spotify) return null
        val tokens = text.split(' ').filter { it.isNotBlank() }
        if (!spotify) {
            // Spotify adı geçmiyorsa: "… şarkısını çal" gibi müzik + çal sözcüğü birlikte olmalı
            if (tokens.none { stem(it, MUSIC_STEMS) } || tokens.none { stem(it, PLAY_STEMS) }) return null
            if (!com.newrex.auto.data.SpotifyVoice.installed(ctx)) return null
        }
        val q = tokens.filterNot { w ->
            w.startsWith("spotify") || stem(w, MUSIC_STEMS) || stem(w, PLAY_STEMS) || w in SPOTIFY_FILLER
        }.map { w ->
            // Türkçe iyelik ve hal ekleri: "sagopanın" → "sagopa", "tarkandan" → "tarkan"
            Regex("^(.{3,}?)(nın|nin|nun|nün|ın|in|un|ün|dan|den|tan|ten)$").find(w)?.groupValues?.get(1) ?: w
        }.joinToString(" ").trim()
        return if (q.isBlank()) (if (spotify) "" else null) else q
    }

    private suspend fun spotify(ui: CarUi, q: String) {
        val ctx = ui.ctx
        if (q.isBlank()) { openPhoneApp(ui, "Spotify", com.newrex.auto.data.SpotifyVoice.PKG); return }
        ui.toast(t("Spotify'da çalınıyor: {0}", q))
        when (com.newrex.auto.data.SpotifyVoice.play(ctx, q)) {
            "ok" -> {}
            "nospotify" -> ui.toast(t("Telefonda Spotify yüklü değil."))
            "noaccess" -> ui.toast(t("Spotify'ı sesle çalmak için telefonda NewREX'e bildirim erişimi ver."), long = true)
            else -> ui.toast(t("Spotify çalmaya başlamadı. Telefonda Spotify'ı bir kez açıp hesabına girdiğinden emin ol."), long = true)
        }
    }

    private suspend fun openSahibinden(ui: CarUi, query: String) {
        val pkg = "com.sahibinden"
        val ctx = ui.ctx
        if (!runCatching { ctx.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)) {
            ui.toast(t("Telefonda Sahibinden uygulaması yüklü değil."))
            return
        }
        val direct = com.newrex.auto.DirectApps
        if (!direct.ownRunning()) {
            ui.toast(t("Telefon uygulamaları bağlantısı gerekli."), long = true)
            return
        }
        if (direct.displayId < 0) { ui.toast(t("Sahibinden açılamadı.")); return }
        if (!direct.open(ctx, pkg)) {
            ui.toast(t("Sahibinden araç ekranında açılamadı."), long = true)
            return
        }
        if (query.isBlank()) {
            ui.toast(t("Sahibinden araç ekranında açıldı."))
        } else {
            kotlinx.coroutines.delay(500)
            val url = "https://www.sahibinden.com/arama?query_text=" + enc(query)
            withContext(Dispatchers.IO) {
                direct.execOwn("am start -a android.intent.action.VIEW -d '$url' -p $pkg -f 0x10000000")
            }
            ui.toast(t("Sahibinden'de aranıyor: {0}", query))
        }
    }

    /** "X'i işaretle / haritada göster" → (X, false); "X'e yol tarifi / götür / git" → (X, true). */
    private fun mapsQuery(text: String): Pair<String, Boolean>? {
        // Ses tanıma "işaretle"yi bazen "inşaat", "işaret et" diye duyuyor; "haritada/haritalarda" geçiyorsa
        // cümle her durumda harita komutu sayılır
        val map = Regex("""\b(harita\p{L}*|google\s*maps?\p{L}*|maps\p{L}*|navigasyon\p{L}*)""")
        // Sonda "inşaat", "inşaatta" = yanlış duyulmuş "işaretle"
        val mark = Regex("""\b(işaretle\p{L}*|işaret\s+et\p{L}*|işaret\p{L}*|konumunu\s+göster\p{L}*|inşaat\p{L}*\s*$)""")
        val verbs = Regex("""\b(göster\p{L}*|bul\p{L}*|aç\p{L}*|inşaat\p{L}*|ara\b|arat\p{L}*|nerede\p{L}*)""")
        val nav = Regex("""\b(yol\s+tarif\p{L}*|götür\p{L}*|rota\p{L}*(\s+(oluştur|çiz|aç|başlat|ver)\p{L}*)?|navigasyon\s+başlat\p{L}*|git\b|gidelim\b|nasıl\s+gid\p{L}*)""")
        val hasMap = map.containsMatchIn(text)
        val isNav = nav.containsMatchIn(text) && (hasMap || Regex("""\b(yol\s+tarif|götür|rota|nasıl\s+gid)""").containsMatchIn(text))
        if (!isNav && !mark.containsMatchIn(text) && !hasMap) return null
        var q = text.replace(nav, " ").replace(mark, " ").replace(map, " ")
        if (hasMap) q = q.replace(verbs, " ")
        q = q.replace(Regex("""\b(bana|lütfen|beni|bir|tane|da|de|ta|te|için|yeri|yerini|konumu|konumunu|şimdi|hemen)\b"""), " ")
        // Ek kaldırılır: "Anıttepe'yi" → "Anıttepe", "Kızılay'a" → "Kızılay"
        q = q.replace(Regex("""['’]\p{L}{1,4}\b"""), "")
        q = clean(q)
        // "Oraya", "işaretli yere" gibi sözler son işaretlenen yeri anlatır
        val here = Regex("""\b(ora\p{L}*|işaretli\p{L}*|seçili\p{L}*|bulduğun\p{L}*|gösterdiğin\p{L}*|son|yer\p{L}*|başlat\p{L}*|aç|ver|şimdi)\b""")
        if (isNav && clean(q.replace(here, " ")).isBlank()) q = ""
        android.util.Log.i("NewREX-Ses", "harita: '$q' yol=$isNav son=$lastPlace")
        if (q.isBlank()) {
            // "Yol tarifini başlat": en son işaretlenen yere
            if (isNav && lastPlace.isNotBlank()) return lastPlace to true
            return null
        }
        return q to isNav
    }

    /** En son haritada işaretlenen / yol tarifi istenen yer ("yol tarifini başlat" buna gider). */
    private var lastPlace = ""

    /** Google Maps'i araç ekranında açar ve yeri işaretler (ya da yol tarifini açar). */
    private suspend fun openMaps(ui: CarUi, query: String, nav: Boolean) {
        val pkg = "com.google.android.apps.maps"
        val ctx = ui.ctx
        if (!runCatching { ctx.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)) {
            ui.toast(t("Telefonda Google Haritalar yüklü değil.")); return
        }
        val direct = com.newrex.auto.DirectApps
        if (!direct.ownRunning() || direct.displayId < 0) {
            ui.toast(t("Telefon uygulamaları bağlantısı gerekli."), long = true); return
        }
        if (!direct.open(ctx, pkg)) { ui.toast(t("Google Haritalar araç ekranında açılamadı."), long = true); return }
        kotlinx.coroutines.delay(500)
        // Maps açıkken "geo:" bağlantısını yok sayıyor; web biçimindeki bağlantı açık haritada da işaretler
        val uri = if (nav) "https://www.google.com/maps/dir/?api=1&travelmode=driving&dir_action=navigate&destination=" + enc(query).replace("+", "%20")
            else "https://www.google.com/maps/search/?api=1&query=" + enc(query).replace("+", "%20")
        withContext(Dispatchers.IO) {
            direct.execOwn("am start --display ${direct.displayId} -a android.intent.action.VIEW -d '$uri' -p $pkg -f 0x10000000")
        }
        lastPlace = query
        val msg = if (nav) t("{0} için yol tarifi başlıyor", query) else t("{0} haritada işaretlendi. Yol tarifi için 'yol tarifini başlat' de.", query)
        ui.toast(msg); com.newrex.auto.Speaker.speak(ctx, msg)
    }

    private fun play(ui: CarUi, e: MediaEntry, list: List<MediaEntry>) {
        val l = if (e in list) list.filter { it.kind == e.kind } else listOf(e)
        // TV: aynı adlı diğer yayınlar ("ATV HD", "ATV 1080p") yedek olur; açılmazsa 10 sn'de onlara geçilir
        fun base(n: String) = n.lowercase().replace(Regex("""\[[^\]]*\]|\([^)]*\)|\b(fhd|uhd|hd|sd|4k|hevc|tr|türkiye|turkey|canlı|live|yedek|backup|\d{3,4}p)\b|[^\p{L}\d]"""), "")
        val key = base(e.title)
        val alts = if (e.kind == Kind.TV && key.isNotBlank()) list.filter { it !== e && it.kind == Kind.TV && base(it.title) == key } else emptyList()
        PlayerHub.playWithBackups(l, l.indexOf(e).coerceAtLeast(0), alts)
        if (e.kind == Kind.TV) ui.push(PlayerPage(ui))
        ui.toast(t("{0} açılıyor", e.title))
    }

    private fun unknown(ui: CarUi, heard: String, alts: List<String> = emptyList()) {
        if (!com.newrex.auto.data.Assistant.configured) {
            ui.toast(t("“{0}” dediğini anladım ama ne yapacağımı bilemedim. Ne yapmamı istersin?", heard), long = true)
            return
        }
        // Hazır komut değil: yapay zekâ asistanına sorulur, cevap ekranda büyük yazılır ve sesli okunur
        ui.showAssistant("“$heard”\n" + t("Düşünüyorum…"), seconds = 40)
        scope.launch {
            // Ses tanımanın diğer tahminleri de verilir: yanlış duyulan kelimeyi yapay zekâ bağlamdan düzeltir
            val others = alts.drop(1).map { it.trim() }.filter { it.isNotBlank() && !it.equals(heard, true) }.distinct().take(3)
            val q = if (others.isEmpty()) heard else "$heard (" + t("başka olası duyuşlar") + ": " + others.joinToString(" | ") + ")"
            val a = withContext(Dispatchers.IO) { com.newrex.auto.data.Assistant.ask(q) }
            val text = a.text ?: when (a.error) {
                "key" -> t("Yapay zekâ anahtarı çalışmıyor. Telefonda NewREX → Yapay zekâ asistanı bölümünden kontrol et.")
                "limit" -> t("Kullanım sınırı doldu, biraz sonra tekrar dene.")
                "refusal" -> t("Bu soruya cevap veremiyorum.")
                "net" -> t("İnternete bağlanılamadı.")
                else -> t("Şu an cevap alınamadı, tekrar dene.")
            }
            ui.showAssistant(if (a.text != null) "“$heard”\n\n$text" else text, seconds = if (a.text != null) 60 else 0)
            if (a.text == null) { chatting = false; com.newrex.auto.Speaker.speak(ui.ctx, text); return@launch }
            chatting = true
            // Cevap okununca mikrofon kendiliğinden açılır: devam sorusu sorulabilir (sessiz kalınırsa sohbet biter)
            com.newrex.auto.Speaker.speak(ui.ctx, text) {
                if (chatting) VoiceCommand.listen(ui.ctx, onError = { chatting = false }) { texts -> handle(ui, texts) }
            }
        }
    }

    private fun help(ui: CarUi) {
        val s = t("Anlayamadım. Ne yapmamı istersin? Tekrar söyler misin?")
        ui.toast(s); com.newrex.auto.Speaker.speak(ui.ctx, s)
    }
}
