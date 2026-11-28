package com.matheus.bot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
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
    private const val LIST_WORK_W = 640
    private const val LIST_Y0 = 0.59f
    private const val LIST_Y1 = 0.81f
    private const val LIST_BINS = 100
    private val listScales = floatArrayOf(0.40f, 0.46f, 0.52f, 0.58f, 0.64f, 0.70f)
    private val keys = listOf("RIFLE", "ARMADURA", "REVESTIDO", "BASTOES", "MANHA", "KAMA", "PLACA", "MACA", "DIVINO", "FACAS", "CACADOR")
    private val templates = HashMap<String, Mat>()
    @Volatile private var ready = false
    private var listCacheFrame: Bitmap? = null
    private var listStrip: Mat? = null
    private val listCache = HashMap<String, FloatArray>()

    data class Hit(val cx: Float, val score: Float)

    fun has(key: String): Boolean = ready && key in templates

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

        try {
            val expectedScore = score(roi, templates.getValue(key))
            if (expectedScore < MIN_SCORE) return false
            for ((candidate, template) in templates) {
                if (candidate == key) continue
                // Para rejeitar um possível sósia, basta um concorrente forte; não precisamos pontuar os restantes.
                if (score(roi, template) > expectedScore - MIN_MARGIN) return false
            }
        } finally {
            roi.release()
        }
        return true
    }

    /** Melhor correspondência da arte no carrossel de equipamentos, devolvendo o centro horizontal da carta. */
    @Synchronized
    fun bestInList(frame: Bitmap, key: String): Hit? {
        val bins = listBins(frame, key) ?: return null
        var bestIndex = -1
        var bestScore = -1f
        for (i in bins.indices) if (bins[i] > bestScore) { bestScore = bins[i]; bestIndex = i }
        if (bestIndex < 0) return null
        return Hit((bestIndex + 0.5f) / LIST_BINS, bestScore)
    }

    /** Pontuação da arte esperada perto da posição lida pelo OCR. */
    @Synchronized
    fun scoreNearList(frame: Bitmap, key: String, centerX: Float, halfWidth: Float = 0.07f): Float? {
        val template = templates[key] ?: return null
        val strip = listStripFor(frame) ?: return null
        val x0 = ((centerX - halfWidth) * strip.cols()).toInt().coerceIn(0, strip.cols() - 1)
        val x1 = ((centerX + halfWidth) * strip.cols()).toInt().coerceIn(x0 + 1, strip.cols())
        val roi = Mat(strip, Rect(x0, 0, x1 - x0, strip.rows()))
        return try { scoreList(roi, template, key).toFloat().coerceAtLeast(0f) }
        finally { roi.release() }
    }

    /** Recusa reconhecimento por arte quando outro equipamento tem pontuação quase igual no mesmo ponto. */
    @Synchronized
    fun isDistinctInList(frame: Bitmap, key: String, centerX: Float, margin: Float = 0.055f): Boolean {
        val expected = scoreNearList(frame, key, centerX) ?: return false
        for (other in keys) {
            if (other == key) continue
            val rival = scoreNearList(frame, other, centerX) ?: continue
            if (rival >= expected - margin) return false
        }
        return true
    }

    private fun listBins(frame: Bitmap, key: String): FloatArray? {
        val strip = listStripFor(frame) ?: return null
        val template = templates[key] ?: return null
        listCache[key]?.let { return it }
        val bins = FloatArray(LIST_BINS) { -1f }
        for ((scaleX, scaleY) in listScalePairs(key)) {
            val w = (template.cols() * scaleX).roundToInt().coerceAtLeast(8)
            val h = (template.rows() * scaleY).roundToInt().coerceAtLeast(8)
            if (w >= strip.cols() || h >= strip.rows()) continue
            val resized = Mat()
            Imgproc.resize(template, resized, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            val result = Mat()
            Imgproc.matchTemplate(strip, resized, result, Imgproc.TM_CCOEFF_NORMED)
            val column = Mat()
            Core.reduce(result, column, 0, Core.REDUCE_MAX, CvType.CV_32F)
            val scores = FloatArray(column.cols())
            column.get(0, 0, scores)
            for (x in scores.indices) {
                val score = scores[x]
                if (score.isNaN() || score.isInfinite()) continue
                val center = (x + w / 2f) / strip.cols()
                val index = (center * LIST_BINS).toInt().coerceIn(0, LIST_BINS - 1)
                if (score > bins[index]) bins[index] = score
            }
            result.release(); column.release(); resized.release()
        }
        listCache[key] = bins
        return bins
    }

    private fun listStripFor(frame: Bitmap): Mat? {
        if (!ready) return null
        if (listCacheFrame !== frame) {
            listCache.clear()
            listStrip?.release()
            listStrip = buildListStrip(frame)
            listCacheFrame = frame
        }
        return listStrip
    }

    private fun buildListStrip(frame: Bitmap): Mat {
        val y0 = (LIST_Y0 * frame.height).toInt().coerceIn(0, frame.height - 2)
        val y1 = (LIST_Y1 * frame.height).toInt().coerceIn(y0 + 1, frame.height)
        val crop = Bitmap.createBitmap(frame, 0, y0, frame.width, y1 - y0)
        val rgba = Mat()
        Utils.bitmapToMat(crop, rgba)
        crop.recycle()
        val rgb = Mat()
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        rgba.release()
        val workH = (rgb.rows() * LIST_WORK_W / rgb.cols().toDouble()).roundToInt().coerceAtLeast(1)
        val out = Mat()
        Imgproc.resize(rgb, out, Size(LIST_WORK_W.toDouble(), workH.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        rgb.release()
        return out
    }

    private fun score(roi: Mat, template: Mat): Double = score(roi, template, scales)

    private fun scoreList(roi: Mat, template: Mat, key: String): Double =
        scoreWithPairs(roi, template, listScalePairs(key))

    private fun score(roi: Mat, template: Mat, searchScales: FloatArray): Double {
        return scoreWithPairs(roi, template, searchScales.map { it to it })
    }

    /** Algumas cartas do carrossel esmagam a arte na vertical; cobre isso sem distorcer a prova do slot equipado. */
    private fun listScalePairs(key: String): List<Pair<Float, Float>> {
        val uniform = listScales.map { it to it }
        if (key != "ARMADURA") return uniform
        return uniform + listOf(0.40f, 0.46f, 0.52f, 0.58f, 0.64f, 0.70f)
            .flatMap { sx -> listOf(0.22f, 0.28f, 0.34f, 0.40f).map { sy -> sx to sy } }
    }

    private fun scoreWithPairs(roi: Mat, template: Mat, scalePairs: List<Pair<Float, Float>>): Double {
        var best = -1.0
        for ((scaleX, scaleY) in scalePairs) {
            val w = (template.cols() * scaleX).roundToInt().coerceAtLeast(8)
            val h = (template.rows() * scaleY).roundToInt().coerceAtLeast(8)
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
