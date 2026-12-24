package com.akhil.dailywalls

import android.graphics.Bitmap
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

/**
 * Catches pictures that were saved turned on their side, by reading them on the phone
 * (nothing is uploaded). If words or faces only make sense after turning the picture
 * 90°, the picture is sideways.
 */
object Upright {
    private const val TAG = "Upright"
    private val text by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val faces by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setMinFaceSize(0.15f)
                .build()
        )
    }
    private val word = Regex("[A-Za-z]{4,}")

    var lastReason = ""
        private set

    /** Must be called off the main thread. */
    fun sideways(src: Bitmap): Boolean {
        lastReason = ""
        val started = System.currentTimeMillis()
        return try {
            val b = small(src)
            // Text: only trust clear, real-looking words (at least 2 words, 8+ letters)
            // that read far better turned than upright.
            val up = readWords(b, 0)
            // Clear upright words mean it's upright: skip the rest (saves battery).
            if (up.second >= 2 && up.first >= 8) return false
            val turned = listOf(readWords(b, 90), readWords(b, 270)).maxBy { it.first }
            if (turned.second >= 2 && turned.first >= 8 && turned.first >= up.first * 3 + 4) {
                lastReason = "text"; return true
            }
            if (System.currentTimeMillis() - started > 6000) return false
            if (up.first > 0 || turned.first > 0) return false // has some text but no clear verdict: keep it
            // Faces: a clear face only when turned, none upright.
            if (countFaces(b, 0) == 0) {
                val f = maxOf(countFaces(b, 90), countFaces(b, 270))
                if (f > 0) { lastReason = "faces"; return true }
            }
            false
        } catch (e: Throwable) {
            Log.w(TAG, "check failed", e); false
        }
    }

    private fun small(b: Bitmap): Bitmap {
        val max = 1024
        val s = max.toFloat() / maxOf(b.width, b.height)
        return if (s >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true)
    }

    /** (letters, words) of clear, real-looking words when the picture is turned by [deg]. */
    private fun readWords(b: Bitmap, deg: Int): Pair<Int, Int> {
        val r = Tasks.await(text.process(InputImage.fromBitmap(b, deg)), 4, TimeUnit.SECONDS)
        val good = r.textBlocks.flatMap { it.lines }
            .filter { (it.confidence) >= 0.7f }
            .flatMap { it.elements }
            .filter { word.matches(it.text) }
        return good.sumOf { it.text.length } to good.size
    }

    private fun countFaces(b: Bitmap, deg: Int): Int =
        Tasks.await(faces.process(InputImage.fromBitmap(b, deg)), 4, TimeUnit.SECONDS).size
}
