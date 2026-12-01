// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.data

import com.newrex.auto.DirectApps
import com.newrex.auto.I18n

/**
 * Sesle arama ("babamı ara"): rehberden kişi bulunur ve telefonun kendi telefon uygulamasıyla aranır (araçtayken arama
 * arabanın hoparlöründen geçer). Rehber ve arama yardımcı üzerinden yapılır, NewREX'e ek izin gerekmez.
 * Rehber sadece o an telefonda okunur; hiçbir yere gönderilmez, saklanmaz.
 */
object Caller {
    class Contact(val name: String, val number: String, val primary: Boolean)

    /** Sonuç: kişi bulunup arandıysa adı; "nohelper", "nomatch:<ad>". */
    sealed class Result {
        class Called(val name: String) : Result()
        object NoHelper : Result()
        object NoMatch : Result()
    }

    private fun contacts(): List<Contact> {
        val out = DirectApps.execOwn("content query --uri content://com.android.contacts/data/phones " +
            "--projection display_name:data1:is_super_primary") ?: return emptyList()
        val rx = Regex("""display_name=(.*), data1=(.*), is_super_primary=(\d+)\s*$""")
        return out.lineSequence().filter { it.startsWith("Row:") }.mapNotNull { line ->
            rx.find(line)?.let { m ->
                val num = m.groupValues[2].filter { it.isDigit() || it == '+' }
                if (num.length < 3 || m.groupValues[1] == "NULL") null else Contact(m.groupValues[1].trim(), num, m.groupValues[3] == "1")
            }
        }.toList()
    }

    private fun compact(s: String) = s.lowercase(I18n.locale()).replace(Regex("[^\\p{L}\\p{N}]"), "")

    private fun sim(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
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

    /** Söylenen adın olası yazılışları: "babamı" → babamı, babam, baba. */
    private fun variants(said: String): List<String> {
        val s = compact(said)
        val v = linkedSetOf(s)
        val noCase = Regex("(y[ıiuü]|n[ıiuü]|[ıiuü])$").replace(s, "").takeIf { it.length >= 2 } ?: s
        v += noCase
        Regex("([ıiuü]?m)$").replace(noCase, "").takeIf { it.length >= 3 }?.let { v += it }   // "babam" → "baba"
        return v.toList()
    }

    /** En iyi eşleşen kişi (emin değilse null). */
    private fun match(said: String, list: List<Contact>): Contact? {
        val vs = variants(said)
        var best: Contact? = null
        var score = 0.0
        for (c in list) {
            val full = compact(c.name)
            val first = compact(c.name.substringBefore(' '))
            val s = vs.maxOf { v -> maxOf(sim(v, full), sim(v, first) * 0.96) } + if (c.primary) 0.001 else 0.0
            if (s > score) { score = s; best = c }
        }
        return best.takeIf { score >= 0.8 }
    }

    /** Arka planda çağrılmalı. */
    fun call(said: String): Result {
        if (!DirectApps.ownRunning()) return Result.NoHelper
        val c = match(said, contacts()) ?: return Result.NoMatch
        val num = c.number.filter { it.isDigit() || it == '+' }
        DirectApps.execOwn("am start -a android.intent.action.CALL -d tel:$num")
        return Result.Called(c.name)
    }
}
