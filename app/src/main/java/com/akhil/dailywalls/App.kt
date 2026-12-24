package com.akhil.dailywalls

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val where = e.stackTrace.firstOrNull { it.className.startsWith("com.akhil") }
                Crashes.note(this, "${e.javaClass.simpleName}: ${e.message ?: ""} at ${where?.fileName}:${where?.lineNumber}", commit = true)
            } catch (_: Throwable) { }
            previous?.uncaughtException(t, e)
        }
    }
}

/** Keeps a short note of crashes so the app can show them in Settings → Download status. */
object Crashes {
    fun note(ctx: Context, msg: String, commit: Boolean = false) {
        val e = Prefs.sp(ctx).edit()
            .putString("lastCrash", msg.take(200))
            .putLong("lastCrashAt", System.currentTimeMillis())
        if (commit) e.commit() else e.apply()
    }

    /** Android's own record of how the app stopped recently (crashes, out of memory, not responding). */
    fun summary(ctx: Context): String {
        return try {
            val am = ctx.getSystemService(ActivityManager::class.java)
            val week = System.currentTimeMillis() - 7 * 24 * 3600_000L
            val bad = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 50)
                .filter { it.timestamp > week }
                .filter { it.reason in setOf(
                    ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
                    ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_LOW_MEMORY,
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE
                ) }
            if (bad.isEmpty()) return "No crashes in the last 7 days"
            val fmt = SimpleDateFormat("d MMM, h:mm a", Locale.getDefault())
            val last = bad.first()
            val kind = when (last.reason) {
                ApplicationExitInfo.REASON_ANR -> "froze"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "ran out of memory"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too much battery"
                else -> "crashed"
            }
            val note = Prefs.sp(ctx).getString("lastCrash", null)
            "${bad.size} in 7 days · last ${fmt.format(Date(last.timestamp))}: $kind" + (note?.let { "\n$it" } ?: "")
        } catch (t: Throwable) {
            "Couldn't read: ${t.javaClass.simpleName}"
        }
    }
}
