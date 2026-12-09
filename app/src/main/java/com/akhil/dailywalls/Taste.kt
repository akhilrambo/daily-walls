package com.akhil.dailywalls

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Learns what you like:
 *  - Heart = like. Next = "don't like this one".
 *  - Words from the pin (title/description) get points up or down.
 *  - A tiny colour "fingerprint" of each disliked wallpaper is kept, so look-alikes are skipped.
 *  - Themes you keep skipping show up less often.
 */
object Taste {
    private val stop = setOf(
        "wallpaper", "wallpapers", "aesthetic", "iphone", "android", "phone", "mobile", "background",
        "backgrounds", "hd", "4k", "8k", "uhd", "free", "download", "the", "and", "for", "with", "from",
        "this", "that", "your", "you", "pin", "pins", "image", "images", "photo", "photos", "lock", "screen",
        "home", "cute", "best", "ideas", "art", "null", "http", "https", "pinimg", "originals", "com", "jpg", "png"
    )

    enum class Mood(val label: String, val words: String) {
        ANY("Surprise me", ""),
        CALM("Calm", "calm soft"),
        ENERGETIC("Energetic", "vibrant colorful"),
        DARK("Dark and moody", "dark moody"),
        BRIGHT("Bright and fresh", "bright light"),
        DREAMY("Dreamy", "dreamy pastel")
    }

    fun mood(ctx: Context): Mood =
        runCatching { Mood.valueOf(Prefs.sp(ctx).getString("mood", "ANY")!!) }.getOrDefault(Mood.ANY)

    fun setMood(ctx: Context, m: Mood) = Prefs.sp(ctx).edit().putString("mood", m.name).apply()

    fun tokens(text: String): Set<String> =
        text.lowercase().split(Regex("[^a-z]+")).filter { it.length >= 3 && it !in stop }.toSet()

    private fun words(ctx: Context) = JSONObject(Prefs.sp(ctx).getString("tasteWords", "{}") ?: "{}")
    private fun themes(ctx: Context) = JSONObject(Prefs.sp(ctx).getString("tasteThemes", "{}") ?: "{}")

    fun score(ctx: Context, text: String): Double {
        val w = words(ctx)
        val t = tokens(text)
        if (t.isEmpty()) return 0.0
        return t.sumOf { w.optDouble(it, 0.0).coerceIn(-4.0, 6.0) } / sqrt(t.size.toDouble())
    }

    fun themeWeight(ctx: Context, theme: String): Double = themes(ctx).optDouble(theme, 0.0)

    /** Like (+) or dislike (−) the wallpaper that's currently set. */
    fun react(ctx: Context, like: Boolean, undo: Boolean = false) {
        val sp = Prefs.sp(ctx)
        val text = sp.getString("curText", "") ?: ""
        val theme = sp.getString("curTheme", null) ?: return
        val w = words(ctx)
        val sign = if (undo) -1.0 else 1.0
        // A skip is a gentle hint, a heart is a strong one. Words from the theme's own search
        // are never punished, otherwise skipping a few anime walls would block all anime.
        val delta = sign * (if (like) 1.0 else -0.4)
        val themeWords = Themes.load(ctx).firstOrNull { it.name == theme }?.let { tokens(it.name + " " + it.query) } ?: emptySet()
        for (t in tokens(text) - themeWords) w.put(t, (w.optDouble(t, 0.0) + delta).coerceIn(-4.0, 8.0))
        val th = themes(ctx)
        th.put(theme, (th.optDouble(theme, 0.0) + sign * (if (like) 1.0 else -0.25)).coerceIn(-3.0, 6.0))
        val edit = sp.edit().putString("tasteWords", w.toString()).putString("tasteThemes", th.toString())
        val sig = sp.getString("curSig", null)
        if (!like && !undo && sig != null) {
            val arr = JSONArray(sp.getString("dislikedSigs", "[]"))
            arr.put(sig)
            val trimmed = JSONArray()
            for (i in maxOf(0, arr.length() - 30) until arr.length()) trimmed.put(arr.getString(i))
            edit.putString("dislikedSigs", trimmed.toString())
        }
        edit.apply()
    }

    /** One-time fix: earlier builds punished skips far too hard and could block whole themes. */
    fun softenOldScores(ctx: Context) {
        val sp = Prefs.sp(ctx)
        if (sp.getInt("tasteFix", 0) >= 1) return
        val w = words(ctx)
        val out = JSONObject()
        for (k in w.keys()) {
            val v = w.optDouble(k, 0.0)
            out.put(k, if (v < 0) (v * 0.25).coerceAtLeast(-2.0) else v.coerceAtMost(8.0))
        }
        val th = themes(ctx)
        val outTh = JSONObject()
        for (k in th.keys()) outTh.put(k, th.optDouble(k, 0.0).coerceIn(-1.0, 6.0))
        sp.edit().putString("tasteWords", out.toString()).putString("tasteThemes", outTh.toString())
            .putString("dislikedSigs", "[]").putInt("tasteFix", 1).apply()
    }

    fun reset(ctx: Context) {
        Prefs.sp(ctx).edit().remove("tasteWords").remove("tasteThemes").remove("dislikedSigs").apply()
    }

    fun likes(ctx: Context): List<String> {
        val w = words(ctx)
        return w.keys().asSequence().map { it to w.optDouble(it) }.filter { it.second > 0.9 }
            .sortedByDescending { it.second }.take(10).map { it.first }.toList()
    }

    fun avoids(ctx: Context): List<String> {
        val w = words(ctx)
        return w.keys().asSequence().map { it to w.optDouble(it) }.filter { it.second < -1.4 }
            .sortedBy { it.second }.take(10).map { it.first }.toList()
    }

    fun summary(ctx: Context): String {
        val w = words(ctx)
        val pairs = w.keys().asSequence().map { it to w.optDouble(it) }.toList()
        val likes = pairs.filter { it.second > 0.9 }.sortedByDescending { it.second }.take(6).map { it.first }
        val dislikes = pairs.filter { it.second < -1.4 }.sortedBy { it.second }.take(6).map { it.first }
        if (likes.isEmpty() && dislikes.isEmpty()) return "Nothing learned yet. Use the heart and Next on the widget."
        return "Likes: " + likes.ifEmpty { listOf("—") }.joinToString(", ") +
            "\nAvoids: " + dislikes.ifEmpty { listOf("—") }.joinToString(", ")
    }

    /** 8×8 colour grid of the image, as a short string. */
    fun signature(b: Bitmap): String {
        val s = Bitmap.createScaledBitmap(b, 8, 8, true)
        val sb = StringBuilder()
        for (y in 0 until 8) for (x in 0 until 8) {
            val p = s.getPixel(x, y)
            sb.append(String.format("%02x%02x%02x", (p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF))
        }
        return sb.toString()
    }

    private fun distance(a: String, b: String): Double {
        if (a.length != b.length) return 255.0
        var sum = 0
        var i = 0
        while (i < a.length) {
            sum += abs(a.substring(i, i + 2).toInt(16) - b.substring(i, i + 2).toInt(16))
            i += 2
        }
        return sum.toDouble() / (a.length / 2)
    }

    /** True if this looks very close to something you said you don't like. */
    fun looksDisliked(ctx: Context, sig: String): Boolean {
        val arr = JSONArray(Prefs.sp(ctx).getString("dislikedSigs", "[]"))
        for (i in 0 until arr.length()) if (distance(sig, arr.getString(i)) < 14.0) return true
        return false
    }
}
