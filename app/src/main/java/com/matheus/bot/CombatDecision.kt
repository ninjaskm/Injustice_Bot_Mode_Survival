package com.matheus.bot

/** Saída da leitura visual dos seis estados dos poderes, em ordem explícita. */
internal data class PowerObservation(
    val ready3: Boolean,
    val ready2: Boolean,
    val ready1: Boolean,
    val blocked3: Boolean,
    val blocked2: Boolean,
    val blocked1: Boolean,
) {
    fun isReady(slot: PowerSlot): Boolean = when (slot) {
        PowerSlot.ULT -> ready3
        PowerSlot.SECOND -> ready2
        PowerSlot.FIRST -> ready1
    }

    fun isBlocked(slot: PowerSlot): Boolean = when (slot) {
        PowerSlot.ULT -> blocked3
        PowerSlot.SECOND -> blocked2
        PowerSlot.FIRST -> blocked1
    }

    fun toHeuristicArray() = booleanArrayOf(ready3, ready2, ready1, blocked3, blocked2, blocked1)

    companion object {
        fun fromHeuristicArray(values: BooleanArray): PowerObservation? {
            if (values.size < 6) return null
            return PowerObservation(values[0], values[1], values[2], values[3], values[4], values[5])
        }
    }
}

/** Entrada de configuração da decisão de poderes; não depende de Android/SharedPreferences. */
internal data class PowerSettings(
    val usePower1: Boolean,
    val usePower2: Boolean,
    val usePower3: Boolean,
    val power1AfterSec: Int,
)

/** Tipos de minigame reconhecidos pelo texto do evento. */
internal enum class MiniGameKind { PING_PONG, SETA, TOQUE, BARRA }
internal enum class MiniGameRoute { PING_PONG, ARROW_SWIPE, TOUCH_SHAPE, BAR_SHAPE }

/** Poder e posição normalizada na barra inferior. */
internal enum class PowerSlot(val number: Int, val loadedIndex: Int, val blockedIndex: Int, val xFraction: Float) {
    ULT(3, 0, 3, 0.13f),
    SECOND(2, 1, 4, 0.236f),
    FIRST(1, 2, 5, 0.343f),
}

/** Resultado puro de uma tentativa submetida à trava anti-loop. */
internal data class PowerAttempt(val allowed: Boolean, val blockedNow: Boolean = false)

/** Trava temporal sem dependências Android; pode ser avançada com timestamps gravados/reproduzidos. */
internal class PowerAttemptGuard {
    private val windowStart = LongArray(4)
    private val useCount = IntArray(4)
    private val blockedUntil = LongArray(4)

    fun tryAllow(slot: PowerSlot, now: Long): PowerAttempt {
        val index = slot.number
        if (now < blockedUntil[index]) return PowerAttempt(allowed = false)
        if (now - windowStart[index] > 1500L) {
            windowStart[index] = now
            useCount[index] = 0
        }
        useCount[index]++
        if (useCount[index] > 3) {
            blockedUntil[index] = now + 2500L
            useCount[index] = 0
            return PowerAttempt(allowed = false, blockedNow = true)
        }
        return PowerAttempt(allowed = true)
    }
}

/** Regras determinísticas do combate. Não lê pixels e não executa gestos. */
internal object CombatDecision {
    const val MIN_ARROW_SWIPES = 22
    private const val ARROW_SWIPES_PER_BATCH = 4

    /** Mantém lotes pequenos, mas completa ao menos 22 arrastos antes de aceitar que a seta sumiu. */
    fun nextArrowSwipeBatchSize(sent: Int): Int =
        if (sent < MIN_ARROW_SWIPES) minOf(ARROW_SWIPES_PER_BATCH, MIN_ARROW_SWIPES - sent)
        else ARROW_SWIPES_PER_BATCH

    /** Estima sentido e velocidade vertical pela regressão linear das últimas 12 posições válidas. */
    fun pingPongVerticalVelocity(timesMs: List<Long>, positions: List<Float>): Float? {
        if (timesMs.size != positions.size || positions.size < 12) return null
        val first = positions.size - 12
        val count = 12
        val t0 = timesMs[first]
        val spanMs = timesMs.last() - t0
        if (spanMs !in 1L..700L) return null

        var meanT = 0.0
        var meanY = 0.0
        for (i in first until positions.size) {
            meanT += (timesMs[i] - t0) / 1000.0
            meanY += positions[i]
        }
        meanT /= count
        meanY /= count

        var covariance = 0.0
        var variance = 0.0
        for (i in first until positions.size) {
            val dt = (timesMs[i] - t0) / 1000.0 - meanT
            covariance += dt * (positions[i] - meanY)
            variance += dt * dt
        }
        if (variance <= 0.0) return null
        return (covariance / variance).toFloat()
    }

    /** Agenda o toque para o cruzamento previsto, compensando apenas o atraso do gesto. */
    fun pingPongTapWait(timeToCenterSeconds: Float, inputLeadSeconds: Float = 0f): Float =
        timeToCenterSeconds - inputLeadSeconds

    /** Só um toque da ultimate aceito pelo serviço pode armar a leitura inicial de um minigame. */
    fun shouldArmMinigame(slot: PowerSlot, gestureSent: Boolean = true): Boolean =
        slot == PowerSlot.ULT && gestureSent

    /** Mapeamento único entre reconhecimento textual e o executor correto do minigame. */
    fun minigameRoute(kind: MiniGameKind): MiniGameRoute = when (kind) {
        MiniGameKind.PING_PONG -> MiniGameRoute.PING_PONG
        MiniGameKind.SETA -> MiniGameRoute.ARROW_SWIPE
        MiniGameKind.TOQUE -> MiniGameRoute.TOUCH_SHAPE
        MiniGameKind.BARRA -> MiniGameRoute.BAR_SHAPE
    }

    /** Durante a janela da ultimate, o combo cede quando OCR ou forma confirmam o minigame. */
    fun shouldYieldComboForMinigame(ultimateWindowActive: Boolean, eventRecognized: Boolean, barConfirmed: Boolean): Boolean =
        ultimateWindowActive && (eventRecognized || barConfirmed)

    /** O OCR do minigame só roda após a ult; durante um minigame ativo também detecta uma sequência encadeada. */
    fun shouldScanMinigame(recentPower: Boolean, minigameInProgress: Boolean): Boolean =
        recentPower || minigameInProgress

    /** Retorna os poderes elegíveis por prioridade. O chamador aplica cooldown e escolhe o primeiro permitido. */
    fun powerCandidates(
        reading: PowerObservation,
        settings: PowerSettings,
        now: Long,
        lastPowerAt: Long,
    ): List<PowerSlot> {
        // A ultimate (poder 3) fica reservada para quando o poder 2 estiver bloqueado,
        // conforme a estratégia descrita na tela de configurações.
        if (reading.blocked2) {
            return buildList {
                if (settings.usePower3 && reading.ready3 && !reading.blocked3) add(PowerSlot.ULT)
                if (settings.usePower1 && reading.ready1) add(PowerSlot.FIRST)
            }
        }

        return buildList {
            if (settings.usePower2 && reading.ready2) add(PowerSlot.SECOND)
            val timedFirst = settings.power1AfterSec > 0 &&
                now - lastPowerAt > settings.power1AfterSec * 1000L
            if (settings.usePower1 && reading.ready1 && (!settings.usePower2 || timedFirst)) {
                add(PowerSlot.FIRST)
            }
        }
    }

    /** Decide qual minigame o texto reconhecido representa. */
    fun minigame(event: Screen, allowGenericBar: Boolean): MiniGameKind? = when {
        event.has("ARREMESS") -> MiniGameKind.PING_PONG
        event.has("PASSE") || event.has("DEDO") -> MiniGameKind.SETA
        hasQuickTapCue(event) -> MiniGameKind.TOQUE
        allowGenericBar && event.has("ENCHER") && event.has("BARRA") -> MiniGameKind.BARRA
        else -> null
    }

    /** ML Kit costuma ler a fonte estreita de TOQUE RÁPIDO como "T0QUE RAPNN" em capturas pequenas. */
    private fun hasQuickTapCue(event: Screen): Boolean {
        val words = event.words.flatMap { TextVision.norm(it.text).split(' ') }.filter { it.isNotBlank() }
        val toque = words.any { it.replace('0', 'O') == "TOQUE" }
        val rapid = words.any { it.startsWith("RAP") && it.length in 4..7 }
        return toque && rapid
    }

    /** Um rótulo recente de minigame ou a barra confirmada também prova que a tela ainda é de combate. */
    fun activeMinigameCue(
        event: Screen?,
        eventAgeMs: Long,
        barConfirmed: Boolean,
        barAgeMs: Long,
        allowGenericBar: Boolean,
    ): Boolean =
        (event != null && eventAgeMs in 0L..600L && minigame(event, allowGenericBar) != null) ||
            (allowGenericBar && barConfirmed && barAgeMs in 0L..800L)
}

/** Reconhecimento textual puro da transição do lobby para a roleta; compartilhado com os testes unitários. */
internal object RouletteDecision {
    fun isTrigger(label: String): Boolean = label == "LUTAR" || label == "REPETIR"

    fun isRecognized(screen: Screen): Boolean =
        screen.has("GIRE") || screen.has("SORTEAR") ||
            screen.has("PARTIDA", yMax = 0.12f) ||
            (screen.has("RODA", yMax = 0.35f) && screen.hasAny("RECOMPENSAS", "PARTIDA"))

    fun hasPartialCue(screen: Screen): Boolean =
        screen.hasAny("GIRE", "SORTEAR", "RODA") || screen.has("PARTIDA", yMax = 0.12f)
}

internal data class FightStartDecision(val label: String, val round: Int?)

/** No lobby, o título mostra a próxima luta; lutas concluídas são sempre uma a menos que essa rodada. */
internal object FightProgress {
    fun completedBefore(nextRound: Int): Int? =
        nextRound.takeIf { it in 1..999 }?.minus(1)
}

/** Número da luta mantém o contador sincronizado, mas não impede iniciar quando o botão do lobby foi reconhecido. */
internal object LobbyDecision {
    fun fightStart(
        buttonLabel: String?,
        ringVisible: Boolean,
        strongDead: Boolean,
        round: Int?,
    ): FightStartDecision? {
        if (strongDead) return null
        val label = buttonLabel ?: if (ringVisible) "REPETIR" else return null
        return FightStartDecision(label, round)
    }
}
