package com.akhil.dailywalls

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Remembers your last 15 wallpapers as small thumbnails only; the images themselves are deleted after use. */
object History {
    data class Item(val id: Long, val theme: String, val liked: Boolean, val url: String = "")

    private const val MAX = 15
    private fun dir(ctx: Context) = File(ctx.filesDir, "history").apply { mkdirs() }
    fun full(ctx: Context, it: Item) = File(dir(ctx), "${it.id}.jpg")
    fun thumb(ctx: Context, it: Item) = File(dir(ctx), "${it.id}_t.jpg")

    fun list(ctx: Context): List<Item> {
        val arr = JSONArray(Prefs.sp(ctx).getString("history", "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Item(o.getLong("id"), o.optString("theme"), o.optBoolean("liked"), o.optString("url"))
        }
    }

    private fun save(ctx: Context, items: List<Item>) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("id", it.id).put("theme", it.theme).put("liked", it.liked).put("url", it.url)) }
        Prefs.sp(ctx).edit().putString("history", arr.toString()).apply()
    }

    fun add(ctx: Context, current: File, theme: String, url: String) {
        try {
            val item = Item(System.currentTimeMillis(), theme, false, url)
            val o = BitmapFactory.Options().apply { inSampleSize = 4 }
            BitmapFactory.decodeFile(current.path, o)?.let { b ->
                val w = 270
                val h = (b.height * w.toFloat() / b.width).toInt().coerceAtLeast(1)
                thumb(ctx, item).outputStream().use {
                    Bitmap.createScaledBitmap(b, w, h, true).compress(Bitmap.CompressFormat.JPEG, 85, it)
                }
            }
            val items = (listOf(item) + list(ctx))
            items.drop(MAX).forEach { full(ctx, it).delete(); thumb(ctx, it).delete() }
            save(ctx, items.take(MAX))
        } catch (_: Exception) {
        }
    }

    /** Deletes any full-size copies left by older versions of the app. */
    fun cleanup(ctx: Context) {
        dir(ctx).listFiles()?.forEach { if (!it.name.endsWith("_t.jpg")) it.delete() }
    }

    /** Mark the newest entry liked/unliked to match the heart. */
    fun setLatestLiked(ctx: Context, liked: Boolean) {
        val items = list(ctx).toMutableList()
        if (items.isEmpty()) return
        items[0] = items[0].copy(liked = liked)
        save(ctx, items)
    }
}
