package com.matheus.bot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.opencv.android.OpenCVLoader
import java.io.File

/** Serviço em primeiro plano: captura de tela + painel flutuante + cérebro. */
class BotService : Service() {
    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var projection: MediaProjection? = null
    private var capture: Capture? = null
    private var brain: Brain? = null
    private var panel: View? = null
    private var statusView: TextView? = null
    private var specialTimerView: TextView? = null
    private var debugOverlay: View? = null
    private var debugCurrentView: TextView? = null
    private var debugExpectedView: TextView? = null
    private var debugAttemptView: TextView? = null
    private var debugUpdater: Runnable? = null

    companion object {
        const val ACTION_TOGGLE = "com.matheus.bot.TOGGLE_PAUSE"
        private const val CHANNEL = "bot"
        private const val NOTIF_ID = 1

        /** Serviço em execução (null se a captura não foi iniciada). A tela principal usa para o botão de pausa. */
        @Volatile var instance: BotService? = null

        /** A tela principal escuta as mudanças de pausa (o bot também pausa sozinho). Sempre chamado na thread principal. */
        @Volatile var pauseListener: ((Boolean) -> Unit)? = null
    }

    /** true = pausado, false = rodando, null = bot ainda não iniciado. */
    val paused: Boolean? get() = brain?.isPaused

    /** Pausa se estiver rodando; continua se estiver pausado. Usado pela notificação, pelo painel e pela tela principal. */
    fun toggle() {
        val b = brain ?: return
        if (b.isPaused) b.start() else b.pause()
    }

    /** Notificação fixa com o botão Pausar/Continuar (aparece ao expandir a notificação). */
    private fun buildNotification(paused: Boolean): Notification {
        val togglePi = PendingIntent.getService(
            this, 1, Intent(this, BotService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val icon = Icon.createWithResource(
            this, if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
        )
        val action = Notification.Action.Builder(icon, if (paused) "▶ Continuar" else "⏸ Pausar", togglePi).build()
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(if (paused) "Bot Sobrevivente pausado" else "Bot Sobrevivente rodando")
            .setContentText(if (paused) "Toque em Continuar para voltar" else "Toque em Pausar para parar")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .addAction(action)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(paused: Boolean) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(paused))
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Botão da notificação. Se o serviço não estiver com o bot montado, não fica vivo à toa.
        if (intent?.action == ACTION_TOGGLE) {
            if (brain != null) toggle() else stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null || projection != null) return START_NOT_STICKY

        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Bot", NotificationManager.IMPORTANCE_LOW))
        // O bot começa pausado (▶ Play), então a notificação começa com o botão Continuar.
        val n = buildNotification(true)
        // Android 14+: tem que entrar em primeiro plano ANTES de pegar o MediaProjection.
        startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val code = intent.getIntExtra("code", 0)
        val data = IntentCompat.getParcelableExtra(intent, "data", Intent::class.java)
        if (data == null) {
            android.util.Log.e("BotService", "Permissão de captura sem os dados da projeção")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { shutdown() } }
        }, main)
        projection = mp

        if (!OpenCVLoader.initLocal()) {
            android.util.Log.e("BotService", "Falha ao inicializar OpenCV; encerrando o serviço")
            shutdown()
            return START_NOT_STICKY
        }
        CardArt.init(this)   // referências de arte das cartas (assets/cartas); se falhar, o bot segue só com o OCR
        EquipmentArt.init(this) // referências de arte dos equipamentos; usadas só quando a confirmação por OCR falha
        FightNumberVision.init(this) // templates visuais do algarismo no título da Sobrevivência
        JokerScreenVision.init(this) // referência da grande face do Coringa para recuperação de tela desconhecida
        wm = getSystemService(WindowManager::class.java)
        val b = wm.maximumWindowMetrics.bounds
        // O jogo é horizontal: captura sempre em paisagem (ex.: 2400x1080).
        val w = maxOf(b.width(), b.height())
        val h = minOf(b.width(), b.height())
        // Captura em % da tela (padrão 100). Os gestos continuam na tela real: BotAccessibilityService.gestureScale converte.
        val pct = BotConfig(this).captureScalePct.coerceIn(30, 100)
        val capW = ((w * pct / 100) / 2 * 2).coerceAtLeast(2)
        val capH = ((h * pct / 100) / 2 * 2).coerceAtLeast(2)
        BotAccessibilityService.gestureScale = w.toFloat() / capW
        val cap = Capture(mp, capW, capH, resources.displayMetrics.densityDpi)
        capture = cap

        val base = getExternalFilesDir(null)
        val dbgDir = File(base, "debug").apply { mkdirs() }
        brain = Brain(scope, cap, TextVision(), BotConfig(this), dbgDir) { msg ->
            main.post { statusView?.text = msg }
        }
        brain?.onSpecialTimerUpdate = { msg -> main.post { specialTimerView?.text = msg } }
        // O painel aparece na captura e cobre o quadrado 1 do time; durante a montagem de times o Brain o esconde.
        brain?.showUi = { vis -> main.post {
            panel?.visibility = if (vis) View.VISIBLE else View.INVISIBLE
            debugOverlay?.visibility = if (vis) View.VISIBLE else View.INVISIBLE
        } }
        showPanel()
        return START_NOT_STICKY
    }

    private fun showPanel() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xAA000000.toInt())
            setPadding(8, 8, 8, 8)
        }
        val st = TextView(this).apply {
            text = "Parado"; setTextColor(Color.WHITE); textSize = 10f; maxWidth = 360
        }
        statusView = st
        box.addView(st)
        val timer = TextView(this).apply {
            text = ""
            setTextColor(Color.WHITE)
            textSize = 10f
            maxWidth = 360
        }
        specialTimerView = timer
        box.addView(timer)
        // Um botão só: começa pausado (▶ Play); apertar roda; apertar de novo pausa; e assim por diante.
        // O texto acompanha o estado real do Brain (ele também pausa sozinho, ex.: time morto).
        val playBtn = panelButton("▶ Play") { toggle() }
        // O texto do painel, a notificação e o botão da tela principal acompanham o estado real do Brain
        // (ele também pausa sozinho, ex.: time morto).
        brain?.onPausedChange = { p ->
            main.post {
                playBtn.text = if (p) "▶ Play" else "⏸ Pausa"
                updateNotification(p)
                pauseListener?.invoke(p)
            }
        }
        box.addView(playBtn)
        box.addView(panelButton("■ Sair") { shutdown() })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // KEEP_SCREEN_ON: o bot roda por horas sem ninguém tocando; com a tela apagando, a captura para.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        wm.addView(box, lp)
        panel = box
        showDebugTab()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** Aba de diagnóstico independente, presa à direita para abrir/fechar sem esconder os controles do bot. */
    private fun showDebugTab() {
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setBackgroundColor(0xCC111111.toInt())
            visibility = View.GONE
        }
        fun row(initial: String) = TextView(this).apply {
            text = initial
            setTextColor(Color.WHITE)
            textSize = 9f
            maxWidth = dp(155)
            setPadding(0, dp(2), 0, dp(2))
        }.also { details.addView(it) }
        debugCurrentView = row("Tela atual: aguardando")
        debugExpectedView = row("Esperando: —")
        debugAttemptView = row("Tentando: —")

        lateinit var toggle: Button
        toggle = panelButton("DBG") {
            val open = details.visibility != View.VISIBLE
            details.visibility = if (open) View.VISIBLE else View.GONE
            toggle.text = if (open) "FECHAR" else "DBG"
        }.apply {
            textSize = 9f
            setPadding(dp(5), dp(2), dp(5), dp(2))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            addView(details, LinearLayout.LayoutParams(dp(160), LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(toggle)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.RIGHT
            x = dp(6)
            y = dp(6)
        }
        wm.addView(root, lp)
        debugOverlay = root
        debugUpdater = object : Runnable {
            override fun run() {
                val snapshot = brain?.debugSnapshot
                if (snapshot != null) {
                    debugCurrentView?.text = "Tela atual: ${snapshot.currentScreen}"
                    debugExpectedView?.text = "Esperando: ${snapshot.expectedScreen}"
                    debugAttemptView?.text = "Tentando: ${snapshot.attempt}"
                }
                if (debugOverlay != null) main.postDelayed(this, 400)
            }
        }.also { main.post(it) }
    }

    private fun panelButton(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 11f
        isAllCaps = false
        minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(16, 6, 16, 6)
        setOnClickListener { onClick() }
    }

    private fun shutdown() {
        brain?.stop(); brain = null
        debugUpdater?.let(main::removeCallbacks)
        debugUpdater = null
        if (::wm.isInitialized) panel?.let { runCatching { wm.removeView(it) } }
        if (::wm.isInitialized) debugOverlay?.let { runCatching { wm.removeView(it) } }
        panel = null
        debugOverlay = null
        BotAccessibilityService.gestureScale = 1f
        capture?.release(); capture = null
        val p = projection
        projection = null
        p?.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        instance = null
        scope.cancel()
        super.onDestroy()
    }
}
