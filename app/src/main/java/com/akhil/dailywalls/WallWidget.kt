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
    }

    override fun onEnabled(ctx: Context) {
        Scheduler.ensure(ctx)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        when (intent.action) {
            ACTION_NEXT -> {
                if (!Prefs.sp(ctx).getBoolean("curLiked", false)) Taste.react(ctx, like = false)
                Prefs.sp(ctx).edit().putBoolean("busy", true).apply()
                refresh(ctx)
                Scheduler.runNow(ctx, "next")
            }
            ACTION_SAVE -> toggleLike(ctx)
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
            var msg: String
            try {
                Taste.react(ctx, like = true, undo = !nowLiked)
                msg = if (nowLiked) {
                    if (Gallery.save(ctx)) "Liked · saved to Gallery" else "Liked"
                } else "Like removed"
            } catch (e: Exception) {
                Log.e("WallWidget", "like failed", e)
                msg = "Couldn't save: ${e.message}"
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                pending.finish()
            }
        }.start()
    }

    companion object {
        const val ACTION_NEXT = "com.akhil.dailywalls.NEXT"
        const val ACTION_SAVE = "com.akhil.dailywalls.SAVE"

        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, WallWidget::class.java))
            if (ids.isNotEmpty()) render(ctx, mgr, ids)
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

        fun render(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
            val sp = Prefs.sp(ctx)
            val v = RemoteViews(ctx.packageName, R.layout.widget_wall)
            val theme = sp.getString("curTheme", null)
            v.setTextViewText(R.id.title, theme ?: "Daily wallpaper")
            v.setTextViewText(
                R.id.subtitle,
                when {
                    sp.getBoolean("busy", false) -> "Getting the next one…"
                    theme == null -> "Tap next to start"
                    else -> "Day ${sp.getInt("day", 1)} · new one in ${timeLeft()}"
                }
            )
            val thumb = Engine.thumbFile(ctx)
            if (thumb.exists()) BitmapFactory.decodeFile(thumb.path)?.let { v.setImageViewBitmap(R.id.thumb, it) }
            v.setInt(R.id.bg, "setColorFilter", sp.getInt("color", 0xFF3A3A40.toInt()))
            v.setOnClickPendingIntent(R.id.next, broadcast(ctx, ACTION_NEXT, 10))
            v.setDisplayedChild(R.id.save, if (sp.getBoolean("curLiked", false)) 1 else 0)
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
