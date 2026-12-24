package com.akhil.dailywalls

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Does the wallpaper work as a short, visible task (a small notification while it runs).
 * Samsung can't put this to sleep the way it does background jobs, so Next always works.
 *   NEXT  = widget button: change now, then top up the 3 ready wallpapers.
 *   AUTO  = midnight: change if the day has turned.
 *   FILL  = just top up the ready wallpapers.
 */
class NextService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val queued = AtomicInteger(0)
    private val main = Handler(Looper.getMainLooper())
    private val jobs = AtomicInteger(0)
    private var latestId = 0
    private val watchdog = Runnable { Log.w(TAG, "taking too long, stopping"); quit() }

    /** Ends the task for good. Always uses the newest start id: an older id would leave it running for hours. */
    private fun quit() {
        main.removeCallbacks(watchdog)
        Prefs.setBusy(this, false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(latestId)
    }

    /** Android 15+: the daily time allowance ran out. Not stopping here would crash the app. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "time allowance used up")
        quit()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: FILL
        latestId = startId
        try {
            goForeground()
        } catch (t: Throwable) {
            // Android said no (e.g. started from the background). Don't crash: hand it to a background job.
            Log.w(TAG, "foreground refused", t)
            Crashes.note(this, "Next task refused by Android: ${t.javaClass.simpleName}")
            if (action == NEXT) Scheduler.runNow(applicationContext, "next")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (action == NEXT && queued.get() >= 2) return START_NOT_STICKY // ignore extra rapid taps
        if (action == NEXT) {
            queued.incrementAndGet()
            Prefs.sp(this).edit().putLong("nextTapAt", System.currentTimeMillis()).putString("nextResult", "Tap received").apply()
            toast(this, "Changing wallpaper…")
        }
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, MAX_RUN_MS)
        jobs.incrementAndGet()
        worker.execute {
            try { run(action) } catch (t: Throwable) {
                Log.e(TAG, "failed", t)
                Prefs.sp(this).edit().putString("nextResult", "Error: ${t.javaClass.simpleName} ${t.message ?: ""}".take(140)).apply()
            } finally {
                if (action == NEXT) queued.decrementAndGet()
            }
        }
        // Once everything queued is done, top up the pool and stop.
        worker.execute {
            try {
                if (queued.get() == 0) {
                    runBlocking { Engine.refill(applicationContext) }
                    WallWidget.refresh(this)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "refill", t)
            } finally {
                main.post { if (jobs.decrementAndGet() == 0) quit() }
            }
        }
        return START_NOT_STICKY
    }

    private fun run(action: String) {
        val ctx = applicationContext
        val sp = Prefs.sp(ctx)
        when (action) {
            NEXT -> {
                val r = WallWidget.nextNow(ctx, refillAfter = false)
                sp.edit().putString("nextResult", r).apply()
            }
            AUTO -> if (Daily.isNewDay(ctx)) {
                Prefs.setBusy(ctx, true); WallWidget.refresh(ctx)
                val ok = runBlocking { Engine.change(ctx) }
                Prefs.setBusy(ctx, false)
                if (!ok) Scheduler.runNow(ctx, "auto")
            }
        }
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Changing wallpaper", NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false); description = "Shown for a few seconds while a wallpaper downloads"
                }
            )
        }
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_next)
            .setContentTitle("Daily Walls")
            .setContentText("Getting your next wallpaper…")
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override fun onDestroy() {
        main.removeCallbacks(watchdog)
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "NextService"
        private const val CHANNEL = "work"
        private const val MAX_RUN_MS = 4 * 60_000L
        const val NEXT = "com.akhil.dailywalls.svc.NEXT"
        const val AUTO = "com.akhil.dailywalls.svc.AUTO"
        const val FILL = "com.akhil.dailywalls.svc.FILL"

        fun intent(ctx: Context, action: String) = Intent(ctx, NextService::class.java).setAction(action)

        /** For the widget button: starts the task straight from the tap. */
        fun pending(ctx: Context): PendingIntent = PendingIntent.getForegroundService(
            ctx, 20, intent(ctx, NEXT), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        /** Returns false if Android refused (then the caller falls back to a background job). */
        fun start(ctx: Context, action: String): Boolean = try {
            ctx.startForegroundService(intent(ctx, action)); true
        } catch (t: Throwable) {
            Log.w(TAG, "can't start $action", t); false
        }

        fun toast(ctx: Context, msg: String) =
            Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
    }
}
