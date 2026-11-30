package com.matheus.bot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.roundToInt

/** Detecta a tela especial do Coringa pela grande face central, sem depender do OCR. */
internal object JokerScreenVision {
    private const val X0 = 0.338f
    private const val X1 = 0.652f
    private const val Y0 = 0.101f
    private const val Y1 = 0.960f
    private const val WORK_W = 128
    private const val WORK_H = 158
    private const val MIN_SCORE = 0.68
    private var reference: Mat? = null

    @Synchronized
    fun init(context: Context) {
        if (reference != null) return
        runCatching {
            val bitmap = context.assets.open("reference/joker_face_reference.jpg")
                .use { BitmapFactory.decodeStream(it) } ?: error("Referência da face do Coringa indisponível")
            try {
                reference = bitmapToWork(bitmap)
            } finally {
                bitmap.recycle()
            }
        }.onFailure {
            reference?.release()
            reference = null
            android.util.Log.w("JokerScreenVision", "Referência visual do Coringa indisponível", it)
        }
    }

    fun matches(frame: Bitmap): Boolean = score(frame)?.let { it >= MIN_SCORE } == true

    fun score(frame: Bitmap): Double? {
        val ref = reference ?: return null
        val x = (frame.width * X0).roundToInt().coerceIn(0, frame.width - 1)
        val y = (frame.height * Y0).roundToInt().coerceIn(0, frame.height - 1)
        val right = (frame.width * X1).roundToInt().coerceIn(x + 1, frame.width)
        val bottom = (frame.height * Y1).roundToInt().coerceIn(y + 1, frame.height)
        val crop = runCatching { Bitmap.createBitmap(frame, x, y, right - x, bottom - y) }.getOrNull() ?: return null
        val sample = try { bitmapToWork(crop) } finally { crop.recycle() }
        val result = Mat()
        return try {
            Imgproc.matchTemplate(sample, ref, result, Imgproc.TM_CCOEFF_NORMED)
            result.get(0, 0)?.firstOrNull()
        } finally {
            sample.release()
            result.release()
        }
    }

    private fun bitmapToWork(bitmap: Bitmap): Mat {
        val rgba = Mat()
        Utils.bitmapToMat(bitmap, rgba)
        val rgb = Mat()
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        rgba.release()
        val resized = Mat()
        Imgproc.resize(rgb, resized, Size(WORK_W.toDouble(), WORK_H.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        rgb.release()
        return resized
    }
}
