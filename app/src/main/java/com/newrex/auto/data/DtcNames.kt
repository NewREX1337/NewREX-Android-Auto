// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.data

import com.newrex.auto.t

/** Arıza kodlarının kısa Türkçe açıklaması: sık görülenler tek tek, diğerleri grubuna göre. */
object DtcNames {
    private val KNOWN = mapOf(
        "P0101" to "Hava akış sensörü değer dışı", "P0113" to "Emme havası sensörü yüksek", "P0115" to "Motor sıcaklık sensörü",
        "P0128" to "Motor geç ısınıyor (termostat)", "P0130" to "Oksijen sensörü 1 devresi", "P0136" to "Oksijen sensörü 2 devresi",
        "P0138" to "Oksijen sensörü 2 yüksek", "P0171" to "Karışım fakir", "P0172" to "Karışım zengin",
        "P0300" to "Rastgele tekleme", "P0301" to "1. silindir tekliyor", "P0302" to "2. silindir tekliyor",
        "P0303" to "3. silindir tekliyor", "P0304" to "4. silindir tekliyor", "P0335" to "Krank sensörü",
        "P0340" to "Eksantrik sensörü", "P0401" to "EGR akışı yetersiz", "P0420" to "Katalizör verimi düşük",
        "P0441" to "Buhar sistemi akışı", "P0442" to "Buhar sisteminde küçük kaçak", "P0455" to "Buhar sisteminde büyük kaçak (depo kapağı?)",
        "P0456" to "Buhar sisteminde çok küçük kaçak", "P0500" to "Hız sensörü", "P0505" to "Rölanti kontrolü",
        "P0562" to "Akü voltajı düşük", "P0563" to "Akü voltajı yüksek", "P0606" to "Motor beyni iç hatası",
        "P0A80" to "Hibrit aküyü değiştirin", "P0A7F" to "Hibrit akü yıpranmış", "P0A93" to "İnvertör soğutması",
        "P0AA6" to "Hibrit sistem yalıtım hatası", "P3000" to "Hibrit akü kontrol sistemi", "P3190" to "Motor gücü düşük",
    )

    fun describe(code: String): String? {
        KNOWN[code]?.let { return t(it) }
        if (code.length < 5) return null
        val g = when (code[0]) {
            'P' -> when (code.substring(1, 3)) {
                "00", "01" -> "Yakıt ve hava ölçümü"; "02" -> "Yakıt ve enjektör"; "03" -> "Ateşleme / tekleme"
                "04" -> "Emisyon sistemi"; "05" -> "Hız ve rölanti"; "06" -> "Motor beyni"; "07", "08", "09" -> "Şanzıman"
                "0A", "0B", "0C" -> "Hibrit sistem"; "30", "31" -> "Toyota hibrit sistemi"; else -> "Motor / aktarma (üreticiye özel)"
            }
            'C' -> "Şasi (fren, direksiyon)"; 'B' -> "Gövde (airbag, kapı, klima)"; 'U' -> "Beyinler arası iletişim"
            else -> return null
        }
        return t(g)
    }
}
