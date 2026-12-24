package com.akhil.dailywalls

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Every downloaded file goes through these checks before it is used:
 * 1. Only HTTPS, only Pinterest's own image servers (*.pinimg.com). Redirects to anywhere else are refused.
 * 2. Server must say it's an image, and the file must be under 25 MB.
 * 3. The first bytes must really be a JPEG, PNG or WebP image (not a disguised file).
 * 4. Pixel count is capped (blocks "decompression bomb" images).
 * 5. The image is fully decoded and re-saved as a brand-new clean JPEG. The original download is deleted,
 *    so nothing but plain pixels ever reaches the wallpaper or the Gallery (no metadata, no hidden payload).
 * The app never runs, opens or installs any downloaded file, and has no storage-read permission.
 */
object Security {
    private const val TAG = "Security"
    private const val MAX_BYTES = 25L * 1024 * 1024
    private const val MAX_PIXELS = 60_000_000L

    fun allowedImageUrl(url: String): Boolean = try {
        val u = URL(url)
        u.protocol == "https" && (u.host == "i.pinimg.com" || u.host.endsWith(".pinimg.com"))
    } catch (e: Exception) {
        false
    }

    /** Downloads [url] into [dest] only if every network-level check passes. */
    fun safeDownload(url: String, dest: File, headers: Map<String, String>, minBytes: Long = 50_000): Boolean {
        var current = url
        repeat(3) {
            if (!allowedImageUrl(current)) { Log.w(TAG, "blocked host: $current"); return false }
            val conn = URL(current).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 20_000
                conn.readTimeout = 40_000
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                val code = conn.responseCode
                if (code in 300..399) {
                    current = URL(URL(current), conn.getHeaderField("Location") ?: return false).toString()
                    return@repeat
                }
                if (code !in 200..299) return false
                val type = conn.contentType ?: ""
                if (!type.startsWith("image/")) { Log.w(TAG, "not an image: $type"); return false }
                if (conn.contentLengthLong > MAX_BYTES) return false
                dest.parentFile?.mkdirs()
                var total = 0L
                conn.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) { dest.delete(); return false }
                            out.write(buf, 0, n)
                        }
                    }
                }
                return total > minBytes && hasImageSignature(dest)
            } catch (e: Exception) {
                Log.w(TAG, "download failed", e)
                dest.delete()
                return false
            } finally {
                conn.disconnect()
            }
        }
        return false
    }

    private fun applyExifRotation(f: File, b: Bitmap): Bitmap {
        val deg = try {
            when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270f
                else -> 0f
            }
        } catch (e: Exception) { 0f }
        if (deg == 0f) return b
        val m = Matrix().apply { postRotate(deg) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    fun hasImageSignature(f: File): Boolean {
        val h = ByteArray(12)
        val n = f.inputStream().use { it.read(h) }
        if (n < 12) return false
        val jpeg = h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte() && h[2] == 0xFF.toByte()
        val png = h[0] == 0x89.toByte() && h[1] == 'P'.code.toByte() && h[2] == 'N'.code.toByte() && h[3] == 'G'.code.toByte()
        val webp = String(h, 0, 4, Charsets.US_ASCII) == "RIFF" && String(h, 8, 4, Charsets.US_ASCII) == "WEBP"
        return jpeg || png || webp
    }

    /**
     * Decodes the download and writes a fresh JPEG to [clean]. Returns the decoded bitmap
     * (sampled down to around [targetW] wide), or null if the file isn't a valid, sane image.
     */
    fun sanitize(raw: File, clean: File, targetW: Int): Bitmap? {
        try {
            if (!hasImageSignature(raw)) return null
            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(raw.path, b)
            if (b.outWidth <= 0 || b.outHeight <= 0) return null
            if (b.outWidth.toLong() * b.outHeight > MAX_PIXELS) return null
            var sample = 1
            while (b.outWidth / (sample * 2) >= targetW) sample *= 2
            val decoded = BitmapFactory.decodeFile(raw.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            // Respect the photo's own rotation tag, so we judge it the way it's meant to be seen.
            val rotated = applyExifRotation(raw, decoded)
            if (rotated !== decoded) decoded.recycle()
            // Shrink to what's needed (keeps memory low; big pictures could crash the app).
            val bmp = if (rotated.width > targetW * 5 / 4) {
                val h = (rotated.height.toLong() * targetW / rotated.width).toInt()
                Bitmap.createScaledBitmap(rotated, targetW, h, true).also { rotated.recycle() }
            } else rotated
            clean.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            return bmp
        } catch (e: Throwable) {
            Log.w(TAG, "sanitize failed", e)
            return null
        } finally {
            raw.delete()
        }
    }
}
