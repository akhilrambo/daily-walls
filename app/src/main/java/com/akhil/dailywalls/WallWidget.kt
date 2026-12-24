package com.akhil.dailywalls

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.widget.RemoteViews
import android.widget.Toast
import java.time.Duration
import java.time.LocalDateTime

class WallWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        render(ctx, mgr, ids)
        Scheduler.ensure(ctx)
        Daily.checkAsync(this, ctx)
    }

    override fun onEnabled(ctx: Context) {
        Scheduler.ensure(ctx)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        when (intent.action) {
            ACTION_NEXT -> {
                val sp = Prefs.sp(ctx)
                sp.edit().putLong("nextTapAt", System.currentTimeMillis()).putString("nextResult", "Tap received").apply()
                Toast.makeText(ctx, "Changing wallpaper…", Toast.LENGTH_SHORT).show()
                if (NextService.start(ctx, NextService.NEXT)) { refresh(ctx); return }
                val pending = goAsync()
                Thread {
                    try {
                        val r = if (Engine.poolCount(ctx) > 0) nextNow(ctx) else { nextWork(ctx); "Searching Pinterest (nothing was ready)" }
                        sp.edit().putString("nextResult", r).apply()
                    } catch (t: Throwable) {
                        Log.e("WallWidget", "next failed", t)
                        sp.edit().putString("nextResult", "Error: ${t.javaClass.simpleName} ${t.message ?: ""}".take(140)).apply()
                        Prefs.setBusy(ctx, false)
                        Scheduler.runNow(ctx, "next")
                    } finally {
                        pending.finish()
                    }
                }.start()
            }
            ACTION_SAVE -> toggleLike(ctx)
            ACTION_FLIP -> {
                val sp = Prefs.sp(ctx)
                val flipped = !sp.getBoolean("coverFlipped", false)
                sp.edit().putBoolean("coverFlipped", flipped).apply()
                val mgr = AppWidgetManager.getInstance(ctx)
                val ids = mgr.getAppWidgetIds(ComponentName(ctx, WallWidget::class.java))
                val q = RemoteViews(ctx.packageName, R.layout.widget_wall)
                q.setDisplayedChild(R.id.coverFlip, if (flipped) 1 else 0)
                mgr.partiallyUpdateAppWidget(ids, q)
            }
        }
    }

    private fun toggleLike(ctx: Context) {
        val sp = Prefs.sp(ctx)
        if (sp.getString("curTheme", null) == null) {
            Toast.makeText(ctx, "No wallpaper yet", Toast.LENGTH_SHORT).show()
            return
        }
        val nowLiked = !sp.getBoolean("curLiked", false)
        sp.edit().putBoolean("curLiked", nowLiked).commit()

        // Flip the heart straight away (pop animation), before any slow work.
        val mgr = AppWidgetManager.getInstance(ctx)
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, WallWidget::class.java))
        val quick = RemoteViews(ctx.packageName, R.layout.widget_wall)
        quick.setDisplayedChild(R.id.save, if (nowLiked) 1 else 0)
        mgr.partiallyUpdateAppWidget(ids, quick)

        val pending = goAsync()
        Thread {
            val msg = likeWork(ctx, nowLiked)
            refresh(ctx)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                pending.finish()
            }
        }.start()
    }

    companion object {
        /** Slow part of a like/unlike. Call off the main thread. Returns a message to show. */
        fun likeWork(ctx: Context, nowLiked: Boolean): String = try {
            Taste.react(ctx, like = true, undo = !nowLiked)
            History.setLatestLiked(ctx, nowLiked)
            if (nowLiked) "Liked" else "Like removed"
        } catch (e: Exception) {
            Log.e("WallWidget", "like failed", e)
            "Couldn't save: ${e.message}"
        }

        /** Instant Next using a ready wallpaper. Call off the main thread. */
        /** Instant Next using a ready wallpaper. Call off the main thread. Returns what happened, in plain words. */
        fun nextNow(ctx: Context, refillAfter: Boolean = true): String {
            val sp = Prefs.sp(ctx)
            if (!sp.getBoolean("curLiked", false)) runCatching { Taste.react(ctx, like = false) }
            Prefs.setBusy(ctx, true)
            refresh(ctx)
            var result: String
            try {
                val ok = kotlinx.coroutines.runBlocking { Engine.change(ctx) }
                result = if (ok) "Changed to ${sp.getString("curTheme", "")}" else (sp.getString("fetchLog", null) ?: "Couldn't get a new wallpaper")
                if (!ok) android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(ctx, result, Toast.LENGTH_LONG).show()
                }
            } finally {
                Prefs.setBusy(ctx, false)
                refresh(ctx)
                if (refillAfter) Scheduler.refill(ctx)
            }
            return result
        }

        /** Next button: counts as "don't like" unless you hearted it. */
        fun nextWork(ctx: Context) {
            if (!Prefs.sp(ctx).getBoolean("curLiked", false)) Taste.react(ctx, like = false)
            Prefs.setBusy(ctx, true)
            refresh(ctx)
            Scheduler.runNow(ctx, "next")
        }

        const val ACTION_NEXT = "com.akhil.dailywalls.NEXT"
        const val ACTION_SAVE = "com.akhil.dailywalls.SAVE"
        const val ACTION_FLIP = "com.akhil.dailywalls.FLIP"

        /** Spin the record for [ms], then a quiet alarm (it never wakes the phone) stops it. */
        fun spinFor(ctx: Context, ms: Long = 40_000) {
            val until = System.currentTimeMillis() + ms
            Prefs.sp(ctx).edit().putLong("spinUntil", until).apply()
            try {
                val am = ctx.getSystemService(android.app.AlarmManager::class.java)
                val pi = PendingIntent.getBroadcast(
                    ctx, 3, Intent(ctx, TickReceiver::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                am.set(android.app.AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + ms + 1000, pi)
            } catch (_: Throwable) { }
        }

        fun refresh(ctx: Context) {
            try {
                val mgr = AppWidgetManager.getInstance(ctx)
                val ids = mgr.getAppWidgetIds(ComponentName(ctx, WallWidget::class.java))
                if (ids.isNotEmpty()) render(ctx, mgr, ids)
            } catch (t: Throwable) {
                Log.e("WallWidget", "draw failed", t)
                Prefs.sp(ctx).edit().putString("drawError", "${t.javaClass.simpleName} ${t.message ?: ""}".take(140)).apply()
            }
        }

        private fun timeLeft(): String {
            val now = LocalDateTime.now()
            val mins = Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay()).toMinutes()
            return if (mins >= 60) "${mins / 60}h ${mins % 60}m" else "${mins}m"
        }

        private fun broadcast(ctx: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                ctx, code, Intent(ctx, WallWidget::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

        private fun minutesLeft(): Long {
            val now = LocalDateTime.now()
            return Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay()).toMinutes()
        }

        private fun frame(ctx: Context, bmp: android.graphics.Bitmap): RemoteViews =
            RemoteViews(ctx.packageName, R.layout.widget_frame).apply { setImageViewBitmap(R.id.frame, bmp) }

        fun render(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
            val sp = Prefs.sp(ctx)
            val v = RemoteViews(ctx.packageName, R.layout.widget_wall)
            val theme = sp.getString("curTheme", null)
            val liked = sp.getBoolean("curLiked", false)
            v.setTextViewText(
                R.id.title,
                when {
                    Prefs.isBusy(ctx) -> "Getting the next one…"
                    theme == null -> "Tap next to start"
                    else -> theme
                }
            )

            val src = RecordArt.loadSource(ctx)
            val mins = minutesLeft()

            // Sleeve: front (pulses gold in the last hour) and back ("Up next").
            v.removeAllViews(R.id.coverFlip)
            if (false) { // pulse removed to save battery; the ring still turns gold in the last hour
                // Last hour only: gentle gold pulse between two images.
                val front = RemoteViews(ctx.packageName, R.layout.widget_cover_front)
                front.removeAllViews(R.id.frontFlip)
                front.addView(R.id.frontFlip, frame(ctx, RecordArt.coverFront(src, mins, liked, false)))
                front.addView(R.id.frontFlip, frame(ctx, RecordArt.coverFront(src, mins, liked, true)))
                v.addView(R.id.coverFlip, front)
            } else {
                // Rest of the day: a still cover, no animation.
                v.addView(R.id.coverFlip, frame(ctx, RecordArt.coverFront(src, mins, liked, false)))
            }
            v.addView(R.id.coverFlip, frame(ctx, RecordArt.coverBack(Engine.upNext(ctx) ?: "Surprise")))
            v.setDisplayedChild(R.id.coverFlip, if (sp.getBoolean("coverFlipped", false)) 1 else 0)
            v.setOnClickPendingIntent(R.id.coverFlip, broadcast(ctx, ACTION_FLIP, 13))

            // Record: a flipbook of frames makes it spin (only while the home screen is showing).
            // To save battery it spins only for a short while after a change, then rests.
            v.removeAllViews(R.id.recFlip)
            val spin = sp.getBoolean("spin", true) && System.currentTimeMillis() < sp.getLong("spinUntil", 0)
            if (spin) {
                RecordArt.discFrames(src, RecordArt.FRAMES).forEach { v.addView(R.id.recFlip, frame(ctx, it)) }
                v.setViewVisibility(R.id.recFlip, android.view.View.VISIBLE)
                v.setViewVisibility(R.id.recStill, android.view.View.GONE)
            } else {
                v.setImageViewBitmap(R.id.recStill, RecordArt.discFrames(src, 1).first())
                v.setViewVisibility(R.id.recFlip, android.view.View.GONE)
                v.setViewVisibility(R.id.recStill, android.view.View.VISIBLE)
            }

            // Glass: a touch darker on bright wallpapers.
            v.setInt(R.id.tint, "setImageAlpha", sp.getInt("glassTint", 40))

            v.setOnClickPendingIntent(R.id.next, NextService.pending(ctx))
            v.setDisplayedChild(R.id.save, if (liked) 1 else 0)
            v.setOnClickPendingIntent(R.id.save, broadcast(ctx, ACTION_SAVE, 11))
            v.setOnClickPendingIntent(
                R.id.root,
                PendingIntent.getActivity(
                    ctx, 12, Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            mgr.updateAppWidget(ids, v)
        }
    }
}

/** Transparent widget: put it in the same stack so you can swipe the pill away. */
class BlankWidget : AppWidgetProvider()

object Gallery {
    fun save(ctx: Context): Boolean {
        val f = Engine.currentFile(ctx)
        if (!f.exists()) return false
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "wall_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Daily Walls")
        }
        return try {
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            ctx.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
            true
        } catch (e: Exception) {
            false
        }
    }
}
