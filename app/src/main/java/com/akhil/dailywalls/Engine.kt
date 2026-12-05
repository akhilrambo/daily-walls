package com.akhil.dailywalls

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Shader
import android.hardware.display.DisplayManager
import android.util.Log
import android.view.Display
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import kotlin.math.max
import kotlin.random.Random
import kotlin.math.roundToInt

data class Meta(
    val theme: String, val url: String, val width: Int, val height: Int,
    val text: String = "", val sig: String = ""
)

object Engine {
    private const val TAG = "Engine"
    private val mutex = Mutex()
    private val suffixes = listOf(
        "phone wallpaper 4k", "iphone wallpaper 4k", "4k mobile wallpaper", "phone wallpaper uhd", "8k phone wallpaper"
    )
    // Ultra HD (4K) held upright: at least 2160 × 3840.
    private const val MIN_W = 2160
    private const val MIN_H = 3840

    fun currentFile(ctx: Context) = File(ctx.filesDir, "current.img")
    fun thumbFile(ctx: Context) = File(ctx.filesDir, "thumb.png")
    private fun nextFile(ctx: Context) = File(ctx.filesDir, "next.img")
    private fun tmpFile(ctx: Context) = File(ctx.cacheDir, "download.img")

    /** Moves to the next theme and sets a new home-screen wallpaper. */
    suspend fun change(ctx: Context): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            try { doChange(ctx.applicationContext) } catch (e: Exception) { Log.e(TAG, "change failed", e); false }
        }
    }

    private fun doChange(ctx: Context): Boolean {
        val sp = Prefs.sp(ctx)
        val themes = Themes.load(ctx)
        val idx = pickTheme(ctx, themes, sp.getInt("themeIndex", -1))

        var file: File? = null
        var meta: Meta? = null
        var useIdx = idx
        val next = nextFile(ctx)

        // 1. Use the wallpaper saved ahead of time, if it's for this theme.
        if (sp.getInt("nextIndex", -1) == idx && next.exists()) {
            meta = readMeta(ctx, "next"); if (meta != null) file = next
        }
        // 2. Otherwise fetch a fresh one from Pinterest.
        if (file == null) {
            val tmp = tmpFile(ctx)
            meta = fetch(ctx, themes[idx], tmp)
            if (meta != null) file = tmp
        }
        // 3. Offline? Fall back to whatever was saved ahead.
        if (file == null && next.exists()) {
            meta = readMeta(ctx, "next")
            if (meta != null) {
                file = next
                useIdx = sp.getInt("nextIndex", idx).coerceIn(0, themes.size - 1)
            }
        }
        if (file == null || meta == null) return false

        if (!apply(ctx, file)) return false
        file.copyTo(currentFile(ctx), overwrite = true)
        if (file == next) next.delete()

        sp.edit()
            .putInt("themeIndex", useIdx)
            .putInt("day", sp.getInt("day", 0) + 1)
            .putString("lastDate", LocalDate.now().toString())
            .putString("curTheme", meta.theme)
            .putString("curUrl", meta.url)
            .putString("curSize", "${meta.width} × ${meta.height}")
            .putString("curText", meta.text)
            .putString("curSig", meta.sig)
            .putBoolean("curLiked", false)
            .remove("nextIndex")
            .apply()
        WallWidget.refresh(ctx)

        // Save the next one ahead of time so Next is instant and offline days still work.
        try {
            val ni = pickTheme(ctx, themes, useIdx)
            val tmp = tmpFile(ctx)
            val m = fetch(ctx, themes[ni], tmp)
            if (m != null) {
                tmp.copyTo(next, overwrite = true)
                tmp.delete()
                writeMeta(ctx, "next", m)
                sp.edit().putInt("nextIndex", ni).apply()
            }
        } catch (e: Exception) {
            Log.w(TAG, "prefetch failed", e)
        }
        return true
    }

    /** Next theme in order, but themes you keep skipping only come up now and then. */
    private fun pickTheme(ctx: Context, themes: List<Theme>, from: Int): Int {
        for (step in 1..themes.size) {
            val i = (from + step).mod(themes.size)
            val w = Taste.themeWeight(ctx, themes[i].name)
            if (w > -3.0 || Random.nextDouble() < 0.2) return i
        }
        return (from + 1).mod(themes.size)
    }

    private fun fetch(ctx: Context, theme: Theme, dest: File): Meta? {
        val sp = Prefs.sp(ctx)
        val used = sp.getStringSet("used", emptySet()) ?: emptySet()
        val mood = Taste.mood(ctx).words
        val raw = File(ctx.cacheDir, "raw.download")
        val (screenW, _) = screenSize(ctx)
        for (attempt in 0 until 7) {
            val q = listOf(theme.query, mood, suffixes.random()).filter { it.isNotBlank() }.joinToString(" ")
            val pins = Pinterest.search(q)
                .filter { it.width >= MIN_W && it.height >= MIN_H && Orientation.phoneShaped(it.width, it.height) }
                .filter { !Orientation.desktopText(it.text) }
                .filter { Security.allowedImageUrl(it.url) }
                .filter { !ContentFilter.blocked(it.text + " " + it.url) }
                .filter { it.url !in used }
                // Best match for your taste first, with some randomness so it doesn't get stuck.
                .map { it to Taste.score(ctx, it.text) + Random.nextDouble(0.0, 1.5) }
                .filter { it.second > -2.0 }
                .sortedByDescending { it.second }
                .map { it.first }
            Log.i(TAG, "query '$q' -> ${pins.size} usable pins")
            for (p in pins.take(10)) {
                if (!Pinterest.download(p.url, raw)) continue
                val bmp = Security.sanitize(raw, dest, maxOf(screenW, MIN_W)) ?: continue
                if (!Orientation.phoneShaped(bmp.width, bmp.height) || Orientation.looksSideways(bmp)) {
                    Log.i(TAG, "skipped: not upright phone-shaped")
                    markUsed(ctx, p.url)
                    continue
                }
                val sig = Taste.signature(bmp)
                markUsed(ctx, p.url)
                if (Taste.looksDisliked(ctx, sig)) { Log.i(TAG, "skipped look-alike of a disliked one"); continue }
                return Meta(theme.name, p.url, p.width, p.height, p.text, sig)
            }
        }
        return null
    }

    private fun markUsed(ctx: Context, url: String) {
        val sp = Prefs.sp(ctx)
        val set = LinkedHashSet(sp.getStringSet("used", emptySet()) ?: emptySet())
        set.add(url)
        val trimmed = if (set.size > 1500) set.toList().takeLast(1000).toSet() else set
        sp.edit().putStringSet("used", trimmed).apply()
    }

    fun screenSize(ctx: Context): Pair<Int, Int> {
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val p = Point()
        @Suppress("DEPRECATION")
        dm.getDisplay(Display.DEFAULT_DISPLAY).getRealSize(p)
        val w = minOf(p.x, p.y).takeIf { it > 0 } ?: 1080
        val h = maxOf(p.x, p.y).takeIf { it > 0 } ?: 2340
        return w to h
    }

    private fun apply(ctx: Context, file: File): Boolean {
        val (sw, sh) = screenSize(ctx)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) return false
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= sw && bounds.outHeight / (sample * 2) >= sh) sample *= 2
        val src = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return false

        // Centre-crop to the screen's shape, then scale to the exact screen size.
        val scale = max(sw.toFloat() / src.width, sh.toFloat() / src.height)
        val cw = (sw / scale).roundToInt().coerceIn(1, src.width)
        val ch = (sh / scale).roundToInt().coerceIn(1, src.height)
        val cropped = Bitmap.createBitmap(src, (src.width - cw) / 2, (src.height - ch) / 2, cw, ch)
        val out = Bitmap.createScaledBitmap(cropped, sw, sh, true)

        WallpaperManager.getInstance(ctx).setBitmap(out, null, true, WallpaperManager.FLAG_SYSTEM)

        // Widget thumbnail + colour taken from the wallpaper.
        val thumb = rounded(Bitmap.createScaledBitmap(out, 108, 168, true), 18f)
        thumbFile(ctx).outputStream().use { thumb.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Prefs.sp(ctx).edit().putInt("color", pillColor(out)).apply()
        return true
    }

    private fun pillColor(b: Bitmap): Int {
        val pal = Palette.from(b).maximumColorCount(16).generate()
        var c = pal.getDarkVibrantColor(pal.getDarkMutedColor(pal.getDominantColor(0xFF3A3A40.toInt())))
        var guard = 0
        while (ColorUtils.calculateLuminance(c) > 0.12 && guard++ < 6) c = ColorUtils.blendARGB(c, Color.BLACK, 0.25f)
        return c
    }

    private fun rounded(b: Bitmap, r: Float): Bitmap {
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val rect = RectF(0f, 0f, b.width.toFloat(), b.height.toFloat())
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        c.drawRoundRect(rect, r, r, p)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.argb(140, 255, 255, 255)
        }
        rect.inset(2f, 2f)
        c.drawRoundRect(rect, r, r, border)
        return out
    }

    private fun writeMeta(ctx: Context, key: String, m: Meta) {
        Prefs.sp(ctx).edit()
            .putString("${key}_theme", m.theme).putString("${key}_url", m.url)
            .putInt("${key}_w", m.width).putInt("${key}_h", m.height)
            .putString("${key}_text", m.text).putString("${key}_sig", m.sig).apply()
    }

    private fun readMeta(ctx: Context, key: String): Meta? {
        val sp = Prefs.sp(ctx)
        val t = sp.getString("${key}_theme", null) ?: return null
        return Meta(
            t, sp.getString("${key}_url", "") ?: "", sp.getInt("${key}_w", 0), sp.getInt("${key}_h", 0),
            sp.getString("${key}_text", "") ?: "", sp.getString("${key}_sig", "") ?: ""
        )
    }
}
