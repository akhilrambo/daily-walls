package com.akhil.dailywalls

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

/** Keeps only wallpapers that are made for a phone held upright. */
object Orientation {
    private val desktopWords = Regex(
        "\\b(desktop|laptop|pc|macbook|monitor|ultrawide|dual screen|widescreen|1920x1080|2560x1440|" +
            "3840x2160|16 ?: ?9|tv|banner|header|cover photo|youtube|twitter|facebook cover)\\b",
        RegexOption.IGNORE_CASE
    )

    /** Pin text says it's for a computer screen. */
    fun desktopText(text: String) = desktopWords.containsMatchIn(text)

    /** Tall like a phone: between 16:9 and roughly 21:9 held upright. */
    fun phoneShaped(w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0) return false
        val r = h.toFloat() / w
        return r in 1.7f..2.45f
    }

    /**
     * Catches landscape photos that were turned sideways to look tall.
     * In a normal upright picture, light changes mostly from top to bottom (sky → ground).
     * In a sideways one it changes mostly from left to right instead.
     */
    fun looksSideways(b: Bitmap): Boolean {
        val n = 24
        val s = Bitmap.createScaledBitmap(b, n, n, true)
        fun lum(x: Int, y: Int): Double {
            val p = s.getPixel(x, y)
            return (0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)) / 255.0
        }
        fun block(x0: Int, x1: Int, y0: Int, y1: Int): Double {
            var sum = 0.0
            for (y in y0 until y1) for (x in x0 until x1) sum += lum(x, y)
            return sum / ((x1 - x0) * (y1 - y0))
        }
        val third = n / 3
        val topBottom = abs(block(0, n, 0, third) - block(0, n, n - third, n))
        val leftRight = abs(block(0, third, 0, n) - block(n - third, n, 0, n))

        // Edge direction: buildings, trees and people give mostly vertical lines when upright.
        var gx = 0.0
        var gy = 0.0
        for (y in 1 until n - 1) for (x in 1 until n - 1) {
            gx += abs(lum(x + 1, y) - lum(x - 1, y))
            gy += abs(lum(x, y + 1) - lum(x, y - 1))
        }
        val brightnessSideways = leftRight > 0.12 && leftRight > topBottom * 2.2
        val edgesSideways = gy > gx * 1.6 && leftRight > topBottom
        return brightnessSideways || edgesSideways
    }
}
