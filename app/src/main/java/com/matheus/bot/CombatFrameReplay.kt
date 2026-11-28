package com.matheus.bot

import java.io.File

/** Observação serializada junto de uma captura do modo Coletar quadros. */
internal data class RecordedCombatFrame(
    val file: File,
    val capturedAt: Long,
    val timerNow: Long,
    val screen: String,
    val runningMini: String,
    val eventText: String,
    val allowGenericBar: Boolean,
    val powerSettings: PowerSettings,
    val powerPct: Int,
    val lastPowerAt: Long,
    val power: PowerObservation?,
) {
    fun eventScreen(): Screen = Screen(
        eventText.split(Regex("\\s+")).filter { it.isNotBlank() }
            .map { Word(it, 0.7f, 0.24f, 0.1f, 0.05f) }
    )
}

/** Leitura e reprodução offline dos metadados gravados; nunca executa gesto ou toque. */
internal object CombatFrameReplay {
    private val timestamp = Regex("\\\"t\\\"\\s*:\\s*(\\d+)")
    private val booleanField = { key: String -> Regex("\\\"${Regex.escape(key)}\\\"\\s*:\\s*(true|false)") }
    private val integerField = { key: String -> Regex("\\\"${Regex.escape(key)}\\\"\\s*:\\s*(-?\\d+)") }
    private val ready = Regex("\\\"carregado_s3_s2_s1\\\"\\s*:\\s*\\[(true|false)\\s*,\\s*(true|false)\\s*,\\s*(true|false)\\s*\\]")
    private val blocked = Regex("\\\"x_s3_s2_s1\\\"\\s*:\\s*\\[(true|false)\\s*,\\s*(true|false)\\s*,\\s*(true|false)\\s*\\]")

    fun load(directory: File): List<RecordedCombatFrame> = directory.listFiles()
        ?.asSequence()
        ?.filter {
            it.isFile && it.extension.equals("json", ignoreCase = true) &&
                File(it.parentFile, "${it.nameWithoutExtension}.jpg").isFile
        }
        ?.sortedBy { it.name }
        ?.mapNotNull(::read)
        ?.toList()
        .orEmpty()

    fun read(file: File): RecordedCombatFrame? = runCatching {
        val json = file.readText()
        val time = timestamp.find(json)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        val r = ready.find(json)?.groupValues?.drop(1)?.map(String::toBoolean)
        val x = blocked.find(json)?.groupValues?.drop(1)?.map(String::toBoolean)
        val power = if (r != null && x != null) PowerObservation(r[0], r[1], r[2], x[0], x[1], x[2]) else null
        RecordedCombatFrame(
            file = file,
            capturedAt = time,
            // Capturas antigas usavam timestamp de parede para ambos os campos.
            timerNow = integerField("timer_elapsed_ms").find(json)?.groupValues?.get(1)?.toLongOrNull() ?: time,
            screen = stringField(json, "estado").orEmpty(),
            runningMini = stringField(json, "mini").orEmpty(),
            eventText = stringField(json, "evento").orEmpty(),
            allowGenericBar = booleanField("janela_especial").find(json)?.groupValues?.get(1)?.toBoolean() ?: false,
            powerSettings = PowerSettings(
                usePower1 = booleanField("usar_poder1").find(json)?.groupValues?.get(1)?.toBoolean() ?: true,
                usePower2 = booleanField("usar_poder2").find(json)?.groupValues?.get(1)?.toBoolean() ?: true,
                usePower3 = booleanField("usar_poder3").find(json)?.groupValues?.get(1)?.toBoolean() ?: false,
                power1AfterSec = integerField("poder1_apos_s").find(json)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            ),
            powerPct = integerField("power_pct").find(json)?.groupValues?.get(1)?.toIntOrNull() ?: 55,
            lastPowerAt = integerField("ultimo_poder_ms").find(json)?.groupValues?.get(1)?.toLongOrNull()
                ?: integerField("ultimo_poder2_ms").find(json)?.groupValues?.get(1)?.toLongOrNull()
                ?: 0L,
            power = power,
        )
    }.getOrNull()

    fun decide(
        frame: RecordedCombatFrame,
        settings: PowerSettings = frame.powerSettings,
        now: Long = frame.timerNow,
        lastPowerAt: Long = frame.lastPowerAt,
        allowGenericBar: Boolean = frame.allowGenericBar,
    ): CombatReplayDecision = CombatReplayDecision(
        minigame = CombatDecision.minigame(frame.eventScreen(), allowGenericBar),
        powerCandidates = frame.power?.let {
            CombatDecision.powerCandidates(it, settings, now, lastPowerAt)
        }.orEmpty(),
    )

    private fun stringField(json: String, key: String): String? {
        val pattern = Regex("\\\"${Regex.escape(key)}\\\"\\s*:\\s*\\\"((?:\\\\.|[^\\\"\\\\])*)\\\"")
        val raw = pattern.find(json)?.groupValues?.get(1) ?: return null
        return raw.replace("\\\"", "\"").replace("\\\\", "\\")
    }

    fun jsonString(value: String): String = buildString {
        append('"')
        value.forEach { ch ->
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }
}

internal data class CombatReplayDecision(
    val minigame: MiniGameKind?,
    val powerCandidates: List<PowerSlot>,
)
