package com.matheus.bot

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class CombatDecisionTest {
    private val settings = PowerSettings(usePower1 = true, usePower2 = true, usePower3 = true, power1AfterSec = 10)

    @Test fun power2WinsWhileAvailable() {
        val reading = PowerObservation(ready3 = true, ready2 = true, ready1 = true,
            blocked3 = false, blocked2 = false, blocked1 = false)
        assertEquals(listOf(PowerSlot.SECOND, PowerSlot.FIRST),
            CombatDecision.powerCandidates(reading, settings, now = 20_000, lastPowerAt = 0))
    }

    @Test fun xOnPower2UsesPower1ImmediatelyAndNeverPower3() {
        val reading = PowerObservation(ready3 = true, ready2 = false, ready1 = true,
            blocked3 = false, blocked2 = true, blocked1 = false)
        assertEquals(listOf(PowerSlot.FIRST),
            CombatDecision.powerCandidates(reading, settings, now = 1_000, lastPowerAt = 999))
    }

    @Test fun power1WaitsForTimerWhenPower2HasNoX() {
        val reading = PowerObservation(ready3 = false, ready2 = false, ready1 = true,
            blocked3 = false, blocked2 = false, blocked1 = false)
        assertTrue(CombatDecision.powerCandidates(reading, settings, now = 9_999, lastPowerAt = 0).isEmpty())
        assertEquals(listOf(PowerSlot.FIRST),
            CombatDecision.powerCandidates(reading, settings, now = 10_001, lastPowerAt = 0))
    }

    @Test fun powerAttemptGuardBlocksRepeatedFalseActivationsAndThenRecovers() {
        val guard = PowerAttemptGuard()
        assertTrue(guard.tryAllow(PowerSlot.SECOND, 1_000).allowed)
        assertTrue(guard.tryAllow(PowerSlot.SECOND, 1_200).allowed)
        assertTrue(guard.tryAllow(PowerSlot.SECOND, 1_400).allowed)
        val fourth = guard.tryAllow(PowerSlot.SECOND, 1_450)
        assertTrue(!fourth.allowed && fourth.blockedNow)
        assertTrue(!guard.tryAllow(PowerSlot.SECOND, 3_949).allowed)
        assertTrue(guard.tryAllow(PowerSlot.SECOND, 3_950).allowed)
    }

    @Test fun minigameClassifierUsesExpectedText() {
        assertEquals(MiniGameKind.PING_PONG, classify("TOQUE PARA ARREMESSAR"))
        assertEquals(MiniGameKind.SETA, classify("PASSE O DEDO"))
        assertEquals(MiniGameKind.TOQUE, classify("TOQUE RAPIDO"))
        assertEquals(null, classify("ENCHER BARRA", allowGenericBar = false))
        assertEquals(MiniGameKind.BARRA, classify("ENCHER BARRA", allowGenericBar = true))
    }

    @Test fun lutarArmsRouletteRecognition() {
        assertTrue(RouletteDecision.isTrigger("LUTAR"))
    }

    @Test fun repetirArmsRouletteRecognition() {
        assertTrue(RouletteDecision.isTrigger("REPETIR"))
    }

    @Test fun partidaAtTopRecognizesRoulette() {
        val screen = Screen(listOf(Word("PARTIDA!", 0.5f, 0.05f, 0.1f, 0.04f)))
        assertTrue(RouletteDecision.isRecognized(screen))
        assertTrue(RouletteDecision.hasPartialCue(screen))
        val unrelatedLowerText = Screen(listOf(Word("PARTIDA!", 0.5f, 0.5f, 0.1f, 0.04f)))
        assertFalse(RouletteDecision.isRecognized(unrelatedLowerText))
    }

    @Test fun recordedFrameCanBeReplayedWithoutActions() {
        val file = File.createTempFile("combat-frame", ".json")
        try {
            file.writeText(
                """{"t":12345,"estado":"COMBATE","mini":"","evento":"PASSE O DEDO","janela_especial":true,"usar_poder1":true,"usar_poder2":true,"poder1_apos_s":10,"ultimo_poder2_ms":10000,"carregado_s3_s2_s1":[false,false,true],"x_s3_s2_s1":[false,true,false]}"""
            )
            val frame = CombatFrameReplay.read(file)
            assertNotNull(frame)
            val decision = CombatFrameReplay.decide(frame!!)
            assertEquals(MiniGameKind.SETA, decision.minigame)
            assertEquals(listOf(PowerSlot.FIRST), decision.powerCandidates)
        } finally {
            file.delete()
        }
    }

    @Test fun replaysCapturedDatasetWhenPathIsProvided() {
        val path = System.getenv("BOT_REPLAY_DATASET")?.takeIf(String::isNotBlank) ?: run {
            assumeTrue("Set BOT_REPLAY_DATASET to a captured dataset folder to run replay", false)
            return
        }
        val frames = CombatFrameReplay.load(File(path))
        assertTrue("No paired .jpg/.json combat captures found in $path", frames.isNotEmpty())
        frames.forEach { frame ->
            val first = CombatFrameReplay.decide(frame)
            val second = CombatFrameReplay.decide(frame)
            assertEquals("Decision changed for ${frame.file.name}", first, second)
        }
        val classified = frames.count { CombatFrameReplay.decide(it).minigame != null }
        println("Replayed ${frames.size} captured frames; minigame text classified in $classified frames")
    }

    private fun classify(text: String, allowGenericBar: Boolean = true) =
        CombatDecision.minigame(
            Screen(text.split(' ').map { Word(it, 0.7f, 0.2f, 0.1f, 0.05f) }),
            allowGenericBar,
        )
}
