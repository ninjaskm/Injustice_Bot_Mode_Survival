package com.matheus.bot

/** Identificação e posição do poder na barra, compartilhadas pelo combate e pelo combo. */
internal enum class PowerSlot(val number: Int, val loadedIndex: Int, val blockedIndex: Int, val xFraction: Float) {
    ULT(3, 0, 3, 0.13f),
    SECOND(2, 1, 4, 0.236f),
    FIRST(1, 2, 5, 0.343f),
}

/** Política de prioridade, temporização e trava para poderes carregados. */
internal class PowerPolicy(private val config: BotConfig) {
    // Evita insistir num poder que continua parecendo carregado: após 3 tentativas em 1,5 s, bloqueia-o por 2,5 s.
    private val windowStart = LongArray(4)
    private val useCount = IntArray(4)
    private val blockedUntil = LongArray(4)

    var lastPower2At: Long = 0L
        private set

    fun resetTimer(now: Long) {
        lastPower2At = now
    }

    /** Recebe [carregados 3,2,1] seguido de [X 3,2,1]. O poder 2 tem prioridade; a ult só substitui o poder 2 bloqueado. */
    fun select(reading: BooleanArray, now: Long): PowerSlot? {
        if (reading.size < 6) return null

        val secondBlocked = reading[PowerSlot.SECOND.blockedIndex]
        if (secondBlocked) {
            // Com X no poder 2, tenta o poder 1 carregado imediatamente, sem esperar o temporizador.
            if (config.usePower1 && reading[PowerSlot.FIRST.loadedIndex]) {
                return if (allow(PowerSlot.FIRST, now)) PowerSlot.FIRST else null
            }
            return null
        }

        // Enquanto o poder 2 estiver disponível, ele sempre vem antes da ult e do poder 1.
        if (config.usePower2 && reading[PowerSlot.SECOND.loadedIndex]) {
            if (allow(PowerSlot.SECOND, now)) return PowerSlot.SECOND
        }

        val firstReady = reading[PowerSlot.FIRST.loadedIndex]
        val timedFirst = config.power1AfterSec > 0 &&
            now - lastPower2At > config.power1AfterSec * 1000L
        val firstAllowed = config.usePower1 && firstReady &&
            (!config.usePower2 || timedFirst)
        if (firstAllowed && allow(PowerSlot.FIRST, now)) return PowerSlot.FIRST
        return null
    }

    fun recordAction(slot: PowerSlot, now: Long) {
        if (slot == PowerSlot.SECOND) lastPower2At = now
    }

    private fun allow(slot: PowerSlot, now: Long): Boolean {
        val index = slot.number
        if (now < blockedUntil[index]) return false
        if (now - windowStart[index] > 1500L) {
            windowStart[index] = now
            useCount[index] = 0
        }
        useCount[index]++
        if (useCount[index] > 3) {
            blockedUntil[index] = now + 2500L
            useCount[index] = 0
            Session.inc("poder${slot.number}_travado")
            return false
        }
        Session.inc("poder${slot.number}")
        return true
    }
}
