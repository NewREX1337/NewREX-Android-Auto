// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.data

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.newrex.auto.DriveState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.UUID

/**
 * OBD-II: araca takılan Bluetooth ELM327 adaptörüyle motor beyninden canlı veri (hız, devir, motor sıcaklığı,
 * akü voltajı, yakıt, motor yükü) ve arıza kodları okunur. Adaptör telefonda bir kez eşleştirilip NewREX'te
 * seçilir; araç bağlanınca kendiliğinden bağlanır, kontak kapalıysa ara ara yeniden dener.
 * Veriler sadece telefonda kalır, hiçbir yere gönderilmez.
 *
 * Sorgulama düzeni (hız/devir her turda, diğerleri seyrek; okunamayan değerde son değerin korunması)
 * msmmsm'in NewREX fork'undaki ObdManager'dan uyarlandı (GPL-3.0); oradaki ayrıştırma hataları burada düzeltildi.
 */
object Obd {
    enum class State { OFF, CONNECTING, CONNECTED, NO_ECU, ERROR }

    data class Live(
        val speedKmh: Int? = null,
        val rpm: Int? = null,
        val coolantC: Int? = null,
        val volt: Float? = null,
        val fuelPct: Int? = null,
        val loadPct: Int? = null,
    )

    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    val state = MutableStateFlow(State.OFF)
    val live = MutableStateFlow(Live())

    /** Standart OBD-II verisi (SAE J1979, mod 01): ad, birim, grup, gösterge aralığı ve çözme formülü. */
    class Def(val pid: String, val name: String, val unit: String, val group: String,
              val min: Float, val max: Float, val decimals: Int = 0, val warn: Float? = null, val f: (IntArray) -> Float?)

    private fun ab(b: IntArray) = if (b.size >= 2) (b[0] * 256 + b[1]).toFloat() else null

    val DEFS: List<Def> = listOf(
        Def("0C", "Motor devri", "rpm", "Motor", 0f, 7000f, warn = 5500f) { ab(it)?.div(4) },
        Def("0D", "Hız", "km/s", "Motor", 0f, 220f) { it[0].toFloat() },
        Def("04", "Motor yükü", "%", "Motor", 0f, 100f) { it[0] * 100f / 255 },
        Def("43", "Mutlak motor yükü", "%", "Motor", 0f, 100f) { ab(it)?.times(100f / 255) },
        Def("61", "İstenen tork", "%", "Motor", -125f, 130f) { it[0] - 125f },
        Def("62", "Gerçek tork", "%", "Motor", -125f, 130f) { it[0] - 125f },
        Def("63", "Referans tork", "Nm", "Motor", 0f, 500f) { ab(it) },
        Def("0E", "Ateşleme avansı", "°", "Motor", -64f, 64f, 1) { it[0] / 2f - 64 },
        Def("1F", "Motor çalışma süresi", "sn", "Motor", 0f, 7200f) { ab(it) },

        Def("05", "Motor sıcaklığı", "°C", "Sıcaklık", -40f, 130f, warn = 110f) { it[0] - 40f },
        Def("5C", "Motor yağı sıcaklığı", "°C", "Sıcaklık", -40f, 150f, warn = 125f) { it[0] - 40f },
        Def("0F", "Emme havası", "°C", "Sıcaklık", -40f, 80f) { it[0] - 40f },
        Def("46", "Dış hava", "°C", "Sıcaklık", -40f, 60f) { it[0] - 40f },
        Def("3C", "Katalizör (ön)", "°C", "Sıcaklık", 0f, 900f, warn = 850f) { ab(it)?.div(10)?.minus(40) },
        Def("3E", "Katalizör (arka)", "°C", "Sıcaklık", 0f, 900f, warn = 850f) { ab(it)?.div(10)?.minus(40) },
        Def("3D", "Katalizör 2 (ön)", "°C", "Sıcaklık", 0f, 900f, warn = 850f) { ab(it)?.div(10)?.minus(40) },

        Def("2F", "Yakıt seviyesi", "%", "Yakıt", 0f, 100f) { it[0] * 100f / 255 },
        Def("5E", "Yakıt tüketimi", "L/sa", "Yakıt", 0f, 30f, 1) { ab(it)?.div(20) },
        Def("10", "Hava akışı (MAF)", "g/sn", "Yakıt", 0f, 150f, 1) { ab(it)?.div(100) },
        Def("0B", "Manifold basıncı", "kPa", "Yakıt", 0f, 255f) { it[0].toFloat() },
        Def("33", "Hava basıncı", "kPa", "Yakıt", 60f, 110f) { it[0].toFloat() },
        Def("0A", "Yakıt basıncı", "kPa", "Yakıt", 0f, 765f) { it[0] * 3f },
        Def("22", "Yakıt rampası basıncı", "kPa", "Yakıt", 0f, 5000f) { ab(it)?.times(0.079f) },
        Def("23", "Yakıt rampası basıncı", "bar", "Yakıt", 0f, 300f) { ab(it)?.times(0.1f) },
        Def("06", "Kısa yakıt ayarı", "%", "Yakıt", -25f, 25f, 1) { (it[0] - 128) * 100f / 128 },
        Def("07", "Uzun yakıt ayarı", "%", "Yakıt", -25f, 25f, 1) { (it[0] - 128) * 100f / 128 },
        Def("44", "İstenen hava/yakıt oranı", "λ", "Yakıt", 0.5f, 1.5f, 2) { ab(it)?.times(2f / 65536) },
        Def("24", "Lambda sensörü 1", "λ", "Yakıt", 0.5f, 1.5f, 2) { ab(it)?.times(2f / 65536) },
        Def("34", "Lambda sensörü 1", "λ", "Yakıt", 0.5f, 1.5f, 2) { ab(it)?.times(2f / 65536) },
        Def("14", "Oksijen sensörü 1", "V", "Yakıt", 0f, 1.3f, 2) { it[0] / 200f },
        Def("15", "Oksijen sensörü 2", "V", "Yakıt", 0f, 1.3f, 2) { it[0] / 200f },
        Def("2E", "Buhar tahliyesi", "%", "Yakıt", 0f, 100f) { it[0] * 100f / 255 },
        Def("2C", "EGR", "%", "Yakıt", 0f, 100f) { it[0] * 100f / 255 },

        Def("11", "Gaz kelebeği", "%", "Pedal", 0f, 100f) { it[0] * 100f / 255 },
        Def("45", "Bağıl gaz kelebeği", "%", "Pedal", 0f, 100f) { it[0] * 100f / 255 },
        Def("4C", "İstenen gaz kelebeği", "%", "Pedal", 0f, 100f) { it[0] * 100f / 255 },
        Def("49", "Gaz pedalı", "%", "Pedal", 0f, 100f) { it[0] * 100f / 255 },
        Def("4A", "Gaz pedalı (2)", "%", "Pedal", 0f, 100f) { it[0] * 100f / 255 },
        Def("5A", "Bağıl gaz pedalı", "%", "Pedal", 0f, 100f) { it[0] * 100f / 255 },

        Def("5B", "Hibrit akü", "%", "Elektrik", 0f, 100f) { it[0] * 100f / 255 },
        Def("42", "Beyin voltajı", "V", "Elektrik", 10f, 16f, 1, warn = 15.2f) { ab(it)?.div(1000) },

        Def("21", "Arıza lambasıyla gidilen", "km", "Kayıt", 0f, 65535f) { ab(it) },
        Def("4D", "Arıza lambasıyla geçen süre", "dk", "Kayıt", 0f, 65535f) { ab(it) },
        Def("31", "Kod silindikten beri", "km", "Kayıt", 0f, 65535f) { ab(it) },
        Def("4E", "Kod silindikten beri", "dk", "Kayıt", 0f, 65535f) { ab(it) },
        Def("30", "Isınma sayısı (silinmeden beri)", "", "Kayıt", 0f, 255f) { it[0].toFloat() },
        Def("A6", "Kilometre", "km", "Kayıt", 0f, 999999f) {
            if (it.size >= 4) ((it[0].toLong() shl 24) + (it[1] shl 16) + (it[2] shl 8) + it[3]).toFloat() / 10 else null
        },
    )

    /** Canlı okunan bütün değerler (PID → değer). Hız/devir de burada. */
    val values = MutableStateFlow<Map<String, Float>>(emptyMap())
    /** Arıza lambası yanıyor mu ve kayıtlı kod sayısı (0101). */
    val mil = MutableStateFlow<Pair<Boolean, Int>?>(null)
    /** Arabanın desteklediğini söylediği veriler (bağlantı başında öğrenilir). */
    val supportedPids = MutableStateFlow<Set<String>>(emptySet())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val io = Mutex()
    private var job: Job? = null
    private var socket: BluetoothSocket? = null
    private var appContext: Context? = null
    private var isCan = true
    /** Aracın desteklemediği veriler bir daha sorulmaz (bağlantı boyunca). */
    private val unsupported = HashSet<String>()
    /** Sorular sadece motor beynine mi soruluyor (ATSH7E0). */
    private var engineOnly = false
    private val broadcastPids = HashSet<String>()
    /** Üst üste boş cevap sayısı: tek bir "veri yok" (ör. hibritte motor dururken) veriyi kapatmasın. */
    private val misses = HashMap<String, Int>()
    /** Aracın 0100 cevabında "destekliyorum" dediği veriler (01–20); bilinmiyorsa null. */
    private var supported: Set<Int>? = null

    /**
     * Adaptörle konuşmaların kaydı. Telefona dosya olarak yazılır: arabadan ayrılınca ya da uygulama kapanınca
     * da kalır (sorun olursa sonradan bakılsın diye). Sadece telefonda durur, hiçbir yere gönderilmez.
     */
    private val pending = ArrayList<String>()
    private var lastFlush = 0L
    private val timeFmt = java.text.SimpleDateFormat("dd.MM HH:mm:ss", java.util.Locale.US)
    private fun logFile(): java.io.File? = appContext?.let { java.io.File(it.filesDir, "obd_log.txt") }

    /** Kaydın son kısmı (en yeni en altta). */
    fun logText(context: Context): String {
        appContext = appContext ?: context.applicationContext
        flushLog(force = true)
        val f = logFile() ?: return ""
        if (!f.exists()) return ""
        return runCatching { f.readLines().takeLast(250).joinToString("\n") }.getOrDefault("")
    }

    private var lastLogged = ""
    private fun logLine(s: String) {
        // Araç yokken tekrar eden "bağlanamadı" satırları araçtaki asıl kaydı silmesin
        if (s.startsWith("— bağlanamadı") && s == lastLogged) return
        lastLogged = s
        val line = timeFmt.format(java.util.Date()) + "  " + s.replace('\r', ' ').replace('\n', ' ').trim().take(160)
        synchronized(pending) { pending += line }
        android.util.Log.i("NewREX-OBD", s.take(300))
        flushLog(force = false)
    }

    private fun flushLog(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastFlush < 5_000) return
        lastFlush = now
        val lines = synchronized(pending) { if (pending.isEmpty()) return; ArrayList(pending).also { pending.clear() } }
        val f = logFile() ?: return
        runCatching {
            f.appendText(lines.joinToString("\n", postfix = "\n"))
            // Dosya büyümesin: 300 KB'ı geçince son yarısı kalır
            if (f.length() > 300_000) f.writeText(f.readLines().takeLast(1500).joinToString("\n", postfix = "\n"))
        }
    }

    fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    val configured get() = Prefs.obdMac.isNotBlank()

    /** Telefonla eşleşmiş Bluetooth cihazları; adı OBD/ELM gibi olanlar başta. */
    @SuppressLint("MissingPermission")
    fun pairedDevices(context: Context): List<BluetoothDevice> {
        if (!hasPermission(context)) return emptyList()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        val list = runCatching { adapter.bondedDevices?.toList() }.getOrNull().orEmpty()
        val hint = Regex("obd|elm|vlink|v-link|vgate|icar|konnwei|scan|car", RegexOption.IGNORE_CASE)
        return list.sortedByDescending { runCatching { hint.containsMatchIn(it.name ?: "") }.getOrDefault(false) }
    }

    fun start(context: Context) {
        appContext = context.applicationContext
        if (!configured || !hasPermission(context)) { state.value = State.OFF; return }
        if (job?.isActive == true) return
        job = scope.launch { loop() }
    }

    fun restart(context: Context) {
        val wasRunning = job?.isActive == true
        stop()
        if (wasRunning || DriveStateActive.active) start(context)
    }

    fun stop() {
        job?.cancel()
        job = null
        close()
        state.value = State.OFF
        live.value = Live()
        DriveState.setObdSpeed(null)
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.loop() {
        var wait = 5_000L
        while (isActive) {
            // Test uygulaması (Araç Veri Kâşifi) taramadayken adaptör ona bırakılır
            if (System.currentTimeMillis() < pausedUntil) { state.value = State.OFF; delay(2_000); continue }
            state.value = State.CONNECTING
            val result = runCatching { connect() }
            if (result.isSuccess) {
                state.value = State.CONNECTED
                wait = 5_000L
                val end = runCatching { poll() }.exceptionOrNull()
                logLine("— bağlantı bitti: ${end?.javaClass?.simpleName ?: "?"} ${end?.message ?: ""}")
            } else {
                val e = result.exceptionOrNull()
                state.value = if (e is NoEcu) State.NO_ECU else State.ERROR
                logLine(if (e is NoEcu) "— araç cevap vermedi (kontak kapalı olabilir)" else "— bağlanamadı: ${e?.javaClass?.simpleName} ${e?.message ?: ""}")
            }
            close()
            flushLog(force = true)
            // Son okunan değerler ekranda kalır (motor sıcaklığı vb. kaybolmasın); hız artık bilinmediği için silinir
            live.value = live.value.copy(speedKmh = null, rpm = null)
            values.value = values.value - setOf("0C", "0D")
            DriveState.setObdSpeed(null)
            delay(wait)
            wait = (wait * 2).coerceAtMost(60_000L)
        }
    }

    @Volatile private var pausedUntil = 0L

    /** Adaptörü belirtilen süre başka uygulamaya bırakır (0 = hemen geri al). */
    fun pauseFor(ms: Long) {
        pausedUntil = if (ms <= 0) 0L else System.currentTimeMillis() + ms
        logLine(if (ms > 0) "— adaptör test uygulamasına bırakıldı (${ms / 60000} dk)" else "— adaptör geri alındı")
        if (ms > 0) close()
    }

    private class NoEcu : IOException()

    @SuppressLint("MissingPermission")
    private suspend fun connect() {
        val ctx = appContext ?: throw IOException()
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IOException()
        if (!adapter.isEnabled) throw IOException()
        val device = adapter.getRemoteDevice(Prefs.obdMac)
        runCatching { adapter.cancelDiscovery() }
        val s = try {
            device.createRfcommSocketToServiceRecord(SPP).also { it.connect() }
        } catch (e: IOException) {
            // Bazı ucuz adaptörler güvenli bağlantıyı kabul etmez
            device.createInsecureRfcommSocketToServiceRecord(SPP).also { it.connect() }
        }
        socket = s
        unsupported.clear()
        misses.clear()
        supported = null
        logLine("— bağlandı: ${Prefs.obdName}")
        send("ATZ", 4_000)
        delay(500)
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) send(c)
        // İlk sorgu protokolü bulur (birkaç saniye sürebilir). Kontak kapalıysa araç cevap vermez.
        val first = send("0100", 12_000)
        val c0 = clean(first)
        val at0 = c0.indexOf("4100")
        if (at0 < 0) throw NoEcu()
        // Desteklenen veriler: 4 bayt, en soldaki bit PID 01
        // Birden çok beyin (motor, hibrit sistemi) cevap verebilir: hepsinin söyledikleri birleştirilir
        val all = HashSet<Int>()
        fun addBits(base: Int, hex: String) { val bits = hex.toLong(16); (1..32).forEach { k -> if (bits and (1L shl (32 - k)) != 0L) all += base + k } }
        Regex("4100([0-9A-F]{8})").findAll(c0).forEach { addBits(0, it.groupValues[1]) }
        // İlk soru protokol ararken yavaş beyinlerin cevabı kaçabiliyor (bazen 17, bazen 54 veri): iki kez daha sorulur
        var c0all = c0
        repeat(2) { val r = clean(send("0100", 4_000)); c0all += r; Regex("4100([0-9A-F]{8})").findAll(r).forEach { addBits(0, it.groupValues[1]) } }
        // 0120, 0140 … : her blok bir sonrakini destekleyip desteklemediğini söyler
        var base = 0
        while (base < 0xC0 && (base + 0x20) in all) {
            base += 0x20
            val hb = "%02X".format(base)
            var ms = emptyList<MatchResult>()
            for (t in 1..2) { ms = Regex("41${hb}([0-9A-F]{8})").findAll(clean(send("01$hb", 4_000))).toList(); if (ms.isNotEmpty()) break }
            if (ms.isEmpty()) break
            ms.forEach { addBits(base, it.groupValues[1]) }
        }
        // Önceki bağlantılarda görülenlerle birleştirilir: liste bağlantıdan bağlantıya küçülmez
        Prefs.obdPids.split(',').mapNotNull { it.toIntOrNull(16) }.forEach { all += it }
        if (all.isNotEmpty()) Prefs.obdPids = all.sorted().joinToString(",") { "%02X".format(it) }
        supported = all.takeIf { it.isNotEmpty() }
        supportedPids.value = all.map { "%02X".format(it) }.toSet()
        logLine("araç destekliyor: " + all.sorted().joinToString(" ") { "%02X".format(it) })
        val proto = send("ATDPN").trim().uppercase()
        isCan = proto.lastOrNull()?.let { it in "6789ABC" } ?: true
        // Adaptör cevap beklemeyi kısa tutup yavaş beyinleri kaçırmasın (en fazla ~400 ms bekler)
        send("ATST64")
        engineOnly = false
        broadcastPids.clear()
        // Birden çok beyin cevap veriyorsa (Toyota hibrit: 4 beyin) sorular doğrudan motor beynine sorulur:
        // tek ve hızlı cevap gelir, motor sıcaklığı gibi veriler kaçmaz. Motor beyni vermezse hepsine sorulur.
        val ecus = maxOf(Regex("4100[0-9A-F]{8}").findAll(c0).count(), Regex("4100[0-9A-F]{8}").findAll(c0all).count() / 3)
        if (isCan && ecus > 1) {
            send("ATSH7E0")
            val test = clean(send("0105")) + clean(send("010C"))
            engineOnly = "4105" in test || "410C" in test
            logLine("$ecus beyin cevap veriyor; " + if (engineOnly) "sorular motor beynine soruluyor" else "motor beyni cevap vermedi, hepsine soruluyor")
            if (!engineOnly) send("ATSH7DF")
        }
    }

    /** Sürekli sorulan değerlerin önceliği: gösterge ve tüketim için sık, kayıt bilgileri seyrek. */
    private val FAST = setOf("11", "10", "5E", "04", "62", "0E")

    /** Gaz pedalı ham değeri boştayken %15-18 gösteriyor: boştaki ve en çok basılan değere göre %0-100'e çevrilir. */
    private var pedalRest = Float.MAX_VALUE
    private var pedalTop = 0f
    private val SLOW = setOf("21", "4D", "31", "4E", "30", "A6", "1F", "33", "46", "2F", "5B", "5C")

    private fun put(m: HashMap<String, Float>, d: Def, b: IntArray?) {
        if (b == null) return
        runCatching { d.f(b) }.getOrNull()?.takeIf { !it.isNaN() }?.let { m[d.pid] = it }
    }

    private suspend fun poll() {
        var i = 0
        var deadSince = 0L
        var fastIdx = 0
        var slowIdx = 0
        var midIdx = 0
        val byPid = DEFS.associateBy { it.pid }
        fun want(p: String) = supported?.contains(p.toInt(16)) ?: true
        // Kilometre: araba arada bir veriyor; bağlanınca birkaç kez sorulur, okunan son değer saklanır
        Prefs.obdOdo.takeIf { it > 0 }?.let { values.value = values.value + ("A6" to it) }
        if (want("A6")) for (t in 1..3) {
            val b = pid("A6") ?: run { delay(150); null } ?: continue
            byPid["A6"]?.let { d -> runCatching { d.f(b) }.getOrNull()?.takeIf { it > 0 }?.let { km ->
                Prefs.obdOdo = km; CarLog.setOdometer(km); values.value = values.value + ("A6" to km) } }
            break
        }
        while (true) {
            var l = live.value
            val m = HashMap(values.value)
            // Hız en önce ve tur ortasında bir daha okunur (gösterge gecikmesin)
            pid("0D")?.let { b ->
                l = l.copy(speedKmh = b[0]); m["0D"] = b[0].toFloat()
                DriveState.setObdSpeed(b[0] / 3.6f)
            }
            // Gaz pedalı: tek beyinden geliyorsa her turda; bütün beyinlere sormak gerekiyorsa (yavaş) iki turda bir
            if (want("49") && (i % 2 == 0 || !(engineOnly && "49" in broadcastPids))) pid("49")?.let { b ->
                val raw = b[0] * 100f / 255
                m["49"] = raw
                if (raw < pedalRest) pedalRest = raw
                if (raw > pedalTop) pedalTop = raw
                val span = maxOf(pedalTop - pedalRest, 55f)
                m["PED"] = ((raw - pedalRest) / span * 100f).coerceIn(0f, 100f)
            }
            pid("0C")?.takeIf { it.size >= 2 }?.let { val r = (it[0] * 256 + it[1]) / 4; l = l.copy(rpm = r); m["0C"] = r.toFloat() }
            // Her turda bir sık, üç turda bir orta, on turda bir seyrek veri
            val fast = FAST.filter(::want)
            if (fast.isNotEmpty()) { val p = fast[fastIdx++ % fast.size]; put(m, byPid.getValue(p), pid(p)) }
            if (i % 3 == 0) {
                val mid = DEFS.map { it.pid }.filter { it !in FAST && it !in SLOW && it != "0C" && it != "0D" && want(it) }
                if (mid.isNotEmpty()) { val p = mid[midIdx++ % mid.size]; put(m, byPid.getValue(p), pid(p)) }
            }
            if (i % 10 == 0) {
                val slow = SLOW.filter(::want)
                if (slow.isNotEmpty()) { val p = slow.elementAt(slowIdx++ % slow.size); put(m, byPid.getValue(p), pid(p)) }
            }
            if (i % 3 == 0 || i % 10 == 0) pid("0D")?.let { b ->
                l = l.copy(speedKmh = b[0]); m["0D"] = b[0].toFloat()
                DriveState.setObdSpeed(b[0] / 3.6f)
            }
            m["05"]?.let { l = l.copy(coolantC = it.toInt()) }
            m["04"]?.let { l = l.copy(loadPct = it.toInt()) }
            m["2F"]?.let { l = l.copy(fuelPct = it.toInt()) }
            m["A6"]?.takeIf { it > 0 && it != Prefs.obdOdo }?.let { Prefs.obdOdo = it; CarLog.setOdometer(it) }
            if (i % 10 == 0 && "RV" !in unsupported) {
                val v = Regex("""(\d{1,2}\.\d)""").find(send("ATRV"))?.value?.toFloatOrNull()
                if (v != null) { l = l.copy(volt = v); m["RV"] = v } else unsupported += "RV"
            }
            if (i % 50 == 0) pid("01")?.let { b -> mil.value = ((b[0] and 0x80) != 0) to (b[0] and 0x7F) }
            values.value = m
            live.value = l
            if (i % 40 == 0) logLine("değerler: " + m.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${"%.1f".format(Locale.US, it.value)}" })
            // Hız ve devir 20 sn boyunca hiç gelmiyorsa araç kapanmıştır: bağlantı yenilenir
            val alive = misses["0D"] == null || misses["0C"] == null
            if (alive) deadSince = 0L else if (deadSince == 0L) deadSince = System.currentTimeMillis()
            else if (System.currentTimeMillis() - deadSince > 20_000) throw IOException("araç cevap vermiyor")
            i++
            delay(30)
        }
    }

    /**
     * Bütün beyinlere sorulunca her beyin kendi satırında cevap verir (başlıklı: "7E8 03 41 49 2E").
     * Önce motor beyni (7E8), yoksa hibrit beyni (7EA), yoksa ilk cevap alınır; diğerlerinin baytları karışmaz
     * (önceden ilk eşleşmenin arkasındaki bütün baytlar alınıyordu, gaz pedalı gibi veriler başka beyinden sabit geliyordu).
     */
    private fun pickEcu(r: String, p: String): String {
        val lines = r.split('\r', '\n').map { clean(it) }.filter { "41$p" in it }
        if (lines.size > 1 || (lines.isNotEmpty() && i40 % 40 == 0)) logLine("$p cevapları: " + lines.joinToString(" | "))
        i40++
        val best = lines.firstOrNull { it.startsWith("7E8") } ?: lines.firstOrNull { it.startsWith("7EA") } ?: lines.firstOrNull() ?: return r
        return best.substring(best.indexOf("41$p"))
    }
    private var i40 = 0

    /** Mod 01 verisi: cevaptaki "41 <pid>" sonrasındaki baytlar; desteklenmiyorsa null. */
    private suspend fun pid(p: String): IntArray? {
        if (p in unsupported) return null
        // 5 kez üst üste cevap gelmediyse 10 turda bir yeniden denenir (bırakılmaz)
        val m = misses[p] ?: 0
        if (m >= 5 && m % 10 != 0) { misses[p] = m + 1; return null }
        // Motor beyninin vermediği ve bütün beyinlere sorunca gelen veri bundan sonra hep bütün beyinlere sorulur
        val wide = engineOnly && p in broadcastPids
        if (wide) { send("ATSH7DF"); send("ATH1") }
        // Tek beyne soruluyorsa sona "1" eklenir: adaptör ilk cevapta durur, zaman aşımını beklemez (gecikme buradan geliyordu)
        var r = send(if (engineOnly && isCan && !wide) "01${p}1" else "01$p")
        if (wide) { send("ATH0"); send("ATSH7E0"); r = pickEcu(r, p) }
        else if (engineOnly && "41$p" !in clean(r)) {
            send("ATSH7DF"); send("ATH1")
            r = send("01$p")
            send("ATH0"); send("ATSH7E0")
            r = pickEcu(r, p)
            if ("41$p" in clean(r)) broadcastPids += p
        }
        val s = clean(r)
        val at = s.indexOf("41$p")
        // Cevapta veri varsa yanında hata yazısı olsa da kullanılır; üst üste 5 kez boşsa bırakılır
        if (at < 0) {
            val n = (misses[p] ?: 0) + 1
            misses[p] = n
            if (n == 5) logLine("$p: 5 kez cevap yok (${clean(r).ifBlank { r.trim() }.take(40)}), seyrek sorulacak" +
                if (supported?.contains(p.toInt(16)) == false) " — araç bu veriyi desteklemediğini söylüyor" else "")
            return null
        }
        misses.remove(p)
        val hex = s.substring(at + 4)
        val bytes = (0 until hex.length / 2).map { hex.substring(it * 2, it * 2 + 2).toInt(16) }
        return bytes.toIntArray().takeIf { it.isNotEmpty() }
    }

    /** Kayıtlı arıza kodları (ör. P0133). Bağlı değilse null. */
    /** Arıza kodları: "03" kayıtlı, "07" bekleyen (henüz lamba yakmamış), "0A" kalıcı. Bağlı değilse null. */
    suspend fun readCodes(mode: String = "03"): List<String>? {
        if (state.value != State.CONNECTED) return null
        return runCatching { parseCodes(send(mode, 8_000), "%02X".format(mode.toInt(16) + 0x40)) }.getOrNull()
    }

    /** Şasi numarası (VIN, mod 09). */
    suspend fun readVin(): String? {
        if (state.value != State.CONNECTED) return null
        Prefs.obdVin.takeIf { it.length == 17 }?.let { return it }
        // Çok parçalı cevap: adaptör uzun beklesin; önce motor beyni, sonra hepsi; birkaç deneme
        send("ATSTFF")
        try {
            for (attempt in 0 until 3) {
                for (h in if (engineOnly) listOf("ATSH7E0", "ATSH7DF") else listOf("ATSH7DF")) {
                    send(h)
                    parseVin(send("0902", 6_000))?.let { Prefs.obdVin = it; return it }
                }
                delay(300)
            }
            return null
        } finally {
            send("ATST64")
            send(if (engineOnly) "ATSH7E0" else "ATSH7DF")
        }
    }

    private fun parseVin(raw: String): String? {
        val hex = raw.uppercase().split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() && !Regex("^[0-9A-F]{3}$").matches(it) }
            .joinToString("") { line -> clean(if (Regex("^[0-9A-F]:").containsMatchIn(line)) line.substringAfter(':') else line) }
        val at = hex.indexOf("4902")
        if (at < 0) return null
        val txt = hex.substring(at + 4).chunked(2).mapNotNull { it.toIntOrNull(16) }.filter { it in 0x30..0x5A }
            .map { it.toChar() }.joinToString("")
        return txt.takeLast(17).takeIf { it.length == 17 && Regex("^[A-HJ-NPR-Z0-9]{17}$").matches(it) }
    }

    /**
     * Anlık yakıt (L/sa): araba yakıt debisini veriyorsa o; yoksa hava akışından; o da yoksa emme basıncı,
     * emme havası sıcaklığı ve devirden tahmin (yaklaşık 1.8-2.0 L motor).
     */
    fun fuelLh(v: Map<String, Float>): Float? {
        v["5E"]?.let { return it }
        val maf = v["10"] ?: run {
            val rpm = v["0C"] ?: return null; val map = v["0B"] ?: return null
            val iat = (v["0F"] ?: 30f) + 273.15f
            rpm / 120f * (map * 1000f * 0.0019f * 0.85f) / (287f * iat) * 1000f
        }
        return maf * 3600f / 14.7f / 745f
    }

    /** Arıza anının kaydı (mod 02, kare 0): arızayı yakan kod ve o anki değerler. */
    suspend fun readFreeze(): Pair<String?, Map<String, Float>>? {
        if (state.value != State.CONNECTED) return null
        val r = clean(send("020200"))
        val at = r.indexOf("420200")
        val code = if (at >= 0 && r.length >= at + 10) {
            val b1 = r.substring(at + 6, at + 8).toInt(16); val b2 = r.substring(at + 8, at + 10).toInt(16)
            if (b1 == 0 && b2 == 0) null else "${"PCBU"[b1 shr 6]}${(b1 shr 4) and 3}${"%X".format(b1 and 0xF)}${"%02X".format(b2)}"
        } else null
        if (code == null) return null to emptyMap()
        val out = HashMap<String, Float>()
        for (d in DEFS.filter { it.pid in setOf("0C", "0D", "05", "04", "11", "0F", "06", "07", "0B", "10") }) {
            val c = clean(send("02${d.pid}00"))
            val k = c.indexOf("42${d.pid}00")
            if (k < 0) continue
            val bytes = c.substring(k + 6).chunked(2).mapNotNull { if (it.length == 2) it.toInt(16) else null }.toIntArray()
            if (bytes.isNotEmpty()) runCatching { d.f(bytes) }.getOrNull()?.let { out[d.pid] = it }
        }
        return code to out
    }

    private fun parseCodes(raw: String, marker: String = "43"): List<String> {
        if (isNoData(raw)) return emptyList()
        val lines = raw.uppercase().split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        val frames = lines.filter { Regex("^[0-9A-F]:").containsMatchIn(it) }
        val chunks = if (frames.isNotEmpty()) listOf(frames.joinToString("") { clean(it.substringAfter(':')) })
            else lines.map { clean(it) }
        val codes = LinkedHashSet<String>()
        for (c in chunks) {
            val at = c.indexOf(marker)
            if (at < 0) continue
            var hex = c.substring(at + 2)
            if (isCan && hex.length >= 2) {
                val n = hex.substring(0, 2).toInt(16)
                hex = hex.substring(2).take(n * 4)
            }
            for (k in 0 until hex.length / 4) {
                val b1 = hex.substring(k * 4, k * 4 + 2).toInt(16)
                val b2 = hex.substring(k * 4 + 2, k * 4 + 4).toInt(16)
                if (b1 == 0 && b2 == 0) continue
                val type = "PCBU"[b1 shr 6]
                codes += "$type${(b1 shr 4) and 3}${"%X".format(b1 and 0xF)}${"%02X".format(b2)}"
            }
        }
        return codes.toList()
    }

    private fun isNoData(r: String): Boolean {
        val u = r.uppercase()
        return "NO DATA" in u || "NODATA" in u || "UNABLE" in u || "ERROR" in u || "STOPPED" in u || u.trim() == "?"
    }

    /** Sadece onaltılık karakterler (SEARCHING... gibi yazılar atılır). */
    private fun clean(r: String): String =
        r.uppercase().replace("SEARCHING...", "").replace("BUS INIT...", "").filter { it in "0123456789ABCDEF" }

    /** Komutu gönderir, adaptörün ">" istemine kadar cevabı okur. */
    /**
     * Araca sadece okuma soruları gider: 01 canlı veri, 02 arıza anı, 03/07/0A arıza kodları, 09 araç bilgisi
     * ve adaptörün kendi ayarları (AT). Silme (04) ya da yazma komutları hiçbir koşulda gönderilmez.
     */
    private val READ_ONLY = Regex("""^(AT[A-Z0-9 ]*|0[12379A][0-9A-F ]*)$""")

    private suspend fun send(cmd: String, timeoutMs: Long = 2_500): String {
        if (!READ_ONLY.matches(cmd.trim().uppercase())) { logLine("Engellendi (yazma komutu): $cmd"); return "" }
        return sendRaw(cmd, timeoutMs)
    }

    private suspend fun sendRaw(cmd: String, timeoutMs: Long): String = io.withLock {
        withContext(Dispatchers.IO) {
            val s = socket ?: throw IOException()
            val out = s.outputStream
            val inp = s.inputStream
            while (inp.available() > 0) inp.read()
            logLine("> $cmd")
            out.write("$cmd\r".toByteArray())
            out.flush()
            val sb = StringBuilder()
            val end = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < end) {
                if (inp.available() > 0) {
                    val b = inp.read()
                    if (b < 0) throw IOException()
                    if (b.toChar() == '>') { logLine("< " + sb.toString().ifBlank { "(boş)" }); return@withContext sb.toString() }
                    sb.append(b.toChar())
                } else delay(15)
            }
            logLine("< " + sb.toString().ifBlank { "(cevap yok)" } + " [süre doldu]")
            if (sb.isEmpty()) throw IOException("timeout")
            sb.toString()
        }
    }

    private fun close() {
        runCatching { socket?.close() }
        socket = null
    }
}

/** Araç oturumu açık mı (OBD yeniden başlatılırken bilinsin diye). */
object DriveStateActive {
    @Volatile var active = false
}
