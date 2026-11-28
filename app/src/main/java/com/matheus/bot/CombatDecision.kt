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
        event.has("TOQUE") && event.has("RAPIDO") -> MiniGameKind.TOQUE
        allowGenericBar && event.has("ENCHER") && event.has("BARRA") -> MiniGameKind.BARRA
        else -> null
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
