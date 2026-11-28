package com.matheus.bot

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader

/** Reprocessa imagens já gravadas pelo modo Coletar quadros. Não conecta o executor de gestos. */
@RunWith(AndroidJUnit4::class)
class CombatFrameReplayInstrumentedTest {
    @Test fun reprocessImagesAndWriteActionFreeDecisionTrace() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.getExternalFilesDir(null), "debug")
        val dataset = File(root, "dataset")
        val frames = CombatFrameReplay.load(dataset)
        assumeTrue("Enable Coletar quadros and capture a fight first", frames.isNotEmpty())
        assertTrue("OpenCV failed to initialize for frame replay", OpenCVLoader.initLocal())

        val textVision = TextVision()
        val rows = ArrayList<String>(frames.size + 1)
        rows += "file,captured_at,stored_event,read_event,stored_minigame,read_minigame,stored_powers,read_powers"
        var reread = 0
        frames.forEach { frame ->
            val imageFile = File(dataset, "${frame.file.nameWithoutExtension}.jpg")
            val bitmap = BitmapFactory.decodeFile(imageFile.absolutePath) ?: return@forEach
            try {
                val storedDecision = CombatFrameReplay.decide(frame)
                val readPower = PowerObservation.fromHeuristicArray(
                    Heur.power(bitmap, frame.powerPct / 100.0, 0.04)
                )
                val readEvent = textVision.read(bitmap, 0.50f, 0.15f, 0.95f, 0.33f, maxWidth = 640)
                val readMini = CombatDecision.minigame(readEvent, frame.allowGenericBar)
                val readCandidates = readPower?.let {
                    CombatDecision.powerCandidates(it, frame.powerSettings, frame.capturedAt, frame.lastPower2At)
                }.orEmpty()
                rows += listOf(
                    csv(frame.file.name),
                    frame.capturedAt.toString(),
                    csv(frame.eventText),
                    csv(readEvent.words.joinToString(" ") { it.text }),
                    storedDecision.minigame?.name.orEmpty(),
                    readMini?.name.orEmpty(),
                    storedDecision.powerCandidates.joinToString("+") { it.number.toString() },
                    readCandidates.joinToString("+") { it.number.toString() },
                ).joinToString(",")
                reread++
            } finally {
                bitmap.recycle()
            }
        }
        assertTrue("No image in the captured dataset could be decoded", reread > 0)
        val report = File(root, "replay.csv")
        report.parentFile?.mkdirs()
        report.writeText(rows.joinToString("\n"))
        println("Reprocessed $reread images without gestures; report: ${report.absolutePath}")
    }

    private fun csv(value: String): String = "\"${value.replace("\"", "\"\"")}\""
}
