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
import org.json.JSONArray
import org.json.JSONObject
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
    // Extra words mixed into each search so Pinterest returns fresh results, not the same top pins.
    private val flavours = listOf(
        "", "", "aesthetic", "dark", "minimal", "cinematic", "neon", "vintage", "moody", "colorful",
        "night", "soft", "illustration", "3d render", "digital art", "photography", "amoled", "artistic"
    )
    private val suffixes = listOf(
        "phone wallpaper 4k", "iphone wallpaper 4k", "4k mobile wallpaper", "phone wallpaper uhd", "8k phone wallpaper"
    )
    // Ultra HD (4K) held upright: at least 2160 × 3840. "Quad HD or better" allows 1440 × 2560.
    private const val MIN_W = 2160
    private fun minSize(ctx: Context): Pair<Int, Int> =
        if (Prefs.sp(ctx).getString("quality", "uhd") == "qhd") 1440 to 2560 else 2160 to 3840

    /** Last search, in plain words, shown in Settings → Download status. */
    fun report(ctx: Context, msg: String) {
        Prefs.sp(ctx).edit().putString("fetchLog", msg).putLong("fetchLogAt", System.currentTimeMillis()).apply()
    }

    fun currentFile(ctx: Context) = File(ctx.filesDir, "current.img")
    fun thumbFile(ctx: Context) = File(ctx.filesDir, "thumb.png")
    private val refillMutex = Mutex()
    private const val POOL_SIZE = 3

    // ---- Ready-to-use pool: wallpapers already downloaded and checked, so Next is instant. ----
    private fun poolDir(ctx: Context) = File(ctx.filesDir, "pool").apply { mkdirs() }

    private data class PoolItem(val file: String, val themeIdx: Int, val meta: Meta)

    @Synchronized
    private fun readPool(ctx: Context): MutableList<PoolItem> {
        val arr = JSONArray(Prefs.sp(ctx).getString("pool", "[]"))
        val out = mutableListOf<PoolItem>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val f = File(poolDir(ctx), o.getString("file"))
            if (!f.exists()) continue
            out += PoolItem(
                o.getString("file"), o.getInt("themeIdx"),
                Meta(o.getString("theme"), o.optString("url"), o.optInt("w"), o.optInt("h"), o.optString("text"), o.optString("sig"))
            )
        }
        return out
    }

    @Synchronized
    private fun writePool(ctx: Context, items: List<PoolItem>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(JSONObject().put("file", it.file).put("themeIdx", it.themeIdx).put("theme", it.meta.theme)
                .put("url", it.meta.url).put("w", it.meta.width).put("h", it.meta.height)
                .put("text", it.meta.text).put("sig", it.meta.sig))
        }
        Prefs.sp(ctx).edit().putString("pool", arr.toString()).commit()
        val keep = items.map { it.file }.toSet()
        poolDir(ctx).listFiles()?.forEach { if (it.name !in keep && System.currentTimeMillis() - it.lastModified() > 600_000) it.delete() }
    }

    fun poolCount(ctx: Context): Int = readPool(ctx).size

    /** Throw away ready wallpapers (e.g. after changing mood or themes) so new ones match. */
    fun clearPool(ctx: Context) {
        writePool(ctx, emptyList())
        poolDir(ctx).listFiles()?.forEach { it.delete() }
    }

    /** Name of the theme that Next will show. */
    fun upNext(ctx: Context): String? {
        readPool(ctx).firstOrNull()?.let { return it.meta.theme }
        val themes = Themes.load(ctx)
        return themes.getOrNull(pickTheme(ctx, themes, Prefs.sp(ctx).getInt("themeIndex", -1)))?.name
    }

    /** Sets a new home-screen wallpaper. Instant when one is ready in the pool. */
    suspend fun change(ctx: Context): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            try { doChange(ctx.applicationContext) } catch (e: Throwable) { Log.e(TAG, "change failed", e); report(ctx, "App error: ${e.javaClass.simpleName} ${e.message ?: ""}".take(140)); false }
        }
    }

    private const val CHECK_VERSION = 2

    /** Throws away ready wallpapers that were checked by an older, weaker sideways test. */
    private fun dropOldPool(ctx: Context) {
        Taste.softenOldScores(ctx)
        val sp = Prefs.sp(ctx)
        if (sp.getInt("poolCheck", 1) < CHECK_VERSION) {
            clearPool(ctx)
            sp.edit().putInt("poolCheck", CHECK_VERSION).commit()
        }
    }

    private fun doChange(ctx: Context): Boolean {
        dropOldPool(ctx)
        val sp = Prefs.sp(ctx)
        val themes = Themes.load(ctx)

        // 1. Fast path: take the first ready wallpaper.
        val pool = readPool(ctx)
        while (pool.isNotEmpty()) {
            val item = pool.removeAt(0)
            writePool(ctx, pool)
            val f = File(poolDir(ctx), item.file)
            if (item.meta.sig.isNotEmpty() && Taste.looksDisliked(ctx, item.meta.sig)) { f.delete(); continue }
            if (finish(ctx, f, item.meta, item.themeIdx.coerceIn(0, themes.size - 1))) { f.delete(); return true }
            f.delete()
        }

        // 2. Nothing ready: fetch one live (slower).
        var from = sp.getInt("themeIndex", -1)
        val giveUpAt = System.currentTimeMillis() + 90_000
        repeat(minOf(4, themes.size)) {
            if (System.currentTimeMillis() > giveUpAt) return@repeat
            val idx = pickTheme(ctx, themes, from)
            from = idx
            val tmp = File.createTempFile("live", ".img", ctx.cacheDir)
            try {
                val meta = fetch(ctx, themes[idx], tmp)
                if (meta != null && finish(ctx, tmp, meta, idx)) {
                    sp.edit().remove("refillFailAt").apply()
                    return true
                }
            } finally {
                tmp.delete()
            }
        }
        // Nothing found: let background top-ups rest too, instead of searching all over again.
        sp.edit().putLong("refillFailAt", System.currentTimeMillis()).apply()
        return false
    }

    private fun finish(ctx: Context, file: File, meta: Meta, themeIdx: Int): Boolean {
        if (!apply(ctx, file)) return false
        file.copyTo(currentFile(ctx), overwrite = true)
        val sp = Prefs.sp(ctx)
        sp.edit()
            .putInt("themeIndex", themeIdx)
            .putInt("day", sp.getInt("day", 0) + 1)
            .putString("lastDate", LocalDate.now().toString())
            .putString("curTheme", meta.theme)
            .putString("curUrl", meta.url)
            .putString("curSize", "${meta.width} × ${meta.height}")
            .putString("curText", meta.text)
            .putString("curSig", meta.sig)
            .putBoolean("curLiked", false)
            .putBoolean("coverFlipped", false)
            .apply()
        History.add(ctx, currentFile(ctx), meta.theme, meta.url)
        WallWidget.spinFor(ctx)
        WallWidget.refresh(ctx)
        return true
    }

    /** Tops the pool up to [POOL_SIZE] ready wallpapers, continuing the theme order. */
    suspend fun refill(ctx: Context) = refillMutex.withLock {
        dropOldPool(ctx.applicationContext)
        withContext(Dispatchers.IO) {
            val app = ctx.applicationContext
            val themes = Themes.load(app)
            var guard = 0
            var failsInRow = 0
            if (System.currentTimeMillis() - Prefs.sp(app).getLong("refillFailAt", 0) < 30 * 60_000L) return@withContext
            var from = readPool(app).lastOrNull()?.themeIdx ?: Prefs.sp(app).getInt("themeIndex", -1)
            while (readPool(app).size < POOL_SIZE && guard++ < POOL_SIZE + 4) {
                val idx = pickTheme(app, themes, from)
                from = idx // success or not, the next try uses a different theme
                val name = "p${System.currentTimeMillis()}.img"
                val dest = File(poolDir(app), name)
                val meta = try { fetch(app, themes[idx], dest) } catch (e: Throwable) {
                    Log.e(TAG, "refill failed", e)
                    report(app, "App error: ${e.javaClass.simpleName} ${e.message ?: ""}".take(140)); null
                }
                if (meta == null) {
                    dest.delete()
                    if (++failsInRow >= 2) { Prefs.sp(app).edit().putLong("refillFailAt", System.currentTimeMillis()).apply(); break }
                    continue
                }
                failsInRow = 0
                writePool(app, readPool(app) + PoolItem(name, idx, meta))
                WallWidget.refresh(app)
            }
        }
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

    /** Put an earlier wallpaper back: downloads it again from Pinterest (nothing old is kept on the phone). */
    suspend fun reapply(ctx: Context, item: History.Item): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            val app = ctx.applicationContext
            if (item.url.isEmpty() || !Security.allowedImageUrl(item.url)) return@withContext false
            val raw = File.createTempFile("raw", ".download", app.cacheDir)
            val clean = File.createTempFile("again", ".img", app.cacheDir)
            try {
                if (!Pinterest.download(item.url, raw)) return@withContext false
                Security.sanitize(raw, clean, maxOf(screenSize(app).first, MIN_W)) ?: return@withContext false
                if (!apply(app, clean)) return@withContext false
                clean.copyTo(currentFile(app), overwrite = true)
                Prefs.sp(app).edit()
                    .putString("curTheme", item.theme).putString("curUrl", item.url)
                    .putString("curText", "").putString("curSig", "")
                    .putBoolean("curLiked", item.liked)
                    .apply()
                WallWidget.refresh(app)
                true
            } catch (e: Throwable) {
                Log.e(TAG, "reapply failed", e); false
            } finally {
                raw.delete(); clean.delete()
            }
        }
    }

    /** Only one search/download runs at a time, so big pictures never pile up in memory. */
    private val heavy = java.util.concurrent.locks.ReentrantLock()

    /** Pinterest's small copy of the same picture (about 100 KB instead of several MB). */
    private fun previewUrl(url: String): String? =
        if ("/originals/" in url) url.replace("/originals/", "/736x/").substringBeforeLast('.') + ".jpg" else null

    private fun fetch(ctx: Context, theme: Theme, dest: File): Meta? {
        heavy.lock()
        try { return fetchLocked(ctx, theme, dest) } finally { heavy.unlock() }
    }

    private fun fetchLocked(ctx: Context, theme: Theme, dest: File): Meta? {
        val sp = Prefs.sp(ctx)
        val used = usedRecently(ctx)
        val mood = Taste.mood(ctx).words
        val (minW, minH) = minSize(ctx)
        val raw = File.createTempFile("raw", ".download", ctx.cacheDir)
        val (screenW, _) = screenSize(ctx)
        var found = 0; var bigEnough = 0; var phoneShaped = 0; var tried = 0; var sideways = 0; var failed = 0; var byText = 0; var byFace = 0; var disliked = 0; var seen = 0
        var err: String? = null
        try {
            val preview = File.createTempFile("small", ".img", ctx.cacheDir)
            var checks = 0
            val giveUpAt = System.currentTimeMillis() + 75_000
            for (attempt in 0 until 5) {
                if (checks >= 24 || System.currentTimeMillis() > giveUpAt) break
                val flavour = if (attempt == 0) "" else flavours.random()
                val q = listOf(theme.query, flavour, mood, suffixes.random()).filter { it.isNotBlank() }.joinToString(" ")
                val all = Pinterest.search(q, pages = if (attempt < 2) 3 else 6)
                if (Pinterest.lastError != null) err = Pinterest.lastError
                if (all.isEmpty() && Pinterest.lastError != null) break // offline or blocked: don't keep trying
                found += all.size
                val big = all.filter { it.width >= minW && it.height >= minH }
                bigEnough += big.size
                val pins = big
                    .filter { Orientation.phoneShaped(it.width, it.height) }
                    .also { phoneShaped += it.size }
                    .filter { !Orientation.desktopText(it.text) }
                    .filter { Security.allowedImageUrl(it.url) }
                    .filter { !ContentFilter.blocked(it.text + " " + it.url) }
                    .filter { (it.url !in used).also { ok -> if (!ok) seen++ } }
                    // Taste only changes the order; it never empties the list.
                    .map { it to Taste.score(ctx, it.text) + Random.nextDouble(0.0, 1.5) }
                    .sortedByDescending { it.second }
                    .map { it.first }
                for (p in pins.take(8)) {
                    if (checks++ >= 24 || System.currentTimeMillis() > giveUpAt) break
                    tried++
                    // 1. Judge the small copy (cheap on data, memory and battery).
                    val pv = previewUrl(p.url)
                    val small = if (pv != null && Pinterest.download(pv, raw, minBytes = 8_000)) Security.sanitize(raw, preview, 736) else null
                    val judge = small ?: run {
                        if (!Pinterest.download(p.url, raw)) null else Security.sanitize(raw, dest, maxOf(screenW, minW))
                    }
                    if (judge == null) { failed++; continue }
                    val shapeBad = !Orientation.phoneShaped(judge.width, judge.height) || Orientation.looksSideways(judge)
                    if (shapeBad || Upright.sideways(judge)) {
                        if (shapeBad) sideways++ else if (Upright.lastReason == "faces") byFace++ else byText++
                        markUsed(ctx, p.url); judge.recycle()
                        continue
                    }
                    val sig = Taste.signature(judge)
                    markUsed(ctx, p.url)
                    if (Taste.looksDisliked(ctx, sig)) { disliked++; judge.recycle(); continue }
                    // 2. Passed: now fetch the full-size picture (unless we already have it).
                    if (small != null) {
                        small.recycle()
                        if (!Pinterest.download(p.url, raw)) { failed++; continue }
                        val full = Security.sanitize(raw, dest, maxOf(screenW, minW)) ?: run { failed++; null } ?: continue
                        val ok = Orientation.phoneShaped(full.width, full.height)
                        full.recycle()
                        if (!ok) { sideways++; continue }
                    } else judge.recycle()
                    preview.delete()
                    report(ctx, "OK · ${theme.name}: ${p.width}×${p.height}")
                    return Meta(theme.name, p.url, p.width, p.height, p.text, sig)
                }
            }
        } finally {
            raw.delete()
            ctx.cacheDir.listFiles()?.forEach { f -> if (f.name.startsWith("small")) f.delete() }
        }
        val q = if (minW >= 2160) "4K" else "Quad HD"
        report(ctx, when {
            found == 0 && err != null -> "Couldn't reach Pinterest (${err.take(60)})"
            found == 0 -> "Pinterest returned no results for ${theme.name}"
            bigEnough == 0 -> "${theme.name}: $found pins found, none $q or bigger"
            phoneShaped == 0 -> "${theme.name}: $bigEnough $q pins, none phone-shaped"
            else -> "${theme.name}: $seen seen before · tried $tried · $failed failed · sideways: $sideways shape, $byText text, $byFace faces · $disliked look like ones you skipped"
        })
        return null
    }

    /** Pictures already seen are skipped for [REUSE_DAYS] days, then may come back. */
    private const val REUSE_DAYS = 45

    private fun usedMap(ctx: Context): org.json.JSONObject {
        val sp = Prefs.sp(ctx)
        sp.getString("usedAt", null)?.let { return org.json.JSONObject(it) }
        // One-time move from the old list (no dates). Old entries free up within a week.
        val m = org.json.JSONObject()
        val old = LocalDate.now().toEpochDay() - (REUSE_DAYS - 7)
        (sp.getStringSet("used", emptySet()) ?: emptySet()).forEach { m.put(it, old) }
        sp.edit().putString("usedAt", m.toString()).remove("used").apply()
        return m
    }

    private fun usedRecently(ctx: Context): Set<String> {
        val m = usedMap(ctx)
        val cutoff = LocalDate.now().toEpochDay() - REUSE_DAYS
        val out = HashSet<String>()
        for (k in m.keys()) if (m.optLong(k) > cutoff) out += k
        return out
    }

    private fun markUsed(ctx: Context, url: String) {
        val m = usedMap(ctx)
        val today = LocalDate.now().toEpochDay()
        m.put(url, today)
        val cutoff = today - REUSE_DAYS
        if (m.length() > 2500) {
            val drop = m.keys().asSequence().filter { m.optLong(it) <= cutoff }.toList()
            drop.forEach { m.remove(it) }
        }
        Prefs.sp(ctx).edit().putString("usedAt", m.toString()).apply()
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
        RecordArt.saveCoverSource(ctx, out)
        Prefs.sp(ctx).edit().putInt("color", pillColor(out)).putInt("glassTint", glassTint(out)).apply()
        return true
    }

    /** How much to darken the widget glass: more for bright wallpapers so white text stays readable. */
    private fun glassTint(b: Bitmap): Int {
        val s = Bitmap.createScaledBitmap(b, 16, 32, true)
        var sum = 0.0
        for (y in 0 until 32) for (x in 0 until 16) sum += ColorUtils.calculateLuminance(s.getPixel(x, y))
        val lum = sum / (16 * 32)
        return (30 + (lum - 0.3) * 260).toInt().coerceIn(30, 120)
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
}
