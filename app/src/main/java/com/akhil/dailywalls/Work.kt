package com.akhil.dailywalls

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** mode = "next" (button), "auto" (midnight / first run), "check" (hourly safety net). */
class ChangeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val sp = Prefs.sp(ctx)
        val mode = inputData.getString("mode") ?: "check"
        try {
            if (mode == "refill") {
                Engine.refill(ctx)
                return Result.success()
            }
            if (mode == "next") {
                val ok = Engine.change(ctx)
                sp.edit().putString("nextResult", if (ok) "Changed to ${sp.getString("curTheme", "")} (background)"
                    else sp.getString("fetchLog", null) ?: "Couldn't get a new wallpaper").apply()
            } else if (sp.getString("lastDate", null) != LocalDate.now().toString()) {
                if (mode == "check" && Engine.poolCount(ctx) == 0 && !online(ctx)) return Result.success()
                val ok = Engine.change(ctx)
                if (!ok && mode == "auto" && runAttemptCount < 3) return Result.retry()
            }
            if (mode == "check") Updater.backgroundCheck(ctx)
            if (Engine.poolCount(ctx) < 3) Scheduler.refill(ctx)
        } finally {
            Prefs.setBusy(ctx, false)
            WallWidget.refresh(ctx)
        }
        return Result.success()
    }
}

private fun online(ctx: Context): Boolean {
    val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
    return cm.getNetworkCapabilities(cm.activeNetwork)
        ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

object Scheduler {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun ensure(ctx: Context) {
        // Safety net: every hour, change it if the day has turned and it hasn't happened yet.
        // No network needed when a ready wallpaper is waiting.
        val hourly = PeriodicWorkRequestBuilder<ChangeWorker>(3, TimeUnit.HOURS)
            .setInputData(workDataOf("mode" to "check"))
            .build()
        WorkManager.getInstance(ctx)
            .enqueueUniquePeriodicWork("check3h", ExistingPeriodicWorkPolicy.KEEP, hourly)
        WorkManager.getInstance(ctx).cancelUniqueWork("hourly")
        WorkManager.getInstance(ctx).cancelUniqueWork("hourly2")
        scheduleMidnight(ctx)
        scheduleTicks(ctx)
    }

    /** Redraws the widget every 15 minutes (countdown ring), only while the phone is awake. */
    fun scheduleTicks(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 2, Intent(ctx, TickReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        am.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_HALF_HOUR,
            AlarmManager.INTERVAL_HALF_HOUR, pi
        )
    }

    fun scheduleMidnight(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, MidnightReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // Fire right after midnight, exactly, even when the phone is idle.
        val at = LocalDate.now().plusDays(1).atTime(0, 0, 20)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    fun refill(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<ChangeWorker>()
            .setInputData(workDataOf("mode" to "refill"))
            .setConstraints(online)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("refill", ExistingWorkPolicy.KEEP, req)
    }

    fun runNow(ctx: Context, mode: String) {
        val b = OneTimeWorkRequestBuilder<ChangeWorker>()
            .setInputData(workDataOf("mode" to mode))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 20, TimeUnit.MINUTES)
        if (mode != "next") b.setConstraints(online)
        WorkManager.getInstance(ctx).enqueueUniqueWork(mode, ExistingWorkPolicy.KEEP, b.build())
    }
}

object Daily {
    fun isNewDay(ctx: Context): Boolean =
        Prefs.sp(ctx).getString("lastDate", null) != LocalDate.now().toString()

    /** Changes the wallpaper now if the day has turned, using a ready wallpaper (no internet needed). Blocking. */
    fun changeNowIfNewDay(ctx: Context): Boolean {
        if (!isNewDay(ctx)) return true
        val ok = Engine.poolCount(ctx) > 0 && runBlocking { Engine.change(ctx) }
        // Don't keep hammering when offline or Pinterest is failing: at most one retry job per hour.
        val sp = Prefs.sp(ctx)
        if (!ok && isNewDay(ctx) && System.currentTimeMillis() - sp.getLong("autoTriedAt", 0) > 60 * 60_000L) {
            sp.edit().putLong("autoTriedAt", System.currentTimeMillis()).apply()
            Scheduler.runNow(ctx, "auto")
        }
        Scheduler.refill(ctx)
        return ok
    }

    /** For broadcast receivers: does the check in the background and keeps the receiver alive meanwhile. */
    fun checkAsync(receiver: BroadcastReceiver, ctx: Context) {
        if (!isNewDay(ctx)) return
        val pending = receiver.goAsync()
        Thread {
            try { changeNowIfNewDay(ctx.applicationContext) } catch (_: Throwable) { } finally { pending.finish() }
        }.start()
    }
}

class MidnightReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Scheduler.scheduleMidnight(ctx)
        // An exact alarm may start a visible task, which Samsung won't put to sleep.
        if (!NextService.start(ctx, NextService.AUTO)) Daily.checkAsync(this, ctx)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Scheduler.ensure(ctx)
        Daily.checkAsync(this, ctx)
    }
}

class TickReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        WallWidget.refresh(ctx)
        Daily.checkAsync(this, ctx)
    }
}
