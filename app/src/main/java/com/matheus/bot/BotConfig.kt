package com.matheus.bot

import android.content.Context

/** Configurações salvas no aparelho. */
class BotConfig(ctx: Context) {
    private val p = ctx.getSharedPreferences("bot", Context.MODE_PRIVATE)

    init {
        // Remove apenas chaves de opções que deixaram de existir; as novas opções do combo usam padrões próprios.
        p.edit()
            .remove("comboSwipes").remove("comboBatch").remove("comboGapMs")
            .remove("comboPattern2x2x2Applied").remove("comboSwipes6DefaultApplied")
            .remove("artVeto")
            .apply()
        // Atualiza o padrão de busca para 17 s também em instalações existentes, sem alterar tempos personalizados.
        if (!p.getBoolean("phaseSec17DefaultApplied", false)) {
            val edit = p.edit()
            if (p.getInt("phaseSec", 15) == 15) edit.putInt("phaseSec", 17)
            edit.putBoolean("phaseSec17DefaultApplied", true).apply()
        }
        // Alinha o tempo padrão de varredura dos personagens a 25 s, preservando configurações personalizadas.
        if (!p.getBoolean("phaseSec25DefaultApplied", false)) {
            val edit = p.edit()
            if (p.getInt("phaseSec", 17) == 17) edit.putInt("phaseSec", 25)
            edit.putBoolean("phaseSec25DefaultApplied", true).apply()
        }
        // Aumenta em 5 s cada trecho da busca de equipamentos antes de inverter; preserva outro valor personalizado.
        if (!p.getBoolean("equipmentPhase30DefaultApplied", false)) {
            val edit = p.edit()
            if (p.getInt("equipmentPhaseSec", 25) == 25) edit.putInt("equipmentPhaseSec", 30)
            edit.putBoolean("equipmentPhase30DefaultApplied", true).apply()
        }
        // A antecipação antiga foi aprendida para movimento horizontal; descarta só esse valor ao mudar para rastreio vertical.
        if (!p.getBoolean("pingVerticalTimingApplied", false)) {
            p.edit().putInt("pingLearnedLeadMs", -1).putBoolean("pingVerticalTimingApplied", true).apply()
        }
        // Reduz o padrão de aceitação da arte para 50% nas instalações existentes, preservando outros valores personalizados.
        if (!p.getBoolean("artAccept50DefaultApplied", false)) {
            val edit = p.edit()
            if (p.getInt("artAccept", 60) == 60) edit.putInt("artAccept", 50)
            edit.putBoolean("artAccept50DefaultApplied", true).apply()
        }
    }

    /** Depois de N lutas, vai em "Parar e receber". 0 = só para quando o time morrer. */
    var fightTarget: Int
        get() = p.getInt("fightTarget", 0)
        set(v) = p.edit().putInt("fightTarget", v).apply()

    /** Poderes habilitados. O poder 3 preserva a preferência antiga `ult` em instalações existentes. */
    var usePower1: Boolean
        get() = p.getBoolean("usePower1", true)
        set(v) = p.edit().putBoolean("usePower1", v).apply()

    var usePower2: Boolean
        get() = p.getBoolean("usePower2", true)
        set(v) = p.edit().putBoolean("usePower2", v).apply()

    var usePower3: Boolean
        get() = p.getBoolean("usePower3", p.getBoolean("ult", true))
        set(v) = p.edit().putBoolean("usePower3", v).apply()

    /** Usa o poder 1 se ficar N segundos sem o poder 2. 0 = nunca. */
    var power1AfterSec: Int
        get() = p.getInt("power1AfterSec", 0)
        set(v) = p.edit().putInt("power1AfterSec", v).apply()

    /** Antecipação aprendida pelo ping pong. -1 significa que ainda não houve um acerto medido. */
    internal var pingLearnedLeadMs: Int
        get() = p.getInt("pingLearnedLeadMs", -1)
        set(v) = p.edit().putInt("pingLearnedLeadMs", v).apply()

    /** Quantidade de arrastos individuais em cada ciclo do combo. */
    var comboSwipesPerCycle: Int
        get() = p.getInt("comboSwipesPerCycle", 8)
        set(v) = p.edit().putInt("comboSwipesPerCycle", v).apply()

    /** Duração-alvo de um ciclo do combo (ms). */
    var comboCycleMs: Int
        get() = p.getInt("comboCycleMs", 1800)
        set(v) = p.edit().putInt("comboCycleMs", v).apply()

    /** Duração individual de cada arrasto do combo (ms). */
    var comboSwipeDurationMs: Int
        get() = p.getInt("comboSwipeDurationMs", 180)
        set(v) = p.edit().putInt("comboSwipeDurationMs", v).apply()

    /** Intervalo-alvo entre os inícios dos arrastos (ms). */
    var comboSwipeIntervalMs: Int
        get() = p.getInt("comboSwipeIntervalMs", 250)
        set(v) = p.edit().putInt("comboSwipeIntervalMs", v).apply()

    /** Brilho mínimo (%) do slot para considerar o poder carregado. */
    var powerPct: Int
        get() = p.getInt("powerPct", 55)
        set(v) = p.edit().putInt("powerPct", v).apply()

    /** Minigame de encher a barra. Desligue se ele estiver atrapalhando o combo (disparo falso). */
    var barGame: Boolean
        get() = p.getBoolean("barGame", true)
        set(v) = p.edit().putBoolean("barGame", v).apply()

    /** Modo de coleta: durante o combate grava quadros reduzidos e um .json de leitura em debug/dataset/ (até 4 por segundo). */
    var record: Boolean
        get() = p.getBoolean("record", false)
        set(v) = p.edit().putBoolean("record", v).apply()

    /** Tamanho da captura em % da tela (30 a 100). 100 = como sempre foi. Vale ao iniciar a captura. Menor = quadros mais baratos, mas o OCR enxerga letra menor. */
    var captureScalePct: Int
        get() = p.getInt("captureScalePct", 100)
        set(v) = p.edit().putInt("captureScalePct", v).apply()

    /** Reconhecimento de personagem: 0 = só OCR; 1/2 = arte primeiro, com validação rápida do nome por OCR. */
    var artMode: Int
        get() = p.getInt("artMode", 2)
        set(v) = p.edit().putInt("artMode", v).apply()

    /** Pontuação mínima da arte (%) para ACEITAR uma carta que o OCR não leu. Ajuste olhando debug/arte_scores.txt. */
    var artAccept: Int
        get() = p.getInt("artAccept", 50)
        set(v) = p.edit().putInt("artAccept", v).apply()

    /**
     * Montagem de times: segundos arrastando a lista para UM lado antes de parar, analisar e inverter a direção.
     * A rodada também acaba antes se a lista parar de andar (chegou ao fim). Era 50 s fixos.
     */
    var phaseSec: Int
        get() = p.getInt("phaseSec", 25)
        set(v) = p.edit().putInt("phaseSec", v).apply()

    /** Equipamentos: segundos arrastando para um lado antes de inverter a busca ping-pong. */
    var equipmentPhaseSec: Int
        get() = p.getInt("equipmentPhaseSec", 30)
        set(v) = p.edit().putInt("equipmentPhaseSec", v).apply()
}
