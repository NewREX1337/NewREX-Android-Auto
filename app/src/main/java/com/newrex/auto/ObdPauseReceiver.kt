// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Araç Veri Kâşifi OBD taraması yaparken adaptörü bırakır; tarama bitince geri alır. */
class ObdPauseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val min = intent.getIntExtra("minutes", 15).coerceIn(0, 30)
        com.newrex.auto.data.Obd.pauseFor(min * 60_000L)
    }
}
