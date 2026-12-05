package com.akhil.dailywalls

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import java.io.File

/** Draws the pieces of the record widget: cover (with countdown ring), cover back, spinning record frames. */
object RecordArt {
    const val COVER = 192
    const val DISC = 168
    const val FRAMES = 16

    fun coverFile(ctx: Context) = File(ctx.filesDir, "cover.png")

    /** Square crop of the wallpaper used for the sleeve and the record label. */
    fun saveCoverSource(ctx: Context, wallpaper: Bitmap) {
        val side = minOf(wallpaper.width, wallpaper.height)
        val x = (wallpaper.width - side) / 2
        val y = ((wallpaper.height - side) * 0.4f).toInt()
        val sq = Bitmap.createBitmap(wallpaper, x, y, side, side)
        val small = Bitmap.createScaledBitmap(sq, 256, 256, true)
        coverFile(ctx).outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun loadSource(ctx: Context): Bitmap? =
        coverFile(ctx).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    private fun heartPath(cx: Float, cy: Float, s: Float): Path {
        // 24x24 heart scaled by s, centred on (cx, cy)
        val p = Path()
        p.moveTo(12f, 20.5f)
        p.lineTo(10.8f, 19.4f)
        p.cubicTo(6f, 15.1f, 3f, 12.4f, 3f, 9f)
        p.cubicTo(3f, 6.5f, 5f, 4.5f, 7.5f, 4.5f)
        p.cubicTo(9.3f, 4.5f, 11.1f, 5.6f, 12f, 7.3f)
        p.cubicTo(12.9f, 5.6f, 14.7f, 4.5f, 16.5f, 4.5f)
        p.cubicTo(19f, 4.5f, 21f, 6.5f, 21f, 9f)
        p.cubicTo(21f, 12.4f, 18f, 15.1f, 13.2f, 19.4f)
        p.close()
        val m = Matrix()
        m.postTranslate(-12f, -12.5f)
        m.postScale(s, s)
        m.postTranslate(cx, cy)
        p.transform(m)
        return p
    }

    /** Front of the sleeve: wallpaper, countdown ring with time left, heart sticker when liked. */
    fun coverFront(src: Bitmap?, minutesLeft: Long, liked: Boolean, dimRing: Boolean): Bitmap {
        val n = COVER
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val r = n * 0.17f
        val rect = RectF(0f, 0f, n.toFloat(), n.toFloat())
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (src != null) {
            val m = Matrix().apply { setScale(n / src.width.toFloat(), n / src.height.toFloat()) }
            p.shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
        } else p.color = 0xFF2A2440.toInt()
        c.drawRoundRect(rect, r, r, p)
        p.shader = null
        p.color = Color.argb(48, 0, 0, 0)
        c.drawRoundRect(rect, r, r, p)
        p.shader = LinearGradient(0f, 0f, n * .6f, n * .6f, Color.argb(60, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, r, r, p)
        p.shader = null

        val last = minutesLeft < 60
        val ringCol = if (last) 0xFFFFC94D.toInt() else Color.WHITE
        val cx = n / 2f
        val cy = n / 2f
        val rad = n * 0.31f
        val sw = n * 0.055f
        p.style = Paint.Style.STROKE
        p.strokeWidth = sw
        p.strokeCap = Paint.Cap.ROUND
        p.color = Color.argb(72, 255, 255, 255)
        c.drawCircle(cx, cy, rad, p)
        p.color = ringCol
        p.alpha = if (dimRing) 90 else 255
        val sweep = 360f * (minutesLeft.coerceIn(0, 1440) / 1440f)
        if (sweep > 0.5f) c.drawArc(RectF(cx - rad, cy - rad, cx + rad, cy + rad), -90f, sweep, false, p)
        p.style = Paint.Style.FILL
        p.alpha = 255
        p.color = ringCol
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        p.textSize = n * 0.17f
        p.setShadowLayer(4f, 0f, 1f, Color.argb(120, 0, 0, 0))
        val label = if (minutesLeft >= 60) "${minutesLeft / 60}h" else "${minutesLeft}m"
        c.drawText(label, cx, cy + p.textSize * 0.36f, p)
        p.clearShadowLayer()

        if (liked) {
            val sr = n * 0.135f
            val sx = n - sr - n * 0.02f
            val sy = sr + n * 0.02f
            c.save()
            c.rotate(-8f, sx, sy)
            p.color = Color.argb(110, 0, 0, 0)
            c.drawCircle(sx + 1.5f, sy + 3f, sr, p)
            p.color = Color.WHITE
            c.drawCircle(sx, sy, sr, p)
            p.color = 0xFFFF3040.toInt()
            c.drawCircle(sx, sy, sr - n * 0.02f, p)
            p.color = Color.WHITE
            c.drawPath(heartPath(sx, sy, sr / 15f), p)
            c.restore()
        }
        return out
    }

    /** Back of the sleeve: "Up next". */
    fun coverBack(nextName: String): Bitmap {
        val n = COVER
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFF121214.toInt()
        c.drawRoundRect(RectF(0f, 0f, n.toFloat(), n.toFloat()), n * .17f, n * .17f, p)
        p.textAlign = Paint.Align.CENTER
        p.color = Color.argb(150, 255, 255, 255)
        p.textSize = n * 0.09f
        p.letterSpacing = 0.15f
        c.drawText("UP NEXT", n / 2f, n * 0.3f, p)
        p.letterSpacing = 0f
        p.color = Color.WHITE
        p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        p.textSize = n * 0.13f
        val words = nextName.split(" ")
        val lines = mutableListOf<String>()
        var cur = ""
        for (w in words) {
            val t = if (cur.isEmpty()) w else "$cur $w"
            if (p.measureText(t) > n * 0.84f && cur.isNotEmpty()) { lines += cur; cur = w } else cur = t
        }
        if (cur.isNotEmpty()) lines += cur
        val shown = lines.take(3)
        var y = n * 0.52f - (shown.size - 1) * p.textSize * 0.55f
        for (l in shown) { c.drawText(l, n / 2f, y, p); y += p.textSize * 1.1f }
        p.typeface = Typeface.DEFAULT
        p.color = Color.argb(150, 255, 255, 255)
        p.textSize = n * 0.085f
        c.drawText("12:00 AM", n / 2f, n * 0.88f, p)
        return out
    }

    /** Record frames: grooves stay put, the label (today's wallpaper) turns, the light sheen stays fixed. */
    fun discFrames(src: Bitmap?, count: Int): List<Bitmap> {
        val n = DISC
        val base = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val bc = Canvas(base)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val cx = n / 2f
        val cy = n / 2f
        val R = n / 2f - 3f
        p.color = Color.argb(90, 0, 0, 0)
        bc.drawCircle(cx + 1f, cy + 3f, R, p)
        p.color = 0xFF151515.toInt()
        bc.drawCircle(cx, cy, R, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.2f
        var rr = R - 3f
        var k = 0
        while (rr > R * 0.42f) {
            p.color = if (k % 2 == 0) 0xFF2A2A2A.toInt() else 0xFF1C1C1C.toInt()
            bc.drawCircle(cx, cy, rr, p)
            rr -= 2.6f; k++
        }
        p.style = Paint.Style.FILL

        val labelR = R * 0.4f
        val label = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        if (src != null) {
            val lc = Canvas(label)
            val lp = Paint(Paint.ANTI_ALIAS_FLAG)
            val m = Matrix().apply {
                setScale(labelR * 2 / src.width, labelR * 2 / src.height)
                postTranslate(cx - labelR, cy - labelR)
            }
            lp.shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
            lc.drawCircle(cx, cy, labelR, lp)
        }
        val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = SweepGradient(
                cx, cy,
                intArrayOf(0, Color.argb(46, 255, 255, 255), 0, 0, Color.argb(30, 255, 255, 255), 0, 0),
                floatArrayOf(0f, 0.08f, 0.16f, 0.5f, 0.58f, 0.66f, 1f)
            )
        }
        val frames = ArrayList<Bitmap>(count)
        for (i in 0 until count) {
            val f = base.copy(Bitmap.Config.ARGB_8888, true)
            val c = Canvas(f)
            c.save()
            c.rotate(360f * i / count, cx, cy)
            if (src != null) c.drawBitmap(label, 0f, 0f, null) else { p.color = 0xFF6B2A8C.toInt(); c.drawCircle(cx, cy, labelR, p) }
            p.color = Color.argb(110, 255, 255, 255)
            c.drawCircle(cx + labelR * 0.62f, cy, labelR * 0.08f, p)
            c.restore()
            c.drawCircle(cx, cy, R, sheen)
            p.color = 0xFF0E0E0E.toInt()
            c.drawCircle(cx, cy, n * 0.022f, p)
            frames += f
        }
        return frames
    }
}
