package com.matheus.bot

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import kotlin.math.abs

/** Reproduz capturas reais do jogo; os tempos registrados são de análise por quadro, não do ADB/toque. */
@RunWith(AndroidJUnit4::class)
class VisualReplayTest {
    private val assets get() = InstrumentationRegistry.getInstrumentation().context.assets

    private fun frame(name: String): Bitmap = assets.open("replay/$name").use {
        requireNotNull(BitmapFactory.decodeStream(it)) { "Não foi possível abrir replay/$name" }
    }

    @Test fun minigamePromptOcrReplayClassifiesEveryVisibleInstruction() {
        val prompts = listOf(
            "minigame-pingpong.jpg" to MiniGameKind.PING_PONG,
            "minigame-swipe.jpg" to MiniGameKind.SETA,
            "minigame-circle.jpg" to MiniGameKind.TOQUE,
        )
        val vision = TextVision()
        for ((file, expected) in prompts) {
            frame(file).useBitmap { bitmap ->
                val event = runBlocking {
                    vision.read(bitmap, 0.42f, 0.12f, 0.98f, 0.36f, maxWidth = 960)
                }
                val recognized = CombatDecision.minigame(event, allowGenericBar = true)
                val text = event.words.joinToString(" ") { it.text }
                assertEquals("$file: OCR='$text'", expected, recognized)
            }
        }
        // A barra compartilha a instrução TOQUE RÁPIDO com a bolinha. O tipo só se define pela forma.
        assertEquals(MiniGameKind.TOQUE,
            CombatDecision.minigame(Screen(listOf(Word("TOQUE", .7f, .2f, .1f, .05f), Word("RAPIDO", .8f, .2f, .1f, .05f))), true))
        assertEquals(MiniGameKind.BARRA,
            CombatDecision.minigame(Screen(listOf(Word("ENCHER", .7f, .2f, .1f, .05f), Word("BARRA", .8f, .2f, .1f, .05f))), true))
    }

    @Test fun miniGamesDetectAndMeasureFrameCost() {
        val results = ArrayList<String>()

        frame("minigame-circle.jpg").useBitmap { bitmap ->
            val times = LongArray(12)
            var detected: android.graphics.PointF? = null
            repeat(12) { i ->
                val start = System.nanoTime()
                detected = Heur.ballFast(bitmap)
                times[i] = System.nanoTime() - start
            }
            assertTrue("TOQUE RÁPIDO não localizou o círculo", detected != null)
            results += "círculo=${medianMs(times)}ms"
        }

        frame("minigame-pingpong.jpg").useBitmap { bitmap ->
            val times = LongArray(32)
            val reader = Heur.PingProfileReader(bitmap, 120)
            var profile = FloatArray(0)
            repeat(32) { i ->
                val start = System.nanoTime()
                profile = reader.read(bitmap)
                times[i] = System.nanoTime() - start
            }
            assertTrue("Perfil do pingue-pongue vazio", profile.any { it > 0f })

            // Simulação de acerto: localiza o grupo de pixels mais brancos na faixa da mira da captura.
            // A imagem estática não mede o atraso real do toque; mede o erro espacial do ponto escolhido.
            val cue = brightestCue(bitmap)
            val errorX = abs(cue.first - Heur.PING_CENTER_X) * bitmap.width
            val errorY = abs(cue.second - Heur.PING_CENTER_Y) * bitmap.height
            val errorPx = kotlin.math.hypot(errorX.toDouble(), errorY.toDouble())
            assertTrue("Ponto de toque afastado da mira branca: erro=${errorPx}px", errorPx <= bitmap.height * 0.03f)
            results += "ping=${medianMs(times)}ms, erro do alvo=${"%.1f".format(errorPx)}px em 741×334"
        }

        frame("minigame-swipe.jpg").useBitmap { bitmap ->
            val times = LongArray(12)
            var arrow: Snap.Arrow? = null
            repeat(12) { i ->
                val start = System.nanoTime()
                arrow = Heur.arrowFast(bitmap)
                times[i] = System.nanoTime() - start
            }
            assertTrue("PASSE O DEDO não encontrou a seta", arrow != null)
            results += "seta=${medianMs(times)}ms"
        }

        frame("minigame-bar.jpg").useBitmap { bitmap ->
            val times = LongArray(12)
            var circle: android.graphics.PointF? = null
            repeat(12) { i ->
                val start = System.nanoTime()
                val snap = Heur.snap(bitmap)
                try { circle = snap.barCircle() } finally { snap.release() }
                times[i] = System.nanoTime() - start
            }
            assertTrue("Minigame da barra não encontrou o círculo", circle != null)
            results += "barra=${medianMs(times)}ms"
        }
        Log.i("VisualReplayTest", "Mediana de 12/32 quadros: ${results.joinToString("; ")}")
    }

    @Test fun bothTeamsEquipmentRecognitionReplay() {
        EquipmentArt.init(InstrumentationRegistry.getInstrumentation().targetContext)
        assertTrue("Templates de equipamento não carregaram", EquipmentArt.has("RIFLE"))
        val checked = ArrayList<String>()

        // Time 1: Flash, Apocalipse e Nevasca.
        checkSlots("gear-flash.jpg", listOf("RIFLE" to .328f, "REVESTIDO" to .658f), checked)
        checkSlots("gear-apocalipse.jpg", listOf("BASTOES" to .328f, "MANHA" to .494f, "KAMA" to .658f), checked)
        checkSlots("gear-nevasca.jpg", listOf("PLACA" to .328f, "MACA" to .494f, "DIVINO" to .658f), checked)

        // Time 2: Batman, Cavaleiro Arkham e Caçador de Marte.
        checkSlots("gear-batman.jpg", listOf("PLACA" to .328f, "MACA" to .494f, "FACAS" to .658f), checked)
        checkSlots("gear-arkham2.jpg", listOf("RIFLE" to .328f, "KAMA" to .494f, "MANHA" to .658f), checked)
        checkSlots("gear-caçador.jpg", listOf("BASTOES" to .328f, "CACADOR" to .658f), checked)

        // A captura mostra a V2 no carrossel e a V1 equipada; confirma nome+versão via OCR, sem aceitar a V1 por arte.
        val armorFrame = frame("gear-arkham.jpg")
        try {
            val screen = runBlocking { TextVision().read(armorFrame, 0.0f, 0.59f, 1.0f, 0.90f, maxWidth = 1280) }
            val text = screen.words.joinToString(" ") { it.text }
            val normalized = TextVision.norm(text)
            // ML Kit costuma juntar o primeiro rótulo com a palavra seguinte nesta fonte estreita
            // (ex.: ARMADURGRITORAL); aceita o prefixo preservado, mas exige marca e versão V2.
            assertTrue("OCR não identificou Armadura LexCorp V2 no carrossel: '$text'", normalized.contains("ARMADUR") && normalized.contains("LEXCORP") && normalized.contains("V2"))
            checked += "ARMADURA V2(OCR)"
        } finally { armorFrame.recycle() }
        Log.i("VisualReplayTest", "Equipamentos dos dois times reconhecidos: ${checked.joinToString()}")
    }

    private fun checkSlots(file: String, expected: List<Pair<String, Float>>, checked: MutableList<String>) {
        frame(file).useBitmap { bitmap ->
            for ((key, x) in expected) {
                assertTrue("$file: não reconheceu $key no slot x=$x", EquipmentArt.matches(bitmap, key, x))
                checked += "$key/$file"
            }
        }
    }

    private fun brightestCue(bitmap: Bitmap): Pair<Float, Float> {
        val x0 = (bitmap.width * 0.535f).toInt()
        val x1 = (bitmap.width * 0.595f).toInt()
        val y0 = (bitmap.height * 0.46f).toInt()
        val y1 = (bitmap.height * 0.55f).toInt()
        var sx = 0.0; var sy = 0.0; var count = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val c = bitmap.getPixel(x, y)
            if ((c ushr 16 and 255) > 210 && (c ushr 8 and 255) > 210 && (c and 255) > 210) {
                sx += x; sy += y; count++
            }
        }
        assertTrue("Não achou pixels brancos na mira", count > 0)
        return (sx / count / bitmap.width).toFloat() to (sy / count / bitmap.height).toFloat()
    }

    private fun medianMs(ns: LongArray): String {
        val ordered = ns.sorted()
        val median = (ordered[ordered.size / 2 - if (ordered.size % 2 == 0) 1 else 0] + ordered[ordered.size / 2]) / 2.0
        return "%.2f".format(median / 1_000_000.0)
    }

    private inline fun Bitmap.useBitmap(block: (Bitmap) -> Unit) {
        try { block(this) } finally { recycle() }
    }

    companion object {
        @JvmStatic @BeforeClass fun initOpenCv() {
            assertTrue("OpenCV não inicializou", OpenCVLoader.initLocal())
        }
    }
}
