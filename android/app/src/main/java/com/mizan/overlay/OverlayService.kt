package com.mizan.overlay

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_SET_TICKER = "com.mizan.overlay.SET_TICKER"
        const val ACTION_TEST_TIER1 = "com.mizan.overlay.TEST_TIER1"
        const val ACTION_TEST_TIER2 = "com.mizan.overlay.TEST_TIER2"
        const val EXTRA_SYMBOL = "symbol"

        private const val CHANNEL_SERVICE = "mizan_overlay_service"
        private const val CHANNEL_ALERTS = "mizan_signal_alerts"
        private const val NOTIF_SERVICE_ID = 1001
        private const val NOTIF_ALERT_ID = 2001

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val priceFetcher = PriceFetcher()
    private val supabaseClient = SupabaseClient()

    private lateinit var wm: WindowManager
    private lateinit var listener: SupabaseListener

    private var rootView: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null

    // Collapsed chat-head views
    private var pillContainer: LinearLayout? = null
    private var statusDot: View? = null
    private var pillText: TextView? = null
    private var pulseAnim: ObjectAnimator? = null

    // Expanded Messenger chat-head signal inspector card
    private var cardContainer: LinearLayout? = null
    private var cardHeaderTitle: TextView? = null
    private var cardTierBadge: TextView? = null
    private var cardHalalText: TextView? = null
    private var cardReasonText: TextView? = null
    private var cardLevelsText: TextView? = null
    private var cardAckBtn: TextView? = null

    private var tickerIndex = 0
    private var currentTicker: TickerItem = WatchlistDefaults.items[0]
    private var latestPrice: Double? = null
    private var activeSignal: Signal? = null
    private var isExpanded = false
    private var isScreenOn = true
    private var pollJob: Job? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> isScreenOn = false
                Intent.ACTION_SCREEN_ON -> {
                    isScreenOn = true
                    triggerImmediatePriceRefresh()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannels()
        startForegroundCompat()

        registerReceiver(
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            },
        )

        setupOverlayView()
        loadInitialConfigAndLatestSignal()

        listener = SupabaseListener(
            onSignal = { signal -> onRealtimeSignal(signal) },
        )
        listener.start()
        startPricePolling()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SET_TICKER -> {
                val sym = intent.getStringExtra(EXTRA_SYMBOL)
                val idx = WatchlistDefaults.items.indexOfFirst { it.symbol.equals(sym, true) }
                if (idx >= 0) {
                    tickerIndex = idx
                    currentTicker = WatchlistDefaults.items[idx]
                    latestPrice = null
                    updateCollapsedUi()
                    triggerImmediatePriceRefresh()
                }
            }
            ACTION_TEST_TIER1 -> onRealtimeSignal(sampleSignal(tier = 1))
            ACTION_TEST_TIER2 -> onRealtimeSignal(sampleSignal(tier = 2))
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        pollJob?.cancel()
        listener.stop()
        pulseAnim?.cancel()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        rootView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundedBg(fillHex: String, strokeHex: String, radiusDp: Int, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(Color.parseColor(fillHex))
            setStroke(dp(strokeDp), Color.parseColor(strokeHex))
        }

    private fun setupOverlayView() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // --- Collapsed Chat-Head Pill ---
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(14), dp(8))
            background = roundedBg("#111216", "#2A2D34", 24, 2)
            elevation = dp(8).toFloat()
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#6B7280"))
            }
        }

        val pillLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#F5F1E8"))
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            text = "${currentTicker.label} …"
        }

        pill.addView(dot)
        pill.addView(pillLabel)

        // --- Expanded Messenger Chat-Head Inspector Card ---
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedBg("#14161D", "#2A2D34", 16, 2)
            elevation = dp(12).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(300), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val headerTitle = TextView(this).apply {
            setTextColor(Color.parseColor("#F5F1E8"))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = "MIZAN • GOLD"
        }

        val closeBtn = TextView(this).apply {
            setTextColor(Color.parseColor("#9CA3AF"))
            textSize = 16f
            setPadding(dp(8), dp(2), dp(4), dp(2))
            text = "✕"
            setOnClickListener { toggleExpanded(false) }
        }
        headerRow.addView(headerTitle)
        headerRow.addView(closeBtn)

        val tierBadge = TextView(this).apply {
            setTextColor(Color.parseColor("#F59E0B"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(2))
            text = "LIVE WATCH • No active alert"
        }

        val halalText = TextView(this).apply {
            setTextColor(Color.parseColor("#10B981"))
            textSize = 11.5f
            setPadding(0, 0, 0, dp(6))
            text = "🕌 Halal Gate: Fail-Closed Active"
        }

        val reasonText = TextView(this).apply {
            setTextColor(Color.parseColor("#E5E7EB"))
            textSize = 12.5f
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = roundedBg("#1B1E27", "#2A2D34", 10, 1)
            text = "Waiting for a Shariah-verified Tier 1 breakout or Tier 2 pullback reclaim signal."
        }

        val levelsText = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(8), 0, dp(10))
            text = "Pinned: ${currentTicker.label} — tap Next to switch"
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeActionBtn(label: String, bgHex: String, fgHex: String, weight: Float = 1f): TextView =
            TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(fgHex))
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = roundedBg(bgHex, "#2A2D34", 10, 1)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
                    marginEnd = dp(6)
                }
            }

        val openAppBtn = makeActionBtn("Open App", "#10B981", "#0B110E", 1.3f).apply {
            setOnClickListener {
                toggleExpanded(false)
                val launch = Intent(this@OverlayService, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(launch)
            }
        }

        val ackBtn = makeActionBtn("Ack", "#1F2937", "#F5F1E8", 0.85f).apply {
            setOnClickListener { acknowledgeActiveSignal() }
        }

        val nextBtn = makeActionBtn("Next", "#1F2937", "#F5F1E8", 0.85f).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
            setOnClickListener { cycleTicker() }
        }

        btnRow.addView(openAppBtn)
        btnRow.addView(ackBtn)
        btnRow.addView(nextBtn)

        card.addView(headerRow)
        card.addView(tierBadge)
        card.addView(halalText)
        card.addView(reasonText)
        card.addView(levelsText)
        card.addView(btnRow)

        root.addView(pill)
        root.addView(card)

        // Drag + tap handler on the floating chat head pill
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        pill.setOnTouchListener { _, event ->
            val lp = params ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = lp.x
                    initialY = lp.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    lp.x = initialX + dx
                    lp.y = initialY + dy
                    wm.updateViewLayout(root, lp)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleExpanded(!isExpanded)
                    true
                }
                else -> false
            }
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(120)
        }

        rootView = root
        params = lp
        pillContainer = pill
        statusDot = dot
        pillText = pillLabel
        cardContainer = card
        cardHeaderTitle = headerTitle
        cardTierBadge = tierBadge
        cardHalalText = halalText
        cardReasonText = reasonText
        cardLevelsText = levelsText
        cardAckBtn = ackBtn

        wm.addView(root, lp)
    }

    private fun toggleExpanded(expand: Boolean) {
        isExpanded = expand
        cardContainer?.visibility = if (expand) View.VISIBLE else View.GONE
        updateExpandedCardUi()
    }

    private fun cycleTicker() {
        tickerIndex = (tickerIndex + 1) % WatchlistDefaults.items.size
        currentTicker = WatchlistDefaults.items[tickerIndex]
        latestPrice = null
        updateCollapsedUi()
        updateExpandedCardUi()
        triggerImmediatePriceRefresh()
        scope.launch(Dispatchers.IO) {
            try {
                supabaseClient.updateOverlayConfig(currentTicker)
            } catch (_: Exception) {
            }
        }
    }

    private fun acknowledgeActiveSignal() {
        val sig = activeSignal ?: return
        activeSignal = null
        pulseAnim?.cancel()
        pillContainer?.alpha = 1f
        updateCollapsedUi()
        updateExpandedCardUi()
        if (sig.id > 0) {
            scope.launch(Dispatchers.IO) {
                try {
                    supabaseClient.ackSignal(sig.id)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun onRealtimeSignal(signal: Signal) {
        activeSignal = signal
        updateCollapsedUi()
        updateExpandedCardUi()
        if (signal.tier == 2) {
            vibrateUrgent()
            postSignalNotification(signal)
        }
    }

    private fun updateCollapsedUi() {
        val sig = activeSignal
        val pill = pillContainer ?: return
        val dot = statusDot ?: return
        val tv = pillText ?: return

        pulseAnim?.cancel()
        pill.alpha = 1f

        when {
            sig != null && sig.tier == 2 -> {
                pill.background = roundedBg("#0D261F", "#10B981", 24, 2)
                (dot.background as? GradientDrawable)?.setColor(Color.parseColor("#10B981"))
                tv.text = "⚡ BUY ${sig.symbol} • $${formatPrice(sig.entryPrice)}"
                pulseAnim = ObjectAnimator.ofFloat(pill, "alpha", 1f, 0.72f, 1f).apply {
                    duration = 1100
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }
            sig != null && sig.tier == 1 -> {
                pill.background = roundedBg("#261D0D", "#F59E0B", 24, 2)
                (dot.background as? GradientDrawable)?.setColor(Color.parseColor("#F59E0B"))
                tv.text = "👀 ${sig.symbol} BREAKOUT"
            }
            else -> {
                pill.background = roundedBg("#111216", "#2A2D34", 24, 2)
                (dot.background as? GradientDrawable)?.setColor(Color.parseColor("#10B981"))
                val priceTxt = latestPrice?.let { "$${formatPrice(it)}" } ?: "…"
                tv.text = "${currentTicker.label} $priceTxt"
            }
        }
    }

    private fun updateExpandedCardUi() {
        val sig = activeSignal
        val card = cardContainer ?: return
        if (sig != null) {
            val isT2 = sig.tier == 2
            val accent = if (isT2) "#10B981" else "#F59E0B"
            card.background = roundedBg("#14161D", accent, 16, 2)
            cardHeaderTitle?.text = "MIZAN • ${sig.symbol}"
            cardTierBadge?.setTextColor(Color.parseColor(accent))
            cardTierBadge?.text = if (isT2) "⚡ TIER 2 CONFIRMED ENTRY" else "👀 TIER 1 BREAKOUT FORMING"
            cardHalalText?.text = "🕌 Halal Gate: PASS (${sig.shariahStatus}) • Feed: ${sig.providerUsed}"
            cardReasonText?.text = sig.reasonSummary.ifBlank { "All Mizan strategy requirements satisfied." }
            cardLevelsText?.text =
                "Entry: $${formatPrice(sig.entryPrice)}  |  SL: $${formatPrice(sig.stopLoss)}\n" +
                "2R TP: $${formatPrice(sig.tp2r)}  |  Qty: ${formatPrice(sig.positionQty)} ($${formatPrice(sig.riskUsd)} risk)\n" +
                "RSI: ${sig.rsi14}  |  ATR: ${formatPrice(sig.atr14)}  |  Vol: ${sig.volumeRatio}x"
            cardAckBtn?.visibility = View.VISIBLE
        } else {
            card.background = roundedBg("#14161D", "#2A2D34", 16, 2)
            cardHeaderTitle?.text = "MIZAN • ${currentTicker.label}"
            cardTierBadge?.setTextColor(Color.parseColor("#9CA3AF"))
            cardTierBadge?.text = "LIVE WATCH • No unacknowledged alert"
            cardHalalText?.text = "🕌 Sharlife Fail-Closed Gate Active"
            val p = latestPrice?.let { "$${formatPrice(it)}" } ?: "Fetching…"
            cardReasonText?.text =
                "Tracking ${currentTicker.symbol} live ($p). Tap Open App to review signal history or log your 100-trade manual entries."
            cardLevelsText?.text = "Strategy: 4H Gold/Crypto • 1D Stocks • Strict 2-Step Retest"
            cardAckBtn?.visibility = View.GONE
        }
    }

    private fun loadInitialConfigAndLatestSignal() {
        scope.launch(Dispatchers.IO) {
            val cfg = try {
                supabaseClient.fetchOverlayConfig()
            } catch (_: Exception) {
                null
            }
            val latestUnacked = try {
                supabaseClient.fetchRecentSignals(10).firstOrNull { !it.acknowledged }
            } catch (_: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                if (cfg != null) {
                    val idx = WatchlistDefaults.items.indexOfFirst { it.symbol.equals(cfg.symbol, true) }
                    if (idx >= 0) {
                        tickerIndex = idx
                        currentTicker = WatchlistDefaults.items[idx]
                    }
                }
                if (latestUnacked != null) {
                    activeSignal = latestUnacked
                }
                updateCollapsedUi()
                updateExpandedCardUi()
            }
        }
    }

    private fun startPricePolling() {
        pollJob?.cancel()
        pollJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                if (isScreenOn) {
                    val price = priceFetcher.fetchPrice(currentTicker)
                    if (price != null) {
                        withContext(Dispatchers.Main) {
                            latestPrice = price
                            updateCollapsedUi()
                            if (isExpanded && activeSignal == null) updateExpandedCardUi()
                        }
                    }
                }
                delay(5_000L)
            }
        }
    }

    private fun triggerImmediatePriceRefresh() {
        scope.launch(Dispatchers.IO) {
            val price = priceFetcher.fetchPrice(currentTicker)
            if (price != null) {
                withContext(Dispatchers.Main) {
                    latestPrice = price
                    updateCollapsedUi()
                    if (isExpanded && activeSignal == null) updateExpandedCardUi()
                }
            }
        }
    }

    private fun sampleSignal(tier: Int): Signal = Signal(
        id = -1L,
        createdAt = "Preview",
        tier = tier,
        symbol = currentTicker.symbol,
        assetType = currentTicker.assetType,
        shariahStatus = "shariah",
        entryPrice = latestPrice ?: 3590.50,
        stopLoss = (latestPrice ?: 3590.50) * 0.99,
        tp2r = (latestPrice ?: 3590.50) * 1.02,
        atr14 = 22.4,
        rsi14 = 63.2,
        volumeRatio = 1.75,
        reasonSummary = if (tier == 2) {
            "4H Tier 2 confirmed: broke 20-bar high, low-vol pullback retest, bullish reclaim close | EMA 7>14>28 | RSI 63.2 | Risk 1.4x ATR (<=2x) | Daily EMA28 rising"
        } else {
            "4H Tier 1 breakout: closed above 20-bar high on 1.75x avg volume | EMA 7>14>28 | RSI 63.2 | Watching 5-candle low-vol pullback"
        },
        positionQty = 0.0031,
        riskUsd = 0.10,
        providerUsed = "preview",
        acknowledged = false,
    )

    private fun vibrateUrgent() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 180, 90, 220), -1))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 180, 90, 220), -1))
            }
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "Mizan Overlay", NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Mizan Buy Signals", NotificationManager.IMPORTANCE_HIGH),
        )
    }

    private fun startForegroundCompat() {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Mizan Chat Head Active")
            .setContentText("Listening for Shariah-verified signals on Supabase Realtime")
            .setContentIntent(pi)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_SERVICE_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_SERVICE_ID, notif)
        }
    }

    private fun postSignalNotification(signal: Signal) {
        val pi = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("⚡ MIZAN BUY: ${signal.symbol} ($${formatPrice(signal.entryPrice)})")
            .setContentText(signal.reasonSummary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(signal.reasonSummary))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ALERT_ID, notif)
    }
}
