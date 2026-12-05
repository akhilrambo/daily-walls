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
                Engine.change(ctx)
            } else if (sp.getString("lastDate", null) != LocalDate.now().toString()) {
                val ok = Engine.change(ctx)
                if (!ok && mode == "auto" && runAttemptCount < 5) return Result.retry()
            }
            if (mode == "check") Updater.backgroundCheck(ctx)
            if (Engine.poolCount(ctx) < 3) Scheduler.refill(ctx)
        } finally {
            sp.edit().putBoolean("busy", false).apply()
            WallWidget.refresh(ctx)
        }
        return Result.success()
    }
}

object Scheduler {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun ensure(ctx: Context) {
        val hourly = PeriodicWorkRequestBuilder<ChangeWorker>(1, TimeUnit.HOURS)
            .setInputData(workDataOf("mode" to "check"))
            .setConstraints(online)
            .build()
        WorkManager.getInstance(ctx)
            .enqueueUniquePeriodicWork("hourly", ExistingPeriodicWorkPolicy.KEEP, hourly)
        scheduleMidnight(ctx)
    }

    fun scheduleMidnight(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, MidnightReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val at = LocalDate.now().plusDays(1).atTime(0, 1)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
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
        if (mode != "next") b.setConstraints(online)
        WorkManager.getInstance(ctx).enqueueUniqueWork(mode, ExistingWorkPolicy.KEEP, b.build())
    }
}

class MidnightReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Scheduler.runNow(ctx, "auto")
        Scheduler.scheduleMidnight(ctx)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Scheduler.ensure(ctx)
        Scheduler.runNow(ctx, "auto")
    }
}
