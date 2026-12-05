package com.akhil.dailywalls

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    fun sp(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("daily_walls", Context.MODE_PRIVATE)

    /** "Busy" only counts for 3 minutes, so a killed job can never leave Next disabled. */
    fun isBusy(ctx: Context): Boolean {
        val sp = sp(ctx)
        return sp.getBoolean("busy", false) && System.currentTimeMillis() - sp.getLong("busySince", 0) < 180_000
    }

    fun setBusy(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("busy", on).putLong("busySince", System.currentTimeMillis()).apply()
    }
}
