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
                .setMinFaceSize(0.08f)
                .build()
        )
    }
    private val word = Regex("[A-Za-z]{3,}")

    var lastReason = ""
        private set

    /** Must be called off the main thread. */
    fun sideways(src: Bitmap): Boolean {
        lastReason = ""
        return try {
            val b = small(src)
            val up = readWords(b, 0)
            val cw = readWords(b, 90)
            val ccw = readWords(b, 270)
            val turned = maxOf(cw, ccw)
            if (turned >= 5 && turned > up * 2) {
                lastReason = "text runs sideways"; return true
            }
            val fUp = countFaces(b, 0)
            if (fUp == 0) {
                val fTurned = maxOf(countFaces(b, 90), countFaces(b, 270))
                if (fTurned > 0) { lastReason = "faces are sideways"; return true }
            }
            false
        } catch (e: Throwable) {
            Log.w(TAG, "check failed", e); false
        }
    }

    private fun small(b: Bitmap): Bitmap {
        val max = 1280
        val s = max.toFloat() / maxOf(b.width, b.height)
        return if (s >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true)
    }

    /** Letters in real-looking words when the picture is turned by [deg]. */
    private fun readWords(b: Bitmap, deg: Int): Int {
        val r = Tasks.await(text.process(InputImage.fromBitmap(b, deg)), 8, TimeUnit.SECONDS)
        return r.textBlocks.flatMap { it.lines }.flatMap { it.elements }
            .filter { word.matches(it.text) }
            .sumOf { it.text.length }
    }

    private fun countFaces(b: Bitmap, deg: Int): Int =
        Tasks.await(faces.process(InputImage.fromBitmap(b, deg)), 8, TimeUnit.SECONDS).size
}
