// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.newrex.auto.data.NaturalVoice

/**
 * Asistan cevaplarını sesli okur; okurken çalan müziğin sesi kısılır, bitince geri gelir.
 * Doğal ses seçiliyse (Gemini) insan gibi bir sesle okunur; olmazsa telefonun kendi sesi kullanılır.
 */
object Speaker {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    private var focus: AudioFocusRequest? = null
    private val main = Handler(Looper.getMainLooper())

    /** Her yeni okuma (ya da durdurma) bu sayıyı artırır; eski, geç gelen ses çalınmaz. */
    @Volatile private var gen = 0
    @Volatile private var track: AudioTrack? = null

    // Araçta navigasyon sesi kanalından çalınır (Android Auto bu kanalı her zaman araca iletir, müziği kısar)
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val pool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }

    /** İlk cümle ayrı seslendirilir; o çalarken kalanı hazırlanır (ses daha çabuk başlar). */
    private fun chunks(text: String): List<String> {
        val m = Regex("""^(.{12,90}?[.!?,])\s+(.+)$""", RegexOption.DOT_MATCHES_ALL).find(text.trim())
        return if (m != null) listOf(m.groupValues[1], m.groupValues[2]) else listOf(text.trim())
    }

    /** @param voice doğal ses adı (boşsa ayardaki ses; ayar da boşsa telefonun sesi). */
    fun speak(context: Context, text: String, voice: String? = null, onDone: (() -> Unit)? = null) {
        val app = context.applicationContext
        val my = ++gen
        doneCb = onDone
        stopTrack()
        runCatching { tts?.stop() }
        val v = voice ?: com.newrex.auto.data.Prefs.aiVoice
        if (v.isNotBlank() && com.newrex.auto.data.Prefs.geminiKey.isNotBlank()) {
            val parts = chunks(text)
            val jobs = parts.map { p -> pool.submit<NaturalVoice.Pcm?> { NaturalVoice.synth(p, v) } }
            pool.execute {
                for ((i, job) in jobs.withIndex()) {
                    // Doğal ses seçiliyse telefonun robotik sesine hiç geçilmez: gelmezse bir kez daha istenir
                    var pcm = runCatching { job.get(15000L, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()
                    if (my != gen) return@execute
                    if (pcm == null) {
                        android.util.Log.w("NewREX-AI", "Doğal ses gelmedi, tekrar isteniyor")
                        pcm = runCatching { NaturalVoice.synth(parts[i], v) }.getOrNull()
                        if (my != gen) return@execute
                    }
                    if (pcm == null) { android.util.Log.w("NewREX-AI", "Doğal ses alınamadı, parça atlandı"); continue }
                    if (!play(app, pcm, my)) android.util.Log.w("NewREX-AI", "Doğal ses çalınamadı")
                }
                if (my == gen) finished()
            }
        } else phone(app, text)
    }

    @Volatile private var doneCb: (() -> Unit)? = null

    /** Okuma bitti: bekleyen "bitince" işi ana iş parçacığında bir kez çalışır. */
    private fun finished() {
        val cb = doneCb ?: return
        doneCb = null
        main.post(cb)
    }

    fun stop() {
        doneCb = null
        gen++
        stopTrack()
        runCatching { tts?.stop() }
    }

    private fun stopTrack() {
        track?.let { runCatching { it.pause(); it.flush(); it.release() } }
        track = null
    }

    /** Doğal sesi çalar (arka plan iş parçacığında, bitene kadar bekler). */
    private fun play(context: Context, pcm: NaturalVoice.Pcm, my: Int): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val t = runCatching {
            AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(pcm.rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(pcm.rate, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT), pcm.rate / 2))
                .build()
        }.getOrNull() ?: return false
        if (my != gen) { t.release(); return true }
        track = t
        duck(am)
        try {
            t.play()
            var off = pcm.offset
            val end = pcm.offset + (pcm.length and 1.inv())
            while (off < end && my == gen) {
                val n = t.write(pcm.data, off, minOf(8192, end - off))
                if (n <= 0) break
                off += n
            }
            // Arabellekte kalan da çalınsın
            val frames = (pcm.length / 2)
            val until = android.os.SystemClock.uptimeMillis() + 3000
            while (my == gen && t.playbackHeadPosition < frames && android.os.SystemClock.uptimeMillis() < until) Thread.sleep(40)
        } catch (e: Exception) {
            // Doğal ses çalınamadı: telefonun sesine düşülsün (yoksa cevap sessiz kalıyordu)
            android.util.Log.w("NewREX-AI", "Doğal ses çalınamadı: ${e.message}")
            if (track === t) { runCatching { t.stop(); t.release() }; track = null }
            return false
        } finally {
            if (track === t) { runCatching { t.stop(); t.release() }; track = null }
            if (my == gen && track == null) release(am)
        }
        return true
    }

    /** Telefonun kendi sesiyle okur. */
    private fun phone(app: Context, text: String) {
        val engine = tts
        if (engine != null && ready) { doSpeak(app, engine, text); return }
        // Motor önceki denemede açılamadıysa (ses hiç çıkmıyordu) baştan kurulur
        if (engine != null && pending == null && !ready) { runCatching { engine.shutdown() }; tts = null }
        pending = text
        if (tts != null) return
        tts = TextToSpeech(app) { status ->
            val e = tts ?: return@TextToSpeech
            runCatching { e.setAudioAttributes(attrs) }
            fun ok(r: Int) = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
            ready = status == TextToSpeech.SUCCESS &&
                (ok(e.setLanguage(I18n.locale())) || ok(e.setLanguage(java.util.Locale(I18n.locale().language))) || ok(e.setLanguage(java.util.Locale.getDefault())))
            if (!ready) android.util.Log.w("NewREX-AI", "Telefon sesi açılamadı: $status")
            val p = pending
            pending = null
            if (p != null) { if (ready) doSpeak(app, e, p) else { runCatching { e.shutdown() }; tts = null; finished() } }
        }
    }

    private fun duck(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= 26) {
            focus?.let { am.abandonAudioFocusRequest(it) }
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
            focus = req
            am.requestAudioFocus(req)
        }
    }

    private fun doSpeak(context: Context, engine: TextToSpeech, text: String) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        duck(am)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { release(am); finished() }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { release(am); finished() }
        })
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "newrex_assistant")
    }

    private fun release(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= 26) focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
    }
}
