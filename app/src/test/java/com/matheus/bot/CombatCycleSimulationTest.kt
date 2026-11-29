package com.matheus.bot

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Replay determinístico do ciclo real de decisão; o fake registra gestos sem tocar no Android. */
class CombatCycleSimulationTest {
    @Test fun fightWithoutPowerRetriesTheRealUltimatePathThenEntersPingPong() {
        val guard = PowerAttemptGuard()
        val settings = PowerSettings(
            usePower1 = true,
            usePower2 = true,
            usePower3 = true,
            power1AfterSec = 0,
        )
        val steps = mutableListOf<String>()

        val noPower = replayFrame(
            time = 1000,
            event = "",
            ready3 = false,
            blocked2 = true,
        )
        val firstDecision = CombatFrameReplay.decide(noPower)
        assertTrue(firstDecision.powerCandidates.isEmpty())
        steps += "Combate: nenhum poder pronto; nenhum toque enviado."

        val readyFrame = replayFrame(
            time = 1100,
            event = "",
            ready3 = true,
            blocked2 = true,
        )
        val firstReadyDecision = CombatFrameReplay.decide(readyFrame, settings)
        val firstSlot = firstReadyDecision.powerCandidates.firstOrNull()
        assertEquals(PowerSlot.ULT, firstSlot)
        assertTrue(guard.tryAllow(firstSlot!!, 1100).allowed)
        val failedTapSent = false // Fake driver: reproduz dispatchGesture rejeitado.
        assertFalse(CombatDecision.shouldArmMinigame(firstSlot, gestureSent = failedTapSent))
        steps += "Combate: slot ${firstSlot.number} escolhido; tentativa de toque 1 rejeitada; sem minigame ainda."

        val retryFrame = replayFrame(
            time = 1200,
            event = "",
            ready3 = true,
            blocked2 = true,
        )
        val retryDecision = CombatFrameReplay.decide(retryFrame, settings)
        val retrySlot = retryDecision.powerCandidates.firstOrNull()
        assertEquals(PowerSlot.ULT, retrySlot)
        assertTrue(guard.tryAllow(retrySlot!!, 1200).allowed)
        val acceptedTapSent = true // Fake driver registra o toque no alvo, sem enviá-lo ao aparelho.
        assertTrue(CombatDecision.shouldArmMinigame(retrySlot, gestureSent = acceptedTapSent))
        steps += "Combate: tentativa 2 aceita; janela de reconhecimento da ultimate armada."

        val pingFrame = replayFrame(
            time = 1250,
            event = "TOQUE PARA ARREMESSAR",
            ready3 = false,
            blocked2 = true,
            miniWindow = true,
        )
        val pingDecision = CombatFrameReplay.decide(pingFrame, settings)
        assertEquals(MiniGameKind.PING_PONG, pingDecision.minigame)
        assertEquals(MiniGameRoute.PING_PONG, CombatDecision.minigameRoute(pingDecision.minigame!!))
        steps += "Captura replay: regra de texto identifica TOQUE PARA ARREMESSAR; rota PING_PONG selecionada."

        val times = (0L..11L).map { 2000L + it * 60L }
        val down = times.indices.map { 0.18f + it * 0.0245f }
        val up = times.indices.map { 0.66f - it * 0.012f }
        val lead = 0.09f
        for ((name, ys) in listOf("descendo" to down, "subindo" to up)) {
            val velocity = CombatDecision.pingPongVerticalVelocity(times, ys)!!
            val timeToCenter = (0.505f - ys.last()) / velocity
            val clickWait = CombatDecision.pingPongTapWait(timeToCenter, lead)
            assertTrue("A agulha $name deve ir em direção ao alvo", (0.505f - ys.last()) * velocity > 0f)
            assertTrue("As 12 capturas devem caber em 700 ms", times.last() - times.first() <= 700L)
            assertTrue("O toque previsto deve entrar na janela de resposta", clickWait <= 0.12f)
            steps += "Ping pong $name: 12 posições/660 ms; velocidade=${"%.3f".format(velocity)}; toque previsto em ${"%.3f".format(clickWait)} s."
        }

        val output = File("build/simulation")
        output.mkdirs()
        File(output, "combat-cycle.json").writeText(
            """{"source":"CombatFrameReplay + CombatDecision (produção)","steps":[${steps.joinToString(",") { CombatFrameReplay.jsonString(it) }}],"timestamps_ms":${times.joinToString(prefix = "[", postfix = "]")},"descending_y":${down.joinToString(prefix = "[", postfix = "]") { "%.3f".format(java.util.Locale.US, it) }},"ascending_y":${up.joinToString(prefix = "[", postfix = "]") { "%.3f".format(java.util.Locale.US, it) }}}""",
        )
    }

    private fun replayFrame(
        time: Long,
        event: String,
        ready3: Boolean,
        blocked2: Boolean,
        miniWindow: Boolean = false,
    ): RecordedCombatFrame {
        val file = File.createTempFile("combat-simulation", ".json")
        file.writeText(
            """{"t":$time,"timer_elapsed_ms":$time,"estado":"COMBATE","mini":"","evento":${CombatFrameReplay.jsonString(event)},"janela_especial":$miniWindow,"usar_poder1":true,"usar_poder2":true,"usar_poder3":true,"poder1_apos_s":0,"ultimo_poder_ms":0,"carregado_s3_s2_s1":[$ready3,false,false],"x_s3_s2_s1":[false,$blocked2,false]}""",
        )
        return CombatFrameReplay.read(file) ?: error("Não foi possível ler o quadro simulado")
    }
}
