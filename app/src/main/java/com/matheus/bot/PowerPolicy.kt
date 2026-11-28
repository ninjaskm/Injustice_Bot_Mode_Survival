package com.matheus.bot

/** Estado de tentativas/cooldown. A ordem das decisões puras fica em [CombatDecision]. */
internal class PowerPolicy(private val config: BotConfig) {
    private val attemptGuard = PowerAttemptGuard()

    var lastPower2At: Long = 0L
        private set

    fun resetTimer(now: Long) {
        lastPower2At = now
    }

    /** Recebe a observação produzida pela leitura da tela e aplica cooldown; nenhum gesto é executado aqui. */
    fun select(reading: PowerObservation, now: Long): PowerSlot? {
        val settings = PowerSettings(config.usePower1, config.usePower2, config.power1AfterSec)
        for (slot in CombatDecision.powerCandidates(reading, settings, now, lastPower2At)) {
            val attempt = attemptGuard.tryAllow(slot, now)
            if (attempt.blockedNow) Session.inc("poder${slot.number}_travado")
            if (attempt.allowed) {
                Session.inc("poder${slot.number}")
                return slot
            }
        }
        return null
    }

    fun recordAction(slot: PowerSlot, now: Long) {
        if (slot == PowerSlot.SECOND) lastPower2At = now
    }

}
