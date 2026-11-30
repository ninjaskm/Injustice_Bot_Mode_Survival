package com.matheus.bot

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.text.Normalizer
import kotlin.coroutines.resume

/** OCR do Google ML Kit (offline, modelo embutido). Reconhece os botões pelo texto. */
class TextVision {
    private val rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    companion object {
        /** MAIÚSCULA, sem acento e sem símbolos: "Avançar!" -> "AVANCAR". */
        private val englishLabels = listOf(
            "CREATE YOUR TEAM" to "CRIE SUA EQUIPE",
            "ONLINE BATTLE" to "BATALHA",
            "CURRENT LEVEL" to "NIVEL ATUAL",
            "SUPPORT UPGRADES" to "MELHORIAS DE SUPORTE",
            "STOP AND CLAIM" to "PARAR E RECEBER",
            "ALL REWARDS" to "TODAS AS RECOMPENSAS",
            "LEAVE MODE" to "SAIR DO MODO",
            "SURVIVOR" to "SOBREVIVENTE",
            "COLLECTION" to "COLECAO",
            "EQUIPMENT" to "EQUIPAMENTO",
            "EQUIP" to "EQUIPAR",
            "FIGHT" to "LUTAR",
            "REPLAY" to "REPETIR",
            "REPEAT" to "REPETIR",
            "CONTINUE" to "CONTINUAR",
            "ADVANCE" to "AVANCAR",
            "NEXT" to "AVANCAR",
            "CLOSE" to "FECHAR",
            "ACCEPT" to "ACEITAR",
            "COLLECT" to "COLETAR",
            "REDEEM" to "RESGATAR",
            "CLAIM" to "RECEBER",
            "RECEIVE" to "RECEBER",
            "TEAM" to "EQUIPE",
            "PLAY" to "JOGAR",
            "STORE" to "LOJA",
            "BATTLE" to "BATALHA",
            "VICTORY" to "VITORIA",
            "EQUIPPED" to "EQUIPADO",
            "CANCEL" to "CANCELAR",
            "BACK" to "VOLTAR",
            "SWAP" to "SUBSTITUIR",
            "REPLACE" to "SUBSTITUIR",
            "CONFIRM" to "CONFIRMAR",
        )

        private fun canonicalizeLabels(s: String): String {
            var out = s
            for ((english, portuguese) in englishLabels) {
                out = out.replace(Regex("(?<![A-Z0-9])${Regex.escape(english)}(?![A-Z0-9])"), portuguese)
            }
            return out
        }

        fun norm(s: String): String = canonicalizeLabels(
            Normalizer.normalize(s, Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
                .uppercase()
                .replace(Regex("[^A-Z0-9 ]"), "")
                .trim()
        )
    }

    /** Lê o quadro inteiro (ou só um recorte em proporção) e devolve palavras e linhas normalizadas. */
    suspend fun read(
        bmp: Bitmap,
        l: Float = 0f,
        t: Float = 0f,
        r: Float = 1f,
        b: Float = 1f,
        maxWidth: Int = 1280,
        scaleUp: Float = 1f,
    ): Screen {
        val x = (l * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val y = (t * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        val w = ((r - l) * bmp.width).toInt().coerceIn(1, bmp.width - x)
        val h = ((b - t) * bmp.height).toInt().coerceIn(1, bmp.height - y)
        val cropped = if (x == 0 && y == 0 && w == bmp.width && h == bmp.height) bmp
        else Bitmap.createBitmap(bmp, x, y, w, h)
        // OCR em 2400 px de largura é lento; os botões são grandes, então 1280 px bastam. As posições voltam em proporção.
        val maxW = maxWidth.coerceAtLeast(1)
        val scale = minOf(scaleUp.coerceAtLeast(1f), maxW.toFloat() / cropped.width)
        val inv = 1f / scale
        val src = if (kotlin.math.abs(scale - 1f) > 0.001f)
            Bitmap.createScaledBitmap(
                cropped,
                (cropped.width * scale).toInt().coerceAtLeast(1),
                (cropped.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        else cropped
        fun recycleTemporaryBitmaps() {
            if (src !== cropped && !src.isRecycled) src.recycle()
            if (cropped !== bmp && !cropped.isRecycled) cropped.recycle()
        }
        val tOcr = System.nanoTime()
        val res = suspendCancellableCoroutine<com.google.mlkit.vision.text.Text?> { c ->
            val task = runCatching { rec.process(InputImage.fromBitmap(src, 0)) }.getOrNull()
            if (task == null) {
                recycleTemporaryBitmaps()
                if (c.isActive) c.resume(null)
            } else {
                // O bitmap só pode ser reciclado quando o ML Kit terminar. O listener também limpa
                // a imagem se a coroutine do OCR for cancelada antes da resposta.
                task.addOnCompleteListener { completed ->
                    recycleTemporaryBitmaps()
                    if (c.isActive) c.resume(completed.takeIf { it.isSuccessful }?.result)
                }
            }
        }
        Perf.addUs("ocr ${src.width}x${src.height}", (System.nanoTime() - tOcr) / 1000)
        val out = ArrayList<Word>()
        res?.textBlocks?.forEach { blk ->
            blk.lines.forEach { line ->
                val bb = line.boundingBox ?: return@forEach
                val txt = norm(line.text)
                if (txt.isNotEmpty()) out += Word(
                    txt,
                    (x + bb.exactCenterX() * inv) / bmp.width, (y + bb.exactCenterY() * inv) / bmp.height,
                    bb.width() * inv / bmp.width, bb.height() * inv / bmp.height,
                )
                line.elements.forEach { el ->
                    val eb = el.boundingBox ?: return@forEach
                    val et = norm(el.text)
                    if (et.isNotEmpty() && et != txt) out += Word(
                        et,
                        (x + eb.exactCenterX() * inv) / bmp.width, (y + eb.exactCenterY() * inv) / bmp.height,
                        eb.width() * inv / bmp.width, eb.height() * inv / bmp.height,
                    )
                }
            }
        }
        return Screen(out)
    }
}
