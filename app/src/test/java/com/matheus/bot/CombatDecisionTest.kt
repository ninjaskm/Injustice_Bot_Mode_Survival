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

    @Test fun arrowMinigameSendsAtLeastTwentyTwoDirectionalSwipesInSmallBatches() {
        assertEquals(4, CombatDecision.nextArrowSwipeBatchSize(0))
        assertEquals(4, CombatDecision.nextArrowSwipeBatchSize(16))
        assertEquals(2, CombatDecision.nextArrowSwipeBatchSize(20))
        assertEquals(4, CombatDecision.nextArrowSwipeBatchSize(22))
    }

    @Test fun pingPongPredictionCompensatesOnlyForGestureLatency() {
        assertEquals(0.10f, CombatDecision.pingPongTapWait(0.10f), 0.0001f)
        assertEquals(0.0f, CombatDecision.pingPongTapWait(0.0f), 0.0001f)
        assertEquals(-0.05f, CombatDecision.pingPongTapWait(-0.05f), 0.0001f)
        assertEquals(0.41f, CombatDecision.pingPongTapWait(0.50f, 0.09f), 0.0001f)
    }

    @Test fun pingPongDirectionUsesTheLastTwelvePositionsAndSmoothsFrameNoise() {
        val times = (0L..11L).map { it * 25L }
        val wobble = listOf(0f, 0.002f, -0.001f, 0.001f, -0.002f, 0f, 0.001f, -0.001f, 0.002f, 0f, -0.001f, 0f)
        val down = times.indices.map { 0.30f + it * 0.01f + wobble[it] }
        val up = times.indices.map { 0.70f - it * 0.01f + wobble[it] }

        assertTrue(CombatDecision.pingPongVerticalVelocity(times, down)!! > 0f)
        assertTrue(CombatDecision.pingPongVerticalVelocity(times, up)!! < 0f)
        assertEquals(null, CombatDecision.pingPongVerticalVelocity(times.take(11), down.take(11)))
        assertNotNull(CombatDecision.pingPongVerticalVelocity((0L..11L).map { it * 63L }, down))
        assertEquals(null, CombatDecision.pingPongVerticalVelocity((0L..11L).map { it * 64L }, down))
    }

    @Test fun power2WinsWhileAvailable() {
        val reading = PowerObservation(ready3 = true, ready2 = true, ready1 = true,
            blocked3 = false, blocked2 = false, blocked1 = false)
        assertEquals(listOf(PowerSlot.SECOND, PowerSlot.FIRST),
            CombatDecision.powerCandidates(reading, settings, now = 20_000, lastPowerAt = 0))
    }

    @Test fun xOnPower2AllowsUltimateAndPower1Immediately() {
        val reading = PowerObservation(ready3 = true, ready2 = false, ready1 = true,
            blocked3 = false, blocked2 = true, blocked1 = false)
        assertEquals(listOf(PowerSlot.ULT, PowerSlot.FIRST),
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
        assertEquals(MiniGameKind.TOQUE, classify("T0QUE RAPNN"))
        assertEquals(null, classify("ENCHER BARRA", allowGenericBar = false))
        assertEquals(MiniGameKind.BARRA, classify("ENCHER BARRA", allowGenericBar = true))
    }

    @Test fun minigameOcrRunsOnlyAfterPowerOrDuringAnActiveMinigame() {
        assertFalse(CombatDecision.shouldScanMinigame(recentPower = false, minigameInProgress = false))
        assertTrue(CombatDecision.shouldScanMinigame(recentPower = true, minigameInProgress = false))
        assertTrue(CombatDecision.shouldScanMinigame(recentPower = false, minigameInProgress = true))
    }

    @Test fun allMinigamesCompleteTheUltimateToActionToComboDecisionCycle() {
        data class Case(val prompt: String, val kind: MiniGameKind, val route: MiniGameRoute)
        val cases = listOf(
            Case("TOQUE PARA ARREMESSAR", MiniGameKind.PING_PONG, MiniGameRoute.PING_PONG),
            Case("PASSE O DEDO RAPIDO", MiniGameKind.SETA, MiniGameRoute.ARROW_SWIPE),
            // A forma separa a bolinha da barra; ambos começam por TOQUE RÁPIDO.
            Case("TOQUE RAPIDO", MiniGameKind.TOQUE, MiniGameRoute.TOUCH_SHAPE),
            Case("ENCHER A BARRA", MiniGameKind.BARRA, MiniGameRoute.BAR_SHAPE),
        )
        assertTrue(CombatDecision.shouldArmMinigame(PowerSlot.ULT, gestureSent = true))
        assertFalse(CombatDecision.shouldArmMinigame(PowerSlot.ULT, gestureSent = false))
        assertFalse(CombatDecision.shouldArmMinigame(PowerSlot.SECOND, gestureSent = true))
        assertFalse(CombatDecision.shouldArmMinigame(PowerSlot.FIRST, gestureSent = true))

        for (case in cases) {
            val event = Screen(case.prompt.split(' ').map { Word(it, 0.7f, 0.2f, 0.1f, 0.05f) })
            val detected = CombatDecision.minigame(event, allowGenericBar = true)
            assertEquals("Classificação para ${case.prompt}", case.kind, detected)
            assertEquals("Rota de execução para ${case.kind}", case.route, CombatDecision.minigameRoute(detected!!))
            assertTrue("A janela pós-ult deve ler ${case.kind}",
                CombatDecision.shouldScanMinigame(recentPower = true, minigameInProgress = false))
            assertTrue("O combo deve ceder a ${case.kind}",
                CombatDecision.shouldYieldComboForMinigame(true, eventRecognized = true, barConfirmed = false))
            assertTrue("A leitura encadeada deve continuar durante ${case.kind}",
                CombatDecision.shouldScanMinigame(recentPower = false, minigameInProgress = true))
            assertFalse("Após ${case.kind}, a leitura de minigame deve parar e o combo retomar",
                CombatDecision.shouldScanMinigame(recentPower = false, minigameInProgress = false))
        }
        assertFalse(CombatDecision.shouldYieldComboForMinigame(false, eventRecognized = true, barConfirmed = false))
        assertFalse(CombatDecision.shouldYieldComboForMinigame(true, eventRecognized = false, barConfirmed = false))
        assertTrue(CombatDecision.shouldYieldComboForMinigame(true, eventRecognized = false, barConfirmed = true))
    }

    @Test fun team1EquipmentMatchesTheThreeUpdatedCharacterScreenshots() {
        assertEquals(
            listOf(
                listOf("Rifle Personalizado", "Marca de Lady Shiva", "Bastões de Escrima Energizados"),
                listOf("Armadura Peitoral LexCorp V2", "Traje do Caçador de Marte", "Kama do Reino Inferior"),
                listOf("Placa Peitoral Divina do Quarto Mundo", "Maça Divina do Quarto Mundo", "Manoplas LexCorp V2"),
            ),
            TeamCatalog.equip1.map { character -> character.map { it.label } },
        )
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

    @Test fun lutarStartsEvenWhenRoundNumberWasNotRead() {
        assertEquals(FightStartDecision("LUTAR", null),
            LobbyDecision.fightStart("LUTAR", ringVisible = false, strongDead = false, round = null))
    }

    @Test fun lobbyRoundSynchronizesCompletedFightCount() {
        assertEquals(0, FightProgress.completedBefore(1))
        assertEquals(4, FightProgress.completedBefore(5))
        assertEquals(null, FightProgress.completedBefore(0))
    }

    @Test fun visibleLobbyRingStartsEvenWhenButtonTextAndRoundWereNotRead() {
        assertEquals(FightStartDecision("REPETIR", null),
            LobbyDecision.fightStart(null, ringVisible = true, strongDead = false, round = null))
    }

    @Test fun confirmedDeadTeamVetoesLobbyRingFallback() {
        assertEquals(null, LobbyDecision.fightStart(null, ringVisible = true, strongDead = true, round = null))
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
