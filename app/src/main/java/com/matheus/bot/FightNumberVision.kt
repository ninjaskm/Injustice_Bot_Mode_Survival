package com.matheus.bot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.util.ArrayDeque
import kotlin.math.roundToInt

/** Leitura visual do algarismo no título da Sobrevivência; não depende do texto do título. */
internal object FightNumberVision {
    // Grade de comparação ampliada em 30% para preservar mais detalhe dos algarismos do cabeçalho.
    private const val CANON_W = 42
    private const val CANON_H = 52
    // O limiar antigo (0.30 / margem 0.01) aceitava classificações fracas, inclusive 4/5 como 9.
    // É melhor deixar o fluxo normal seguir após o timeout do que atualizar a luta com um palpite.
    private const val MIN_SCORE = 0.42
    private const val MIN_MARGIN = 0.08
    private val templates = HashMap<Int, BooleanArray>()
    @Volatile private var ready = false

    fun init(context: Context) {
        if (ready) return
        runCatching {
            for (digit in 0..9) {
                val bitmap = context.assets.open("fight_digits/$digit.png").use(BitmapFactory::decodeStream)
                    ?: error("Template do dígito $digit indisponível")
                try {
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    val mask = BooleanArray(pixels.size) { Color.red(pixels[it]) > 150 }
                    templates[digit] = normalize(mask, bitmap.width, bitmap.height)
                } finally {
                    bitmap.recycle()
                }
            }
            ready = templates.size == 10
        }.onFailure {
            templates.clear()
            android.util.Log.w("FightNumberVision", "Templates visuais indisponíveis; será usada a leitura do recorte", it)
        }
    }

    /** Captura só o retângulo do título onde aparece o número da luta. */
    fun captureTitleRegion(frame: Bitmap): Bitmap? {
        if (frame.width < 4 || frame.height < 2) return null
        val x0 = (frame.width * 0.30f).roundToInt().coerceIn(0, frame.width - 1)
        val x1 = (frame.width * 0.58f).roundToInt().coerceIn(x0 + 1, frame.width)
        val y1 = (frame.height * 0.075f).roundToInt().coerceIn(1, frame.height)
        return Bitmap.createBitmap(frame, x0, 0, x1 - x0, y1)
    }

    fun read(frame: Bitmap): Int? {
        val region = captureTitleRegion(frame) ?: return null
        return try { readTitleRegion(region) } finally { region.recycle() }
    }

    /** Classifica a imagem recortada; a mesma captura pode ser guardada/processada em background. */
    fun readTitleRegion(region: Bitmap): Int? {
        if (!ready) return null
        val width = region.width
        val height = region.height
        val pixels = IntArray(width * height)
        region.getPixels(pixels, 0, width, 0, 0, width, height)
        val mask = BooleanArray(pixels.size) { index ->
            val color = pixels[index]
            Color.red(color) > 165 && Color.green(color) > 165 && Color.blue(color) > 165
        }
        val components = components(mask, width, height)
            .filter { it.height >= height * 0.32f && it.width >= 2 && it.width <= width * 0.40f }
            .sortedBy { it.left }
        if (components.isEmpty()) return null

        // O algarismo fica no fim do título. A separação entre SOBREVIVENTE e o número é maior que o espaço entre letras.
        val group = ArrayList<Component>()
        group += components.last()
        var i = components.lastIndex - 1
        // A região capturada tem 28% da largura original; mantém a mesma separação proporcional do título.
        val wordGap = (width * 0.032f).roundToInt().coerceAtLeast(5)
        while (i >= 0 && group.first().left - components[i].right <= wordGap) {
            group.add(0, components[i])
            i--
        }
        val left = group.minOf { it.left }
        val right = group.maxOf { it.right }
        val top = group.minOf { it.top }
        val bottom = group.maxOf { it.bottom }
        if (right <= left || bottom <= top) return null
        val digits = group.map { component ->
            val glyphW = component.width
            val glyphH = component.height
            val glyph = BooleanArray(glyphW * glyphH)
            for (y in component.top until component.bottom) for (x in component.left until component.right) {
                glyph[(y - component.top) * glyphW + x - component.left] = mask[y * width + x]
            }
            val candidate = normalize(glyph, glyphW, glyphH)
            val scores = templates.mapValues { (_, template) -> dice(candidate, template) }
            val best = scores.maxByOrNull { it.value } ?: return null
            val second = scores.values.sortedDescending().getOrNull(1) ?: 0f
            if (best.value < MIN_SCORE || best.value - second < MIN_MARGIN) {
                android.util.Log.d(
                    "FightNumberVision",
                    "Dígito ambíguo: ${best.key} score=${"%.2f".format(best.value)}, " +
                        "margem=${"%.2f".format(best.value - second)}"
                )
                return null
            }
            android.util.Log.d("FightNumberVision", "Dígito visual ${best.key}, score=${"%.2f".format(best.value)}, margem=${"%.2f".format(best.value - second)}")
            best.key
        }
        if (digits.isEmpty() || digits.size > 2) return null
        val round = digits.fold(0) { value, digit -> value * 10 + digit }
        return round.takeIf { it in 1..13 }
    }

    private data class Component(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    private fun components(mask: BooleanArray, width: Int, height: Int): List<Component> {
        val visited = BooleanArray(mask.size)
        val queue = ArrayDeque<Int>()
        val out = ArrayList<Component>()
        for (index in mask.indices) {
            if (!mask[index] || visited[index]) continue
            visited[index] = true
            queue.addLast(index)
            var minX = width; var minY = height; var maxX = -1; var maxY = -1
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                val x = current % width
                val y = current / width
                minX = minOf(minX, x); minY = minOf(minY, y)
                maxX = maxOf(maxX, x); maxY = maxOf(maxY, y)
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until width || ny !in 0 until height) continue
                    val neighbor = ny * width + nx
                    if (mask[neighbor] && !visited[neighbor]) {
                        visited[neighbor] = true
                        queue.addLast(neighbor)
                    }
                }
            }
            out += Component(minX, minY, maxX + 1, maxY + 1)
        }
        return out
    }

    /** Normaliza o traço sem deformar o aspecto e deixa margem para diferenças de escala. */
    private fun normalize(input: BooleanArray, width: Int, height: Int): BooleanArray {
        var left = width; var top = height; var right = -1; var bottom = -1
        for (y in 0 until height) for (x in 0 until width) {
            if (input[y * width + x]) {
                left = minOf(left, x); top = minOf(top, y)
                right = maxOf(right, x); bottom = maxOf(bottom, y)
            }
        }
        if (right < left || bottom < top) return BooleanArray(CANON_W * CANON_H)
        val sourceW = right - left + 1; val sourceH = bottom - top + 1
        val scale = minOf((CANON_W - 6f) / sourceW, (CANON_H - 6f) / sourceH)
        val outW = (sourceW * scale).roundToInt().coerceAtLeast(1)
        val outH = (sourceH * scale).roundToInt().coerceAtLeast(1)
        val offsetX = (CANON_W - outW) / 2
        val offsetY = (CANON_H - outH) / 2
        val out = BooleanArray(CANON_W * CANON_H)
        for (y in 0 until outH) for (x in 0 until outW) {
            val sx = left + (x / scale).toInt().coerceIn(0, sourceW - 1)
            val sy = top + (y / scale).toInt().coerceIn(0, sourceH - 1)
            out[(offsetY + y) * CANON_W + offsetX + x] = input[sy * width + sx]
        }
        return out
    }

    private fun dice(a: BooleanArray, b: BooleanArray): Float {
        var intersection = 0
        var total = 0
        for (i in a.indices) {
            if (a[i]) total++
            if (b[i]) total++
            if (a[i] && b[i]) intersection++
        }
        return if (total == 0) 0f else 2f * intersection / total
    }
}
