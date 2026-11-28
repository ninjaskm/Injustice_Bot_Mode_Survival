package com.matheus.bot

/** Estado de tentativas/cooldown. A ordem das decisões puras fica em [CombatDecision]. */
internal class PowerPolicy(private val config: BotConfig) {
    private val timerSafetyLimitMs = 30_000L
    private val attemptGuard = PowerAttemptGuard()

    @Volatile var lastPowerAt: Long = 0L
        private set

    /** Marca a base inicial uma vez; mudanças de tela nunca zeram o tempo decorrido. */
    fun initializeTimer(now: Long) {
        if (lastPowerAt == 0L) lastPowerAt = now
    }

    /** Evita que uma confirmação visual perdida deixe o contador passar de 30 s. */
    fun resetTimerIfOverdue(now: Long) {
        if (lastPowerAt != 0L && now - lastPowerAt >= timerSafetyLimitMs) lastPowerAt = now
    }

    /** Recebe a observação produzida pela leitura da tela e aplica cooldown; nenhum gesto é executado aqui. */
    fun select(reading: PowerObservation, now: Long): PowerSlot? {
        val settings = PowerSettings(config.usePower1, config.usePower2, config.usePower3, config.power1AfterSec)
        for (slot in CombatDecision.powerCandidates(reading, settings, now, lastPowerAt)) {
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
        if (slot == PowerSlot.FIRST || slot == PowerSlot.SECOND) lastPowerAt = now
    }

}
