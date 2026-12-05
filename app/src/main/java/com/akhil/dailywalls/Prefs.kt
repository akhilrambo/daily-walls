package com.akhil.dailywalls

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    fun sp(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("daily_walls", Context.MODE_PRIVATE)
}
