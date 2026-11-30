package com.matheus.bot

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** Tipos de tela de menu e autorização de roleta. Regras puras de minigame ficam em CombatDecision. */
private enum class MenuPrep { CONTINUAR, LOBBY_SOBREVIVENCIA }
private enum class RoulettePermit { SCREEN_RECOGNIZED, LUTAR_PREINIT }
private const val MINIGAME_CLASSIFICATION_GRACE_MS = 50L
private const val MINIGAME_EXECUTION_LIMIT_MS = 2500L
private const val FIGHT_NUMBER_PRESTART_MS = 500L
private const val FIGHT_NUMBER_SCAN_MS = 20_000L
data class BrainDebugSnapshot(val currentScreen: String, val expectedScreen: String, val attempt: String)

private enum class Sc { COMBATE, AVANCAR, CONTINUAR, FECHAR, CONFIRMA, ZONA_FANTASMA, LOBBY_MORTO, LOBBY_VIVO, ROLETA, HOME, EQUIPE_VAZIA, DETALHE, EQUIPAMENTO, DESCONHECIDA }

/**
 * "Cérebro": a cada ciclo LÊ a tela (texto dos botões + formas/cores), descobre em que
 * estado está e age. Nunca age sem reconhecer a tela. Nada de marcar botões na mão.
 */
class Brain(
    private val scope: CoroutineScope,
    private val cap: Capture,
    private val text: TextVision,
    private val cfg: BotConfig,
    private val debugDir: File,
    private val say: (String) -> Unit,
) {
    /** Mostra/esconde o painel flutuante (ele aparece na captura e cobre o quadrado 1 na montagem de times). */
    var showUi: (Boolean) -> Unit = {}
    @Volatile private var pausedFlag = true
    /** Chamado quando o estado pausado/rodando muda (inclusive quando o próprio bot pausa), para o botão do painel acompanhar. */
    var onPausedChange: (Boolean) -> Unit = {}
    /** Linha independente do painel para o cronômetro do especial, sem sobrescrever o estado/minigame. */
    var onSpecialTimerUpdate: (String) -> Unit = {}
    private var paused: Boolean
        get() = pausedFlag
        set(v) { if (pausedFlag != v) { pausedFlag = v; if (v) Session.inc("pausas"); onPausedChange(v) } }
    val isPaused: Boolean get() = pausedFlag
    private var job: Job? = null
    private var specialTimerJob: Job? = null
    @Volatile private var fights = 0
    /** Início da janela de até 20 s para analisar a faixa do número do lobby em background. */
    private var fightNumberWaitStartedAt = 0L
    @Volatile private var lobbyImageRound: Int? = null
    @Volatile private var lobbyImageRoundAt = 0L
    @Volatile private var lobbyNumberScanStartedAt = 0L
    private var lobbyNumberVisionJob: Job? = null
    private var unknown = 0
    private var unknownSince = 0L
    private var lastJokerProbeAt = 0L
    private var deadVotes = 0
    @Volatile private var last: Sc? = null
    private var stopAfter = false
    /** Evita reenviar o mesmo botão antes de reler a tela após o gesto. */
    private var lastMenuTapLabel = ""
    private var lastMenuTapAt = 0L
    private val powerPolicy = PowerPolicy(cfg)
    /** Só uma confirmação pendente por vez; o reconhecimento do consumo roda junto com o vigia. */
    private val confirmingTimedPowerUse = AtomicBoolean(false)
    private val pendingPowerTapAt = AtomicLong(0L)
    @Volatile private var pendingPowerSlot: PowerSlot? = null
    private var lastInfo = 0L
    @Volatile private var lastEvCheck = 0L
    private var tossDebug = 0
    private var arrowDebug = 0
    private var evDebug = 0
    private var ballTapRemainderPct = 0
    private var barTapRemainderPct = 0
    private var lastProbe = 0L
    private var lastComboMenuProbeAt = 0L
    /** Releitura OCR completa periódica para recuperar telas/transições que o reconhecimento visual não detectou. */
    private var lastMandatoryScreenReadAt = 0L
    /** Um arrasto aceito por entrada na zona: repetir durante a animação pode inverter a navegação. */
    private var ghostZoneSwipeSent = false
    /** O minigame que acabou de rodar parou porque já apareceu OUTRO: o próximo não deve esperar o bloqueio de 0,8 s. */
    /** Tipo de minigame visto durante o executor atual; permanece guardado até iniciar o próximo executor. */
    @Volatile private var queuedMiniKind: MiniGameKind? = null
    @Volatile private var lastCompletedMiniKind: MiniGameKind? = null
    private var noCombat = 0
    /** Toques seguidos para fechar a tela de detalhes do personagem (abriu sem querer). */
    private var detailTaps = 0
    private var team = 1
    /** Vigia de inatividade: marca de referência (início/última ação do vigia) e quantas tentativas seguidas sem reconhecer a tela. */
    private var idleMark = 0L
    private var stuckN = 0
    private val IDLE_LIMIT_MS = 8000L
    private var transientErrors = 0
    private var lastRecoveryNotice = 0L

    /**
     * PROTEÇÃO DE MONTAGEM DE TIMES. Liga (no máximo 90 s) quando o bot clica em SOBREVIVENTE e quando o time 1 morre, e desliga quando
     * a montagem termina ou quando aparece o lobby com LUTAR / combate. Enquanto ligada o Brain NÃO gira a roleta (o arrasto rápido para
     * a esquerda no meio da tela, que lança a lista de personagens) e ignora a evidência fraca de combate.
     */
    @Volatile private var teamGuardUntil = 0L
    private val guarded: Boolean get() = now() < teamGuardUntil
    private fun guardOn() { teamGuardUntil = now() + 90_000L }
    private fun guardOff() { teamGuardUntil = 0L }
    private var spinDebug = 0
    private val swap = TeamSwap(cap, text, cfg, { paused }, scope) { b, tag -> saveDebug(b, tag) }.also {
        it.say = { message -> trying(message); say(message) }
        it.artLog = { l -> artLog(l) }
    }
    private var lastHud = 0.0
    private var lastPur = 0.0
    private val evBusy = AtomicBoolean(false)
    @Volatile private var evScreen: Screen? = null
    @Volatile private var evAt = 0L
    @Volatile private var activeMiniKind: MiniGameKind? = null
    /** Fallback visual após poder: confirma seta/anel quando o OCR já localizou a instrução. */
    @Volatile private var visualMiniKind: MiniGameKind? = null
    @Volatile private var visualMiniAt = 0L
    private var visualCandidateKind: MiniGameKind? = null
    private var visualCandidateAt = 0L
    private var visualCandidateX = 0f
    private var visualCandidateY = 0f
    private var visualCandidateDx = 0
    private var visualCandidateDy = 0
    private var lastVisualProbeAt = 0L
    @Volatile private var evBlockUntil = 0L
    /** Quadros anteriores ao último especial não podem disparar nem sobrescrever a leitura do minigame atual. */
    @Volatile private var evAfter = 0L
    private var lastShape = 0L
    /** Janela ampliada para reconhecer o minigame inicial e outro que venha encadeado no mesmo especial. */
    @Volatile private var evWindowUntil = 0L
    /** Curta janela após um poder em que o combo aguarda o início da leitura do minigame. */
    @Volatile private var miniClassificationUntil = 0L
    private fun markPower(slot: PowerSlot) {
        evWindowUntil = now() + 5000
        android.util.Log.d("Brain", "Pré-início minigames: poder ${slot.number}")
    }
    /** A partida pode abrir uma roleta depois do combate; a expectativa só acelera a leitura, nunca autoriza o arrasto. */
    @Volatile private var rouletteExpectedUntil = 0L
    private var lastRouletteVisualProbeAt = 0L
    @Volatile private var team1ExpectedUntil = 0L
    @Volatile private var team1ProbeUntil = 0L
    @Volatile private var menuPrep: MenuPrep? = null
    @Volatile private var menuPrepUntil = 0L
    @Volatile private var menuPrepProbeUntil = 0L
    @Volatile private var debugCurrentScreen = "Aguardando Play"
    @Volatile private var debugAttempt = "Parado"
    private val team1Triggers = setOf("JOGAR", "SOBREVIVENTE")
    private fun prepareTeam1(trigger: String) {
        team1ExpectedUntil = now() + 60_000L
        team1ProbeUntil = now() + 5000L
        android.util.Log.d("Brain", "Pré-início seleção da equipe 1: $trigger")
    }
    private fun prepareContinue(trigger: String) {
        menuPrep = MenuPrep.CONTINUAR
        menuPrepUntil = now() + 30_000L
        menuPrepProbeUntil = now() + 5000L
        android.util.Log.d("Brain", "Pré-início tela CONTINUAR: $trigger")
    }
    private fun prepareSurvivalLobby(trigger: String) {
        menuPrep = MenuPrep.LOBBY_SOBREVIVENCIA
        menuPrepUntil = now() + 30_000L
        menuPrepProbeUntil = now() + 5000L
        android.util.Log.d("Brain", "Pré-início lobby da Sobrevivência: $trigger")
    }
    private fun prepareRoulette(trigger: String) {
        rouletteExpectedUntil = now() + 15 * 60_000L
        android.util.Log.d("Brain", "Pré-início roleta: $trigger")
    }
    private fun rouletteExpected(): Boolean = now() < rouletteExpectedUntil
    /** Indícios fortes suficientes para reconhecer a tela da roleta sem depender de uma expectativa anterior. */
    private fun rouletteScreenRecognized(s: Screen): Boolean = RouletteDecision.isRecognized(s)

    /** A tela pode cortar o título; estes indícios fracos só valem dentro do fluxo armado por LUTAR/REPETIR. */
    private fun roulettePartialCue(s: Screen): Boolean = RouletteDecision.hasPartialCue(s)

    /** O botão ou o cabeçalho do lobby têm prioridade sobre palavras genéricas como PARTIDA/RECOMPENSAS. */
    private fun survivalLobbyCue(s: Screen): Boolean =
        s.find("LUTAR", 0.45f, 0.78f, 0.30f, 0.65f) != null ||
            s.find("REPETIR", 0.45f, 0.78f, 0.30f, 0.65f) != null ||
            (s.has("SOBREVIVENTE", yMax = 0.18f) && s.has("EQUIPE", yMin = 0.65f))

    /** Recuperação para o lobby mostrado atrás do painel: o texto do botão pode ficar coberto/perder o OCR. */
    private fun survivalLobbyCue(s: Screen, bmp: Bitmap): Boolean =
        survivalLobbyCue(s) || (s.has("SOBREVIVENTE", yMax = 0.18f) && ringVisible(bmp))

    /** O título pode vir cortado; confirma o disco visual só no fluxo que começou ao tocar LUTAR/REPETIR. */
    private fun rouletteVisualCue(bmp: Bitmap): Boolean {
        if (now() - lastRouletteVisualProbeAt < 500L) return false
        lastRouletteVisualProbeAt = now()
        val snap = Heur.snap(bmp)
        return try { snap.rouletteWheel() } finally { snap.release() }
    }

    val debugSnapshot: BrainDebugSnapshot
        get() {
            val pending = ArrayList<String>(4)
            if (now() < team1ExpectedUntil) pending += "Seleção da equipe 1"
            if (now() < menuPrepUntil) pending += when (menuPrep) {
                MenuPrep.CONTINUAR -> "CONTINUAR"
                MenuPrep.LOBBY_SOBREVIVENCIA -> "Lobby da Sobrevivência"
                null -> ""
            }
            if (now() < evWindowUntil) pending += "Lendo minigame após poder"
            if (rouletteExpected()) pending += "Roleta após LUTAR/REPETIR"
            return BrainDebugSnapshot(debugCurrentScreen, pending.filter { it.isNotEmpty() }.joinToString(" + ").ifEmpty { "Nenhuma" }, debugAttempt)
        }

    private fun trying(action: String) { debugAttempt = action }

    private var barDebug = 0
    /** Última detecção da forma da barra (ainda não confirmada) e quando foi. Só vira minigame se aparecer 2x seguidas no mesmo lugar. */
    private var barSeen: PointF? = null
    private var barSeenAt = 0L

    // ---- Vigia (percepção em paralelo): campos ----
    /** Última leitura rápida dos poderes feita pelo vigia, no formato de Heur.power: [0..2] carregado (slot 3, 2, 1) e [3..5] X vermelho. `ts` = horário da captura do quadro (ms). */
    private class Perceived(val ts: Long, val power: PowerObservation)
    @Volatile private var perceived: Perceived? = null
    private var watcherJob: Job? = null
    /** true enquanto um minigame lê os quadros por conta própria: o vigia não disputa a captura nem a CPU. */
    @Volatile private var watcherHold = false
    /** Nome do minigame em andamento (só para o .json da coleta). */
    @Volatile private var miniNow = ""
    /** Forma da barra de encher já confirmada pelo vigia (2 leituras seguidas no mesmo ponto) e quando. O combatTick consome. */
    @Volatile private var barConfirmed: PointF? = null
    @Volatile private var barConfirmedAt = 0L
    private var lastRec = 0L
    private val recN = AtomicInteger(0)
    private var lastTrim = 0L

    fun start() {
        paused = false
        idleMark = now(); stuckN = 0
        // Play sempre recomeça a navegação pelo estado visível da tela, sem reaproveitar uma roleta esperada antiga.
        last = null
        fightNumberWaitStartedAt = 0L
        stopLobbyNumberVision()
        unknownSince = 0L
        lastJokerProbeAt = 0L
        rouletteExpectedUntil = 0L
        team1ExpectedUntil = 0L; team1ProbeUntil = 0L
        menuPrep = null; menuPrepUntil = 0L; menuPrepProbeUntil = 0L
        miniClassificationUntil = 0L
        debugCurrentScreen = "Indefinida"
        trying("Procurando Home e Sobrevivente")
        if (job?.isActive != true) {
            // O timer tem uma base inicial única; retomar ou trocar de tela não o zera.
            fights = 0; unknown = 0; deadVotes = 0; last = null; stopAfter = false
            job = scope.launch { loop() }
        }
        startSpecialTimerTicker()
        startWatcher()
        say("Rodando")
    }

    fun pause() { paused = true; trying("Pausado"); say("Pausado") }
    fun stop() { job?.cancel(); watcherJob?.cancel(); specialTimerJob?.cancel(); Session.flush(debugDir, force = true) }

    private fun now() = System.currentTimeMillis()
    /** Relógio monotônico: ajustes do relógio do aparelho não alteram o tempo desde a última ult. */
    private fun powerTimerNow() = SystemClock.elapsedRealtime()

    /** Mantém o texto principal no estado de combate; o cronômetro tem uma linha e rotina próprias. */
    private fun updateCombatStatus() {
        say("Combate | lutas: $fights")
        lastInfo = now()
    }

    /** Atualização isolada do cronômetro: continua inclusive enquanto a rotina principal executa um minigame. */
    private fun startSpecialTimerTicker() {
        if (specialTimerJob?.isActive == true) return
        specialTimerJob = scope.launch {
            while (currentCoroutineContext().isActive) {
                val timerText = if (!paused && last == Sc.COMBATE && BotAccessibilityService.isTargetGameForeground()) {
                    val seconds = ((powerTimerNow() - powerPolicy.lastPowerAt).coerceAtLeast(0L) / 1000L) % 35L
                    "Especial há ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
                } else ""
                onSpecialTimerUpdate(timerText)
                delay(1000L)
            }
        }
    }

    private suspend fun loop() {
        while (currentCoroutineContext().isActive) {
            try {
                Perf.flush(debugDir)
                trimMaybe()
                Session.flush(debugDir)
                if (paused) { delay(200); continue }
                consumeLobbyNumberResult()
                val g = BotAccessibilityService.instance
                if (g == null) {
                    if (now() - lastRecoveryNotice > 5000L) {
                        say("Aguardando o serviço de acessibilidade; vou tentar de novo.")
                        lastRecoveryNotice = now()
                    }
                    delay(1000)
                    continue
                }
                if (!BotAccessibilityService.isTargetGameForeground()) {
                    if (now() - lastForegroundWaitNoticeAt >= 3000L) {
                        val seen = BotAccessibilityService.foregroundPackage ?: "pacote não identificado"
                        say("Aguardando Injustice (janela: $seen); leitura e ações suspensas.")
                        lastForegroundWaitNoticeAt = now()
                    }
                    delay(200)
                    continue
                }
                // O resultado visual do cabeçalho pode chegar depois do toque em LUTAR/REPETIR;
                // aplique-o no ciclo principal sem interromper combate ou navegação.
                consumeLobbyNumberResult()
                val bmp = cap.latest()
                if (bmp == null) { delay(100); continue }
                val snap = Perf.time("snap") { Heur.snap(bmp) }
                try {
                    lastHud = snap.hud(); lastPur = snap.purple()
                    // VIGIA DE INATIVIDADE (regra geral, vale para qualquer tela): 8 s sem nenhum gesto = o ciclo travou. Relê a tela do zero
                    // e tenta seguir. Fora da montagem de times (que tem o próprio limite de 90 s e faz gestos o tempo todo).
                    if (!guarded && now() - maxOf(BotAccessibilityService.lastGestureAt, idleMark) > IDLE_LIMIT_MS) {
                        unstick(bmp, g, snap)
                        continue
                    }
                    // A cada 5 s, força OCR da tela inteira mesmo durante combate. Isso permite reconhecer PARTIDA!/roleta
                    // quando a transição visual passa despercebida; probe evita classificar uma tela sem texto como menu.
                    if (!guarded && now() >= miniClassificationUntil && now() - lastMandatoryScreenReadAt >= 5000L) {
                        lastMandatoryScreenReadAt = now()
                        menuTick(bmp, g, probe = true, forceFullRead = true)
                        if (last in setOf(Sc.ROLETA, Sc.AVANCAR, Sc.CONTINUAR, Sc.FECHAR, Sc.CONFIRMA, Sc.ZONA_FANTASMA,
                                Sc.LOBBY_MORTO, Sc.LOBBY_VIVO, Sc.HOME, Sc.EQUIPE_VAZIA, Sc.DETALHE, Sc.EQUIPAMENTO)) {
                            continue
                        }
                    }
                    val strict = snap.isCombat()
                    val recentMiniCue = CombatDecision.activeMinigameCue(
                        event = evScreen,
                        eventAgeMs = now() - evAt,
                        barConfirmed = barConfirmed != null,
                        barAgeMs = now() - barConfirmedAt,
                        allowGenericBar = cfg.barGame && now() < evWindowUntil,
                    )
                    // Evidência fraca de luta também vale: já em combate (sinal folgado) ou numa "tela desconhecida" com os
                    // slots roxos de poder bem visíveis (era o caso do bot ficar preso em "desconhecida" no meio da luta).
                    val fightish = strict || (!guarded && (recentMiniCue || (last == Sc.COMBATE && snap.isCombatLoose()) ||
                        (last == Sc.DESCONHECIDA && lastPur > 0.25)))
                    if (fightish) {
                        // Mesmo com barras/cores residuais de combate, confere o OCR dos menus a cada 150 ms:
                        // resultados e Zona Fantasma podem manter cores que satisfazem isCombat().
                        val probeGap = 150L
                        if (now() >= miniClassificationUntil && now() - lastProbe > probeGap) {
                            lastProbe = now()
                            menuTick(bmp, g, probe = true)
                            if (last != Sc.COMBATE && last != Sc.DESCONHECIDA) continue
                        }
                        noCombat = 0
                        combatTick(bmp, snap, g)
                    } else if (last == Sc.COMBATE && noCombat < 25) {
                        // Sem HUD no meio da luta (animação de especial, efeito): NÃO vira "menu" nem fica lendo a tela.
                        // Continua batendo (inofensivo) e só de ~1 s em 1 s pergunta ao OCR se apareceu um botão
                        // (AVANÇAR, FECHAR...), sem mexer no estado se a tela não for reconhecida.
                        noCombat++
                        val probeGap = 150L
                        if (now() >= miniClassificationUntil && now() - lastProbe > probeGap) {
                            lastProbe = now()
                            menuTick(bmp, g, probe = true)
                        }
                        if (last == Sc.COMBATE) {
                            if (now() < miniClassificationUntil) combatTick(bmp, snap, g)
                            else combo(g, bmp.width, bmp.height)   // se o OCR achou um menu, `last` mudou
                        }
                    } else {
                        menuTick(bmp, g)
                    }
                } finally {
                    snap.release()
                }
                transientErrors = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                transientErrors++
                if (transientErrors == 1 || transientErrors % 5 == 0) {
                    android.util.Log.e("Brain", "Falha no ciclo principal; tentando recuperar (tentativa $transientErrors)", e)
                    cap.latest()?.let { saveDebug(it, "erro_ciclo_$transientErrors") }
                    say("Erro ${e.javaClass.simpleName}; tentando recuperar (tentativa $transientErrors).")
                }
                // Descarta só o estado visual transitório. A luta, a equipe e o pedido manual de pausa são preservados.
                last = null
                deadVotes = 0
                noCombat = 0
                unknown = 0
                idleMark = now()
                delay((250L * transientErrors.coerceAtMost(20)).coerceAtMost(5000L))
            }
        }
    }

    private var combatStart = 0L
    private var lastForegroundWaitNoticeAt = 0L

    /**
     * Chamado quando ficou [IDLE_LIMIT_MS] sem gesto. Esquece o estado (tela anterior, votos, bloqueios) e decide de novo pela tela
     * atual: combate ou menu completo. Se mesmo assim não agiu, tenta apenas botões de seguir reconhecidos por OCR na metade de baixo.
     * Sem um alvo textual ou visual confirmado, não envia toque de recuperação.
     */
    private suspend fun unstick(bmp: Bitmap, g: BotAccessibilityService, snap: Snap) {
        idleMark = now()
        stuckN++
        Session.inc("watchdog")
        if (stuckN <= 3) saveDebug(bmp, "parado_8s")
        say("Parado há 8s. Relendo a tela (tentativa $stuckN)...")
        last = null; deadVotes = 0; unknown = 0; detailTaps = 0
        evScreen = null
        visualMiniKind = null; visualCandidateKind = null
        evBlockUntil = 0L; queuedMiniKind = null; lastCompletedMiniKind = null; barConfirmed = null; barSeen = null
        val before = BotAccessibilityService.lastGestureAt
        if (snap.isCombat()) combatTick(bmp, snap, g) else menuTick(bmp, g)
        if (BotAccessibilityService.lastGestureAt > before || paused) return
        val s = text.read(bmp)
        val btn = listOf("CONTINUAR", "AVANCAR", "FECHAR", "ACEITAR", "COLETAR", "RESGATAR")
            .firstNotNullOfOrNull { s.find(it, yMin = 0.4f) }
        if (btn != null) { say("Parado: tocando em ${btn.text}"); tapW(g, btn, bmp); delay(800); return }
        // Sem um alvo reconhecido, não toca no centro: continua relendo até encontrar um controle seguro.
        if (stuckN in 2..6) say("Ainda não achei um botão seguro; vou reler a tela sem tocar no centro.")
    }

    private fun enter(sc: Sc) {
        if (sc == last) return
        if (sc == Sc.DESCONHECIDA) {
            if (unknownSince == 0L) unknownSince = now()
        } else unknownSince = 0L
        // Uma leitura transitória como DESCONHECIDA não cancela a tentativa de número já armada no lobby.
        val lobbyNumberStillPending = lobbyNumberVisionJob?.isActive == true ||
            (lobbyImageRound != null && now() - lobbyImageRoundAt in 0L..FIGHT_NUMBER_SCAN_MS)
        if (sc != Sc.LOBBY_VIVO && sc != Sc.DESCONHECIDA && !lobbyNumberStillPending) {
            fightNumberWaitStartedAt = 0L
            stopLobbyNumberVision()
        }
        if (last == Sc.COMBATE && combatStart > 0) { Session.add("combate_ms", now() - combatStart); combatStart = 0L }
        if (sc == Sc.AVANCAR) { fights++; Session.inc("lutas") }
        if (sc == Sc.COMBATE) {
            powerPolicy.initializeTimer(powerTimerNow())
            combatStart = now()
        }
        if (sc == Sc.ROLETA) rouletteExpectedUntil = 0L
        if (sc == Sc.EQUIPE_VAZIA || sc == Sc.LOBBY_VIVO || sc == Sc.LOBBY_MORTO || sc == Sc.HOME) {
            team1ExpectedUntil = 0L
            team1ProbeUntil = 0L
        }
        if (sc == Sc.LOBBY_VIVO || sc == Sc.LOBBY_MORTO || sc == Sc.HOME) {
            menuPrep = null
            menuPrepUntil = 0L
            menuPrepProbeUntil = 0L
        }
        if (sc == Sc.LOBBY_MORTO || sc == Sc.HOME) rouletteExpectedUntil = 0L
        if (sc == Sc.LOBBY_VIVO || sc == Sc.COMBATE || sc == Sc.AVANCAR || sc == Sc.CONTINUAR || sc == Sc.CONFIRMA || sc == Sc.ROLETA) guardOff()
        unknown = 0
        if (sc != Sc.DESCONHECIDA) stuckN = 0
        say("$sc | lutas: $fights")
        last = sc
        debugCurrentScreen = when (sc) {
            Sc.COMBATE -> "Combate"
            Sc.AVANCAR -> "Resultado da luta"
            Sc.CONTINUAR -> "Vitória / recompensa"
            Sc.FECHAR -> "Janela de recompensa"
            Sc.CONFIRMA -> "Confirmação de recebimento"
            Sc.ZONA_FANTASMA -> "Condições da Zona Fantasma"
            Sc.LOBBY_MORTO -> "Lobby: equipe derrotada"
            Sc.LOBBY_VIVO -> "Lobby da Sobrevivência"
            Sc.ROLETA -> "Roleta"
            Sc.HOME -> "Home"
            Sc.EQUIPE_VAZIA -> "Seleção da equipe 1"
            Sc.DETALHE -> "Detalhes do personagem"
            Sc.EQUIPAMENTO -> "Seletor de equipamentos"
            Sc.DESCONHECIDA -> "Tela não reconhecida"
        }
        trying("Reconheceu ${debugCurrentScreen.lowercase()}")
    }

    private suspend fun tapW(g: BotAccessibilityService, w: Word, bmp: Bitmap, force: Boolean = false): Boolean {
        val label = TextVision.norm(w.text).split(' ').firstOrNull().orEmpty()
        val sinceLastTap = now() - lastMenuTapAt
        if (!force && label == lastMenuTapLabel && sinceLastTap in 0L..1200L) {
            trying("Aguardando a tela responder ao toque em $label")
            return false
        }
        if (label in team1Triggers) prepareTeam1("botão $label")
        if (RouletteDecision.isTrigger(label)) prepareRoulette("botão $label")
        when (label) {
            "AVANCAR" -> prepareContinue("botão AVANÇAR")
            "CONTINUAR" -> if (!stopAfter) prepareSurvivalLobby("botão CONTINUAR")
        }
        trying("Tocando $label")
        lastMenuTapLabel = label
        lastMenuTapAt = now()
        val sent = g.tap(w.cx * bmp.width, w.cy * bmp.height)
        if (!sent) lastMenuTapAt = 0L
        return sent
    }

    /** Toca um controle de menu, relê o quadro e repete uma vez se a tela de origem continuar confirmada. */
    private suspend fun tapMenuVerified(
        bmp: Bitmap,
        g: BotAccessibilityService,
        target: Word,
        sourceStillVisible: (Screen) -> Boolean,
        destinationVisible: (Screen) -> Boolean = { false },
    ) {
        tapW(g, target, bmp)
        delay(600L)
        var frame = cap.latest()
        var observed = frame?.let { text.read(it) }
        if (observed != null && destinationVisible(observed)) {
            trying("Mudança de tela confirmada após ${target.text}")
            return
        }
        if (observed == null || !sourceStillVisible(observed)) {
            trying("Tela relida após ${target.text}; aguardando próxima etapa")
            return
        }

        trying("${target.text} ainda visível; repetindo o toque uma vez")
        val retryFrame = frame ?: bmp
        tapW(g, target, retryFrame, force = true)
        delay(600L)
        frame = cap.latest()
        observed = frame?.let { text.read(it) }
        if (observed != null && (destinationVisible(observed) || !sourceStillVisible(observed))) {
            trying("Mudança de tela confirmada após ${target.text}")
        } else {
            trying("${target.text} continua visível; vou reler e recuperar")
        }
    }

    // ---------------- Menus (leitura de texto) ----------------
    private fun replacementScreen(s: Screen): Boolean =
        s.has("SUBSTITUICOES") && (s.has("CLASSIFICAR") || s.has("CONFIRMAR"))

    private fun isGhostZone(s: Screen, frame: Bitmap): Boolean =
        s.has("ZONA") && s.has("FANTASMA") &&
            (s.has("CONDICOES") || s.has("BONUS")) &&
            (hasYellowGhostBonus(frame) || s.has("BONUS X3"))

    /** O BÔNUS X3 amarelo fica no cabeçalho central da Zona Fantasma; usa cor como confirmação visual. */
    private fun hasYellowGhostBonus(frame: Bitmap): Boolean {
        val left = (frame.width * 0.34f).toInt().coerceIn(0, frame.width - 1)
        val right = (frame.width * 0.46f).toInt().coerceIn(left + 1, frame.width)
        val top = (frame.height * 0.065f).toInt().coerceIn(0, frame.height - 1)
        val bottom = (frame.height * 0.14f).toInt().coerceIn(top + 1, frame.height)
        val width = right - left
        val pixels = IntArray(width * (bottom - top))
        frame.getPixels(pixels, 0, width, left, top, width, bottom - top)
        var yellowPixels = 0
        for (pixel in pixels) {
            val red = Color.red(pixel)
            val green = Color.green(pixel)
            val blue = Color.blue(pixel)
            if (red >= 175 && green >= 135 && blue <= 125 && red > green && green > blue * 1.2f) {
                yellowPixels++
                if (yellowPixels >= 8) return true
            }
        }
        return false
    }

    /** Atualiza o contador a partir do próximo número de luta reconhecido na faixa do título. */
    private fun applyFightNumber(nextRound: Int): Int? {
        if (nextRound !in 1..13) return null
        val completed = FightProgress.completedBefore(nextRound) ?: return null
        if (completed != fights) {
            fights = completed
            say("Lobby indica a próxima luta $nextRound; lutas concluídas: $fights")
        }
        return nextRound
    }

    /** Consome uma leitura visual pronta mesmo depois que o lobby já foi deixado para começar a luta. */
    private fun consumeLobbyNumberResult(): Int? {
        val number = lobbyImageRound?.takeIf { now() - lobbyImageRoundAt in 0L..FIGHT_NUMBER_SCAN_MS } ?: return null
        val applied = applyFightNumber(number) ?: return null
        fightNumberWaitStartedAt = 0L
        return applied
    }

    /** Extrai apenas o algarismo da imagem do topo; a tela já foi classificada como lobby pelo fluxo principal. */
    private fun startLobbyNumberVision(seedFrame: Bitmap) {
        if (lobbyNumberVisionJob?.isActive == true ||
            (lobbyNumberScanStartedAt != 0L && now() - lobbyNumberScanStartedAt in 0L..FIGHT_NUMBER_SCAN_MS)
        ) return
        lobbyImageRound = null
        lobbyImageRoundAt = 0L
        // Guarda a faixa do título no instante em que o lobby é reconhecido. O leitor usa
        // somente esse retângulo em cada quadro novo, sem recapturar/OCRizar a tela inteira.
        val seedRegion = FightNumberVision.captureTitleRegion(seedFrame) ?: return
        lobbyNumberScanStartedAt = now()
        val deadline = now() + FIGHT_NUMBER_SCAN_MS
        lobbyNumberVisionJob = scope.launch(Dispatchers.Default) {
            val votes = HashMap<Int, Int>()
            var lastFrame: Bitmap? = null
            var useSeed = true
            try {
                saveDebug(seedRegion, "lobby_numero_roi")
                while (isActive && !paused && now() < deadline) {
                    val frame = if (useSeed) seedFrame else {
                        val captured = cap.latestFrame()
                        val fresh = captured?.first
                        if (fresh == null || fresh === lastFrame) {
                            delay(15L)
                            continue
                        }
                        fresh
                    }
                    useSeed = false
                    lastFrame = frame
                    val region = if (frame === seedFrame) seedRegion else FightNumberVision.captureTitleRegion(frame)
                    if (region != null) {
                        try {
                            val number = FightNumberVision.readTitleRegion(region)
                            if (number != null) votes[number] = (votes[number] ?: 0) + 1
                            val leader = votes.maxByOrNull { it.value }
                            val runnerUp = votes.asSequence().filter { it.key != leader?.key }.maxOfOrNull { it.value } ?: 0
                            // Voto acumulado em quadros novos: exige cinco leituras e margem de três,
                            // tolerando quadros sem dígito e evitando trocar 2 por 9 num palpite isolado.
                            if (leader != null && leader.value >= 5 && leader.value - runnerUp >= 3) {
                                if (lobbyImageRound != leader.key) {
                                    android.util.Log.d("Brain", "Número da próxima luta ${leader.key} confirmado por ${leader.value} quadros do recorte")
                                }
                                lobbyImageRound = leader.key
                                lobbyImageRoundAt = now()
                            }
                        } finally {
                            if (region !== seedRegion && !region.isRecycled) region.recycle()
                        }
                    }
                    delay(80L)
                }
            } finally {
                if (!seedRegion.isRecycled) seedRegion.recycle()
            }
        }
    }

    private fun stopLobbyNumberVision() {
        lobbyNumberVisionJob?.cancel()
        lobbyNumberVisionJob = null
        lobbyImageRound = null
        lobbyImageRoundAt = 0L
        lobbyNumberScanStartedAt = 0L
    }

    private suspend fun menuTick(
        bmp: Bitmap,
        g: BotAccessibilityService,
        probe: Boolean = false,
        forceFullRead: Boolean = false,
    ) {
        trying(if (last == null) "Procurando Home e Sobrevivente" else "Lendo menu")
        // Após Sobrevivente, usa OCR de meia tela (onde ficam o título e o botão da equipe). Isso encurta a leitura
        // durante a transição; se não aparecer em 5 s, volta automaticamente ao OCR completo normal.
        val s = if (forceFullRead) {
            text.read(bmp)
        } else if (now() < team1ExpectedUntil && now() < team1ProbeUntil) {
            val quick = text.read(bmp, 0f, 0f, 1f, 0.50f)
            if (quick.has("CRIE SUA EQUIPE")) {
                createInitialTeam(g)
                return
            }
            trying("Aguardando a tela da equipe 1")
            delay(60)
            return
        } else if (now() < menuPrepUntil && now() < menuPrepProbeUntil) {
            val prep = menuPrep
            val quick = when (prep) {
                MenuPrep.CONTINUAR -> text.read(bmp, 0.20f, 0.68f, 0.90f, 1f)
                MenuPrep.LOBBY_SOBREVIVENCIA -> text.read(bmp, 0.28f, 0.25f, 0.98f, 0.98f)
                null -> text.read(bmp)
            }
            val targetFound = when (prep) {
                MenuPrep.CONTINUAR -> quick.find("CONTINUAR", yMin = 0.75f) != null
                MenuPrep.LOBBY_SOBREVIVENCIA -> quick.find("LUTAR", 0.45f, 0.78f, 0.30f, 0.65f) != null ||
                    quick.find("REPETIR", 0.45f, 0.78f, 0.30f, 0.65f) != null ||
                    (quick.find("EQUIPE", yMin = 0.7f) != null && quick.find("RECEBER", yMin = 0.7f) != null)
                null -> true
            }
            if (targetFound) {
                menuPrep = null
                menuPrepUntil = 0L
                menuPrepProbeUntil = 0L
                quick
            } else {
                trying(when (prep) {
                    MenuPrep.CONTINUAR -> "Aguardando a tela CONTINUAR"
                    MenuPrep.LOBBY_SOBREVIVENCIA -> "Aguardando o lobby da Sobrevivência"
                    null -> "Lendo menu"
                })
                delay(60)
                return
            }
        } else {
            text.read(bmp)
        }
        val avancar = s.find("AVANCAR", yMin = 0.7f)
        val continuar = s.find("CONTINUAR", yMin = 0.75f)
        // Modais e avisos podem ter títulos diferentes. O botão FECHAR na faixa inferior basta;
        // se o OCR da tela inteira não o localizar, relê essa faixa em maior escala.
        val fechar = s.find("FECHAR", yMin = 0.75f)
            ?: text.read(bmp, 0.15f, 0.78f, 0.85f, 0.99f, maxWidth = 2048, scaleUp = 1.5f)
                .find("FECHAR", yMin = 0.78f)
        val recompensa = s.find("ACEITAR", yMin = 0.35f)
            ?: s.find("COLETAR", yMin = 0.35f)
            ?: s.find("RESGATAR", yMin = 0.35f)
        // O botão grande do lobby se chama LUTAR e, depois da troca de time (ou de uma run repetida), REPETIR: mesmo lugar, mesma função.
        val lutar = s.find("LUTAR", 0.45f, 0.78f, 0.30f, 0.65f) ?: s.find("REPETIR", 0.45f, 0.78f, 0.30f, 0.65f)
        val receber = s.find("RECEBER", yMin = 0.7f)
        val equipe = s.find("EQUIPE", yMin = 0.7f)
        val sobrev = s.find("SOBREVIVENTE", yMin = 0.7f)
        // O Play pode ser retomado já no meio da troca. O OCR completo às vezes perde o título no topo,
        // então consulta a região superior direita antes de classificar a tela como desconhecida.
        val replacement = replacementScreen(s) || replacementScreen(
            text.read(bmp, 0.50f, 0f, 0.95f, 0.48f)
        )
        val ghostZone = isGhostZone(s, bmp)
        val nextProgressButton = avancar ?: continuar ?: fechar ?: recompensa
        if (!ghostZone && nextProgressButton != null) ghostZoneSwipeSent = false

        when {
            replacement -> {
                trying("Retomando a substituição de personagem")
                say("Retomando a troca que já estava aberta...")
                showUi(false)
                val err = try {
                    guardOn()
                    swap.run(g)
                } finally {
                    showUi(true)
                    guardOff()
                }
                if (err == null) {
                    team = 2
                    deadVotes = 0
                    say("Substituição concluída. Seguindo a luta.")
                } else if (!isPaused) {
                    say("$err. Vou tentar retomar a substituição.")
                    delay(800L)
                }
            }
            avancar != null -> {
                enter(Sc.AVANCAR)
                tapMenuVerified(bmp, g, avancar, sourceStillVisible = { it.find("AVANCAR", yMin = 0.7f) != null })
            }
            ghostZone && ghostZoneSwipeSent -> {
                enter(Sc.ZONA_FANTASMA)
                trying("Arrasto da Zona Fantasma já enviado; aguardando a próxima tela")
                delay(120L)
            }
            ghostZone -> {
                enter(Sc.ZONA_FANTASMA)
                movePastGhostZone(bmp, g)
            }
            ghostZoneSwipeSent && nextProgressButton == null -> {
                trying("Arrasto da Zona Fantasma já enviado; aguardando a tela de resultado")
                delay(120L)
            }
            // Confirmação do "Parar e receber": só age se reconhecer o texto de aviso (não existe EQUIPE aqui).
            receber != null && equipe == null &&
                (s.has("OPTAR") || s.has("SAIR DO MODO") || s.has("TODAS AS RECOMPENSAS")) -> {
                enter(Sc.CONFIRMA)
                tapMenuVerified(
                    bmp, g, receber,
                    sourceStillVisible = { it.find("RECEBER", yMin = 0.7f) != null },
                    destinationVisible = { it.hasAny("RECOMPENSAS RECEBIDAS", "VOLTAR AO MENU", "CONTINUAR") },
                )
                stopAfter = true
            }
            fechar != null -> {
                enter(Sc.FECHAR)
                tapMenuVerified(bmp, g, fechar, sourceStillVisible = { it.find("FECHAR", yMin = 0.75f) != null })
            }
            continuar != null -> {
                enter(Sc.CONTINUAR)
                tapMenuVerified(bmp, g, continuar, sourceStillVisible = { it.find("CONTINUAR", yMin = 0.75f) != null })
            }
            recompensa != null -> {
                trying("Continuando pela tela de recompensa")
                say("Tela de recompensa reconhecida: ${recompensa.text}. Continuando.")
                tapMenuVerified(bmp, g, recompensa, sourceStillVisible = {
                    it.find("ACEITAR", yMin = 0.35f) != null || it.find("COLETAR", yMin = 0.35f) != null ||
                        it.find("RESGATAR", yMin = 0.35f) != null
                })
            }
            // A captura de vitória pode aparecer antes do botão AVANÇAR. Reconhece o resultado e espera o botão sem continuar o combo.
            s.has("VITORIA", yMax = 0.28f) -> {
                enter(Sc.AVANCAR)
                trying("Vitória reconhecida: aguardando AVANÇAR")
                delay(250)
            }
            // Se o bot for iniciado nos detalhes ou no seletor de equipamentos, volta pelo botão VOLTAR/CANCELAR
            // até o lobby. Assim ele não fica preso numa tela cuja equipe/personagem atual não dá para inferir com segurança.
            s.has("CLASSIFICADO") || s.has("PONTUACAO") ||
                (s.has("EQUIPAMENTO") && s.hasAny("SUPORTE", "MELHORIAS", "NIVEL ATUAL", "CRITICO")) -> {
                enter(if (s.has("CLASSIFICADO") || s.has("PONTUACAO")) Sc.EQUIPAMENTO else Sc.DETALHE)
                trying("Retomando pelo seletor de equipamentos")
                say("Iniciei na tela de equipamento; voltando ao lobby para continuar a Sobrevivência.")
                showUi(false)
                try {
                    guardOn()
                    if (swap.recoverEquipmentToLobby(g)) say("Saí da tela de equipamento; vou continuar pela tela atual.")
                    else say("Ainda não consegui sair do equipamento; vou reler e tentar de novo.")
                } finally {
                    showUi(true)
                    guardOff()
                }
            }
            survivalLobbyCue(s, bmp) || receber != null && equipe != null ->
                lobby(bmp, g, lutar, receber)
            sobrev != null && s.hasAny("BATALHA", "COLECAO", "LOJA") -> {
                enter(Sc.HOME)
                if (stopAfter) { say("Ciclo terminado."); paused = true }
                else {
                    guardOn()
                    tapMenuVerified(bmp, g, sobrev, sourceStillVisible = {
                        it.find("SOBREVIVENTE", yMin = 0.7f) != null && it.hasAny("BATALHA", "COLECAO", "LOJA")
                    }, destinationVisible = { it.has("CRIE SUA EQUIPE") })
                }
            }
            !guarded && receber == null && !survivalLobbyCue(s, bmp) && rouletteScreenRecognized(s) -> {
                spinWheel(bmp, g, RoulettePermit.SCREEN_RECOGNIZED)
            }
            s.has("CRIE SUA EQUIPE") -> {
                createInitialTeam(g)
            }
            else -> {
                if (probe) {
                    // Na saída da luta, o OCR geral pode não ler o texto cortado da roleta. Consulta a faixa do topo
                    // em alta frequência enquanto essa transição estiver armada; sem confirmação, não faz gesto algum.
                    if (rouletteExpected() && !guarded && receber == null && !survivalLobbyCue(s, bmp)) {
                        val top = text.read(bmp, 0.15f, 0f, 0.85f, 0.32f)
                        if (roulettePartialCue(top) || roulettePartialCue(s) || rouletteVisualCue(bmp)) {
                            spinWheel(bmp, g, RoulettePermit.LUTAR_PREINIT)
                        }
                    }
                    return   // tela não reconhecida = continua em combate
                }
                if (stopAfter) {
                    enter(Sc.DESCONHECIDA); unknown++
                    if (tryRecognizeJokerScreen(bmp, g, s)) { delay(250); return }
                    coringa(bmp, g, s)
                } else {
                    // A leitura da faixa superior para roleta só roda se LUTAR/REPETIR armou esse fluxo.
                    val top = if (rouletteExpected() && !guarded && receber == null && !survivalLobbyCue(s, bmp))
                        text.read(bmp, 0.15f, 0f, 0.85f, 0.32f) else null
                    if (top != null && (roulettePartialCue(top) || roulettePartialCue(s) || rouletteVisualCue(bmp))) {
                        spinWheel(bmp, g, RoulettePermit.LUTAR_PREINIT)
                    } else {
                        enter(Sc.DESCONHECIDA)
                        unknown++
                        if (unknown == 1) {
                            saveDebug(bmp, "desconhecida")
                            Session.inc("tela_desconhecida")
                            say("Tela desconhecida")
                        }
                        // Tela desconhecida: NÃO gira a roleta às cegas. Só continua lendo (OCR geral + faixa de cima) a cada volta e age
                        // normalmente assim que reconhecer a tela. Se ficar tempo demais sem reconhecer, pausa (abaixo).
                        if (unknown > 120 && unknown % 120 == 0) {
                            saveDebug(bmp, "desconhecida_recuperacao")
                            say("Tela ainda desconhecida; tentando reconhecer de novo.")
                        }
                        if (tryRecognizeJokerScreen(bmp, g, s)) { delay(250); return }
                    }
                }
                delay(250)
            }
        }
        delay(60)
    }

    /** A tela de condições da Zona Fantasma avança com um arrasto da direita para a esquerda. */
    private suspend fun movePastGhostZone(source: Bitmap, g: BotAccessibilityService) {
        val frame = cap.latest() ?: source
        trying("Deslizando para sair da Zona Fantasma")
        val sent = g.swipe(frame.width * 0.88f, frame.height * 0.52f,
            frame.width * 0.42f, frame.height * 0.52f, 260L)
        if (!sent) {
            delay(200L)
            return
        }
        // Não repete o gesto enquanto o OCR ainda reconhece a tela antiga: isso pode
        // atingir a animação de transição e trazer a navegação de volta.
        ghostZoneSwipeSent = true
        trying("Aguardando a transição da Zona Fantasma para AVANÇAR")
    }

    private suspend fun createInitialTeam(g: BotAccessibilityService) {
        enter(Sc.EQUIPE_VAZIA)
        trying("Montando a equipe 1")
        say("Montando o time 1...")
        showUi(false)
        val err = try { guardOn(); delay(100); swap.createTeam1(g) } finally { showUi(true); guardOff() }
        if (err == null) say("Time 1 pronto (personagens e equipamentos). Seguindo.")
        else {
            say("$err. Vou reler a tela e tentar continuar.")
            last = null
            deadVotes = 0
            delay(1000)
        }
    }

    /** Roleta: arrasto rápido para a esquerda (a seta do jogo aponta para a esquerda). */
    private suspend fun spinSwipe(bmp: Bitmap, g: BotAccessibilityService): Boolean =
        g.swipe(bmp.width * 0.74f, bmp.height * 0.62f, bmp.width * 0.20f, bmp.height * 0.62f, 200)

    private suspend fun spinWheel(bmp: Bitmap, g: BotAccessibilityService, permit: RoulettePermit) {
        if (permit == RoulettePermit.LUTAR_PREINIT && !rouletteExpected()) return
        enter(Sc.ROLETA)
        trying("Girando a roleta")
        if (spinDebug < 5) { saveDebug(bmp, "roleta_disparou"); spinDebug++ }   // para conferir se a roleta disparou numa tela que não era a dela
        val first = spinSwipe(bmp, g)
        // Confirma o estado depois do primeiro gesto; só tenta de novo se a roleta ainda estiver visível.
        delay(700)
        val afterFirst = cap.latest()
        val inCombat = afterFirst?.let { b ->
            val sn = Heur.snap(b)
            try { sn.isCombat() } finally { sn.release() }
        } ?: false
        val stillWheel = afterFirst?.let { b ->
            val freshText = text.read(b)
            !survivalLobbyCue(freshText) &&
                (rouletteScreenRecognized(freshText) || roulettePartialCue(freshText) || rouletteVisualCue(b))
        } ?: false
        val second = if (inCombat || !stillWheel) false else spinSwipe(afterFirst!!, g)
        val ok = first || second
        // Espera o giro acabar, mas sai assim que o combate aparecer (antes esperava 4,5 s fixos).
        val limit = now() + if (ok) 4500 else 1200
        while (currentCoroutineContext().isActive && now() < limit) {
            delay(150)
            val b = cap.latest() ?: continue
            val s = Heur.snap(b)
            val c = try { s.isCombat() } finally { s.release() }
            if (c) break
        }
    }

    /**
     * O anel vermelho brilhante do botão grande (LUTAR/REPETIR) está na tela? Reserva para quando o leitor de texto não lê o nome do
     * botão: sem isto o bot achava que o time tinha morrido (no lobby de time morto não existe esse botão). Olha só a região do anel
     * (x 0,57–0,70, y 0,33–0,60), longe dos X vermelhos das cartas.
     */
    private fun ringVisible(bmp: Bitmap): Boolean {
        val x0 = (0.57f * bmp.width).toInt(); val x1 = (0.70f * bmp.width).toInt()
        val y0 = (0.33f * bmp.height).toInt(); val y1 = (0.60f * bmp.height).toInt()
        val hsv = FloatArray(3)
        var n = 0; var hit = 0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                Color.colorToHSV(bmp.getPixel(x, y), hsv)
                n++
                if ((hsv[0] < 12f || hsv[0] > 348f) && hsv[1] > 0.55f && hsv[2] > 0.75f) hit++
                x += 10
            }
            y += 10
        }
        return n > 0 && hit.toDouble() / n > 0.02
    }

    /**
     * O X VERMELHO no centro do botão grande? É o que aparece no lugar de LUTAR quando o time inteiro morreu (o botão fica com um X em vez
     * do texto). Valida a morte do time. Olha o miolo do botão (x 0,575–0,64, y 0,38–0,56): X = muito vermelho vivo e quase nenhum
     * branco; LUTAR/REPETIR tem letras brancas grandes ali. Diferente do anel, que é vermelho nos dois casos (por isso o anel sozinho
     * confundia o botão de X com o de lutar).
     */
    private fun deadX(bmp: Bitmap): Boolean {
        val x0 = (0.575f * bmp.width).toInt(); val x1 = (0.64f * bmp.width).toInt()
        val y0 = (0.38f * bmp.height).toInt(); val y1 = (0.56f * bmp.height).toInt()
        val hsv = FloatArray(3)
        var n = 0; var red = 0; var white = 0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                Color.colorToHSV(bmp.getPixel(x, y), hsv)
                n++
                if ((hsv[0] < 12f || hsv[0] > 348f) && hsv[1] > 0.6f && hsv[2] > 0.7f) red++
                if (hsv[1] < 0.25f && hsv[2] > 0.85f) white++
                x += 6
            }
            y += 6
        }
        return n > 0 && red.toDouble() / n > 0.06 && white.toDouble() / n < 0.02
    }

    /**
     * A CAVEIRA branca sobre as 3 cartas do time (a carta morta fica com caveira + X por cima). Segundo validador de "time morto",
     * independente do X do botão central. Para cada carta olha uma caixa no centro da carta (x 32–68% da largura da carta,
     * y 0,396–0,535 da tela): a caveira enche ~35% dela de branco, e as faixas logo acima e abaixo ficam sem branco (~0%). Só vale
     * se as TRÊS cartas têm a caveira: o time inteiro morreu. Calibrado no print do lobby com o time morto (brancoCaixa 0,34–0,36).
     * Cartas vivas mostram a arte do personagem, sem um bloco branco isolado nesse ponto.
     */
    private fun deadCards(bmp: Bitmap): Boolean {
        val cardX = floatArrayOf(0.069f, 0.227f, 0.386f)   // início de cada carta (proporção da largura)
        val cardW = 0.142f
        val hsv = FloatArray(3)
        fun whiteFrac(x0: Int, x1: Int, y0: Int, y1: Int): Double {
            var n = 0; var wh = 0
            var y = y0
            while (y < y1) {
                var x = x0
                while (x < x1) {
                    Color.colorToHSV(bmp.getPixel(x, y), hsv)
                    n++
                    if (hsv[1] < 0.30f && hsv[2] > 0.80f) wh++
                    x += 4
                }
                y += 4
            }
            return if (n == 0) 0.0 else wh.toDouble() / n
        }
        for (cx in cardX) {
            val x0 = ((cx + 0.32f * cardW) * bmp.width).toInt()
            val x1 = ((cx + 0.68f * cardW) * bmp.width).toInt()
            val inside = whiteFrac(x0, x1, (0.396f * bmp.height).toInt(), (0.535f * bmp.height).toInt())
            val above = whiteFrac(x0, x1, (0.28f * bmp.height).toInt(), (0.375f * bmp.height).toInt())
            val below = whiteFrac(x0, x1, (0.549f * bmp.height).toInt(), (0.597f * bmp.height).toInt())
            if (inside < 0.20 || above > 0.05 || below > 0.05) return false
        }
        return true
    }

    private suspend fun lobby(
        bmp: Bitmap,
        g: BotAccessibilityService,
        lutarTxt: Word?,
        receber: Word?,
    ) {
        // VALIDADORES DE TIME MORTO (dois, independentes): o X vermelho no botão central e a caveira+X nas 3 cartas.
        // Se o texto do botão não foi lido mas o anel vermelho está lá, o time está vivo: toca no centro do botão (x ~0,61 / y ~0,47).
        // EXCETO se os dois validadores mostram a morte: aí o anel é do botão de time morto, não de LUTAR.
        val xBtn = deadX(bmp)
        val xCards = deadCards(bmp)
        val xDead = xBtn || xCards
        // Os DOIS sinais juntos são prova forte: nesse caso um "LUTAR"/"REPETIR" lido pelo OCR é engano (ex.: texto de outra região).
        val strongDead = xBtn && xCards
        // O anel vermelho é evidência positiva do botão repetível. Um X vermelho isolado pode vir do brilho do
        // próprio anel; só o par de validadores de derrota veta o fallback visual.
        val visibleRing = ringVisible(bmp)
        var round: Int? = null
        val buttonLabel = lutarTxt?.let { if (TextVision.norm(it.text).contains("REPETIR")) "REPETIR" else "LUTAR" }
        if (!strongDead && (buttonLabel != null || visibleRing)) enter(Sc.LOBBY_VIVO)
        // O leitor começa ao reconhecer o lobby, não espera a classificação/leitura do botão.
        if (!strongDead) startLobbyNumberVision(bmp)
        if (!strongDead && (buttonLabel != null || visibleRing)) {
            if (fightNumberWaitStartedAt == 0L) fightNumberWaitStartedAt = now()
            round = consumeLobbyNumberResult()
        } else if (strongDead) {
            fightNumberWaitStartedAt = 0L
            stopLobbyNumberVision()
        }
        val start = LobbyDecision.fightStart(buttonLabel, visibleRing, strongDead, round)
        // PARAR E RECEBER é independente da leitura do número; respeita a meta sem aguardar o leitor paralelo.
        if (cfg.fightTarget > 0 && fights >= cfg.fightTarget) {
            deadVotes = 0
            trying("Meta atingida: parando e recebendo")
            if (receber == null) {
                trying("Meta atingida; aguardando identificar PARAR E RECEBER")
                delay(200)
                return
            }
            say("Meta de lutas atingida: parar e receber")
            tapW(g, receber, bmp)
            delay(900)
            return
        }
        if (start != null && round == null) {
            if (fightNumberWaitStartedAt == 0L) fightNumberWaitStartedAt = now()
            val waitedMs = now() - fightNumberWaitStartedAt
            if (waitedMs < FIGHT_NUMBER_PRESTART_MS) {
                trying("Tentando ler o número por até 0,5 s antes de ${start.label}")
                delay(minOf(50L, FIGHT_NUMBER_PRESTART_MS - waitedMs))
                return
            }
            // O contador ainda pode ser atualizado pelo leitor paralelo durante 20 s; o toque nunca espera mais que 0,5 s.
            trying("Iniciando ${start.label}; leitura do número continua em paralelo")
        } else {
            fightNumberWaitStartedAt = 0L
        }
        val lutar = when {
            start == null -> null
            lutarTxt != null -> lutarTxt
            else -> Word(start.label, 0.61f, 0.47f, 0.2f, 0.2f)
        }
        if (lutar != null) {
            deadVotes = 0
            enter(Sc.LOBBY_VIVO)
            val label = start!!.label
            trying("$label reconhecido; iniciando luta${round?.let { " $it" } ?: " (número não lido)"}")
            tapMenuVerified(bmp, g, lutar, sourceStillVisible = { observed ->
                survivalLobbyCue(observed, cap.latest() ?: bmp)
            })
        } else {
            // Sem o botão LUTAR: confirma por 3 pontos antes de concluir "time morto". Cada validador (X do botão, caveira nas cartas)
            // vale 2; os dois juntos fecham na 1ª leitura (4 pontos). Sem nenhum, cada leitura vale 1 (precisa de 3 seguidas).
            if (xDead && deadVotes == 0) saveDebug(bmp, "time_morto_x")
            deadVotes += (if (xBtn) 2 else 0) + (if (xCards) 2 else 0)
            if (!xDead) deadVotes += 1
            if (deadVotes >= 3) {
                enter(Sc.LOBBY_MORTO)
                if (team == 1) {
                    trying("Equipe 1 derrotada: preparando equipe 2")
                    Session.inc("time_morto")
                    say("Time 1 morreu. Trocando para o time 2...")
                    showUi(false)
                    var err: String? = "iniciando troca"
                    try {
                        while (err != null && !paused) {
                            guardOn()
                            err = try {
                                delay(700)
                                swap.run(g)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                android.util.Log.e("Brain", "Falha durante a troca; tentando novamente", e)
                                "Erro ${e.javaClass.simpleName} durante a troca"
                            }
                            if (err != null && !paused) {
                                say("$err. Tentando continuar a troca...")
                                delay(1200)
                            }
                        }
                    } finally { showUi(true); guardOff() }
                    if (err == null) {
                        team = 2
                        deadVotes = 0
                        say("Time 2 escolhido. Seguindo a luta.")
                    } else if (paused) {
                        say("Troca interrompida pela pausa manual.")
                    }
                } else {
                    say("Time $team morreu. Fim do ciclo. Pausado.")
                    paused = true
                }
            }
            delay(400)
        }
    }

    /** Só aceita/recolhe quando o OCR localiza um botão de ação. */
    private suspend fun coringa(bmp: Bitmap, g: BotAccessibilityService, s: Screen, faceConfirmed: Boolean = false) {
        val ok = listOf("ACEITAR", "COLETAR", "RESGATAR", "CONTINUAR", "RECEBER")
            .firstNotNullOfOrNull { s.find(it, yMin = 0.4f) }
        if (ok != null) { tapW(g, ok, bmp); delay(1000); return }
        trying(if (faceConfirmed) "Tela do Coringa reconhecida; aguardando um botão seguro" else "Recompensa não reconhecida; aguardando localizar um botão")
    }

    /** Depois de 3 s sem classificar a tela, procura a referência da grande face do Coringa. */
    private suspend fun tryRecognizeJokerScreen(bmp: Bitmap, g: BotAccessibilityService, s: Screen): Boolean {
        if (unknownSince == 0L || now() - unknownSince < 3000L || now() - lastJokerProbeAt < 500L) return false
        lastJokerProbeAt = now()
        val score = JokerScreenVision.score(bmp) ?: return false
        if (score < 0.68) return false
        if (debugCurrentScreen != "Tela do Coringa") {
            saveDebug(bmp, "joker_tela_reconhecida")
            say("Tela do Coringa reconhecida pela face grande; procurando botão seguro.")
        }
        debugCurrentScreen = "Tela do Coringa"
        coringa(bmp, g, s, faceConfirmed = true)
        return true
    }

    // ---------------- Combate ----------------
    private suspend fun combatTick(bmp: Bitmap, snap: Snap, g: BotAccessibilityService) {
        if (paused) return
        enter(Sc.COMBATE)
        val w = bmp.width
        val h = bmp.height

        // Evento do minigame: OCR ou forma visual confirmada após qualquer poder. O percentual de dano não participa da decisão.
        scanEvent(bmp)
        val queuedKind = queuedMiniKind
        val ev = evScreen?.takeIf { now() - evAt in 0L..1500L }
        val textKind = ev?.let(::miniOf)
        val visualKind = visualMiniKind?.takeIf { now() - visualMiniAt in 0L..1200L }
        // Texto ou movimento da agulha identifica pingue-pongue; formas estáveis resolvem seta/bolinha sem depender do OCR.
        val kind = queuedKind ?: if (textKind == MiniGameKind.PING_PONG) textKind else visualKind ?: textKind
        // Um segundo tipo diferente pode chegar logo após o executor acabar; não o descarte pelo bloqueio do primeiro.
        val isQueued = queuedKind != null
        if (kind != null && (isQueued || now() >= evBlockUntil || kind != lastCompletedMiniKind)) {
            android.util.Log.d("Brain", "Minigame confirmado: $kind (${if (textKind == kind) "OCR" else "forma visual"})")
            if (isQueued) queuedMiniKind = null
            evScreen = null
            visualMiniKind = null
            visualCandidateKind = null
            lastCompletedMiniKind = null
            miniClassificationUntil = 0L
            miniNow = kind.name
            debugCurrentScreen = when (kind) {
                MiniGameKind.PING_PONG -> "Minigame: ping pong"
                MiniGameKind.SETA -> "Minigame: seta"
                MiniGameKind.TOQUE -> "Minigame: bolinha"
                MiniGameKind.BARRA -> "Minigame: barra"
            }
            trying("Executando minigame ${kind.name.lowercase()}")
            activeMiniKind = kind
            watcherHold = true
            val acted: Boolean = try {
                when (CombatDecision.minigameRoute(kind)) {
                    MiniGameRoute.PING_PONG -> { say("Minigame: ping pong"); pingPong(g, w, h) }
                    MiniGameRoute.ARROW_SWIPE -> { say("Minigame: seta"); swipeEvent(g) }
                    MiniGameRoute.TOUCH_SHAPE -> touchGame(g, w, h, preferBar = false)
                    MiniGameRoute.BAR_SHAPE -> {
                        if (evDebug < 3) { saveDebug(bmp, "evento_barra"); evDebug++ }
                        touchGame(g, w, h, preferBar = true)
                    }
                }
            } finally {
                watcherHold = false; miniNow = ""; activeMiniKind = null
                debugCurrentScreen = "Combate"
            }
            if (paused) return
            Session.inc("mini_${kind.name}_" + if (acted) "ok" else "falso")
            lastCompletedMiniKind = kind
            evBlockUntil = when {
                queuedMiniKind != null -> 0L
                !acted -> now() + 3000
                kind == MiniGameKind.PING_PONG -> 0L
                else -> now() + 400
            }
            return
        }

        // Gatilho pela FORMA (só a barra de encher), para quando o texto do evento já sumiu ou o OCR não leu: círculo pequeno
        // + barra vertical. A cada ~0,3 s. A seta do PASSE O DEDO NÃO dispara por forma: brilhos azuis do cenário e dos
        // personagens (ex.: Batman) eram lidos como seta e interrompiam o combo; ela só começa pelo TEXTO do evento.
        // CONFIRMAÇÃO: um quadro só não basta (brilhos de efeito imitam círculo + faixa clara e disparavam o spam no meio da luta).
        // Só vira minigame se a forma aparecer 2 leituras seguidas (<0,7 s entre elas) praticamente no mesmo ponto; o minigame de
        // verdade fica vários segundos na tela, o falso some. Enquanto não confirma, o combo segue normal.
        // A deteccao da forma agora roda no vigia (watchBar), em paralelo; aqui so se consome a barra ja confirmada.
        val bc = barConfirmed
        if (bc != null && cfg.barGame && now() - barConfirmedAt < 800 && now() >= evBlockUntil) {
            miniClassificationUntil = 0L
            barConfirmed = null
            if (barDebug < 3) { saveDebug(bmp, "barra_ok"); barDebug++ }
            say("Minigame: barra")
            miniNow = "BARRA"
            debugCurrentScreen = "Minigame: barra"
            // O rótulo OCR pode continuar dizendo TOQUE RÁPIDO enquanto a forma confirma que é a barra.
            activeMiniKind = evScreen?.let(::miniOf) ?: MiniGameKind.BARRA
            watcherHold = true
            Session.inc("mini_BARRA_forma")
            try { mash(g, w, h, bc) } finally {
                watcherHold = false; miniNow = ""; activeMiniKind = null
                debugCurrentScreen = "Combate"
            }
            lastCompletedMiniKind = MiniGameKind.BARRA
            evBlockUntil = if (queuedMiniKind != null) 0L else now() + 1500
            return
        }

        // A pausa fixa após o poder é curta; OCR/forma seguem sendo lidos pelo vigia em paralelo,
        // e o fluxo acima entra no executor assim que um minigame é confirmado.
        if (now() < miniClassificationUntil) {
            trying("Confirmando o poder e identificando o minigame")
            delay(15L)
            return
        }
        miniClassificationUntil = 0L
        if (debugCurrentScreen == "Lendo minigame" && now() >= evWindowUntil) debugCurrentScreen = "Combate"

        val th = cfg.powerPct / 100.0
        val v3 = snap.slotV(3); val v2 = snap.slotV(2); val v1 = snap.slotV(1)
        val p3 = snap.slotPink(3); val p2 = snap.slotPink(2); val p1 = snap.slotPink(1)
        val pinkTh = 0.04
        if (now() - lastInfo > 1000) updateCombatStatus()
        val x3 = snap.slotBlocked(3); val x2 = snap.slotBlocked(2); val x1 = snap.slotBlocked(1)   // X vermelho = poder indisponível
        val c3 = !x3 && (p3 > pinkTh || v3 > th)
        val c2 = !x2 && (p2 > pinkTh || v2 > th)
        val c1 = !x1 && (p1 > pinkTh || v1 > th)
        // Política única: mesma prioridade e trava para a leitura local e para a percepção em paralelo.
        val powerRead = PowerObservation(c3, c2, c1, x3, x2, x1)
        if (useReadyPower(powerRead, g, w, h)) return
        combo(g, w, h)
    }

    private suspend fun useReadyPower(reading: PowerObservation, g: BotAccessibilityService, w: Int, h: Int): Boolean {
        if (paused) return false
        val slot = powerPolicy.select(reading, powerTimerNow()) ?: return false
        perceived = null
        var scanArmed = false
        trying("Usando poder ${slot.number}; lendo minigame")
        // Qualquer especial pode abrir um minigame. Limpa sinais antigos antes do toque para
        // o OCR/forma só relacionarem o evento ao poder que acabou de ser enviado.
        evScreen = null
        evAt = 0L
        visualMiniKind = null
        visualCandidateKind = null
        lastEvCheck = 0L
        evAfter = now()
        evBlockUntil = 0L
        queuedMiniKind = null
        lastCompletedMiniKind = null
        barSeen = null
        barConfirmed = null
        var gestureSent = false
        var confirmationAfterMs = 0L
        var lastTapAt = 0L
        // Ultimate é enviada uma vez para não tocar repetidamente sobre o minigame que acabou de abrir.
        // Outros poderes mantêm as tentativas de confirmação existentes.
        val attempts = if (slot == PowerSlot.ULT) 1 else 3
        for (attempt in 0 until attempts) {
            val sent = g.tap(w * slot.xFraction, h * 0.905f)
            lastTapAt = now()
            if (sent) {
                gestureSent = true
                if (confirmationAfterMs == 0L) confirmationAfterMs = lastTapAt
                if (!scanArmed && CombatDecision.shouldArmMinigame(slot, gestureSent = sent)) {
                    evAfter = lastTapAt
                    markPower(slot)
                    miniClassificationUntil = lastTapAt + MINIGAME_CLASSIFICATION_GRACE_MS
                    debugCurrentScreen = "Lendo minigame"
                    scanArmed = true
                    if (slot == PowerSlot.ULT) break
                }
            }
            if (attempt < attempts - 1 && sent && confirmPowerConsumed(slot, lastTapAt, timeoutMs = 250L)) break
            if (attempt < attempts - 1) delay(25L)
        }
        if (gestureSent) miniClassificationUntil = lastTapAt + MINIGAME_CLASSIFICATION_GRACE_MS
        // Após o primeiro toque, mantém o combo interrompido por 50 ms; o vigia continua confirmando em paralelo.
        val resetsTimer = slot == PowerSlot.FIRST || slot == PowerSlot.SECOND
        if (gestureSent && resetsTimer && confirmingTimedPowerUse.compareAndSet(false, true)) {
            pendingPowerSlot = slot
            pendingPowerTapAt.set(confirmationAfterMs)
            scope.launch {
                try {
                    if (confirmPowerConsumed(slot, confirmationAfterMs)) {
                        confirmTimedPowerUse(confirmationAfterMs)
                    }
                } finally {
                    if (pendingPowerTapAt.compareAndSet(confirmationAfterMs, 0L)) pendingPowerSlot = null
                    confirmingTimedPowerUse.set(false)
                }
            }
        }
        // A leitura começa após o primeiro toque enviado; não reinicia a janela durante as tentativas de confirmação.
        if (!gestureSent) trying("Toque do poder não enviado; mantendo combo")
        return gestureSent
    }

    /**
     * Confirma o consumo pelo estado dos slots do jogador, no lado esquerdo da tela.
     * Aviso de minigame ou efeito visual do oponente não pode resetar o cronômetro.
     */
    private suspend fun confirmPowerConsumed(slot: PowerSlot, afterMs: Long, timeoutMs: Long = 1000L): Boolean {
        val deadline = now() + timeoutMs
        var lastFrameAt = 0L
        var spentFrames = 0
        while (!paused && now() < deadline) {
            val frame = perceived
            if (frame != null && frame.ts > afterMs && frame.ts > lastFrameAt) {
                lastFrameAt = frame.ts
                if (!frame.power.isReady(slot) || frame.power.isBlocked(slot)) {
                    spentFrames++
                    if (spentFrames >= 2) return true
                } else {
                    spentFrames = 0
                }
            }
            delay(15L)
        }
        return false
    }

    /** Consome a confirmação uma única vez quando o poder 1 ou 2 foi realmente usado. */
    private fun confirmTimedPowerUse(tapAt: Long) {
        if (tapAt > 0L && pendingPowerTapAt.compareAndSet(tapAt, 0L)) {
            val slot = pendingPowerSlot
            pendingPowerSlot = null
            if (slot == PowerSlot.FIRST || slot == PowerSlot.SECOND) {
                powerPolicy.recordAction(slot, powerTimerNow())
            }
        }
    }

    /**
     * ÚNICO lugar que decide qual minigame é, pelo texto do canto (a ordem importa):
     *  1) PING PONG (texto ARREMESSAR do jogo; seta que vai e volta) vem antes de tudo, para nunca virar o de arrastar;
     *  2) PASSE O DEDO (seta de arrastar);
     *  3) TOQUE RÁPIDO (bolinha ou barra: quem separa os dois é a FORMA, em touchGame);
     *  4) palavras soltas de "encher a barra", só na janela logo depois de usar um poder (senão dão falso positivo).
     * Os textos específicos valem sempre, porque também podem vir por um ícone na tela.
     */
    private fun miniOf(ev: Screen): MiniGameKind? =
        CombatDecision.minigame(ev, allowGenericBar = cfg.barGame && now() < evWindowUntil)

    /** Um segundo tipo confirmado durante a execução interrompe o minigame atual para executá-lo em seguida. */
    private fun chainedMiniGameReady(): Boolean {
        val event = evScreen?.takeIf { now() - evAt in 0L..1500L }
        val textKind = event?.let(::miniOf)
        val visualKind = visualMiniKind?.takeIf { now() - visualMiniAt in 0L..1200L }
        val kind = if (textKind == MiniGameKind.PING_PONG) textKind else visualKind ?: textKind ?: return false
        if (kind == activeMiniKind) return false
        queueChainedMiniGame(kind)
        return true
    }

    private fun queueChainedMiniGame(kind: MiniGameKind) {
        if (queuedMiniKind == null) {
            queuedMiniKind = kind
            android.util.Log.d("Brain", "Minigame encadeado guardado: $kind")
        }
    }

    /** Intervalo entre leituras do texto do evento: rápido logo depois de usar um poder (minigame provável), lento no resto. */
    // Dentro da janela, inicia nova leitura assim que a anterior termina e chega um quadro novo.
    private fun evGap(): Long = if (now() < evWindowUntil) 0L else 300L

    /** Lê só a faixa do evento em thread de trabalho, para não atrasar o ciclo do bot. */
    private fun scanEvent(bmp: Bitmap, capturedAt: Long = now()) {
        if (capturedAt < evAfter) return
        // Fora da janela iniciada pelo poder, o combo só consulta a carga dos poderes entre arrastos.
        // Mantém OCR durante um minigame ativo para identificar o próximo evento encadeado (ex.: seta -> ping pong).
        if (!CombatDecision.shouldScanMinigame(now() < evWindowUntil, watcherHold)) return
        if (now() - lastEvCheck < evGap()) return
        if (!evBusy.compareAndSet(false, true)) return   // uma leitura por vez (o vigia, o combo e a seta chamam isto)
        lastEvCheck = now()
        scope.launch(Dispatchers.Default) {
            try {
                // Recorte apenas da faixa do aviso, em resolução menor; preserva letras grandes e reduz o trabalho do OCR.
                val result = text.read(bmp, 0.48f, 0.08f, 0.98f, 0.36f, maxWidth = 512)
                if (capturedAt >= evAfter) {
                    val kind = miniOf(result)
                    if (kind != null && kind != activeMiniKind) {
                        // Uma leitura textual específica já confirma a instrução; os executores validam a forma antes de agir.
                        // Não exija uma segunda leitura: o aviso pode sumir durante a animação entre dois quadros OCR.
                        evScreen = result
                        evAt = capturedAt
                    }
                }
            } finally {
                evBusy.set(false)
            }
        }
    }

    /** Uma leitura válida após um poder interrompe cedo o combo para o combatTick executar o minigame. */
    private fun miniGameReadyAfterUlt(): Boolean {
        val allowedWindow = now() < evWindowUntil && now() >= evBlockUntil
        val eventReady = evScreen?.let { now() - evAt in 0L..1500L && miniOf(it) != null } == true
        val visualReady = visualMiniKind != null && now() - visualMiniAt in 0L..1200L
        val barReady = barConfirmed != null && now() - barConfirmedAt in 0L..800L
        return CombatDecision.shouldYieldComboForMinigame(allowedWindow, eventReady || visualReady, barReady)
    }

    /** Combo contínuo em ciclos de arrastos individuais; consulta poderes e minigames entre gestos. */
    private suspend fun combo(g: BotAccessibilityService, w: Int, h: Int) {
        trying("Executando combo")
        val th = cfg.powerPct / 100.0
        val cycleMs = cfg.comboCycleMs.coerceIn(300, 10_000).toLong()
        val requestedSwipes = cfg.comboSwipesPerCycle.coerceIn(1, 20)
        val requestedDuration = cfg.comboSwipeDurationMs.coerceIn(20, 500).toLong()
        // Se a configuração pedir mais tempo de gesto do que cabe no ciclo, reduz o número para
        // o máximo fisicamente possível; com os padrões (8 x 180 ms em 1,8 s), mantém os oito.
        val swipesPerCycle = minOf(requestedSwipes, (cycleMs / requestedDuration).toInt().coerceAtLeast(1))
        val duration = requestedDuration.coerceAtMost(cycleMs)
        val requestedInterval = cfg.comboSwipeIntervalMs.coerceIn(20, 2_000).coerceAtLeast(duration.toInt()).toLong()
        // O intervalo configurado é um teto. Calcula o máximo que deixa o último gesto terminar
        // dentro do ciclo: 1800 - 180 ms, distribuídos pelos 7 intervalos = 231 ms.
        val maxIntervalToFit = if (swipesPerCycle > 1) {
            ((cycleMs - duration) / (swipesPerCycle - 1)).coerceAtLeast(duration)
        } else requestedInterval
        val intervalMs = minOf(requestedInterval, maxIntervalToFit).coerceAtLeast(duration)
        var done = 0
        var cycleStartedAt = powerTimerNow()
        while (!paused) {
            val strokeStartedAt = powerTimerNow()
            val y = h * (0.40f + Random.nextFloat() * 0.30f)
            val distance = w * (0.28f + Random.nextFloat() * 0.08f) * 0.8f
            // O combo de combate sempre arrasta da direita para a esquerda.
            val x1 = w * (0.72f + Random.nextFloat() * 0.08f)
            val x2 = x1 - distance
            // Mantém um arrasto por gesto para poder interromper logo que algum poder fique pronto.
            // Se o Android cancelar o gesto, não repete o mesmo arrasto.
            val sent = g.swipe(x1, y, x2, y, duration)
            if (!sent) {
                if (paused) return
                say("O Android cancelou um arrasto; descartando só esse gesto e mantendo o combo.")
            } else {
                if (comboInterrupt(g, w, h, th)) return
            }
            // Uma tentativa cancelada também ocupa sua posição: descarta o gesto, sem repeti-lo.
            done++
            if (!sent && comboInterrupt(g, w, h, th)) return

            if (done % swipesPerCycle == 0) {
                // Não adiciona mais um intervalo depois do último gesto; só espera o fim do ciclo-alvo.
                val cycleRemaining = (cycleStartedAt + cycleMs - powerTimerNow()).coerceAtLeast(0L)
                if (cycleRemaining > 0 && waitComboPeriod(cycleRemaining, g, w, h, th)) return
                cycleStartedAt = powerTimerNow()
            } else {
                // Ritmo adaptativo: respeita o intervalo configurado quando cabe; senão encurta
                // apenas a pausa entre inícios para concluir o ciclo dentro do limite.
                val untilNext = strokeStartedAt + intervalMs
                val cadenceWait = (untilNext - powerTimerNow()).coerceAtLeast(0L)
                if (cadenceWait > 0 && waitComboPeriod(cadenceWait, g, w, h, th)) return
            }

        }
    }

    /**
     * Interrompe o ritmo para atender um poder; depois de um toque aceito na ult, também cede quando o evento é reconhecido.
     * Fora dessa janela, não consulta minigame entre arrastos.
     */
    private suspend fun comboInterrupt(g: BotAccessibilityService, w: Int, h: Int, th: Double): Boolean {
        if (miniGameReadyAfterUlt()) return true
        // O combo mantém suspenso o ciclo principal; sondagens pequenas permitem ceder para Zona Fantasma/AVANÇAR
        // sem bloquear cada gesto com uma leitura OCR de tela inteira.
        if (now() - lastComboMenuProbeAt >= 150L) {
            lastComboMenuProbeAt = now()
            val frame = cap.latest()
            if (frame != null) {
                val header = text.read(frame, 0.18f, 0f, 0.70f, 0.18f, maxWidth = 640)
                val ghostCue = isGhostZone(header, frame)
                val advanceCue = text.read(frame, 0.45f, 0.70f, 0.84f, 0.94f, maxWidth = 512)
                    .find("AVANCAR") != null
                if (ghostCue || advanceCue) {
                    // Faz o ciclo principal reler e tratar a tela inteira assim que o combo ceder.
                    lastProbe = 0L
                    return true
                }
            }
        }
        val power = freshPower(th, maxAgeMs = 50L)
        return power != null && useReadyPower(power, g, w, h)
    }

    /** Aguarda o intervalo em fatias curtas, mantendo ativa a interrupção por poder. */
    private suspend fun waitComboPeriod(ms: Long, g: BotAccessibilityService, w: Int, h: Int, th: Double): Boolean {
        val until = powerTimerNow() + ms
        while (!paused) {
            if (comboInterrupt(g, w, h, th)) return true
            val remaining = until - powerTimerNow()
            if (remaining <= 0L) return false
            delay(minOf(20L, remaining))
        }
        return true
    }

    /** Poderes: usa a leitura do vigia se tiver até 300 ms; senão lê o quadro mais recente. Formato de Heur.power. */
    private fun freshPower(th: Double, maxAgeMs: Long = 300L): PowerObservation? {
        val p = perceived
        if (p != null && now() - p.ts < maxAgeMs) return p.power
        val b = cap.latest() ?: return null
        return Perf.time("power") { PowerObservation.fromHeuristicArray(Heur.power(b, th, 0.04)) }
    }

    // ---------------- Vigia (percepção em paralelo) ----------------

    private fun startWatcher() {
        if (watcherJob?.isActive == true) return
        watcherJob = scope.launch { watch() }
    }

    /** De tempos em tempos limpa a pasta debug/ (não mexe em perf*, pingpong_acertos* nem na subpasta dataset). */
    private fun trimMaybe() {
        if (now() - lastTrim < 300_000) return
        lastTrim = now()
        DebugStore.trim(debugDir)
    }

    /** Distribui toques extras entre as rajadas para obter +20% sem alterar os intervalos. */
    private fun tapCountWith20Percent(base: Int, forBar: Boolean): Int {
        val accumulated = (if (forBar) barTapRemainderPct else ballTapRemainderPct) + base * 20
        val extra = accumulated / 100
        if (forBar) barTapRemainderPct = accumulated % 100 else ballTapRemainderPct = accumulated % 100
        return base + extra
    }

    /**
     * Vigia: enquanto o bot está em combate, lê CADA quadro novo (sem esperar o combo) só com recortes pequenos:
     *  - poderes (Heur.power) -> `perceived`, que o combo consulta entre arrastos e durante as pausas;
     *  - texto do evento (OCR em segundo plano, via scanEvent) -> evScreen;
     *  - forma da barra de encher (só na janela depois de um poder) -> barConfirmed;
     *  - coleta de quadros, se `record` estiver ligado.
     * Ele só PERCEBE; quem age é o Brain. Durante minigame o executor mantém a captura e chama `scanEvent` para detectar encadeamento.
     */
    private suspend fun watch() {
        var lastBmp: Bitmap? = null
        val dataDir = File(debugDir, "dataset")
        while (currentCoroutineContext().isActive) {
            if (paused || last != Sc.COMBATE || !BotAccessibilityService.isTargetGameForeground()) {
                perceived = null
                delay(80)
                continue
            }
            // O minigame faz sua própria captura contínua. Não consuma quadros em paralelo enquanto ele está ativo.
            if (watcherHold) { delay(10); continue }
            val fr = cap.latestFrame()
            if (fr == null || fr.first === lastBmp) { delay(4); continue }
            val b = fr.first
            lastBmp = b
            try {
                // Comece a leitura do minigame antes das heurísticas dos poderes; logo após o especial, cada quadro conta.
                scanEvent(b, fr.second)
                val th = cfg.powerPct / 100.0
                val p = Perf.time("watch_power") {
                    PowerObservation.fromHeuristicArray(Heur.power(b, th, 0.04))
                }
                if (p != null) perceived = Perceived(fr.second, p)
                watchVisualMiniGame(b)
                watchBar(b)
                if (cfg.record) record(b, fr.second, dataDir)
            } catch (e: Exception) {
                // uma leitura ruim não pode derrubar o vigia
            }
            // Cada quadro novo custa uma cópia de ~10 MB. Fora da janela de minigame (logo depois de usar a ult) 30 leituras por
            // segundo bastam para ver um poder carregar; dentro da janela, o ritmo máximo.
            delay(if (now() < evWindowUntil) 8L else 25L)
        }
    }

    /** Usa a forma para confirmar o tipo depois que o OCR localizar a instrução do minigame. */
    private fun watchVisualMiniGame(b: Bitmap) {
        val n = now()
        if (n >= evWindowUntil || n < evAfter || n < evBlockUntil || n - lastVisualProbeAt < 50L) return
        if (visualMiniKind != null) return
        val cue = evScreen?.takeIf { n - evAt in 0L..1500L }?.let(::miniOf) ?: return
        lastVisualProbeAt = n

        val arrow = if (cue == MiniGameKind.SETA) Heur.arrowFast(b) else null
        if (arrow != null) {
            confirmVisualMiniGame(MiniGameKind.SETA, arrow.cx, arrow.cy, arrow.dx, arrow.dy)
            return
        }
        val ball = if (cue == MiniGameKind.TOQUE) detectBall(b) else null
        if (ball != null && ball.x in 0.42f..0.82f && ball.y in 0.25f..0.78f) {
            confirmVisualMiniGame(MiniGameKind.TOQUE, ball.x, ball.y, 0, 0)
            return
        }
        if (n - visualCandidateAt > 300L) visualCandidateKind = null
    }

    /** Mantém o detector do replay como fallback se ballFast perder o anel na captura do aparelho. */
    private fun detectBall(b: Bitmap): PointF? {
        Heur.ballFast(b)?.let { return it }
        val snap = Heur.snap(b)
        return try { snap.ball() } finally { snap.release() }
    }

    /** Exige duas formas próximas para não confundir clarões de ataque com o alvo estável do minigame. */
    private fun confirmVisualMiniGame(kind: MiniGameKind, x: Float, y: Float, dx: Int, dy: Int) {
        val n = now()
        if (kind == activeMiniKind) { visualCandidateKind = null; return }
        val same = visualCandidateKind == kind && n - visualCandidateAt in 50L..700L &&
            visualCandidateDx == dx && visualCandidateDy == dy &&
            kotlin.math.abs(visualCandidateX - x) < 0.10f && kotlin.math.abs(visualCandidateY - y) < 0.10f
        if (same) {
            visualMiniKind = kind
            visualMiniAt = n
            visualCandidateKind = null
            visualCandidateAt = 0L
            return
        }
        visualCandidateKind = kind
        visualCandidateAt = n
        visualCandidateX = x
        visualCandidateY = y
        visualCandidateDx = dx
        visualCandidateDy = dy
    }

    /** Forma da barra de encher, limitada à tela de toque rápido confirmada por OCR. */
    private fun watchBar(b: Bitmap) {
        if (!(cfg.barGame && now() >= evBlockUntil && now() < evWindowUntil && now() - lastShape > 50)) return
        val cue = evScreen?.takeIf { now() - evAt in 0L..1500L }?.let(::miniOf)
        if (cue != MiniGameKind.TOQUE && cue != MiniGameKind.BARRA) return
        lastShape = now()
        // Confirma pela própria forma; a janela pós-poder e o veto da seta limitam falsos positivos.
        val s = Heur.snap(b)
        val bp = try { s.barCircle() } finally { s.release() }
        // Como segundo veto, confira a seta azul antes de classificar a forma como barra.
        val arrow = if (bp != null) Heur.arrowFast(b) else null
        if (arrow != null) {
            barSeen = null
            barConfirmed = null
            if (barDebug < 3) { saveDebug(b, "barra_ignorada_seta"); barDebug++ }
            return
        }
        val prev = barSeen
        if (bp == null) {
            barSeen = null
        } else if (prev != null && now() - barSeenAt < 700 &&
            kotlin.math.abs(prev.x - bp.x) < 0.03f && kotlin.math.abs(prev.y - bp.y) < 0.03f
        ) {
            barSeen = null
            barConfirmed = bp
            barConfirmedAt = now()
        } else {
            barSeen = bp; barSeenAt = now()
        }
    }

    private fun f3(v: Double) = String.format(java.util.Locale.US, "%.3f", v)

    /**
     * Modo de coleta: no máximo 4 quadros por segundo em debug/dataset/, cada um com f_<horario>.jpg (1280 px de largura) e um
     * f_<horario>.json com o que o bot leu (estado, minigame, texto do evento, hud, roxo, brilho/rosa/X de cada slot, poderes).
     * Serve para treinar e conferir depois. Grava em outra thread; limite de 2000 arquivos na pasta.
     */
    private fun record(b: Bitmap, tsMs: Long, dir: File) {
        val n = now()
        if (n - lastRec < 250) return
        lastRec = n
        val pw = perceived?.power
        val mini = miniNow
        val ev = evScreen?.words?.take(8)?.joinToString(" ") { it.text } ?: ""
        val st = last?.name ?: "-"
        val specialWindow = n < evWindowUntil
        val powerSettings = PowerSettings(cfg.usePower1, cfg.usePower2, cfg.usePower3, cfg.power1AfterSec)
        val powerPct = cfg.powerPct
        val lastPowerAt = powerPolicy.lastPowerAt
        val timerNow = powerTimerNow()
        scope.launch(Dispatchers.IO) {
            runCatching {
                dir.mkdirs()
                val base = "f_$tsMs"
                val sb = StringBuilder()
                val sn = Heur.snap(b)
                try {
                    sb.append("{\"t\":").append(tsMs)
                    sb.append(",\"estado\":").append(CombatFrameReplay.jsonString(st))
                    sb.append(",\"mini\":").append(CombatFrameReplay.jsonString(mini))
                    sb.append(",\"evento\":").append(CombatFrameReplay.jsonString(ev))
                    sb.append(",\"janela_especial\":").append(specialWindow)
                    sb.append(",\"usar_poder1\":").append(powerSettings.usePower1)
                    sb.append(",\"usar_poder2\":").append(powerSettings.usePower2)
                    sb.append(",\"usar_poder3\":").append(powerSettings.usePower3)
                    sb.append(",\"poder1_apos_s\":").append(powerSettings.power1AfterSec)
                    sb.append(",\"power_pct\":").append(powerPct)
                    sb.append(",\"timer_elapsed_ms\":").append(timerNow)
                    sb.append(",\"ultimo_poder_ms\":").append(lastPowerAt)
                    sb.append(",\"hud\":").append(f3(sn.hud())).append(",\"roxo\":").append(f3(sn.purple()))
                    sb.append(",\"slots\":[")
                    for (i in 3 downTo 1) {
                        if (i != 3) sb.append(",")
                        sb.append("{\"slot\":").append(i)
                        sb.append(",\"v\":").append(f3(sn.slotV(i)))
                        sb.append(",\"rosa\":").append(f3(sn.slotPink(i)))
                        sb.append(",\"x\":").append(sn.slotBlocked(i)).append("}")
                    }
                    sb.append("]")
                    if (pw != null) sb.append(",\"carregado_s3_s2_s1\":[${pw.ready3},${pw.ready2},${pw.ready1}],\"x_s3_s2_s1\":[${pw.blocked3},${pw.blocked2},${pw.blocked1}]")
                    sb.append("}")
                } finally {
                    sn.release()
                }
                val ww = 1280
                val hh = (b.height * ww / b.width.toDouble()).toInt().coerceAtLeast(1)
                val sm = if (b.width > ww) Bitmap.createScaledBitmap(b, ww, hh, true) else b
                File(dir, "$base.jpg").outputStream().use { sm.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                File(dir, "$base.json").writeText(sb.toString())
                if (sm !== b) sm.recycle()
            }
            if (recN.incrementAndGet() % 100 == 0) DebugStore.trim(dir, 2000, 400L * 1024 * 1024) { false }
        }
    }

    /**
     * TOQUE RÁPIDO: acha o círculo e mantém toques regulares no centro dele. O texto do evento some logo (nos prints ele já
     * não aparece com a bola ainda na tela), então o fim é decidido pela BOLA: some por ~5 leituras seguidas = acabou.
     */
    private suspend fun ball(g: BotAccessibilityService, w: Int, h: Int, deadline: Long) {
        val t0 = now()
        ballTapRemainderPct = 0
        // O limite é compartilhado com a classificação inicial da forma.
        val end = deadline
        var lastPt: PointF? = null
        var misses = 0
        var seen = false
        var lastBallDetectionAt = 0L
        while (currentCoroutineContext().isActive && !paused && now() < end) {
            val bmp = cap.latest() ?: break
            scanEvent(bmp)
            watchVisualMiniGame(bmp)
            if (chainedMiniGameReady()) break
            // Atualiza a posição no máximo uma vez a cada ~20 ms; entre leituras continua tocando
            // no último centro confirmado para não deixar a cadência do toque depender da detecção.
            var p: PointF? = null
            if (lastBallDetectionAt == 0L || now() - lastBallDetectionAt >= 20L) {
                lastBallDetectionAt = now()
                p = detectBall(bmp)
                if (p != null) { lastPt = p; misses = 0; seen = true } else misses++
            }
            if (seen && misses >= 5) break
            if (!seen && now() - t0 > 3200) break
            val t = lastPt
            if (t == null) { delay(20); continue }
            // Um toque por despacho, sem lotes/rajadas: 4 ms pressionado e 1 ms de intervalo.
            g.tap(t.x * w, t.y * h, dur = 4L)
            delay(1L)
        }
    }

    /** PASSE O DEDO RÁPIDO: tenta pelo menos 33 arrastos individuais ao longo da seta em até 3,3 segundos. */
    private suspend fun swipeEvent(g: BotAccessibilityService): Boolean {
        val t0 = now()
        val end = t0 + MINIGAME_EXECUTION_LIMIT_MS
        var misses = 0
        var did = 0
        var seen = false
        var lastArrow: Snap.Arrow? = null
        var lastArrowCheckAt = 0L
        while (currentCoroutineContext().isActive && !paused && now() < end) {
            val detectionWait = 20L - (now() - lastArrowCheckAt)
            if (lastArrowCheckAt != 0L && detectionWait > 0L) delay(detectionWait)
            if (now() >= end) break
            val bmp = cap.latest() ?: break
            lastArrowCheckAt = now()
            val detected = Heur.arrowFast(bmp)   // recorta antes de converter: bem mais leve que o quadro todo
            // Se o OCR reconhecer outro minigame encadeado (como ARREMESSAR), para os arrastos e devolve o controle.
            scanEvent(bmp)
            watchVisualMiniGame(bmp)
            val evx = evScreen
            val nextKind = evx?.takeIf { evAt > t0 + 200 && now() - evAt in 0L..1500L }?.let(::miniOf)
            if (nextKind != null && nextKind != MiniGameKind.SETA) { queueChainedMiniGame(nextKind); break }
            val w = bmp.width.toFloat()
            val h = bmp.height.toFloat()
            val a = if (detected != null) {
                lastArrow = detected
                misses = 0
                seen = true
                detected
            } else {
                misses++
                if (!seen && misses >= 8) break       // texto sem seta visível: não envia gesto às cegas
                if (did >= CombatDecision.MIN_ARROW_SWIPES && misses >= 4) break
                val cached = lastArrow
                if (cached == null) { delay(10); continue }
                // A animação/brilho pode esconder a seta por alguns quadros; não perde os arrastos mínimos.
                cached
            }
            if (detected != null && arrowDebug < 3) { saveDebug(bmp, "seta_ok"); arrowDebug++ }
            val cx = a.cx * w
            val cy = a.cy * h
            val lenPx = if (a.dx != 0) a.len * w else a.len * h
            val half = (lenPx * 0.6f).coerceIn(h * 0.12f, h * 0.45f)
            val x1 = (cx - a.dx * half).coerceIn(0f, w - 1)
            val y1 = (cy - a.dy * half).coerceIn(0f, h - 1)
            val x2 = (cx + a.dx * half).coerceIn(0f, w - 1)
            val y2 = (cy + a.dy * half).coerceIn(0f, h - 1)
            // Um gesto por despacho, sem lote: 15 ms de arrasto e 2 ms de intervalo configurado.
            val sent = !paused && g.swipe(x1, y1, x2, y2, 15L)
            if (sent) {
                did++
                if (did < CombatDecision.MIN_ARROW_SWIPES && now() < end) delay(2L)
            } else delay(2L)
        }
        return seen
    }

    /**
     * Minigame de encher a barra: toques individuais NO CÍRCULO (ponto achado pela forma; se não achar, onde ele fica no print:
     * ~57% da largura, ~62% da altura) até o círculo sumir (~0,75 s). O texto do evento não serve de critério: some logo.
     * Se a forma nunca for achada (só o texto disparou), toca no ponto padrão até o limite de 3,3 s.
     */
    private suspend fun mash(g: BotAccessibilityService, w: Int, h: Int, start: PointF?, deadline: Long = now() + MINIGAME_EXECUTION_LIMIT_MS) {
        val t0 = now()
        barTapRemainderPct = 0
        val end = deadline
        var pt = start ?: PointF(0.568f, 0.62f)
        var seen = start != null
        var misses = 0
        var lastCheck = now()   // o 1º toque sai já; a forma é reconferida em intervalos de ~20 ms
        while (currentCoroutineContext().isActive && !paused && now() < end) {
            if (now() - lastCheck >= 20) {
                lastCheck = now()
                val b = cap.latest()
                if (b != null) {
                    scanEvent(b)
                    watchVisualMiniGame(b)
                    if (chainedMiniGameReady()) break
                    val s = Heur.snap(b)
                    val p = try { s.barCircle() } finally { s.release() }
                    if (p != null) { pt = p; misses = 0; seen = true } else misses++
                }
                val el = now() - t0
                if (el > 1000 && ((seen && misses >= 3) || (!seen && el > 3000))) break
            }
            // Um toque por despacho, sem rajadas: 4 ms pressionado e 1 ms de intervalo explícito.
            g.tap(pt.x * w, pt.y * h, dur = 4L)
            delay(1L)
        }
    }

    /**
     * PING PONG (OCR do jogo: "TOQUE PARA ARREMESSAR"): acompanha a agulha que desce pelo centro da ampulheta e toca ao cruzar o alvo.
     * A cada captura lê uma coluna vertical estreita e guarda, por linha, o menor brilho já visto (fundo parado); o marcador móvel
     * é a faixa que aparece mais brilhante que esse fundo. A captura é dedicada a este minigame enquanto `watcherHold` está ligado.
     *  2) Com 3 posições seguidas na mesma direção tira a velocidade e calcula quanto falta para chegar ao centro.
     *  3) Se ele vai PARA o centro, prevê a chegada, compensa o atraso do toque aprendido e toca.
     *     Se está se afastando, espera ele voltar (bate e volta). Se nunca achar o marcador (2,5 s), toca uma vez mesmo assim.
     * Depois do toque mede quando o marcador cruzou o ponto branco e ajusta o atraso de entrada salvo automaticamente.
     */
    private suspend fun pingPong(g: BotAccessibilityService, w: Int, h: Int): Boolean {
        val k = tossDebug
        if (k < 2) tossDebug++
        val rec = k < 2
        val n = 160
        val bg = FloatArray(n) { 1f }
        var profileReader: Heur.PingProfileReader? = null
        val ts = ArrayList<Long>()
        val ys = ArrayList<Float>()
        val log = StringBuilder()
        val t0 = now()
        // Usa o atraso aprendido pelos acertos anteriores; antes de aprender, usa a mediana medida ou 90 ms iniciais.
        val ovMed = Perf.overheadMs.median()
        val measuredLead = if (ovMed != null && Perf.overheadMs.count() >= 5) ovMed else 90L
        val lead = (cfg.pingLearnedLeadMs.takeIf { it >= 0 }?.toLong() ?: measuredLead).coerceIn(0L, 400L)
        var lastBmp: Bitmap? = null
        var tapJob: Job? = null
        var tReq = 0L
        var yEst = 0f
        var vTap = 0f
        var idxTap = 0
        var frames = 0
        var tapped = false
        var why = ""
        val deadline = t0 + MINIGAME_EXECUTION_LIMIT_MS
        while (currentCoroutineContext().isActive && !paused && now() < deadline) {
            val fr = cap.latestFrame()
            if (fr == null) { delay(1); continue }
            val b = fr.first
            if (b === lastBmp) { delay(1); continue }   // quadro repetido: consulta de novo quase imediatamente
            lastBmp = b
            Perf.gap("ping_gap")
            val tf = fr.second   // horário REAL da captura do quadro (ms) quando o carimbo é confiável; senão, o de agora
            scanEvent(b, tf)
            watchVisualMiniGame(b)
            if (chainedMiniGameReady()) break
            val reader = profileReader ?: Heur.PingProfileReader(b, n).also { profileReader = it }
            val prof = Perf.time("ping_profile_vertical") { reader.read(b) }
            val y = if (frames >= 1) pingMarker(prof, bg) else null
            for (i in 0 until n) if (prof[i] < bg[i]) bg[i] = prof[i]
            frames++
            if (y != null) { ts.add(tf); ys.add(y) }
            if (rec) {
                log.append("${tf - t0}ms y=${if (y != null) "%.3f".format(y) else "-"}\n")
            }
            val m = ys.size
            if (m >= 3) {
                val tc = ts[m - 1]
                val yc = ys[m - 1]
                // A regressão nas últimas 12 posições reduz ruído de um único quadro e
                // informa o sentido: velocidade positiva = descendo; negativa = subindo.
                val v = CombatDecision.pingPongVerticalVelocity(ts, ys)
                if (v != null) {
                    val toward = (Heur.PING_CENTER_Y - yc) * v > 0f
                    if (toward && kotlin.math.abs(v) >= 0.05f) {
                        val timeToCenter = (Heur.PING_CENTER_Y - yc) / v - (now() - tc) / 1000f
                        // Toca no cruzamento previsto, descontando só o atraso medido do gesto.
                        val tapWait = CombatDecision.pingPongTapWait(timeToCenter, lead / 1000f)
                        if (rec) log.append("  amostras=${minOf(m, 12)} sentido=${if (v > 0f) "descendo" else "subindo"} v=%.3f falta=%.3f s toqueEm=%.3f s\n".format(v, timeToCenter, tapWait))
                        if (tapWait <= 0.12f) {
                            if (tapWait > 0f) delay((tapWait * 1000f).toLong())
                            tReq = now()
                            yEst = yc + v * ((tReq - tc) / 1000f)   // posição vertical prevista no instante do pedido
                            vTap = v
                            idxTap = ys.size
                            // O toque sai em paralelo: o bot continua lendo quadros para ver QUANDO o marcador cruza o centro de verdade.
                            tapJob = scope.launch { if (!paused) g.tap(w * Heur.PING_CENTER_X, h * Heur.PING_CENTER_Y) }
                            tapped = true
                            why = "v=%.2f".format(v)
                            break
                        }
                    }
                }
            }
            if (ys.isEmpty() && now() - t0 > 2000) { why = "sem marcador"; break }
        }
        // Sem marcador acompanhado e previsão de cruzamento, a frase do OCR sozinha nunca autoriza um toque.
        // Registro do acerto: depois do toque, 600 ms de quadros para ver quando o marcador cruzou o centro de verdade.
        // Sai uma linha por ping pong em debug/pingpong_acertos.txt: compare "cruzouApos" com a antecipação usada (lead).
        // erroPrevisao > 0 = o marcador chegou DEPOIS do que o bot previu (toque cedo); < 0 = chegou antes (toque tarde).
        var sampled = false
        val tj = tapJob
        if (tapped && tj != null) {
            sampled = true
            val endAt = minOf(tReq + 600, deadline)
            var lb: Bitmap? = lastBmp
            while (currentCoroutineContext().isActive && !paused && now() < endAt) {
                val fr2 = cap.latestFrame()
                if (fr2 == null) { delay(1); continue }
                if (fr2.first === lb) { delay(1); continue }
                lb = fr2.first
                val prof2 = profileReader!!.read(fr2.first)
                val y2 = pingMarker(prof2, bg)
                if (y2 != null) { ts.add(fr2.second); ys.add(y2) }
            }
            tj.join()
            var cross = -1L
            for (i in maxOf(idxTap - 1, 0) until ys.size - 1) {
                val a = ys[i] - Heur.PING_CENTER_Y
                val c2 = ys[i + 1] - Heur.PING_CENTER_Y
                if (a * c2 <= 0f && ys[i + 1] != ys[i]) {
                    cross = ts[i] + ((ts[i + 1] - ts[i]) * (-a / (c2 - a))).toLong()
                    break
                }
            }
            val error = if (cross >= 0) cross - (tReq + lead) else Long.MIN_VALUE
            if (error != Long.MIN_VALUE) {
                // Erro positivo = cruzou depois do toque previsto; reduz o atraso compensado para tocar mais tarde.
                // Erro negativo = cruzou antes; aumenta a compensação para tocar mais cedo.
                val adjustment = (error / 2).coerceIn(-40L, 40L)
                cfg.pingLearnedLeadMs = (lead - adjustment).coerceIn(0L, 400L).toInt()
            }
            val linha = "${java.util.Date()} modo=auto lead=${lead}ms atrasoToque=${ovMed ?: -1}ms " +
                "v=${"%.3f".format(vTap)} yNoPedido=${"%.3f".format(yEst)} " +
                (if (cross >= 0) "cruzouApos=${cross - tReq}ms erroPrevisao=$error" else "cruzou=nao_visto") + "\n"
            runCatching { File(debugDir, "pingpong_acertos.txt").appendText(linha) }
            if (rec) log.append(linha)
        }
        if (rec) {
            lastBmp?.let { savePingCrop(it, "pp${k}_TAP") }
            log.append("TOQUE aos ${now() - t0}ms (${why}), atrasoCompensado ${lead}ms\n")
            runCatching { File(debugDir, "pingpong${k}_log_$t0.txt").writeText(log.toString()) }
        }
        if (tapped) {
            say("Ping pong: toque ($why)")
            val remaining = (deadline - now()).coerceAtLeast(0L)
            delay(minOf(if (sampled) 600L else 1200L, remaining))
        } else {
            say("Ping pong sem marcador confirmado; nenhum toque enviado.")
        }
        return tapped
    }

    /** Posição vertical (proporção da altura da tela) da mancha móvel mais brilhante que o fundo. */
    private fun pingMarker(prof: FloatArray, bg: FloatArray): Float? {
        var bestMass = 0f
        var bestPos = 0f
        var i = 0
        while (i < prof.size) {
            if (prof[i] - bg[i] >= 0.15f) {
                var j = i
                var mass = 0f
                var wy = 0f
                while (j < prof.size && prof[j] - bg[j] >= 0.15f) { val d = prof[j] - bg[j]; mass += d; wy += d * (j + 0.5f); j++ }
                if (mass > bestMass) { bestMass = mass; bestPos = wy / mass }
                i = j
            } else i++
        }
        if (bestMass < 0.35f) return null
        return Heur.PING_Y0 + bestPos / prof.size * (Heur.PING_Y1 - Heur.PING_Y0)
    }

    /** Grava só a coluna vertical da agulha para conferir o movimento depois. */
    private fun savePingCrop(b: Bitmap, tag: String) {
        runCatching {
            val c = Bitmap.createBitmap(b, (Heur.PING_X0 * b.width).toInt(), (Heur.PING_Y0 * b.height).toInt(), ((Heur.PING_X1 - Heur.PING_X0) * b.width).toInt(), ((Heur.PING_Y1 - Heur.PING_Y0) * b.height).toInt())
            saveDebug(c, tag, 70)
            c.recycle()
        }
    }

    /**
     * Os minigames da BOLINHA e da BARRA podem aparecer com texto parecido (os dois são de tocar rápido), então o texto não
     * decide qual é. Quem decide é a FORMA, lida no quadro: círculo com a barra vertical em cima = BARRA; círculo solto (que
     * não é o da barra) = BOLINHA. Dá até 2,2 s para a forma aparecer, como no fluxo validado pelos replays visuais.
     */
    private suspend fun touchGame(g: BotAccessibilityService, w: Int, h: Int, preferBar: Boolean): Boolean {
        val t0 = now()
        val deadline = t0 + MINIGAME_EXECUTION_LIMIT_MS
        // A classificação visual e a execução compartilham o mesmo limite total de 2,5 s.
        val waitMs = if (preferBar) 600L else 2200L
        while (currentCoroutineContext().isActive && !paused && now() - t0 < waitMs && now() < deadline) {
            val b = cap.latest()
            if (b != null) {
                val s = Heur.snap(b)
                var bar: PointF? = null
                var ballPt: PointF? = null
                try {
                    bar = s.barCircle()
                    if (bar == null) ballPt = Heur.ballFast(b) ?: s.ball()   // Snap.ball é fallback do replay
                } finally { s.release() }
                if (bar != null && cfg.barGame) {
                    say("Minigame: barra"); miniNow = "BARRA"; debugCurrentScreen = "Minigame: barra"
                    mash(g, w, h, bar, deadline); return true
                }
                if (ballPt != null) {
                    say("Minigame: bolinha"); miniNow = "TOQUE"; debugCurrentScreen = "Minigame: bolinha"
                    ball(g, w, h, deadline); return true
                }
            }
            delay(30)
        }
        // Antes, se só o texto disparou e a forma não apareceu, o bot tocava 4 s às cegas no ponto padrão (travava o combo em falso
        // alarme). Agora sem forma = não é minigame: não toca em nada.
        return false   // forma não achada: não conta como minigame confirmado (o chamador bloqueia o gatilho por um tempo)
    }

    private val artLogN = AtomicInteger(0)

    /** Pontuações da arte das cartas (debug/arte_scores.txt, no máximo 600 linhas): serve para ajustar os limites na tela de configurações. */
    private fun artLog(l: String) {
        if (artLogN.incrementAndGet() > 600) return
        runCatching { File(debugDir, "arte_scores.txt").appendText("${java.util.Date()} $l\n") }
    }

    private fun saveDebug(b: Bitmap, tag: String, quality: Int = 85) {
        runCatching {
            File(debugDir, "${tag}_${now()}.jpg").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        }
    }
}
