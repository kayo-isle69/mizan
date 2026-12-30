package com.mizan.overlay

import android.Manifest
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
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_SET_TICKER = "com.mizan.overlay.SET_TICKER"
        const val ACTION_TEST_TIER1 = "com.mizan.overlay.TEST_TIER1"
        const val ACTION_TEST_TIER2 = "com.mizan.overlay.TEST_TIER2"
        const val ACTION_START_WATCHER = "com.mizan.overlay.START_WATCHER"
        const val ACTION_STOP_WATCHER = "com.mizan.overlay.STOP_WATCHER"
        const val ACTION_SHOW_BUBBLE = "com.mizan.overlay.SHOW_BUBBLE"
        const val ACTION_HIDE_BUBBLE = "com.mizan.overlay.HIDE_BUBBLE"
        const val ACTION_REFRESH_TRIGGERS = "com.mizan.overlay.REFRESH_TRIGGERS"

        const val EXTRA_SYMBOL = "symbol"
        const val EXTRA_LABEL = "label"
        const val EXTRA_TYPE = "asset_type"

        private const val CHANNEL_SERVICE = "mizan_overlay_service"
        private const val CHANNEL_ALERTS = "mizan_signal_alerts"
        private const val CHANNEL_PRICE_TRIGGERS = "mizan_price_triggers"
        private const val NOTIF_SERVICE_ID = 1001
        private const val NOTIF_ALERT_ID = 2001
        private const val NOTIF_TRIGGER_BASE_ID = 3001

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isBubbleVisible: Boolean = false
            private set

        @Volatile
        var isWatcherEnabled: Boolean = false
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var devicePrefs: DevicePrefs
    private lateinit var priceFetcher: PriceFetcher
    private val supabaseClient = SupabaseClient()

    private lateinit var wm: WindowManager
    private var listener: SupabaseListener? = null
    private var receiverRegistered = false

    private var rootView: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null

    private var pillContainer: LinearLayout? = null
    private var statusDot: View? = null
    private var pillText: TextView? = null
    private var pulseAnim: ObjectAnimator? = null

    private var cardContainer: LinearLayout? = null
    private var cardHeaderTitle: TextView? = null
    private var cardTierBadge: TextView? = null
    private var cardHalalText: TextView? = null
    private var cardReasonText: TextView? = null
    private var cardLevelsText: TextView? = null
    private var cardAckBtn: TextView? = null

    private var tickerIndex = 0
    @Volatile
    private var currentTicker: TickerItem = WatchlistDefaults.items[0]
    private var latestPrice: Double? = null
    private var activeSignal: Signal? = null
    private var isExpanded = false
    @Volatile
    private var isScreenOn = true
    private var pollJob: Job? = null
    private var triggerPollJob: Job? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenOn = false
                    pulseAnim?.pause()
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenOn = true
                    pulseAnim?.resume()
                    triggerImmediatePriceRefresh()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        devicePrefs = DevicePrefs(this)
        priceFetcher = PriceFetcher { devicePrefs.finnhubApiKey }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        createNotificationChannels()
        startForegroundCompat()

        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true

        loadInitialConfigAndLatestSignal()
        listener = SupabaseListener(onSignal = { signal -> onRealtimeSignal(signal) }).also {
            it.start()
        }
        startPricePolling()
        startTriggerPolling()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            ACTION_START_WATCHER -> {
                isWatcherEnabled = true
                if (triggerPollJob == null || triggerPollJob?.isActive != true) {
                    startTriggerPolling()
                } else {
                    checkPriceTriggersOnce()
                }
            }
            ACTION_STOP_WATCHER -> {
                isWatcherEnabled = false
                triggerPollJob?.cancel()
                triggerPollJob = null
                if (!isBubbleVisible) {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
            ACTION_HIDE_BUBBLE -> {
                detachOverlayView()
                if (!isWatcherEnabled) {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
            ACTION_REFRESH_TRIGGERS -> {
                if (isWatcherEnabled) checkPriceTriggersOnce()
            }
            ACTION_SET_TICKER -> {
                val sym = intent.getStringExtra(EXTRA_SYMBOL)?.uppercase()
                if (!sym.isNullOrBlank()) {
                    val list = devicePrefs.pinnedWatchlist
                    val idx = list.indexOfFirst { it.symbol.equals(sym, true) }
                    currentTicker = if (idx >= 0) {
                        tickerIndex = idx
                        list[idx]
                    } else {
                        TickerItem(
                            symbol = sym,
                            label = intent.getStringExtra(EXTRA_LABEL) ?: sym,
                            assetType = intent.getStringExtra(EXTRA_TYPE) ?: "stock",
                        )
                    }
                    latestPrice = null
                    updateCollapsedUi()
                    updateExpandedCardUi()
                    triggerImmediatePriceRefresh()
                }
            }
            ACTION_TEST_TIER1 -> {
                ensureOverlayAttached()
                onRealtimeSignal(sampleSignal(tier = 1))
            }
            ACTION_TEST_TIER2 -> {
                ensureOverlayAttached()
                onRealtimeSignal(sampleSignal(tier = 2))
            }
            else -> {
                // Default / ACTION_SHOW_BUBBLE: attach floating chat head when overlay perm is granted
                if (Settings.canDrawOverlays(this)) {
                    ensureOverlayAttached()
                } else if (!isWatcherEnabled && devicePrefs.localTriggers.none { it.active }) {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        isBubbleVisible = false
        isWatcherEnabled = false
        pollJob?.cancel()
        triggerPollJob?.cancel()
        listener?.stop()
        listener = null
        pulseAnim?.cancel()
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        detachOverlayView()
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

    private fun ensureOverlayAttached() {
        if (rootView != null || !Settings.canDrawOverlays(this)) return
        setupOverlayView()
        isBubbleVisible = true
        updateCollapsedUi()
        updateExpandedCardUi()
    }

    private fun detachOverlayView() {
        pulseAnim?.cancel()
        rootView?.let {
            if (it.isAttachedToWindow) {
                try {
                    wm.removeView(it)
                } catch (_: Exception) {
                }
            }
        }
        rootView = null
        params = null
        pillContainer = null
        statusDot = null
        pillText = null
        cardContainer = null
        cardHeaderTitle = null
        cardTierBadge = null
        cardHalalText = null
        cardReasonText = null
        cardLevelsText = null
        cardAckBtn = null
        isExpanded = false
        isBubbleVisible = false
    }

    private fun setupOverlayView() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(14), dp(8))
            background = roundedBg("#0B0E11", "#2B3139", 24, 2)
            elevation = dp(8).toFloat()
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(DesignTokens.TRADING_UP)
            }
        }

        val pillLabel = TextView(this).apply {
            setTextColor(DesignTokens.TEXT_PRIMARY)
            textSize = 13f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            text = "${currentTicker.label} …"
        }

        pill.addView(dot)
        pill.addView(pillLabel)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedBg("#1E2329", "#2B3139", 14, 2)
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
            setTextColor(DesignTokens.TEXT_STRONG)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = "MIZAN • GOLD"
        }

        val closeBtn = TextView(this).apply {
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            textSize = 16f
            setPadding(dp(8), dp(2), dp(4), dp(2))
            text = "✕"
            setOnClickListener { toggleExpanded(false) }
        }
        headerRow.addView(headerTitle)
        headerRow.addView(closeBtn)

        val tierBadge = TextView(this).apply {
            setTextColor(DesignTokens.PRIMARY)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(2))
            text = "LIVE WATCH • No active alert"
        }

        val halalText = TextView(this).apply {
            setTextColor(DesignTokens.TRADING_UP)
            textSize = 11.5f
            setPadding(0, 0, 0, dp(6))
            text = "Halal Gate: Fail-Closed Active"
        }

        val reasonText = TextView(this).apply {
            setTextColor(DesignTokens.TEXT_PRIMARY)
            textSize = 12.5f
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = roundedBg("#0B0E11", "#2B3139", 8, 1)
            text = "Watching Shariah-verified strategy setups & your active price triggers."
        }

        val levelsText = TextView(this).apply {
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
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
                background = roundedBg(bgHex, "#2B3139", 8, 1)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
                    marginEnd = dp(6)
                }
            }

        val openAppBtn = makeActionBtn("Open Chart", "#FCD535", "#181A20", 1.3f).apply {
            setOnClickListener {
                toggleExpanded(false)
                val launch = Intent(this@OverlayService, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(launch)
            }
        }

        val ackBtn = makeActionBtn("Ack", "#2B3139", "#EAECEF", 0.85f).apply {
            setOnClickListener { acknowledgeActiveSignal() }
        }

        val nextBtn = makeActionBtn("Next", "#2B3139", "#EAECEF", 0.85f).apply {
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
                    val maxW = (resources.displayMetrics.widthPixels - dp(80)).coerceAtLeast(0)
                    val maxH = (resources.displayMetrics.heightPixels - dp(80)).coerceAtLeast(0)
                    lp.x = (initialX + dx).coerceIn(0, maxW)
                    lp.y = (initialY + dy).coerceIn(0, maxH)
                    if (root.isAttachedToWindow) wm.updateViewLayout(root, lp)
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
        val list = devicePrefs.pinnedWatchlist
        if (list.isEmpty()) return
        tickerIndex = (tickerIndex + 1) % list.size
        val next = list[tickerIndex]
        currentTicker = next
        latestPrice = null
        updateCollapsedUi()
        updateExpandedCardUi()
        triggerImmediatePriceRefresh()
        val token = devicePrefs.ownerToken
        if (token.isNotBlank()) {
            scope.launch(Dispatchers.IO) {
                try {
                    supabaseClient.updateOverlayConfig(next, token)
                } catch (_: Exception) {
                }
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
            val token = devicePrefs.ownerToken
            if (token.isBlank()) {
                Toast.makeText(this, "Dismissed locally — set Owner Token in Settings to sync ack", Toast.LENGTH_SHORT).show()
                return
            }
            scope.launch(Dispatchers.IO) {
                try {
                    supabaseClient.ackSignal(sig.id, token)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun onRealtimeSignal(signal: Signal) {
        val current = activeSignal
        if (current != null && current.tier == 2 && signal.tier == 1) return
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
                pill.background = roundedBg("#102920", "#0ECB81", 24, 2)
                (dot.background as? GradientDrawable)?.setColor(DesignTokens.TRADING_UP)
                tv.text = "⚡ BUY ${sig.symbol} • $${formatPrice(sig.entryPrice)}"
                pulseAnim = ObjectAnimator.ofFloat(pill, "alpha", 1f, 0.72f, 1f).apply {
                    duration = 1100
                    repeatCount = ValueAnimator.INFINITE
                    start()
                    if (!isScreenOn) pause()
                }
            }
            sig != null && sig.tier == 1 -> {
                pill.background = roundedBg("#2B2410", "#FCD535", 24, 2)
                (dot.background as? GradientDrawable)?.setColor(DesignTokens.PRIMARY)
                tv.text = "👀 ${sig.symbol} BREAKOUT"
            }
            else -> {
                pill.background = roundedBg("#0B0E11", "#2B3139", 24, 2)
                (dot.background as? GradientDrawable)?.setColor(DesignTokens.TRADING_UP)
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
            val accent = if (isT2) "#0ECB81" else "#FCD535"
            card.background = roundedBg("#1E2329", accent, 14, 2)
            cardHeaderTitle?.text = "MIZAN • ${sig.symbol}"
            cardTierBadge?.setTextColor(Color.parseColor(accent))
            cardTierBadge?.text = if (isT2) "⚡ TIER 2 CONFIRMED ENTRY" else "👀 TIER 1 BREAKOUT FORMING"
            cardHalalText?.text = "Halal Gate: PASS (${sig.shariahStatus}) • Feed: ${sig.providerUsed}"
            cardReasonText?.text = sig.reasonSummary.ifBlank { "All Mizan strategy requirements satisfied." }
            cardLevelsText?.text =
                "Entry: $${formatPrice(sig.entryPrice)}  |  SL: $${formatPrice(sig.stopLoss)}\n" +
                "2R TP: $${formatPrice(sig.tp2r)}  |  Qty: ${formatPrice(sig.positionQty)} ($${formatPrice(sig.riskUsd)} risk)\n" +
                "RSI: ${sig.rsi14}  |  ATR: ${formatPrice(sig.atr14)}  |  Vol: ${sig.volumeRatio}x"
            cardAckBtn?.visibility = View.VISIBLE
        } else {
            card.background = roundedBg("#1E2329", "#2B3139", 14, 2)
            cardHeaderTitle?.text = "MIZAN • ${currentTicker.label}"
            cardTierBadge?.setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            val activeTrigCount = devicePrefs.localTriggers.count { it.active }
            cardTierBadge?.text = "LIVE WATCH • $activeTrigCount active price trigger(s)"
            cardHalalText?.text = "Sharlife Fail-Closed Gate Active"
            val p = latestPrice?.let { "$${formatPrice(it)}" } ?: "Fetching…"
            cardReasonText?.text =
                "Tracking ${currentTicker.symbol} live ($p). Tap Open Chart to view candlesticks, strategy match %, or manage price alerts."
            cardLevelsText?.text = "4H Gold/Crypto • 1D Stocks/Materials • Live Price Triggers"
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
                    val list = devicePrefs.pinnedWatchlist
                    val idx = list.indexOfFirst { it.symbol.equals(cfg.symbol, true) }
                    if (idx >= 0) {
                        tickerIndex = idx
                        currentTicker = list[idx]
                    } else {
                        currentTicker = cfg
                    }
                }
                if (latestUnacked != null && (activeSignal == null || latestUnacked.id > (activeSignal?.id ?: -1L))) {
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
                if (isScreenOn && isBubbleVisible) {
                    val target = currentTicker
                    val price = priceFetcher.fetchPrice(target)
                    if (price != null) {
                        withContext(Dispatchers.Main) {
                            if (currentTicker.symbol == target.symbol) {
                                latestPrice = price
                                updateCollapsedUi()
                                if (isExpanded && activeSignal == null) updateExpandedCardUi()
                            }
                        }
                    }
                }
                delay(5_000L)
            }
        }
    }

    private fun startTriggerPolling() {
        triggerPollJob?.cancel()
        triggerPollJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                if (isWatcherEnabled) {
                    runTriggerCheckInternal()
                }
                delay(if (isScreenOn) 20_000L else 60_000L)
            }
        }
    }

    private fun checkPriceTriggersOnce() {
        scope.launch(Dispatchers.IO) { runTriggerCheckInternal() }
    }

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private suspend fun runTriggerCheckInternal() {
        if (!currentCoroutineContext().isActive) return
        // Do not silently consume triggers on Android 13+ before notification permission is granted.
        if (!hasNotificationPermission()) return

        val triggers = try {
            if (supabaseClient.isConfigured) {
                val remote = supabaseClient.fetchPriceTriggers()
                devicePrefs.mergeRemoteTriggers(remote)
            } else {
                devicePrefs.localTriggers
            }
        } catch (_: Exception) {
            devicePrefs.localTriggers
        }

        val active = triggers.filter { it.active }
        if (active.isEmpty()) return

        val quoteCache = HashMap<String, Double?>()
        val token = devicePrefs.ownerToken

        for (trig in active) {
            if (!currentCoroutineContext().isActive) return
            val cacheKey = "${trig.symbol}:${trig.assetType}"
            val price = if (quoteCache.containsKey(cacheKey)) {
                quoteCache[cacheKey]
            } else {
                val fetched = priceFetcher.fetchPrice(TickerItem(trig.symbol, trig.label, trig.assetType))
                quoteCache[cacheKey] = fetched
                fetched
            } ?: continue

            if (!currentCoroutineContext().isActive) return

            if (!PriceTriggerMatcher.isHit(trig.direction, trig.targetPrice, price, trig.anchorPrice)) {
                // Establish a baseline for TOUCH triggers created when an initial quote was unavailable.
                if (trig.direction == "TOUCH" && trig.anchorPrice == null) {
                    devicePrefs.upsertLocalTrigger(trig.copy(anchorPrice = price))
                }
                continue
            }

            if (trig.id > 0 && supabaseClient.isConfigured) {
                if (token.isNotBlank()) {
                    val fired = try {
                        supabaseClient.firePriceTrigger(token, trig.id, price, expectedGeneration = trig.armingGeneration)
                    } catch (_: Exception) {
                        null
                    }
                    if (fired != null) {
                        devicePrefs.upsertLocalTrigger(fired)
                        devicePrefs.markNotifiedReceipt(trig.id, trig.armingGeneration)
                        // NotificationManager & Vibrator are thread-safe; deliver directly so Main cancellation cannot drop it.
                        postPriceTriggerNotification(trig, price)
                        vibrateUrgent()
                    }
                } else if (!devicePrefs.hasNotifiedReceipt(trig.id, trig.armingGeneration)) {
                    // Without an owner token, do not clobber remote active state; record a per-device receipt so it notifies once.
                    devicePrefs.markNotifiedReceipt(trig.id, trig.armingGeneration)
                    postPriceTriggerNotification(trig, price)
                    vibrateUrgent()
                }
            } else {
                // Local-only trigger (negative ID): post notification first, then commit inactive state.
                if (!currentCoroutineContext().isActive) return
                postPriceTriggerNotification(trig, price)
                vibrateUrgent()
                val updated = trig.copy(
                    active = false,
                    triggeredAt = Instant.now().toString(),
                    triggeredPrice = price,
                )
                devicePrefs.upsertLocalTrigger(updated)
            }
        }
    }

    private fun triggerImmediatePriceRefresh() {
        scope.launch(Dispatchers.IO) {
            val target = currentTicker
            val price = priceFetcher.fetchPrice(target)
            if (price != null) {
                withContext(Dispatchers.Main) {
                    if (currentTicker.symbol == target.symbol) {
                        latestPrice = price
                        updateCollapsedUi()
                        if (isExpanded && activeSignal == null) updateExpandedCardUi()
                    }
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
            NotificationChannel(CHANNEL_SERVICE, "Mizan Active Watcher", NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Mizan Buy Signals", NotificationManager.IMPORTANCE_HIGH),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PRICE_TRIGGERS, "Mizan Price Alerts", NotificationManager.IMPORTANCE_HIGH),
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
            .setContentTitle("Mizan Terminal Watcher Active")
            .setContentText("Monitoring live price triggers & Shariah-verified signals")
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
        val notifId = NOTIF_ALERT_ID + ((if (signal.id > 0) signal.id else System.currentTimeMillis()) % 1000).toInt()
        val notif = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("⚡ MIZAN BUY: ${signal.symbol} ($${formatPrice(signal.entryPrice)})")
            .setContentText(signal.reasonSummary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(signal.reasonSummary))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        getSystemService(NotificationManager::class.java).notify(notifId, notif)
    }

    private fun postPriceTriggerNotification(trigger: PriceTrigger, livePrice: Double) {
        val pi = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val verb = when (trigger.direction) {
            "UP" -> "crossed above"
            "DOWN" -> "dropped below"
            else -> "touched"
        }
        val title = "🔔 ${trigger.label} ${trigger.direction} $${formatPrice(trigger.targetPrice)}"
        val notePart = if (trigger.note.isNotBlank()) " • ${trigger.note}" else ""
        val body = "${trigger.symbol} $verb $${formatPrice(trigger.targetPrice)} (live: $${formatPrice(livePrice)})$notePart"
        val notifId = NOTIF_TRIGGER_BASE_ID + (abs(trigger.id) % 1000).toInt()

        val notif = NotificationCompat.Builder(this, CHANNEL_PRICE_TRIGGERS)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        getSystemService(NotificationManager::class.java).notify(notifId, notif)
    }
}
