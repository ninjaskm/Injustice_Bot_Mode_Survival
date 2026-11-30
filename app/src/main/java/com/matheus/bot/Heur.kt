package com.matheus.bot

import android.graphics.Bitmap
import android.graphics.PointF
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs

/** Quadro reduzido (largura 800) com análises que não precisam de template. */
class Snap(val w: Int, val h: Int, private val hsv: Mat, private val gray: Mat) {

    private fun r(l: Float, t: Float, rr: Float, b: Float): Rect {
        val x0 = (l * w).toInt().coerceIn(0, w - 1)
        val y0 = (t * h).toInt().coerceIn(0, h - 1)
        val x1 = (rr * w).toInt().coerceIn(x0 + 1, w)
        val y1 = (b * h).toInt().coerceIn(y0 + 1, h)
        return Rect(x0, y0, x1 - x0, y1 - y0)
    }

    private fun frac(rect: Rect, lo: Scalar, hi: Scalar): Double {
        val sub = Mat(hsv, rect)
        val m = Mat()
        Core.inRange(sub, lo, hi, m)
        val v = Core.mean(m).`val`[0] / 255.0
        sub.release(); m.release()
        return v
    }

    /** Barras de vida azuis no topo (só existem no combate). */
    fun hud(): Double = frac(r(0.30f, 0.025f, 0.80f, 0.11f), Scalar(95.0, 12.0, 170.0), Scalar(125.0, 170.0, 255.0))   // saturação mínima baixa: a barra fica quase branca quando brilha

    /** Slots roxos do medidor de poder do jogador, na metade esquerda e embaixo (só existem no combate). */
    fun purple(): Double = frac(r(0.06f, 0.88f, 0.40f, 0.96f), Scalar(120.0, 50.0, 40.0), Scalar(155.0, 255.0, 230.0))

    /**
     * Combate = slots roxos embaixo + um pouco de azul da vida no topo.
     * O limite do azul é baixo de propósito: com a vida do personagem baixa a barra encolhe e o limite antigo (8%) falhava.
     */
    // No Pixel 6 API 34 os slots roxos ficam mais altos e só ~6% da faixa analisada
    // coincide com a máscara HSV; 10% deixava a luta inteira como "desconhecida".
    // A barra azul do HUD continua obrigatória para não confundir menus roxos com combate.
    fun isCombat(): Boolean = hud() > 0.02 && purple() > 0.04

    /**
     * Versão folgada, só usada quando o bot JÁ está em combate: basta um dos dois sinais (e bem fraco).
     * Durante especiais e efeitos a barra de vida some um tempo, e o critério normal falhava no meio da luta.
     */
    fun isCombatLoose(): Boolean = hud() > 0.008 || purple() > 0.04

    /** Disco grande com setores dourados e ponteiro central inferior da roleta de sobrevivência. */
    fun rouletteWheel(): Boolean {
        val wheelGold = frac(
            r(0.04f, 0.08f, 0.96f, 0.90f),
            Scalar(8.0, 45.0, 75.0), Scalar(38.0, 255.0, 255.0),
        )
        val pointerGold = frac(
            r(0.46f, 0.80f, 0.54f, 0.97f),
            Scalar(8.0, 65.0, 110.0), Scalar(38.0, 255.0, 255.0),
        )
        return wheelGold > 0.12 && pointerGold > 0.035
    }

    /** Brilho médio (0..1) dos slots do jogador, todos dentro da metade esquerda: poder 1 (direita), 2 (meio), 3 (esquerda). */
    fun slotV(i: Int): Double {
        val (a, b) = when (i) { 3 -> 0.08f to 0.18f; 2 -> 0.185f to 0.287f; else -> 0.293f to 0.395f }
        val sub = Mat(hsv, r(a, 0.89f, b, 0.95f))
        val v = Core.mean(sub).`val`[2] / 255.0
        sub.release()
        return v
    }

    /**
     * Fração de rosa/magenta (o círculo com o número) no slot i. Só aparece quando o poder está carregado;
     * slot vazio é só roxo-escuro. Mais confiável que o brilho.
     */
    fun slotPink(i: Int): Double {
        val (a, b) = when (i) { 3 -> 0.08f to 0.18f; 2 -> 0.185f to 0.287f; else -> 0.293f to 0.395f }
        val rect = r(a, 0.87f, b, 0.945f)
        return frac(rect, Scalar(160.0, 90.0, 100.0), Scalar(180.0, 255.0, 255.0)) +
            frac(rect, Scalar(0.0, 90.0, 100.0), Scalar(6.0, 255.0, 255.0))
    }

    /** O slot i (1, 2 ou 3) está com o X vermelho: poder indisponível agora, não adianta tocar nele. */
    fun slotBlocked(i: Int): Boolean {
        val (a, b) = when (i) { 3 -> 0.08f to 0.18f; 2 -> 0.185f to 0.287f; else -> 0.293f to 0.395f }
        val sub = Mat(hsv, r(a, 0.87f, b, 0.945f))
        val x = isRedX(sub)
        sub.release()
        return x
    }

    /** Círculo do mini-evento "TOQUE RÁPIDO": centro em proporção da tela. */
    fun ball(): PointF? {
        val rect = r(0.40f, 0.15f, 0.95f, 0.90f)
        val sub = Mat(gray, rect)
        val blur = Mat()
        Imgproc.GaussianBlur(sub, blur, Size(9.0, 9.0), 2.0)
        val c = Mat()
        Imgproc.HoughCircles(blur, c, Imgproc.HOUGH_GRADIENT, 1.2, 80.0, 120.0, 40.0, 30, 70)
        var res: PointF? = null
        var bar: PointF? = null
        var barChecked = false
        for (i in 0 until c.cols()) {
            val v = c.get(0, i)
            val px = rect.x + v[0]
            val py = rect.y + v[1]
            // O círculo do minigame da BARRA tem tamanho parecido e fica nesta zona. Se for ele (tem a barra vertical em cima),
            // não é a bolinha: pula e olha o próximo círculo.
            val inBarZone = px >= 0.46f * w && px <= 0.69f * w && py >= 0.50f * h && py <= 0.78f * h
            if (inBarZone) {
                if (!barChecked) { bar = barCircle(); barChecked = true }
                val b = bar
                if (b != null && abs(b.x * w - px) < 0.05f * w && abs(b.y * h - py) < 0.05f * h) continue
            }
            res = PointF((px / w).toFloat(), (py / h).toFloat())
            break
        }
        sub.release(); blur.release(); c.release()
        if (res != null) return res

        // Em capturas compactas o anel pode ficar fino demais para o Hough. O centro branco continua nítido;
        // aceita-o apenas se houver a barra vertical característica logo acima.
        val source = Mat(gray, rect)
        val bright = Mat()
        Imgproc.threshold(source, bright, 235.0, 255.0, Imgproc.THRESH_BINARY)
        source.release()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            Imgproc.findContours(bright, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            val candidates = contours.asSequence()
                .filter { val area = Imgproc.contourArea(it); area in 4.0..100.0 }
                .sortedByDescending { Imgproc.contourArea(it) }
            for (contour in candidates) {
                val box = Imgproc.boundingRect(contour)
                val aspect = box.width.toFloat() / box.height.coerceAtLeast(1)
                if (aspect !in 0.35f..2.8f) continue
                val px = rect.x + box.x + box.width / 2f
                val py = rect.y + box.y + box.height / 2f
                if (hasBarAbove(px, py)) return PointF((px / w).toFloat(), (py / h).toFloat())
            }
        } finally {
            contours.forEach { it.release() }
            hierarchy.release(); bright.release()
        }
        return null
    }

    private fun hasBarAbove(px: Float, py: Float): Boolean {
        val barRect = r(((px - 0.03f * w) / w).toFloat(), ((py - 0.34f * h) / h).toFloat(),
            ((px + 0.04f * w) / w).toFloat(), ((py - 0.10f * h) / h).toFloat())
        val bs = Mat(hsv, barRect)
        val mask = Mat()
        Core.inRange(bs, Scalar(0.0, 0.0, 160.0), Scalar(180.0, 120.0, 255.0), mask)
        val col = Mat()
        Core.reduce(mask, col, 0, Core.REDUCE_AVG, CvType.CV_32F)
        val best = Core.minMaxLoc(col).maxVal / 255.0
        bs.release(); mask.release(); col.release()
        return best >= 0.35
    }

    /**
     * Minigame de ENCHER A BARRA: um círculo pequeno (raio ~16-34 px na imagem de 800) embaixo de uma barra vertical
     * de contorno claro, no centro-direita da tela (círculo em ~57% da largura, ~62% da altura, no print).
     * Não depende do texto, que some logo. Exige o círculo E uma linha vertical clara logo acima dele.
     * Calibrado em um único print: o bot salva `barra_ok_*` em debug/ para conferir.
     */
    fun barCircle(): PointF? {
        val rect = r(0.48f, 0.52f, 0.67f, 0.76f)
        val sub = Mat(gray, rect)
        val blur = Mat()
        Imgproc.GaussianBlur(sub, blur, Size(5.0, 5.0), 1.5)
        val c = Mat()
        // O círculo de mira passa de 34 px em capturas de 761–800 px de largura; o limite antigo
        // rejeitava justamente a captura de replay no aparelho, embora a barra vertical estivesse presente.
        Imgproc.HoughCircles(blur, c, Imgproc.HOUGH_GRADIENT, 1.2, 40.0, 100.0, 26.0, 16, 46)
        var res: PointF? = null
        for (i in 0 until c.cols()) {
            val v = c.get(0, i)
            val px = rect.x + v[0]
            val py = rect.y + v[1]
            val barRect = r(((px - 0.03f * w) / w).toFloat(), ((py - 0.34f * h) / h).toFloat(),
                ((px + 0.04f * w) / w).toFloat(), ((py - 0.10f * h) / h).toFloat())
            val bs = Mat(hsv, barRect)
            val m = Mat()
            Core.inRange(bs, Scalar(0.0, 0.0, 160.0), Scalar(180.0, 120.0, 255.0), m)
            val col = Mat()
            Core.reduce(m, col, 0, Core.REDUCE_AVG, CvType.CV_32F)
            val best = Core.minMaxLoc(col).maxVal / 255.0   // coluna mais clara: uma linha vertical cheia dá perto de 1
            bs.release(); m.release(); col.release()
            if (best >= 0.35) { res = PointF((px / w).toFloat(), (py / h).toFloat()); break }
        }
        sub.release(); blur.release(); c.release()
        return res
    }

    /** Resultado de seta: direção (dx,dy; dy=+1 é para baixo), centro e comprimento em proporção da tela. */
    class Arrow(val dx: Int, val dy: Int, val cx: Float, val cy: Float, val len: Float)

    fun release() { hsv.release(); gray.release() }
}

/**
 * O recorte HSV de um slot de poder mostra o X vermelho (poder indisponível agora)? O X é vermelho puro e vai de ponta a ponta
 * do slot (vermelho nos terços esquerdo E direito); o círculo rosa de poder carregado é só uma mancha no centro e é magenta.
 * Calibrado no print do jogo: X = 0,08 nos dois terços e 0 de magenta; slots normais = 0.
 */
private fun isRedX(sub: Mat): Boolean {
    val red = Mat(); val red2 = Mat(); val mag = Mat()
    Core.inRange(sub, Scalar(0.0, 150.0, 120.0), Scalar(5.0, 255.0, 255.0), red)
    Core.inRange(sub, Scalar(174.0, 150.0, 120.0), Scalar(180.0, 255.0, 255.0), red2)
    Core.bitwise_or(red, red2, red)
    Core.inRange(sub, Scalar(150.0, 90.0, 100.0), Scalar(172.0, 255.0, 255.0), mag)
    val t = maxOf(1, red.cols() / 3)
    val l = Mat(red, Rect(0, 0, t, red.rows()))
    val rr = Mat(red, Rect(red.cols() - t, 0, t, red.rows()))
    val left = Core.mean(l).`val`[0] / 255.0
    val right = Core.mean(rr).`val`[0] / 255.0
    val magenta = Core.mean(mag).`val`[0] / 255.0
    l.release(); rr.release(); red.release(); red2.release(); mag.release()
    return left > 0.03 && right > 0.03 && magenta < 0.02
}

object Heur {
    /**
     * Leitura rápida só da metade esquerda (lado do jogador) e da faixa inferior que contém os 3 slots de poder.
     * A área efetiva dos slots termina em x=0,40, dentro do limite x=0,50; o lado do oponente nunca entra na amostra.
     * Devolve 6 valores: [0..2] = [slot3, slot2, slot1] carregado? (rosa do número OU brilho acima do limite, e SEM o X vermelho);
     * [3..5] = [slot3, slot2, slot1] está com o X vermelho (indisponível)?
     */
    fun power(bmp: Bitmap, brightTh: Double, pinkTh: Double): BooleanArray {
        val x0 = (0.06f * bmp.width).toInt()
        val x1 = (0.40f * bmp.width).toInt()
        val y0 = (0.86f * bmp.height).toInt()
        val y1 = (0.96f * bmp.height).toInt()
        val crop = Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
        val rgba = Mat(); Utils.bitmapToMat(crop, rgba)
        val rgb = Mat(); Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        val hsv = Mat(); Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
        val out = BooleanArray(6)
        val slots = listOf(0.08f to 0.18f, 0.185f to 0.287f, 0.293f to 0.395f)   // slot 3, 2, 1
        for ((i, ab) in slots.withIndex()) {
            val sx = ((ab.first * bmp.width) - x0).toInt().coerceIn(0, hsv.cols() - 2)
            val ex = ((ab.second * bmp.width) - x0).toInt().coerceIn(sx + 1, hsv.cols())
            val sy = ((0.87f * bmp.height) - y0).toInt().coerceIn(0, hsv.rows() - 2)
            val ey = ((0.945f * bmp.height) - y0).toInt().coerceIn(sy + 1, hsv.rows())
            val sub = Mat(hsv, Rect(sx, sy, ex - sx, ey - sy))
            val a = Mat(); val b = Mat()
            Core.inRange(sub, Scalar(160.0, 90.0, 100.0), Scalar(180.0, 255.0, 255.0), a)
            Core.inRange(sub, Scalar(0.0, 90.0, 100.0), Scalar(6.0, 255.0, 255.0), b)
            val pink = Core.mean(a).`val`[0] / 255.0 + Core.mean(b).`val`[0] / 255.0
            // Brilho na mesma faixa do Snap.slotV (0,89–0,95), para o limite do painel valer aqui também.
            val by0 = ((0.89f * bmp.height) - y0).toInt().coerceIn(0, hsv.rows() - 2)
            val by1 = ((0.95f * bmp.height) - y0).toInt().coerceIn(by0 + 1, hsv.rows())
            val bsub = Mat(hsv, Rect(sx, by0, ex - sx, by1 - by0))
            val bright = Core.mean(bsub).`val`[2] / 255.0
            bsub.release()
            val blocked = isRedX(sub)
            out[i] = !blocked && (pink > pinkTh || bright > brightTh)
            out[3 + i] = blocked
            sub.release(); a.release(); b.release()
        }
        rgba.release(); rgb.release(); hsv.release(); crop.recycle()
        return out
    }
    /**
     * Detector rápido da seta do minigame PASSE O DEDO: recorta a região antes de converter (o quadro todo
     * 2400x1080 nem chega a virar HSV nem cinza) e já reduz para a mesma escala do Snap (800 de largura no quadro cheio), então
     * os limites de área e formato são os mesmos. Devolve a seta com direção, centro e comprimento em proporção da tela.
     */
    fun arrowFast(bmp: Bitmap, minArea: Double = 600.0, minAspect: Float = 1.5f): Snap.Arrow? {
        val fx0 = 0.35f; val fy0 = 0.15f; val fx1 = 0.85f; val fy1 = 0.92f
        val x0 = (fx0 * bmp.width).toInt().coerceIn(0, bmp.width - 2)
        val y0 = (fy0 * bmp.height).toInt().coerceIn(0, bmp.height - 2)
        val x1 = (fx1 * bmp.width).toInt().coerceIn(x0 + 1, bmp.width)
        val y1 = (fy1 * bmp.height).toInt().coerceIn(y0 + 1, bmp.height)
        val crop = Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
        val rgba = Mat()
        val rgb = Mat()
        val small = Mat()
        val hsv = Mat()
        val mask = Mat()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            try { Utils.bitmapToMat(crop, rgba) } finally { crop.recycle() }
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            val sw = 400   // = 0,5 de 800: mesma escala do Snap
            val sh = (rgb.rows() * sw / rgb.cols().toDouble()).toInt().coerceAtLeast(1)
            Imgproc.resize(rgb, small, Size(sw.toDouble(), sh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.cvtColor(small, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, Scalar(100.0, 30.0, 150.0), Scalar(135.0, 160.0, 255.0), mask)
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel)
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            val best = contours.maxByOrNull { Imgproc.contourArea(it) }
            if (best == null || Imgproc.contourArea(best) <= minArea) return null
            val bb = Imgproc.boundingRect(best)
            val ar = maxOf(bb.width, bb.height).toFloat() / minOf(bb.width, bb.height).coerceAtLeast(1)
            if (ar < minAspect) return null

            val mm = Mat(mask, bb)
            try {
                // Proporção da TELA: a região cobre x de 0,35 a 0,85 e y de 0,15 a 0,92.
                val cx = fx0 + ((bb.x + bb.width / 2f) / sw) * (fx1 - fx0)
                val cy = fy0 + ((bb.y + bb.height / 2f) / sh) * (fy1 - fy0)
                return if (bb.height >= bb.width) {
                    val n = maxOf(1, bb.height / 4)
                    val topRow = mm.rowRange(0, n)
                    val bottomRow = mm.rowRange(bb.height - n, bb.height)
                    try {
                        val top = Core.countNonZero(topRow)
                        val bot = Core.countNonZero(bottomRow)
                        Snap.Arrow(0, if (bot > top) 1 else -1, cx, cy, (bb.height.toFloat() / sh) * (fy1 - fy0))
                    } finally { topRow.release(); bottomRow.release() }
                } else {
                    val n = maxOf(1, bb.width / 4)
                    val leftCols = mm.colRange(0, n)
                    val rightCols = mm.colRange(bb.width - n, bb.width)
                    try {
                        val left = Core.countNonZero(leftCols)
                        val right = Core.countNonZero(rightCols)
                        Snap.Arrow(if (right > left) 1 else -1, 0, cx, cy, (bb.width.toFloat() / sw) * (fx1 - fx0))
                    } finally { leftCols.release(); rightCols.release() }
                }
            } finally { mm.release() }
        } finally {
            contours.forEach { it.release() }
            hierarchy.release(); kernel.release(); mask.release(); hsv.release(); small.release(); rgb.release(); rgba.release()
        }
    }

    /**
     * Versão RÁPIDA e mais PRECISA de Snap.ball() para o minigame TOQUE RÁPIDO. Recorta a região antes de converter e usa a mesma escala do
     * Snap (800 de largura no quadro cheio), então os limites do Hough são os mesmos. Depois de achar o círculo, AFINA o centro: a bolinha
     * branca no meio do anel é a mira; o centro dela (medido no quadro em resolução cheia) substitui o do Hough se ficar perto dele.
     * Se o círculo cair na zona do minigame da BARRA, confere com Snap.barCircle() para não confundir os dois.
     * Devolve o centro em proporção da tela.
     */
    fun ballFast(bmp: Bitmap): PointF? {
        val fx0 = 0.40f; val fy0 = 0.15f; val fx1 = 0.95f; val fy1 = 0.90f
        val x0 = (fx0 * bmp.width).toInt().coerceIn(0, bmp.width - 2)
        val y0 = (fy0 * bmp.height).toInt().coerceIn(0, bmp.height - 2)
        val x1 = (fx1 * bmp.width).toInt().coerceIn(x0 + 1, bmp.width)
        val y1 = (fy1 * bmp.height).toInt().coerceIn(y0 + 1, bmp.height)
        val crop = Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
        val rgba = Mat(); Utils.bitmapToMat(crop, rgba); crop.recycle()
        val gray = Mat(); Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY); rgba.release()
        val sw = (0.55f * 800f).toInt()
        val scale = gray.cols() / sw.toFloat()   // pixels reais por pixel reduzido
        val sh = (gray.rows() / scale).toInt().coerceAtLeast(1)
        val small = Mat(); Imgproc.resize(gray, small, Size(sw.toDouble(), sh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        val blur = Mat(); Imgproc.GaussianBlur(small, blur, Size(9.0, 9.0), 2.0)
        val c = Mat()
        Imgproc.HoughCircles(blur, c, Imgproc.HOUGH_GRADIENT, 1.2, 80.0, 120.0, 40.0, 30, 70)
        var out: PointF? = null
        var barChecked = false
        var bar: PointF? = null
        for (i in 0 until c.cols()) {
            val v = c.get(0, i)
            val fxp = fx0 + (v[0].toFloat() / sw) * (fx1 - fx0)
            val fyp = fy0 + (v[1].toFloat() / sh) * (fy1 - fy0)
            if (fxp in 0.46f..0.69f && fyp in 0.50f..0.78f) {
                if (!barChecked) { val s = snap(bmp); bar = try { s.barCircle() } finally { s.release() }; barChecked = true }
                val b = bar
                if (b != null && abs(b.x - fxp) < 0.05f && abs(b.y - fyp) < 0.05f) continue
            }
            // Afina o centro pela bolinha branca do meio do anel (resolução cheia). Só vale se ficar perto do centro do Hough.
            val cxF = v[0] * scale
            val cyF = v[1] * scale
            val rF = v[2] * scale
            var rx = cxF
            var ry = cyF
            val half = (rF * 0.45).toInt().coerceAtLeast(6)
            val rx0 = (cxF - half).toInt().coerceIn(0, gray.cols() - 2)
            val ry0 = (cyF - half).toInt().coerceIn(0, gray.rows() - 2)
            val rw = (2 * half).coerceAtMost(gray.cols() - rx0)
            val rh = (2 * half).coerceAtMost(gray.rows() - ry0)
            if (rw > 4 && rh > 4) {
                val roi = Mat(gray, Rect(rx0, ry0, rw, rh))
                val bin = Mat(); Imgproc.threshold(roi, bin, 235.0, 255.0, Imgproc.THRESH_BINARY)
                val area = Core.countNonZero(bin)
                if (area in 6..(rw * rh * 6 / 10)) {
                    val mo = Imgproc.moments(bin, true)
                    if (mo.m00 > 0) {
                        val mx = rx0 + mo.m10 / mo.m00
                        val my = ry0 + mo.m01 / mo.m00
                        if (abs(mx - cxF) < rF * 0.35 && abs(my - cyF) < rF * 0.35) { rx = mx; ry = my }
                    }
                }
                roi.release(); bin.release()
            }
            out = PointF((x0 + rx.toFloat()) / bmp.width, (y0 + ry.toFloat()) / bmp.height)
            break
        }
        gray.release(); small.release(); blur.release(); c.release()
        return out
    }

    /** Pingue-pongue: coluna vertical da agulha e centro do alvo, calibrados pela captura de referência. */
    const val PING_X0 = 0.535f
    const val PING_X1 = 0.595f
    const val PING_Y0 = 0.08f
    const val PING_Y1 = 0.88f
    const val PING_CENTER_X = 0.580f
    // Centro da mira branca medido na captura de pingue-pongue (x≈419, y≈169 em 741×334).
    const val PING_CENTER_Y = 0.505f

    /** Leitor reutilizável: evita criar/copiar vários Mat do OpenCV a cada quadro do minigame. */
    class PingProfileReader(firstFrame: Bitmap, private val bins: Int) {
        private val x0 = (PING_X0 * firstFrame.width).toInt().coerceIn(0, firstFrame.width - 2)
        private val y0 = (PING_Y0 * firstFrame.height).toInt().coerceIn(0, firstFrame.height - 2)
        private val width = ((PING_X1 * firstFrame.width).toInt().coerceIn(x0 + 1, firstFrame.width) - x0)
        private val height = ((PING_Y1 * firstFrame.height).toInt().coerceIn(y0 + 1, firstFrame.height) - y0)
        private val pixels = IntArray(width * height)
        private val bright = IntArray(bins)
        private val totals = IntArray(bins)
        private val profile = FloatArray(bins)

        fun read(frame: Bitmap): FloatArray {
            java.util.Arrays.fill(bright, 0)
            java.util.Arrays.fill(totals, 0)
            frame.getPixels(pixels, 0, width, x0, y0, width, height)
            for (row in 0 until height) {
                val bin = (row * bins / height).coerceAtMost(bins - 1)
                val start = row * width
                var count = 0
                for (col in 0 until width) {
                    val color = pixels[start + col]
                    val luminance = (((color shr 16 and 0xff) * 77) + ((color shr 8 and 0xff) * 150) + ((color and 0xff) * 29)) shr 8
                    if (luminance > 95) count++
                }
                bright[bin] += count
                totals[bin] += width
            }
            for (i in 0 until bins) profile[i] = if (totals[i] == 0) 0f else bright[i].toFloat() / totals[i]
            return profile
        }
    }

    /**
     * Perfil do PING PONG: para cada uma de `bins` linhas (cima para baixo, cobrindo PING_Y0..PING_Y1),
     * a fração de pixels brilhantes na coluna da agulha. Recorta antes de converter para processar quadros rapidamente.
     */
    fun pingProfileVertical(bmp: Bitmap, bins: Int): FloatArray {
        val x0 = (PING_X0 * bmp.width).toInt().coerceIn(0, bmp.width - 2)
        val y0 = (PING_Y0 * bmp.height).toInt().coerceIn(0, bmp.height - 2)
        val x1 = (PING_X1 * bmp.width).toInt().coerceIn(x0 + 1, bmp.width)
        val y1 = (PING_Y1 * bmp.height).toInt().coerceIn(y0 + 1, bmp.height)
        val crop = Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
        val rgba = Mat(); Utils.bitmapToMat(crop, rgba); crop.recycle()
        val gray = Mat(); Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        // A agulha da referência é azul/ciano; em escala de cinza fica abaixo do branco da interface.
        val m = Mat(); Imgproc.threshold(gray, m, 95.0, 1.0, Imgproc.THRESH_BINARY)
        val rows = Mat(); Core.reduce(m, rows, 1, Core.REDUCE_AVG, CvType.CV_32F)
        val small = Mat(); Imgproc.resize(rows, small, Size(1.0, bins.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        val out = FloatArray(bins)
        small.get(0, 0, out)
        rgba.release(); gray.release(); m.release(); rows.release(); small.release()
        return out
    }

    fun snap(bmp: Bitmap): Snap {
        val rgba = Mat()
        Utils.bitmapToMat(bmp, rgba)
        val rgb = Mat()
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        val ws = 800
        val hs = (bmp.height * ws / bmp.width.toDouble()).toInt()
        val small = Mat()
        Imgproc.resize(rgb, small, Size(ws.toDouble(), hs.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        val hsv = Mat(); Imgproc.cvtColor(small, hsv, Imgproc.COLOR_RGB2HSV)
        val gray = Mat(); Imgproc.cvtColor(small, gray, Imgproc.COLOR_RGB2GRAY)
        rgba.release(); rgb.release(); small.release()
        return Snap(ws, hs, hsv, gray)
    }
}
