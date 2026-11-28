package com.matheus.bot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.roundToInt

/** Confirma os equipamentos por arte quando o OCR não consegue ler o nome no slot. */
internal object EquipmentArt {
    private const val ROI_X_HALF = 0.055f
    private const val ROI_Y0 = 0.225f
    private const val ROI_Y1 = 0.405f
    private const val ROI_W = 128
    private const val ROI_H = 94
    private const val MIN_SCORE = 0.80
    private const val MIN_MARGIN = 0.055
    private val scales = floatArrayOf(0.64f, 0.70f, 0.76f, 0.82f, 0.88f)
    private val keys = listOf("RIFLE", "ARMADURA", "REVESTIDO", "BASTOES", "MANHA", "KAMA", "PLACA", "MACA", "DIVINO", "FACAS", "CACADOR")
    private val templates = HashMap<String, Mat>()
    @Volatile private var ready = false

    /** Carrega recortes pequenos de arte fornecidos nas capturas de equipamento. */
    @Synchronized
    fun init(context: Context) {
        if (ready) return
        runCatching {
            for (key in keys) {
                val bitmap = context.assets.open("equipment/${key.lowercase()}.png").use { BitmapFactory.decodeStream(it) }
                    ?: error("Sem referência visual para $key")
                val rgba = Mat()
                Utils.bitmapToMat(bitmap, rgba)
                bitmap.recycle()
                val rgb = Mat()
                Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
                rgba.release()
                templates[key] = rgb
            }
            ready = templates.size == keys.size
        }.onFailure {
            templates.values.forEach(Mat::release)
            templates.clear()
            ready = false
        }
    }

    /** Exige que a arte esperada seja forte e se destaque das demais antes de marcar o slot como concluído. */
    @Synchronized
    fun matches(frame: Bitmap, key: String, centerX: Float): Boolean {
        if (!ready || key !in templates) return false
        val x0 = ((centerX - ROI_X_HALF) * frame.width).toInt().coerceIn(0, frame.width - 1)
        val x1 = ((centerX + ROI_X_HALF) * frame.width).toInt().coerceIn(x0 + 1, frame.width)
        val y0 = (ROI_Y0 * frame.height).toInt().coerceIn(0, frame.height - 1)
        val y1 = (ROI_Y1 * frame.height).toInt().coerceIn(y0 + 1, frame.height)
        val crop = Bitmap.createBitmap(frame, x0, y0, x1 - x0, y1 - y0)
        val rgba = Mat()
        Utils.bitmapToMat(crop, rgba)
        crop.recycle()
        val rgb = Mat()
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        rgba.release()
        val roi = Mat()
        Imgproc.resize(rgb, roi, Size(ROI_W.toDouble(), ROI_H.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        rgb.release()

        var bestKey: String? = null
        var best = -1.0
        var runnerUp = -1.0
        try {
            for ((candidate, template) in templates) {
                val score = score(roi, template)
                if (score > best) {
                    runnerUp = best
                    best = score
                    bestKey = candidate
                } else if (score > runnerUp) runnerUp = score
            }
        } finally {
            roi.release()
        }
        return bestKey == key && best >= MIN_SCORE && best - runnerUp >= MIN_MARGIN
    }

    private fun score(roi: Mat, template: Mat): Double {
        var best = -1.0
        for (scale in scales) {
            val w = (template.cols() * scale).roundToInt().coerceAtLeast(8)
            val h = (template.rows() * scale).roundToInt().coerceAtLeast(8)
            if (w >= roi.cols() || h >= roi.rows()) continue
            val resized = Mat()
            Imgproc.resize(template, resized, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            val result = Mat()
            Imgproc.matchTemplate(roi, resized, result, Imgproc.TM_CCOEFF_NORMED)
            val current = Core.minMaxLoc(result).maxVal
            if (!current.isNaN() && current > best) best = current
            result.release()
            resized.release()
        }
        return best
    }
}
