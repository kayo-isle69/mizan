package com.mizan.overlay

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val supabaseClient = SupabaseClient()
    private val authClient = SupabaseAuthClient()
    private val searchRepo = AssetSearchRepository()
    private lateinit var devicePrefs: DevicePrefs
    private lateinit var marketRepo: MarketDataRepository

    // Navigation
    private var activeTab = 0 // 0=Chart, 1=Calc, 2=Alerts, 3=Journal, 4=Settings
    private lateinit var tabContainers: List<View>
    private lateinit var navButtons: List<TextView>
    private lateinit var bottomNavBar: LinearLayout

    // Tab 0: Chart Terminal
    private lateinit var searchInput: EditText
    private lateinit var searchClearBtn: TextView
    private lateinit var searchResultsCard: LinearLayout
    private lateinit var searchResultsList: LinearLayout
    private lateinit var searchCatChips: Map<String, TextView>
    private var activeSearchCategory = "ALL"
    private var searchJob: Job? = null
    private var chartLoadJob: Job? = null

    private lateinit var watchlistChipsRow: LinearLayout
    private lateinit var assetSymbolTitle: TextView
    private lateinit var assetSubtitle: TextView
    private lateinit var assetCategoryBadge: TextView
    private lateinit var assetPriceText: TextView
    private lateinit var assetChangeText: TextView
    private lateinit var tf4hBtn: TextView
    private lateinit var tf1dBtn: TextView
    private lateinit var pinWatchlistBtn: TextView
    private lateinit var chartView: CandlestickChartView
    private lateinit var chartLegendText: TextView
    private lateinit var scorePercentText: TextView
    private lateinit var scoreStatusBadge: TextView
    private lateinit var scoreBarFill: View
    private lateinit var activeSetupBanner: TextView
    private lateinit var indicatorsStrip: TextView
    private lateinit var rulesContainer: LinearLayout

    private var currentTicker: TickerItem = WatchlistDefaults.items[0]
    private var currentTimeframe = "4H"
    private var currentSnapshot: ChartSnapshot? = null

    // Tab 1: 3-Variant Fee-Aware Trade Calculator (Target, Close P&L, Stop Loss)
    private lateinit var calcSubtitleText: TextView
    private lateinit var calcVariantTargetBtn: TextView
    private lateinit var calcVariantCloseBtn: TextView
    private lateinit var calcVariantStopBtn: TextView
    private lateinit var calcEntryInput: EditText
    private lateinit var calcInvestedInput: EditText
    private lateinit var calcValueLabelText: TextView
    private lateinit var calcProfitInput: EditText
    private lateinit var calcBuyFeeInput: EditText
    private lateinit var calcSellFeeInput: EditText
    private lateinit var calcModeUsdBtn: TextView
    private lateinit var calcModePctBtn: TextView
    private lateinit var calcSlPriceBtn: TextView
    private lateinit var calcSlUsdBtn: TextView
    private lateinit var calcSlPctBtn: TextView
    private lateinit var calcUseLiveBtn: TextView
    private lateinit var calcUseLiveCloseBtn: TextView
    private lateinit var calcFeeSummaryText: TextView
    private lateinit var calcResultCard: LinearLayout
    private lateinit var calcHeroLabelText: TextView
    private lateinit var calcHeroPriceText: TextView
    private lateinit var calcHeroSubText: TextView
    private lateinit var calcBreakdownText: TextView
    private lateinit var calcSetAlertBtn: Button
    private var calcVariant: CalcVariant = CalcVariant.TARGET
    private var calcProfitMode: ProfitTargetMode = ProfitTargetMode.USDT
    private var calcStopLossMode: StopLossInputMode = StopLossInputMode.PRICE
    private val calcInputCache = mutableMapOf<String, String>()
    private var lastCalcResult: ProfitCalcResult? = null
    private var calcAsset: TickerItem = WatchlistDefaults.items[0]
    private var calcEntryEditGen: Long = 0L
    private var calcCloseEditGen: Long = 0L
    private var calcProgrammaticEntryEdit: Boolean = false
    private var calcProgrammaticValueEdit: Boolean = false
    private var calcQuoteJob: Job? = null
    private var calcCloseQuoteJob: Job? = null

    // Serialized coalescing cloud upload worker (prevents out-of-order overwrites)
    private var cloudUploadJob: Job? = null
    private var cloudUploadRequested: Boolean = false
    private var cloudUploadNotifyToast: Boolean = false

    // Tab 2: Price Alerts
    private lateinit var watcherStatusBadge: TextView
    private lateinit var triggersListContainer: LinearLayout
    private var allTriggers: List<PriceTrigger> = emptyList()
    private var liveQuoteMap: Map<String, Double> = emptyMap()

    // Tab 3: Journal
    private lateinit var statsText: TextView
    private lateinit var signalsListContainer: LinearLayout
    private var allSignals: List<Signal> = emptyList()
    private var activeJournalFilter = "ALL"

    // Tab 4: Settings
    private lateinit var accountStatusText: TextView
    private lateinit var accountSignInBtn: Button
    private lateinit var accountSignUpBtn: Button
    private lateinit var accountSyncBtn: Button
    private lateinit var accountSignOutBtn: Button
    private lateinit var overlayPermStatus: TextView
    private lateinit var toggleOverlayBtn: Button
    private lateinit var toggleWatcherBtn: Button
    private lateinit var tickerSpinner: Spinner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        devicePrefs = DevicePrefs(this)
        marketRepo = MarketDataRepository { devicePrefs.finnhubApiKey }

        val launchSym = intent?.getStringExtra(OverlayService.EXTRA_SYMBOL)?.trim()?.takeIf { it.isNotBlank() }
        val savedSym = launchSym ?: devicePrefs.lastSelectedSymbol
        val localMatch = devicePrefs.pinnedWatchlist.firstOrNull { it.symbol.equals(savedSym, true) }
        currentTicker = localMatch
            ?: devicePrefs.pinnedWatchlist.firstOrNull()
            ?: WatchlistDefaults.items[0]
        calcAsset = currentTicker
        currentTimeframe = defaultTimeframeFor(currentTicker)

        setContentView(buildRootUi())
        selectTab(0)
        rebuildWatchlistChips()
        loadChartFor(currentTicker, currentTimeframe)
        if (launchSym != null && localMatch == null) {
            scope.launch {
                val found = withContext(Dispatchers.IO) {
                    searchRepo.search(launchSym, "ALL").firstOrNull { it.symbol.equals(launchSym, true) }
                }
                if (found != null) {
                    selectTab(0)
                    selectAsset(found)
                }
            }
        }
        loadTriggers(fetchQuotes = false)
        loadSignals()
        refreshSettingsUi()
        if (devicePrefs.isSignedIn) {
            syncAccountFromCloud(silent = true)
        }

        addOnNewIntentListener { incoming ->
            setIntent(incoming)
            val sym = incoming.getStringExtra(OverlayService.EXTRA_SYMBOL)?.trim()
            if (!sym.isNullOrBlank()) {
                val localMatch = devicePrefs.pinnedWatchlist.firstOrNull { it.symbol.equals(sym, true) }
                if (localMatch != null) {
                    selectTab(0)
                    selectAsset(localMatch)
                } else {
                    scope.launch {
                        val found = withContext(Dispatchers.IO) {
                            searchRepo.search(sym, "ALL").firstOrNull { it.symbol.equals(sym, true) }
                        }
                        if (found != null) {
                            selectTab(0)
                            selectAsset(found)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshSettingsUi()
        loadTriggers(fetchQuotes = activeTab == 2)
        if (activeTab == 3) loadSignals()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            refreshSettingsUi()
            if (OverlayService.isWatcherEnabled) {
                try {
                    startService(Intent(this, OverlayService::class.java).apply {
                        action = OverlayService.ACTION_REFRESH_TRIGGERS
                    })
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun dp(v: Int): Int = DesignTokens.dp(this, v)

    private fun defaultTimeframeFor(item: TickerItem): String =
        if (item.assetType == "stock" || item.assetType == "material") "1D" else "4H"

    private fun buildRootUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(DesignTokens.CANVAS_DARK)
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT,
            )
        }

        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }

        val chartTab = buildChartTab()
        val calcTab = buildCalcTab()
        val alertsTab = buildAlertsTab()
        val journalTab = buildJournalTab()
        val settingsTab = buildSettingsTab()

        tabContainers = listOf(chartTab, calcTab, alertsTab, journalTab, settingsTab)
        tabContainers.forEach { tab ->
            contentFrame.addView(
                tab,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }

        bottomNavBar = buildBottomNav()

        root.addView(contentFrame)
        root.addView(bottomNavBar)

        // Android 15 (targetSdk 35) edge-to-edge + cutout + IME inset safety
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomInset = maxOf(bars.bottom, ime.bottom)
            contentFrame.setPadding(bars.left, bars.top, bars.right, 0)
            bottomNavBar.setPadding(bars.left, dp(6), bars.right, dp(6) + bottomInset)
            insets
        }
        root.post {
            ViewCompat.requestApplyInsets(root)
            root.requestFocus()
        }

        return root
    }

    private fun buildBottomNav(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(DesignTokens.SURFACE_CARD)
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val labels = listOf("Chart", "Calc", "Alerts", "Journal", "Settings")
        val buttons = mutableListOf<TextView>()
        labels.forEachIndexed { idx, title ->
            val tv = TextView(this).apply {
                text = title
                gravity = Gravity.CENTER
                textSize = 11f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                minimumHeight = dp(42)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(2), dp(10), dp(2), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(2)
                    marginEnd = dp(2)
                }
                setOnClickListener { selectTab(idx) }
            }
            buttons.add(tv)
            bar.addView(tv)
        }
        navButtons = buttons
        return bar
    }

    private fun selectTab(index: Int) {
        activeTab = index
        tabContainers.forEachIndexed { i, v ->
            v.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        updateBottomNavStyles()
        when (index) {
            1 -> {
                calcUseLiveBtn.text = "Use ${currentTicker.label}"
                updateCalcLiveCloseButtonLabel()
                recalculateProfitTarget()
            }
            2 -> loadTriggers(fetchQuotes = true)
            3 -> loadSignals()
            4 -> refreshSettingsUi()
        }
    }

    private fun updateBottomNavStyles() {
        val activeTriggerCount = allTriggers.count { it.active }
        val titles = listOf(
            "Chart",
            "Calc",
            if (activeTriggerCount > 0) "Alerts·$activeTriggerCount" else "Alerts",
            "Journal",
            "Settings",
        )
        navButtons.forEachIndexed { i, tv ->
            tv.text = titles[i]
            val selected = i == activeTab
            tv.setTextColor(if (selected) DesignTokens.PRIMARY else DesignTokens.TEXT_MUTED_STRONG)
            tv.background = if (selected) {
                DesignTokens.roundedBg(this, DesignTokens.SURFACE_ELEVATED, DesignTokens.PRIMARY, 8, 1)
            } else {
                null
            }
        }
    }

    // =========================================================================
    // TAB 0: CHART-FIRST TRADING TERMINAL
    // =========================================================================

    private fun buildChartTab(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(DesignTokens.CANVAS_DARK)
            isFillViewport = true
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        // --- 1. Universal Search Bar (Materials, Stocks, Crypto) ---
        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.HAIRLINE, 10)
            setPadding(dp(12), dp(2), dp(8), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44),
            ).apply { bottomMargin = dp(8) }
        }
        searchBox.addView(TextView(this).apply {
            text = "⌕"
            textSize = 18f
            setTextColor(DesignTokens.PRIMARY)
            setPadding(0, 0, dp(8), 0)
        })
        searchInput = EditText(this).apply {
            hint = "Search materials (gold, silver), stocks, crypto…"
            setHintTextColor(DesignTokens.TEXT_MUTED)
            setTextColor(DesignTokens.TEXT_STRONG)
            textSize = 13.5f
            background = null
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    searchResultsCard.visibility = View.VISIBLE
                    searchClearBtn.visibility = View.VISIBLE
                    runSearch(text.toString())
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString() ?: ""
                    searchClearBtn.visibility = if (q.isNotEmpty() || searchResultsCard.visibility == View.VISIBLE) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
                    searchResultsCard.visibility = View.VISIBLE
                    runSearch(q)
                }
            })
        }
        searchClearBtn = TextView(this).apply {
            text = "✕"
            textSize = 15f
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(dp(10), dp(6), dp(6), dp(6))
            visibility = View.GONE
            setOnClickListener {
                searchInput.setText("")
                searchInput.clearFocus()
                searchResultsCard.visibility = View.GONE
                visibility = View.GONE
            }
        }
        searchBox.addView(searchInput)
        searchBox.addView(searchClearBtn)
        root.addView(searchBox)

        // --- Collapsible Search Results Dropdown ---
        searchResultsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.HAIRLINE, 12)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        val catScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }
        val catRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val cats = listOf("ALL" to "All", "MATERIALS" to "Materials", "STOCKS" to "Stocks", "CRYPTO" to "Crypto")
        val catMap = LinkedHashMap<String, TextView>()
        cats.forEach { (key, label) ->
            val chip = TextView(this).apply {
                text = label
                textSize = 11.5f
                maxLines = 1
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(10), dp(5), dp(10), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) }
                setOnClickListener {
                    activeSearchCategory = key
                    updateSearchCategoryStyles()
                    runSearch(searchInput.text.toString())
                }
            }
            catMap[key] = chip
            catRow.addView(chip)
        }
        searchCatChips = catMap
        updateSearchCategoryStyles()
        catScroll.addView(catRow)
        searchResultsCard.addView(catScroll)

        searchResultsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        searchResultsCard.addView(searchResultsList)
        root.addView(searchResultsCard)

        // --- 2. Pinned Watchlist Horizontal Strip ---
        val watchlistScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        watchlistChipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        watchlistScroll.addView(watchlistChipsRow)
        root.addView(watchlistScroll)

        // --- 3. Asset Header Card (Price, % Change, Timeframe, Quick Actions) ---
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.HAIRLINE, 12)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }

        // Row 1: Symbol title (left) + Live Price (right) — never collides on narrow phones
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        assetSymbolTitle = TextView(this).apply {
            text = currentTicker.label
            textSize = 19f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        assetPriceText = TextView(this).apply {
            text = "$—"
            textSize = 20f
            maxLines = 1
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(DesignTokens.TEXT_STRONG)
        }
        titleRow.addView(assetSymbolTitle)
        titleRow.addView(assetPriceText)
        headerCard.addView(titleRow)

        // Row 2: Category badge + Subtitle (left) + % Change / Provider (right)
        val subRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        assetCategoryBadge = TextView(this).apply {
            text = currentTicker.categoryTag()
            textSize = 9.5f
            maxLines = 1
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.AMBER_BG, DesignTokens.PRIMARY, 4, 1)
            setPadding(dp(5), dp(2), dp(5), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(6) }
        }
        assetSubtitle = TextView(this).apply {
            text = "${currentTicker.symbol} • ${currentTicker.name}"
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        assetChangeText = TextView(this).apply {
            text = "Loading…"
            textSize = 11.5f
            maxLines = 1
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
        }
        subRow.addView(assetCategoryBadge)
        subRow.addView(assetSubtitle)
        subRow.addView(assetChangeText)
        headerCard.addView(subRow)

        // Row 3: Timeframe toggle (left) + Refresh (right)
        val tfRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        tf4hBtn = compactChip("4H") {
            if (currentTimeframe != "4H") {
                currentTimeframe = "4H"
                loadChartFor(currentTicker, "4H")
            }
        }
        tf1dBtn = compactChip("1D") {
            if (currentTimeframe != "1D") {
                currentTimeframe = "1D"
                loadChartFor(currentTicker, "1D")
            }
        }
        val tfSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        val refreshBtn = compactChip("↻ Refresh") {
            loadChartFor(currentTicker, currentTimeframe)
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        }
        tfRow.addView(tf4hBtn)
        tfRow.addView(tf1dBtn)
        tfRow.addView(tfSpacer)
        tfRow.addView(refreshBtn)
        headerCard.addView(tfRow)

        // Row 4: Full-width evenly distributed action buttons (no horizontal clipping on 360dp screens)
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val addAlertBtn = TextView(this).apply {
            text = "+ Price Alert"
            gravity = Gravity.CENTER
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.ON_PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.PRIMARY, DesignTokens.PRIMARY, 6, 0)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { openMultiTriggerDialog(prefill = currentTicker) }
        }
        pinWatchlistBtn = TextView(this).apply {
            text = "★ Watched"
            gravity = Gravity.CENTER
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_ELEVATED, DesignTokens.HAIRLINE, 6)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                val wasPinned = devicePrefs.isPinned(currentTicker.symbol)
                if (!wasPinned && devicePrefs.pinnedWatchlist.size >= DevicePrefs.MAX_WISHLIST_SIZE) {
                    Toast.makeText(this@MainActivity, "Wishlist limit reached (${DevicePrefs.MAX_WISHLIST_SIZE} max)", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val pinned = devicePrefs.togglePinned(currentTicker)
                onWishlistChanged()
                Toast.makeText(
                    this@MainActivity,
                    if (pinned) "Added ${currentTicker.label} to Live Wishlist" else "Removed ${currentTicker.label} from Live Wishlist",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        val pinHeadBtn = TextView(this).apply {
            text = "Chat Head"
            gravity = Gravity.CENTER
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_ELEVATED, DesignTokens.HAIRLINE, 6)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f)
            setOnClickListener { pinToChatHead(currentTicker) }
        }

        actionRow.addView(addAlertBtn)
        actionRow.addView(pinWatchlistBtn)
        actionRow.addView(pinHeadBtn)
        headerCard.addView(actionRow)
        root.addView(headerCard)

        // --- 4. Interactive Candlestick Chart Card ---
        val chartCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.CANVAS_DARK, DesignTokens.HAIRLINE, 12)
            setPadding(dp(6), dp(8), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        chartLegendText = TextView(this).apply {
            text = "EMA7 (Yellow) • EMA14 (Cyan) • EMA28 (Purple) • Hold chart to inspect"
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(dp(6), 0, dp(6), dp(4))
        }
        chartView = CandlestickChartView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(235),
            )
        }
        chartCard.addView(chartLegendText)
        chartCard.addView(chartView)
        root.addView(chartCard)

        // --- 5. Strategy Requirements Match % Card ---
        val strategyCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.HAIRLINE, 12)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val scoreHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scoreHeader.addView(TextView(this).apply {
            text = "Strategy Match"
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        })
        scoreStatusBadge = TextView(this).apply {
            text = "LOADING"
            textSize = 10f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_ELEVATED, DesignTokens.HAIRLINE, 6)
            setPadding(dp(7), dp(3), dp(7), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(8) }
        }
        scorePercentText = TextView(this).apply {
            text = "—%"
            textSize = 20f
            maxLines = 1
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(DesignTokens.PRIMARY)
        }
        scoreHeader.addView(scoreStatusBadge)
        scoreHeader.addView(scorePercentText)
        strategyCard.addView(scoreHeader)

        // Visual progress meter
        val barTrack = FrameLayout(this).apply {
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.CANVAS_DARK, DesignTokens.HAIRLINE, 6, 1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(8),
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(10)
            }
        }
        scoreBarFill = View(this).apply {
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.PRIMARY, DesignTokens.PRIMARY, 6, 0)
            layoutParams = FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        barTrack.addView(scoreBarFill)
        strategyCard.addView(barTrack)

        activeSetupBanner = TextView(this).apply {
            visibility = View.GONE
            textSize = 12f
            setTextColor(DesignTokens.PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.AMBER_BG, DesignTokens.PRIMARY, 8, 1)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        strategyCard.addView(activeSetupBanner)

        indicatorsStrip = TextView(this).apply {
            text = "RSI14: —  |  ATR14: —  |  VOL: —"
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.CANVAS_DARK, DesignTokens.HAIRLINE, 8)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        strategyCard.addView(indicatorsStrip)

        rulesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        strategyCard.addView(rulesContainer)
        root.addView(strategyCard)

        scroll.addView(root)
        return scroll
    }

    private fun compactChip(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(DesignTokens.TEXT_PRIMARY)
        background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_ELEVATED, DesignTokens.HAIRLINE, 6)
        setPadding(dp(9), dp(6), dp(9), dp(6))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(6) }
        setOnClickListener { onClick() }
    }

    private fun updateSearchCategoryStyles() {
        searchCatChips.forEach { (key, tv) ->
            val active = key == activeSearchCategory
            tv.setTextColor(if (active) DesignTokens.ON_PRIMARY else DesignTokens.TEXT_MUTED_STRONG)
            tv.background = DesignTokens.pillBg(
                this,
                if (active) DesignTokens.PRIMARY else DesignTokens.SURFACE_ELEVATED,
                if (active) DesignTokens.PRIMARY else DesignTokens.HAIRLINE,
            )
        }
    }

    private fun runSearch(query: String) {
        searchJob?.cancel()
        searchJob = scope.launch {
            delay(180L)
            val results = withContext(Dispatchers.IO) {
                searchRepo.search(query, activeSearchCategory)
            }
            renderSearchResults(results)
        }
    }

    private fun renderSearchResults(results: List<TickerItem>) {
        searchResultsList.removeAllViews()
        if (results.isEmpty()) {
            searchResultsList.addView(TextView(this).apply {
                text = "No matching materials, stocks, or crypto found."
                textSize = 12.5f
                setTextColor(DesignTokens.TEXT_MUTED_STRONG)
                setPadding(dp(4), dp(8), dp(4), dp(8))
            })
            return
        }
        results.take(10).forEach { item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(9), dp(6), dp(9))
                background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.CANVAS_DARK, DesignTokens.HAIRLINE, 8)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    searchInput.setText("")
                    searchInput.clearFocus()
                    searchResultsCard.visibility = View.GONE
                    searchClearBtn.visibility = View.GONE
                    selectAsset(item)
                }
            }
            val leftCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            leftCol.addView(TextView(this).apply {
                text = "${item.label}  (${item.symbol})"
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(DesignTokens.TEXT_STRONG)
            })
            leftCol.addView(TextView(this).apply {
                text = item.name
                textSize = 11.5f
                setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            })

            val catBadge = TextView(this).apply {
                text = item.categoryTag()
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(DesignTokens.PRIMARY)
                background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.AMBER_BG, DesignTokens.HAIRLINE, 4)
                setPadding(dp(6), dp(3), dp(6), dp(3))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) }
            }
            val alertShortcut = TextView(this).apply {
                text = "🔔"
                textSize = 14f
                setPadding(dp(6), dp(4), dp(4), dp(4))
                setOnClickListener {
                    searchResultsCard.visibility = View.GONE
                    openMultiTriggerDialog(prefill = item)
                }
            }

            row.addView(leftCol)
            row.addView(catBadge)
            row.addView(alertShortcut)
            searchResultsList.addView(row)
        }
    }

    private fun rebuildWatchlistChips() {
        watchlistChipsRow.removeAllViews()
        val manageChip = TextView(this).apply {
            text = "✎ Wishlist (${devicePrefs.pinnedWatchlist.size})"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.PRIMARY)
            background = DesignTokens.pillBg(
                this@MainActivity,
                DesignTokens.AMBER_BG,
                DesignTokens.PRIMARY,
            )
            setPadding(dp(11), dp(6), dp(11), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(8) }
            setOnClickListener { openWishlistManagerDialog() }
        }
        watchlistChipsRow.addView(manageChip)

        val list = devicePrefs.pinnedWatchlist
        for (item in list) {
            val active = item.symbol.equals(currentTicker.symbol, true)
            val chip = TextView(this).apply {
                text = item.label
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (active) DesignTokens.ON_PRIMARY else DesignTokens.TEXT_PRIMARY)
                background = DesignTokens.pillBg(
                    this@MainActivity,
                    if (active) DesignTokens.PRIMARY else DesignTokens.SURFACE_CARD,
                    if (active) DesignTokens.PRIMARY else DesignTokens.HAIRLINE,
                )
                setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) }
                setOnClickListener { selectAsset(item) }
            }
            watchlistChipsRow.addView(chip)
        }
    }

    private fun updateTimeframeStyles() {
        fun styleTf(tv: TextView, selected: Boolean) {
            tv.setTextColor(if (selected) DesignTokens.ON_PRIMARY else DesignTokens.TEXT_MUTED_STRONG)
            tv.background = DesignTokens.roundedBg(
                this,
                if (selected) DesignTokens.PRIMARY else DesignTokens.SURFACE_ELEVATED,
                if (selected) DesignTokens.PRIMARY else DesignTokens.HAIRLINE,
                6,
            )
        }
        styleTf(tf4hBtn, currentTimeframe == "4H")
        styleTf(tf1dBtn, currentTimeframe == "1D")
    }

    private fun updatePinButtonState() {
        val pinned = devicePrefs.isPinned(currentTicker.symbol)
        pinWatchlistBtn.text = if (pinned) "★ Watched" else "☆ Watch"
        pinWatchlistBtn.setTextColor(if (pinned) DesignTokens.PRIMARY else DesignTokens.TEXT_PRIMARY)
    }

    private fun selectAsset(item: TickerItem) {
        currentTicker = item
        devicePrefs.lastSelectedSymbol = item.symbol
        currentTimeframe = defaultTimeframeFor(item)
        if (::calcUseLiveBtn.isInitialized) {
            calcUseLiveBtn.text = "Use ${item.label}"
            if (calcEntryInput.text.isNullOrBlank()) {
                setCalcAsset(item)
            } else {
                updateCalcLiveCloseButtonLabel()
            }
        }
        rebuildWatchlistChips()
        loadChartFor(item, currentTimeframe)
    }

    /** Called whenever the user adds, removes, or resets wishlist assets. */
    private fun onWishlistChanged(syncCloud: Boolean = true, notifyToast: Boolean = false) {
        rebuildWatchlistChips()
        updatePinButtonState()
        refreshSettingsUi()

        if (OverlayService.isRunning) {
            try {
                startService(Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_REFRESH_WATCHLIST
                })
            } catch (_: Exception) {
            }
        }

        if (syncCloud) {
            scheduleCloudUpload(notifyToast = notifyToast)
        }
    }

    /**
     * Single serialized coalescing uploader: ensures rapid wishlist/key edits upload in strict
     * mutation order and always converge to the newest local snapshot.
     */
    private fun scheduleCloudUpload(notifyToast: Boolean = false) {
        cloudUploadRequested = true
        if (notifyToast) cloudUploadNotifyToast = true
        if (cloudUploadJob?.isActive == true) return

        cloudUploadJob = scope.launch {
            while (cloudUploadRequested) {
                cloudUploadRequested = false
                val shouldToast = cloudUploadNotifyToast
                cloudUploadNotifyToast = false

                val targetRev = devicePrefs.localProfileRevision
                val items = devicePrefs.pinnedWatchlist
                val ownerToken = devicePrefs.ownerToken
                val finnhubKey = devicePrefs.finnhubApiKey
                val startAuthGen = devicePrefs.authGeneration

                val uploadError = withContext(Dispatchers.IO) {
                    var err: Exception? = null
                    if (ownerToken.isNotBlank() && supabaseClient.isConfigured) {
                        try {
                            supabaseClient.updateWatchlist(items, ownerToken)
                        } catch (e: Exception) {
                            err = e
                        }
                    }
                    if (devicePrefs.isSignedIn && authClient.isConfigured) {
                        try {
                            val pair = authClient.ensureFreshSessionWithGeneration(devicePrefs)
                            if (pair != null && pair.second == startAuthGen) {
                                authClient.upsertProfile(
                                    pair.first,
                                    CloudProfile(
                                        wishlist = items,
                                        ownerToken = ownerToken,
                                        finnhubApiKey = finnhubKey,
                                    ),
                                )
                                val syncedLabel = java.time.Instant.now().toString().take(19).replace("T", " ") + " UTC"
                                if (devicePrefs.authGeneration == startAuthGen) {
                                    devicePrefs.markProfileSynced(targetRev, syncedLabel)
                                }
                            }
                        } catch (e: Exception) {
                            err = e
                        }
                    }
                    err
                }

                refreshSettingsUi()
                if (shouldToast) {
                    if (uploadError == null) {
                        Toast.makeText(this@MainActivity, "Synced keys & wishlist to your account", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            "Saved locally — cloud sync failed: ${uploadError.message}",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }

    private fun openWishlistManagerDialog() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(8))
        }

        val headerText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(0, 0, 0, dp(8))
        }

        val searchBox = EditText(this).apply {
            hint = "Add asset: search BTC, SOL, XAUT, SILVER, NVDA, AAPL…"
            isSingleLine = true
        }
        val searchMatchesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }

        val currentListHeader = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.PRIMARY)
            setPadding(0, dp(6), 0, dp(6))
        }
        val currentListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        lateinit var renderCurrentList: () -> Unit
        lateinit var renderSearchMatches: (String) -> Unit

        renderCurrentList = {
            val list = devicePrefs.pinnedWatchlist
            headerText.text = "The floating overlay & scanner watch all assets in your wishlist simultaneously."
            currentListHeader.text = "Watching Now (${list.size})"
            currentListContainer.removeAllViews()
            list.forEach { item ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.CANVAS_DARK, DesignTokens.HAIRLINE, 8)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(5) }
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(this).apply {
                    text = "${item.label}  (${item.symbol})"
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(DesignTokens.TEXT_STRONG)
                })
                col.addView(TextView(this).apply {
                    text = "${item.categoryTag()} • ${item.name}"
                    textSize = 11f
                    setTextColor(DesignTokens.TEXT_MUTED_STRONG)
                })
                val removeBtn = TextView(this).apply {
                    text = if (list.size > 1) "Remove" else "Keep ≥1"
                    textSize = 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(if (list.size > 1) DesignTokens.TRADING_DOWN else DesignTokens.TEXT_MUTED)
                    setPadding(dp(8), dp(4), dp(4), dp(4))
                    setOnClickListener {
                        if (devicePrefs.removeFromWishlist(item.symbol)) {
                            onWishlistChanged()
                            renderCurrentList()
                            renderSearchMatches(searchBox.text.toString())
                        } else {
                            Toast.makeText(this@MainActivity, "Add another asset first before removing the last one", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                row.addView(col)
                row.addView(removeBtn)
                currentListContainer.addView(row)
            }
        }

        var dlgSearchJob: Job? = null
        renderSearchMatches = { q ->
            dlgSearchJob?.cancel()
            dlgSearchJob = scope.launch {
                if (q.isNotBlank()) delay(180L)
                val hits = withContext(Dispatchers.IO) {
                    if (q.isBlank()) searchRepo.popularByCategory("ALL").take(6)
                    else searchRepo.search(q, "ALL").take(8)
                }
                searchMatchesContainer.removeAllViews()
                hits.forEach { item ->
                    val already = devicePrefs.isPinned(item.symbol)
                    val row = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8), dp(6), dp(8), dp(6))
                        background = DesignTokens.roundedBg(
                            this@MainActivity,
                            DesignTokens.SURFACE_CARD,
                            if (already) DesignTokens.TRADING_UP else DesignTokens.HAIRLINE,
                            8,
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { bottomMargin = dp(4) }
                        setOnClickListener {
                            if (already) {
                                if (devicePrefs.removeFromWishlist(item.symbol)) {
                                    onWishlistChanged()
                                    renderCurrentList()
                                    renderSearchMatches(searchBox.text.toString())
                                }
                            } else {
                                if (devicePrefs.addToWishlist(item)) {
                                    onWishlistChanged()
                                    renderCurrentList()
                                    renderSearchMatches(searchBox.text.toString())
                                } else {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Wishlist limit reached (${DevicePrefs.MAX_WISHLIST_SIZE} max)",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        }
                    }
                    row.addView(TextView(this@MainActivity).apply {
                        text = "${item.label} (${item.symbol}) • ${item.categoryTag()}"
                        textSize = 12f
                        setTextColor(DesignTokens.TEXT_PRIMARY)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    row.addView(TextView(this@MainActivity).apply {
                        text = if (already) "✓ Watching" else "+ Add"
                        textSize = 11.5f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(if (already) DesignTokens.TRADING_UP else DesignTokens.PRIMARY)
                    })
                    searchMatchesContainer.addView(row)
                }
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                renderSearchMatches(s?.toString() ?: "")
            }
        })

        renderCurrentList()
        renderSearchMatches("")

        box.addView(headerText)
        box.addView(searchBox)
        box.addView(searchMatchesContainer)
        box.addView(currentListHeader)
        box.addView(currentListContainer)
        scroll.addView(box)

        AlertDialog.Builder(this)
            .setTitle("Live Wishlist Manager")
            .setView(scroll)
            .setPositiveButton("Done", null)
            .setNeutralButton("Reset Defaults") { _, _ ->
                devicePrefs.resetDefaultWishlist()
                onWishlistChanged()
                Toast.makeText(this, "Default wishlist restored", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun loadChartFor(item: TickerItem, timeframe: String) {
        chartLoadJob?.cancel()
        assetSymbolTitle.text = item.label
        assetSubtitle.text = "${item.symbol} • ${item.name}"
        assetCategoryBadge.text = item.categoryTag()
        assetPriceText.text = "$…"
        assetChangeText.text = "Fetching $timeframe…"
        assetChangeText.setTextColor(DesignTokens.TEXT_MUTED_STRONG)
        updateTimeframeStyles()
        updatePinButtonState()
        chartView.setLoading("Loading ${item.label} ($timeframe) candles…")

        chartLoadJob = scope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val (candles, provider) = marketRepo.fetchCandles(item, timeframe)
                val (regimeBars, regimeLabel) = if (candles.size >= 35) {
                    marketRepo.fetchRegimeDailyCandles(item, candles, timeframe)
                } else {
                    emptyList<Candle>() to item.label
                }
                val assessment = StrategyEvaluator.evaluate(candles, regimeBars, regimeLabel, item.assetType)
                val spot = marketRepo.fetchSpotPrice(item) ?: assessment?.latestClose
                val setup = try {
                    supabaseClient.fetchActiveSetup(item.symbol)
                } catch (_: Exception) {
                    null
                }
                ChartSnapshot(
                    ticker = item,
                    timeframe = timeframe,
                    candles = candles,
                    assessment = assessment,
                    livePrice = spot,
                    providerUsed = provider,
                    activeSetup = setup,
                )
            }
            if (currentTicker.symbol.equals(item.symbol, true)) {
                currentSnapshot = snapshot
                renderChartSnapshot(snapshot)
            }
        }
    }

    private fun renderChartSnapshot(snap: ChartSnapshot) {
        val price = snap.livePrice
        assetPriceText.text = if (price != null) "$${formatPrice(price)}" else "$—"

        val ass = snap.assessment
        if (ass != null) {
            val sign = if (ass.changePercent >= 0) "+" else ""
            assetChangeText.text = String.format(Locale.US, "%s%.2f%%  •  %s", sign, ass.changePercent, snap.providerUsed.uppercase())
            assetChangeText.setTextColor(if (ass.changePercent >= 0) DesignTokens.TRADING_UP else DesignTokens.TRADING_DOWN)
        } else {
            assetChangeText.text = "Feed: ${snap.providerUsed}"
            assetChangeText.setTextColor(DesignTokens.TEXT_MUTED_STRONG)
        }

        val matchingTriggers = allTriggers.filter {
            it.active && it.symbol.equals(snap.ticker.symbol, true)
        }
        chartView.setData(snap.candles, ass, matchingTriggers)

        if (ass != null) {
            chartLegendText.text =
                "EMA7 ${formatPrice(ass.ema7)} • EMA14 ${formatPrice(ass.ema14)} • EMA28 ${formatPrice(ass.ema28)} • H20 ${formatPrice(ass.high20)}"
        } else {
            chartLegendText.text = "Insufficient bars (<35) to compute full EMA/RSI strategy score"
        }

        renderStrategyAssessment(ass, snap.activeSetup)
    }

    private fun renderStrategyAssessment(ass: StrategyAssessment?, setup: ActiveSetup?) {
        rulesContainer.removeAllViews()
        if (setup != null) {
            activeSetupBanner.visibility = View.VISIBLE
            activeSetupBanner.text =
                "Active 5-Bar Retest Setup: Breakout $${formatPrice(setup.breakoutLevel)} • " +
                "Bar ${setup.candlesSince}/5 • Retested: ${if (setup.retested) "YES (low $${formatPrice(setup.retestLow)})" else "Awaiting low-vol pullback"}"
        } else {
            activeSetupBanner.visibility = View.GONE
        }

        if (ass == null) {
            scorePercentText.text = "—%"
            scoreStatusBadge.text = "NO DATA"
            indicatorsStrip.text = "Could not load 35+ candles for this symbol."
            return
        }

        val scoreColor = when {
            ass.scorePercent >= 75 -> DesignTokens.TRADING_UP
            ass.scorePercent >= 45 -> DesignTokens.PRIMARY
            else -> DesignTokens.TRADING_DOWN
        }
        val statusBg = when {
            ass.scorePercent >= 75 -> DesignTokens.TRADING_UP_BG
            ass.scorePercent >= 45 -> DesignTokens.AMBER_BG
            else -> DesignTokens.TRADING_DOWN_BG
        }

        scorePercentText.text = "${ass.scorePercent}%"
        scorePercentText.setTextColor(scoreColor)
        scoreStatusBadge.text = ass.statusLabel
        scoreStatusBadge.setTextColor(scoreColor)
        scoreStatusBadge.background = DesignTokens.roundedBg(this, statusBg, scoreColor, 6, 1)

        // Update progress bar fill width after layout
        scoreBarFill.background = DesignTokens.roundedBg(this, scoreColor, scoreColor, 6, 0)
        val parentTrack = scoreBarFill.parent as? View
        parentTrack?.post {
            val targetW = (parentTrack.width * ass.scorePercent) / 100
            scoreBarFill.layoutParams = FrameLayout.LayoutParams(targetW, FrameLayout.LayoutParams.MATCH_PARENT)
            scoreBarFill.requestLayout()
        }

        indicatorsStrip.text = String.format(
            Locale.US,
            "RSI14: %.1f   |   ATR14: %s   |   VOL: %.2fx avg",
            ass.rsi14,
            formatPrice(ass.atr14),
            ass.volumeRatio,
        )

        for (rule in ass.rules) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = DesignTokens.roundedBg(
                    this@MainActivity,
                    DesignTokens.CANVAS_DARK,
                    if (rule.passed) DesignTokens.TRADING_UP_BG else DesignTokens.HAIRLINE,
                    8,
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
            }

            val icon = TextView(this).apply {
                text = if (rule.passed) "✓" else "✗"
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(if (rule.passed) DesignTokens.TRADING_UP else DesignTokens.TRADING_DOWN)
                background = DesignTokens.roundedBg(
                    this@MainActivity,
                    if (rule.passed) DesignTokens.TRADING_UP_BG else DesignTokens.TRADING_DOWN_BG,
                    if (rule.passed) DesignTokens.TRADING_UP else DesignTokens.TRADING_DOWN,
                    6,
                )
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) }
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            textCol.addView(TextView(this).apply {
                text = rule.name
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(DesignTokens.TEXT_PRIMARY)
            })
            textCol.addView(TextView(this).apply {
                text = rule.detail
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            })

            val weightBadge = TextView(this).apply {
                text = if (rule.passed) "+${rule.weight}%" else "0/${rule.weight}%"
                textSize = 11f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(if (rule.passed) DesignTokens.TRADING_UP else DesignTokens.TEXT_MUTED)
            }

            row.addView(icon)
            row.addView(textCol)
            row.addView(weightBadge)
            rulesContainer.addView(row)
        }
    }

    // =========================================================================
    // TAB 1: 3-VARIANT FEE-AWARE TRADE CALCULATOR (TARGET / CLOSE P&L / STOP LOSS)
    // =========================================================================

    private fun buildCalcTab(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(DesignTokens.CANVAS_DARK)
            isFillViewport = true
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        root.addView(TextView(this).apply {
            text = "Trade Calculator"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
        })
        calcSubtitleText = TextView(this).apply {
            text = "Exact sell price to pocket your full net profit after both buy & sell fees"
            textSize = 11.5f
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(0, dp(2), 0, dp(10))
        }
        root.addView(calcSubtitleText)

        // --- 3-Way Variant Switcher (Target | Close P&L | Stop Loss) ---
        val variantBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.HAIRLINE, 10)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
        }
        fun variantPill(label: String, variant: CalcVariant): TextView = TextView(this).apply {
            text = label
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { setCalcVariant(variant) }
        }
        calcVariantTargetBtn = variantPill("Target", CalcVariant.TARGET)
        calcVariantCloseBtn = variantPill("Close P&L", CalcVariant.CLOSE_PNL)
        calcVariantStopBtn = variantPill("Stop Loss", CalcVariant.STOP_LOSS)
        variantBar.addView(calcVariantTargetBtn)
        variantBar.addView(calcVariantCloseBtn)
        variantBar.addView(calcVariantStopBtn)
        root.addView(variantBar)

        val recalcWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = recalculateProfitTarget()
        }

        fun styledDecimalInput(hintText: String, initial: String = ""): EditText = EditText(this).apply {
            hint = hintText
            setText(initial)
            setHintTextColor(DesignTokens.TEXT_MUTED)
            setTextColor(DesignTokens.TEXT_STRONG)
            textSize = 15f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            isSingleLine = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.CANVAS_DARK, DesignTokens.HAIRLINE, 8)
            addTextChangedListener(recalcWatcher)
        }

        fun fieldLabel(text: String): TextView = TextView(this).apply {
            this.text = text
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(dp(2), dp(8), dp(2), dp(4))
        }

        fun subModePill(label: String, marginEndDp: Int = 6, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(9), dp(4), dp(9), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { if (marginEndDp > 0) marginEnd = dp(marginEndDp) }
            setOnClickListener { onClick() }
        }

        // --- Inputs Card ---
        val inputCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.HAIRLINE, 12)
            setPadding(dp(14), dp(10), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
        }

        // Entry Price + Use Live Chart Price quick-fill
        val entryLabelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        entryLabelRow.addView(TextView(this).apply {
            text = "Entry Price (USDT)"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        calcUseLiveBtn = TextView(this).apply {
            text = "Use ${currentTicker.label}"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.AMBER_BG, DesignTokens.PRIMARY, 6)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            setOnClickListener { fillCalcEntryFromLiveChart() }
        }
        entryLabelRow.addView(calcUseLiveBtn)
        inputCard.addView(entryLabelRow)

        calcEntryInput = styledDecimalInput("e.g. 111.00")
        calcEntryInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!calcProgrammaticEntryEdit) {
                    calcEntryEditGen++
                    calcQuoteJob?.cancel()
                    if (s.isNullOrBlank()) {
                        setCalcAsset(currentTicker)
                    } else {
                        updateCalcLiveCloseButtonLabel()
                    }
                }
            }
        })
        inputCard.addView(calcEntryInput)

        // Invested Amount
        inputCard.addView(fieldLabel("Amount Invested (USDT)"))
        calcInvestedInput = styledDecimalInput("e.g. 100.00")
        inputCard.addView(calcInvestedInput)

        // Dynamic 3rd Field Header (Target Profit / Close Price / Stop Loss)
        val valueHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }
        calcValueLabelText = TextView(this).apply {
            text = "Desired Net Profit"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        valueHeaderRow.addView(calcValueLabelText)

        calcModeUsdBtn = subModePill("USDT ($)", 6) { setCalcProfitMode(ProfitTargetMode.USDT) }
        calcModePctBtn = subModePill("Percent (%)", 0) { setCalcProfitMode(ProfitTargetMode.PERCENT) }
        valueHeaderRow.addView(calcModeUsdBtn)
        valueHeaderRow.addView(calcModePctBtn)

        calcUseLiveCloseBtn = TextView(this).apply {
            text = "Use ${currentTicker.label}"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.AMBER_BG, DesignTokens.PRIMARY, 6)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            visibility = View.GONE
            setOnClickListener { fillCalcCloseFromLiveChart() }
        }
        valueHeaderRow.addView(calcUseLiveCloseBtn)

        calcSlPriceBtn = subModePill("Price", 5) { setCalcStopLossMode(StopLossInputMode.PRICE) }.apply {
            visibility = View.GONE
        }
        calcSlUsdBtn = subModePill("Max $", 5) { setCalcStopLossMode(StopLossInputMode.MAX_LOSS_USDT) }.apply {
            visibility = View.GONE
        }
        calcSlPctBtn = subModePill("Max %", 0) { setCalcStopLossMode(StopLossInputMode.MAX_LOSS_PERCENT) }.apply {
            visibility = View.GONE
        }
        valueHeaderRow.addView(calcSlPriceBtn)
        valueHeaderRow.addView(calcSlUsdBtn)
        valueHeaderRow.addView(calcSlPctBtn)
        inputCard.addView(valueHeaderRow)

        calcProfitInput = styledDecimalInput("e.g. 1.00 (exact USDT net profit)")
        calcProfitInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!calcProgrammaticValueEdit) {
                    calcInputCache[currentCalcInputSlot()] = s?.toString().orEmpty()
                    calcCloseEditGen++
                    calcCloseQuoteJob?.cancel()
                }
            }
        })
        inputCard.addView(calcProfitInput)

        // Buy Fee % + Sell Fee % (default 0.1% + 0.1% = 0.2% round-trip)
        inputCard.addView(fieldLabel("Exchange Fees (Buy + Sell)"))
        val feeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val buyFeeCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        buyFeeCol.addView(TextView(this).apply {
            text = "Buy Fee (%)"
            textSize = 10.5f
            setTextColor(DesignTokens.TEXT_MUTED)
            setPadding(dp(2), 0, 0, dp(3))
        })
        calcBuyFeeInput = styledDecimalInput("0.1", "0.1")
        buyFeeCol.addView(calcBuyFeeInput)

        val sellFeeCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        sellFeeCol.addView(TextView(this).apply {
            text = "Sell Fee (%)"
            textSize = 10.5f
            setTextColor(DesignTokens.TEXT_MUTED)
            setPadding(dp(2), 0, 0, dp(3))
        })
        calcSellFeeInput = styledDecimalInput("0.1", "0.1")
        sellFeeCol.addView(calcSellFeeInput)

        feeRow.addView(buyFeeCol)
        feeRow.addView(sellFeeCol)
        inputCard.addView(feeRow)

        calcFeeSummaryText = TextView(this).apply {
            text = "Round-Trip Fee: 0.20% (0.10% Buy + 0.10% Sell)"
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(DesignTokens.PRIMARY)
            setPadding(dp(2), dp(6), dp(2), dp(6))
        }
        inputCard.addView(calcFeeSummaryText)

        // Quick fee presets
        val presetScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val presets = listOf(
            "Spot 0.1%×2 (0.2%)" to (0.1 to 0.1),
            "BNB 0.075%×2" to (0.075 to 0.075),
            "Maker 0.05%×2" to (0.05 to 0.05),
            "0% Fee" to (0.0 to 0.0),
        )
        presets.forEach { (label, pair) ->
            presetRow.addView(compactChip(label) {
                calcBuyFeeInput.setText(pair.first.toString())
                calcSellFeeInput.setText(pair.second.toString())
            })
        }
        presetScroll.addView(presetRow)
        inputCard.addView(presetScroll)
        root.addView(inputCard)

        // --- Hero Output Card ---
        calcResultCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.TRADING_UP, 12)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        calcHeroLabelText = TextView(this).apply {
            text = "TARGET SELL PRICE (AFTER ALL FEES)"
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
        }
        calcResultCard.addView(calcHeroLabelText)

        calcHeroPriceText = TextView(this).apply {
            text = "$—"
            textSize = 28f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(DesignTokens.TRADING_UP)
            setPadding(0, dp(4), 0, dp(2))
        }
        calcResultCard.addView(calcHeroPriceText)

        calcHeroSubText = TextView(this).apply {
            text = "Enter entry price, invested USDT & desired profit above"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(0, 0, 0, dp(10))
        }
        calcResultCard.addView(calcHeroSubText)

        calcBreakdownText = TextView(this).apply {
            text = "Fee-aware breakdown will appear here."
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(DesignTokens.TEXT_PRIMARY)
            setLineSpacing(dp(3).toFloat(), 1f)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.CANVAS_DARK, DesignTokens.HAIRLINE, 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
        }
        calcResultCard.addView(calcBreakdownText)

        val calcActionsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        calcSetAlertBtn = primaryBtn("+ Set Price Alert (${calcAsset.label})", 1.5f) {
            val res = lastCalcResult
            if (res == null) {
                Toast.makeText(this, "Enter valid numbers first to set a price alert", Toast.LENGTH_SHORT).show()
                return@primaryBtn
            }
            val (targetStr, direction, note) = when (calcVariant) {
                CalcVariant.TARGET -> Triple(
                    ProfitCalculator.formatTargetPrice(res.targetSellPriceDecimal, withGrouping = false),
                    "UP",
                    "Sell target (${ProfitCalculator.formatSignedUsd(res.netProfitUsd)} net)",
                )
                CalcVariant.CLOSE_PNL -> Triple(
                    ProfitCalculator.formatPlainPrice(res.targetSellPriceDecimal, withGrouping = false),
                    if (res.targetSellPrice >= res.entryPrice) "UP" else "DOWN",
                    "Close price (${ProfitCalculator.formatSignedUsd(res.netProfitUsd)} net)",
                )
                CalcVariant.STOP_LOSS -> {
                    val priceStr = if (calcStopLossMode == StopLossInputMode.PRICE) {
                        ProfitCalculator.formatPlainPrice(res.targetSellPriceDecimal, withGrouping = false)
                    } else {
                        ProfitCalculator.formatTargetPrice(res.targetSellPriceDecimal, withGrouping = false)
                    }
                    val suffix = if (calcStopLossMode == StopLossInputMode.PRICE) "net" else "max cap"
                    Triple(priceStr, "DOWN", "Stop-loss (${ProfitCalculator.formatSignedUsd(res.netProfitUsd)} $suffix)")
                }
            }
            openMultiTriggerDialog(
                prefill = calcAsset,
                prefillTargetPriceStr = targetStr,
                prefillDirection = direction,
                prefillNote = note,
            )
        }
        calcActionsRow.addView(calcSetAlertBtn)
        calcActionsRow.addView(secondaryBtn("Clear", 0.65f, last = true) {
            calcQuoteJob?.cancel()
            calcCloseQuoteJob?.cancel()
            calcEntryEditGen++
            calcCloseEditGen++
            calcInputCache.clear()
            calcProgrammaticEntryEdit = true
            calcEntryInput.setText("")
            calcProgrammaticEntryEdit = false
            calcInvestedInput.setText("")
            calcProgrammaticValueEdit = true
            calcProfitInput.setText("")
            calcProgrammaticValueEdit = false
            setCalcAsset(currentTicker)
            calcBuyFeeInput.setText(ProfitCalculator.DEFAULT_BUY_FEE_PCT.toString())
            calcSellFeeInput.setText(ProfitCalculator.DEFAULT_SELL_FEE_PCT.toString())
            recalculateProfitTarget()
        })
        calcResultCard.addView(calcActionsRow)

        root.addView(calcResultCard)
        scroll.addView(root)
        setCalcVariant(CalcVariant.TARGET)
        return scroll
    }

    private fun currentCalcInputSlot(): String = when (calcVariant) {
        CalcVariant.TARGET -> "TARGET"
        CalcVariant.CLOSE_PNL -> "CLOSE_PNL"
        CalcVariant.STOP_LOSS -> if (calcStopLossMode == StopLossInputMode.PRICE) "SL_PRICE" else "SL_MAX_LOSS"
    }

    private fun updateCalcAlertButtonLabel() {
        if (!::calcSetAlertBtn.isInitialized) return
        calcSetAlertBtn.text = when (calcVariant) {
            CalcVariant.TARGET -> "+ Set Price Alert (${calcAsset.label})"
            CalcVariant.CLOSE_PNL -> "+ Set Close Alert (${calcAsset.label})"
            CalcVariant.STOP_LOSS -> "+ Set Stop-Loss Alert (${calcAsset.label})"
        }
    }

    private fun updateCalcLiveCloseButtonLabel() {
        if (!::calcUseLiveCloseBtn.isInitialized || !::calcEntryInput.isInitialized) return
        val labelAsset = if (calcEntryInput.text.isNullOrBlank()) currentTicker else calcAsset
        calcUseLiveCloseBtn.text = "Use ${labelAsset.label}"
    }

    private fun setCalcAsset(nextAsset: TickerItem) {
        val assetChanged = !calcAsset.symbol.equals(nextAsset.symbol, true)
        calcAsset = nextAsset
        if (assetChanged) {
            // Invalidate absolute-price caches so prices from a previous asset are never mixed with the new entry.
            calcInputCache.remove("CLOSE_PNL")
            calcInputCache.remove("SL_PRICE")
            calcCloseQuoteJob?.cancel()
            calcCloseEditGen++
            val activeSlot = currentCalcInputSlot()
            if (::calcProfitInput.isInitialized && (activeSlot == "CLOSE_PNL" || activeSlot == "SL_PRICE")) {
                calcProgrammaticValueEdit = true
                calcProfitInput.setText("")
                calcProgrammaticValueEdit = false
            }
        }
        updateCalcAlertButtonLabel()
        updateCalcLiveCloseButtonLabel()
    }

    private fun styleSubPill(view: TextView, active: Boolean) {
        view.setTextColor(if (active) DesignTokens.ON_PRIMARY else DesignTokens.TEXT_MUTED_STRONG)
        view.background = DesignTokens.pillBg(
            this,
            if (active) DesignTokens.PRIMARY else DesignTokens.SURFACE_ELEVATED,
            if (active) DesignTokens.PRIMARY else DesignTokens.HAIRLINE,
        )
    }

    private fun restoreCalcSlotInput(previousSlot: String) {
        val nextSlot = currentCalcInputSlot()
        if (nextSlot == previousSlot) return
        calcCloseQuoteJob?.cancel()
        calcCloseEditGen++
        calcProgrammaticValueEdit = true
        calcProfitInput.setText(calcInputCache[nextSlot].orEmpty())
        calcProfitInput.setSelection(calcProfitInput.text.length)
        calcProgrammaticValueEdit = false
    }

    private fun setCalcVariant(variant: CalcVariant) {
        val previousSlot = currentCalcInputSlot()
        calcVariant = variant
        restoreCalcSlotInput(previousSlot)

        listOf(
            calcVariantTargetBtn to CalcVariant.TARGET,
            calcVariantCloseBtn to CalcVariant.CLOSE_PNL,
            calcVariantStopBtn to CalcVariant.STOP_LOSS,
        ).forEach { (btn, v) ->
            val selected = v == variant
            btn.setTextColor(if (selected) DesignTokens.ON_PRIMARY else DesignTokens.TEXT_MUTED_STRONG)
            btn.background = if (selected) {
                DesignTokens.roundedBg(this, DesignTokens.PRIMARY, DesignTokens.PRIMARY, 7, 0)
            } else {
                null
            }
        }

        calcSubtitleText.text = when (variant) {
            CalcVariant.TARGET -> "Exact sell price to pocket your full net profit after both buy & sell fees"
            CalcVariant.CLOSE_PNL -> "Enter your close price to see exact net payout & profit/loss after fees"
            CalcVariant.STOP_LOSS -> "Check exact stop-loss damage by price, or solve stop price from max loss"
        }

        val isTarget = variant == CalcVariant.TARGET
        val isClose = variant == CalcVariant.CLOSE_PNL
        val isStop = variant == CalcVariant.STOP_LOSS

        calcModeUsdBtn.visibility = if (isTarget) View.VISIBLE else View.GONE
        calcModePctBtn.visibility = if (isTarget) View.VISIBLE else View.GONE
        calcUseLiveCloseBtn.visibility = if (isClose) View.VISIBLE else View.GONE
        calcSlPriceBtn.visibility = if (isStop) View.VISIBLE else View.GONE
        calcSlUsdBtn.visibility = if (isStop) View.VISIBLE else View.GONE
        calcSlPctBtn.visibility = if (isStop) View.VISIBLE else View.GONE

        calcValueLabelText.text = when (variant) {
            CalcVariant.TARGET -> "Desired Net Profit"
            CalcVariant.CLOSE_PNL -> "Close Price (USDT)"
            CalcVariant.STOP_LOSS -> "Stop Loss"
        }

        updateCalcAlertButtonLabel()
        refreshCalcSubModeControls()
        recalculateProfitTarget()
    }

    private fun setCalcProfitMode(mode: ProfitTargetMode) {
        calcProfitMode = mode
        refreshCalcSubModeControls()
        recalculateProfitTarget()
    }

    private fun setCalcStopLossMode(mode: StopLossInputMode) {
        val previousSlot = currentCalcInputSlot()
        calcStopLossMode = mode
        restoreCalcSlotInput(previousSlot)
        refreshCalcSubModeControls()
        recalculateProfitTarget()
    }

    private fun refreshCalcSubModeControls() {
        styleSubPill(calcModeUsdBtn, calcProfitMode == ProfitTargetMode.USDT)
        styleSubPill(calcModePctBtn, calcProfitMode == ProfitTargetMode.PERCENT)
        styleSubPill(calcSlPriceBtn, calcStopLossMode == StopLossInputMode.PRICE)
        styleSubPill(calcSlUsdBtn, calcStopLossMode == StopLossInputMode.MAX_LOSS_USDT)
        styleSubPill(calcSlPctBtn, calcStopLossMode == StopLossInputMode.MAX_LOSS_PERCENT)

        calcProfitInput.hint = when (calcVariant) {
            CalcVariant.TARGET -> if (calcProfitMode == ProfitTargetMode.USDT) {
                "e.g. 1.00 (exact USDT net profit)"
            } else {
                "e.g. 5.0 (exact % net profit)"
            }
            CalcVariant.CLOSE_PNL -> "e.g. 115.00 (planned or actual close)"
            CalcVariant.STOP_LOSS -> when (calcStopLossMode) {
                StopLossInputMode.PRICE -> "e.g. 95.00 (stop-loss close price)"
                StopLossInputMode.MAX_LOSS_USDT -> "e.g. 5.00 (max USDT net loss)"
                StopLossInputMode.MAX_LOSS_PERCENT -> "e.g. 5.0 (max % net loss)"
            }
        }
    }

    private fun fillCalcEntryFromLiveChart() {
        calcQuoteJob?.cancel()
        val target = currentTicker

        val snap = currentSnapshot
        if (snap != null && snap.ticker.symbol.equals(target.symbol, true) && snap.livePrice != null) {
            setCalcAsset(target)
            calcProgrammaticEntryEdit = true
            calcEntryInput.setText(formatPrice(snap.livePrice).replace(",", ""))
            calcProgrammaticEntryEdit = false
            calcEntryEditGen++
            Toast.makeText(this, "Filled ${target.label} live price", Toast.LENGTH_SHORT).show()
            return
        }
        val capturedEditGen = calcEntryEditGen
        Toast.makeText(this, "Fetching ${target.label} live price…", Toast.LENGTH_SHORT).show()
        calcQuoteJob = scope.launch(Dispatchers.IO) {
            val live = marketRepo.fetchSpotPrice(target)
            withContext(Dispatchers.Main) {
                if (!currentTicker.symbol.equals(target.symbol, true) || calcEntryEditGen != capturedEditGen) {
                    return@withContext
                }
                if (live != null) {
                    setCalcAsset(target)
                    calcProgrammaticEntryEdit = true
                    calcEntryInput.setText(formatPrice(live).replace(",", ""))
                    calcProgrammaticEntryEdit = false
                    calcEntryEditGen++
                } else {
                    Toast.makeText(this@MainActivity, "Could not fetch live quote for ${target.label}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun fillCalcCloseFromLiveChart() {
        calcCloseQuoteJob?.cancel()
        val entryBlank = calcEntryInput.text.isNullOrBlank()
        val target = if (entryBlank) currentTicker else calcAsset
        val snap = currentSnapshot
        if (snap != null && snap.ticker.symbol.equals(target.symbol, true) && snap.livePrice != null) {
            if (entryBlank) setCalcAsset(target)
            val priceText = formatPrice(snap.livePrice).replace(",", "")
            calcInputCache["CLOSE_PNL"] = priceText
            calcProgrammaticValueEdit = true
            calcProfitInput.setText(priceText)
            calcProgrammaticValueEdit = false
            calcCloseEditGen++
            Toast.makeText(this, "Filled ${target.label} live close price", Toast.LENGTH_SHORT).show()
            return
        }
        val capturedEditGen = calcCloseEditGen
        Toast.makeText(this, "Fetching ${target.label} live price…", Toast.LENGTH_SHORT).show()
        calcCloseQuoteJob = scope.launch(Dispatchers.IO) {
            val live = marketRepo.fetchSpotPrice(target)
            withContext(Dispatchers.Main) {
                val nowEntryBlank = calcEntryInput.text.isNullOrBlank()
                val expectedAsset = if (nowEntryBlank) currentTicker else calcAsset
                if (calcVariant != CalcVariant.CLOSE_PNL || !expectedAsset.symbol.equals(target.symbol, true) || calcCloseEditGen != capturedEditGen) {
                    return@withContext
                }
                if (live != null) {
                    if (nowEntryBlank) setCalcAsset(target)
                    val priceText = formatPrice(live).replace(",", "")
                    calcInputCache["CLOSE_PNL"] = priceText
                    calcProgrammaticValueEdit = true
                    calcProfitInput.setText(priceText)
                    calcProgrammaticValueEdit = false
                    calcCloseEditGen++
                } else {
                    Toast.makeText(this@MainActivity, "Could not fetch live quote for ${target.label}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun applyCalcHeroAccent(accentColor: Int) {
        calcHeroPriceText.setTextColor(accentColor)
        val borderColor = if (accentColor == DesignTokens.TEXT_MUTED_STRONG) DesignTokens.HAIRLINE else accentColor
        calcResultCard.background = DesignTokens.roundedBg(this, DesignTokens.SURFACE_CARD, borderColor, 12)
    }

    private fun recalculateProfitTarget() {
        if (!::calcEntryInput.isInitialized) return
        val entry = calcEntryInput.text.toString().trim().replace(",", "").toDoubleOrNull()
        val invested = calcInvestedInput.text.toString().trim().replace(",", "").toDoubleOrNull()
        val thirdValue = calcProfitInput.text.toString().trim().replace(",", "").toDoubleOrNull()
        val buyFee = calcBuyFeeInput.text.toString().trim().replace(",", "").toDoubleOrNull()
            ?: ProfitCalculator.DEFAULT_BUY_FEE_PCT
        val sellFee = calcSellFeeInput.text.toString().trim().replace(",", "").toDoubleOrNull()
            ?: ProfitCalculator.DEFAULT_SELL_FEE_PCT

        calcFeeSummaryText.text = String.format(
            Locale.US,
            "Round-Trip Fee: %.3f%% (%.3f%% Buy + %.3f%% Sell)",
            buyFee + sellFee,
            buyFee,
            sellFee,
        )

        if (entry == null || invested == null || thirdValue == null) {
            lastCalcResult = null
            applyCalcHeroAccent(DesignTokens.TEXT_MUTED_STRONG)
            calcHeroPriceText.text = "$—"
            calcHeroLabelText.text = when (calcVariant) {
                CalcVariant.TARGET -> "TARGET SELL PRICE (AFTER ALL FEES)"
                CalcVariant.CLOSE_PNL -> "NET PROFIT / LOSS (AFTER ALL FEES)"
                CalcVariant.STOP_LOSS -> if (calcStopLossMode == StopLossInputMode.PRICE) {
                    "STOP-LOSS IMPACT (AFTER ALL FEES)"
                } else {
                    "EXACT STOP-LOSS PRICE (AFTER FEES)"
                }
            }
            calcHeroSubText.text = when (calcVariant) {
                CalcVariant.TARGET -> "Enter entry price, invested USDT & desired profit above"
                CalcVariant.CLOSE_PNL -> "Enter entry price, invested USDT & close price above"
                CalcVariant.STOP_LOSS -> if (calcStopLossMode == StopLossInputMode.PRICE) {
                    "Enter entry price, invested USDT & stop-loss close price above"
                } else {
                    "Enter entry price, invested USDT & max acceptable loss above"
                }
            }
            calcBreakdownText.text = "Exact spot compounding accounts for both buy & sell fees so you see true net payout and exact profit/loss."
            return
        }

        val res = when (calcVariant) {
            CalcVariant.TARGET -> ProfitCalculator.calculate(
                entryPrice = entry,
                investedUsd = invested,
                desiredProfit = thirdValue,
                mode = calcProfitMode,
                buyFeePct = buyFee,
                sellFeePct = sellFee,
            )
            CalcVariant.CLOSE_PNL -> ProfitCalculator.calculateFromClosePrice(
                entryPrice = entry,
                investedUsd = invested,
                closePrice = thirdValue,
                buyFeePct = buyFee,
                sellFeePct = sellFee,
            )
            CalcVariant.STOP_LOSS -> when (calcStopLossMode) {
                StopLossInputMode.PRICE -> ProfitCalculator.calculateFromClosePrice(
                    entryPrice = entry,
                    investedUsd = invested,
                    closePrice = thirdValue,
                    buyFeePct = buyFee,
                    sellFeePct = sellFee,
                )
                StopLossInputMode.MAX_LOSS_USDT -> ProfitCalculator.calculateStopLoss(
                    entryPrice = entry,
                    investedUsd = invested,
                    maxLoss = thirdValue,
                    mode = ProfitTargetMode.USDT,
                    buyFeePct = buyFee,
                    sellFeePct = sellFee,
                )
                StopLossInputMode.MAX_LOSS_PERCENT -> ProfitCalculator.calculateStopLoss(
                    entryPrice = entry,
                    investedUsd = invested,
                    maxLoss = thirdValue,
                    mode = ProfitTargetMode.PERCENT,
                    buyFeePct = buyFee,
                    sellFeePct = sellFee,
                )
            }
        }
        lastCalcResult = res

        if (res == null) {
            applyCalcHeroAccent(DesignTokens.TRADING_DOWN)
            calcHeroPriceText.text = "Invalid"
            calcHeroSubText.text = if (calcVariant == CalcVariant.STOP_LOSS && calcStopLossMode != StopLossInputMode.PRICE) {
                "Prices & invested must be > 0; max loss must be < 100%; fees 0–99.9%"
            } else {
                "Prices & invested amount must be > 0; fees must be 0–99.9%"
            }
            calcBreakdownText.text = "Check your inputs and try again."
            return
        }

        val breakevenDisplay = ProfitCalculator.formatTargetPrice(res.breakevenPriceDecimal, withGrouping = true)
        val signedNetUsd = ProfitCalculator.formatSignedUsd(res.netProfitUsd)
        val isLoss = signedNetUsd.startsWith("-")
        val signedNetPct = ProfitCalculator.formatSignedPct(res.netProfitPct)
        val signedMovePct = ProfitCalculator.formatSignedPct(res.priceChangePct)

        when (calcVariant) {
            CalcVariant.TARGET -> {
                applyCalcHeroAccent(DesignTokens.TRADING_UP)
                calcHeroLabelText.text = "TARGET SELL PRICE (AFTER ALL FEES)"
                calcHeroPriceText.text = "$${ProfitCalculator.formatTargetPrice(res.targetSellPriceDecimal, withGrouping = true)}"
                calcHeroSubText.text = "Move needed: $signedMovePct  •  Breakeven: $$breakevenDisplay"
            }
            CalcVariant.CLOSE_PNL -> {
                applyCalcHeroAccent(if (isLoss) DesignTokens.TRADING_DOWN else DesignTokens.TRADING_UP)
                calcHeroLabelText.text = if (isLoss) "ESTIMATED NET LOSS (AFTER FEES)" else "ESTIMATED NET PROFIT (AFTER FEES)"
                calcHeroPriceText.text = signedNetUsd
                calcHeroSubText.text = "ROI: $signedNetPct  •  Net Payout: $${ProfitCalculator.formatUsd(res.netProceedsUsd)}"
            }
            CalcVariant.STOP_LOSS -> {
                if (calcStopLossMode == StopLossInputMode.PRICE) {
                    applyCalcHeroAccent(if (isLoss) DesignTokens.TRADING_DOWN else DesignTokens.TRADING_UP)
                    calcHeroLabelText.text = if (isLoss) {
                        "ESTIMATED NET LOSS (AFTER FEES)"
                    } else {
                        "TRAILING STOP NET PROFIT (AFTER FEES)"
                    }
                    calcHeroPriceText.text = signedNetUsd
                    calcHeroSubText.text = "Impact: $signedNetPct  •  Remaining: $${ProfitCalculator.formatUsd(res.netProceedsUsd)}"
                } else {
                    applyCalcHeroAccent(DesignTokens.TRADING_DOWN)
                    calcHeroLabelText.text = "EXACT STOP-LOSS PRICE (AFTER FEES)"
                    calcHeroPriceText.text = "$${ProfitCalculator.formatTargetPrice(res.targetSellPriceDecimal, withGrouping = true)}"
                    calcHeroSubText.text = "Move to SL: $signedMovePct  •  Remaining: $${ProfitCalculator.formatUsd(res.netProceedsUsd)}"
                }
            }
        }

        val summaryLabel = when (calcVariant) {
            CalcVariant.TARGET -> "Guaranteed Net:  "
            CalcVariant.CLOSE_PNL -> if (isLoss) "Net Loss:        " else "Net Profit:      "
            CalcVariant.STOP_LOSS -> if (calcStopLossMode == StopLossInputMode.PRICE) {
                if (isLoss) "Stop-Loss Net:   " else "Trailing Net:    "
            } else {
                "Max Net Loss Cap:"
            }
        }

        calcBreakdownText.text = buildString {
            appendLine(String.format(Locale.US, "Net Qty Bought:   %.6f units", res.qtyNetBought))
            if (calcVariant != CalcVariant.TARGET) {
                appendLine("Price Move:       $signedMovePct  (BE: $$breakevenDisplay)")
            }
            appendLine(String.format(Locale.US, "Buy Fee (%.2f%%):   -$%s", res.buyFeePct, ProfitCalculator.formatUsd(res.buyFeeUsd)))
            appendLine(String.format(Locale.US, "Sell Fee (%.2f%%):  -$%s", res.sellFeePct, ProfitCalculator.formatUsd(res.sellFeeUsd)))
            appendLine(String.format(Locale.US, "Total Fees:       -$%s (%.2f%%)", ProfitCalculator.formatUsd(res.totalFeesUsd), res.totalFeePctDisplay))
            appendLine(String.format(Locale.US, "Gross Sale Value: $%s", ProfitCalculator.formatUsd(res.grossProceedsUsd)))
            appendLine(String.format(Locale.US, "Net Payout:       $%s", ProfitCalculator.formatUsd(res.netProceedsUsd)))
            append("$summaryLabel $signedNetUsd ($signedNetPct)")
        }
    }

    // =========================================================================
    // TAB 2: MULTI-ASSET PRICE TRIGGERS (UP / DOWN / TOUCH)
    // =========================================================================

    private fun buildAlertsTab(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(DesignTokens.CANVAS_DARK)
            isFillViewport = true
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Price Triggers"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
        })
        titleCol.addView(TextView(this).apply {
            text = "Instant alerts when price touches, rises above, or drops below targets"
            textSize = 11.5f
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
        })
        watcherStatusBadge = TextView(this).apply {
            text = "WATCHER OFF"
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(5), dp(8), dp(5))
            setOnClickListener { toggleBackgroundWatcher() }
        }
        topRow.addView(titleCol)
        topRow.addView(watcherStatusBadge)
        root.addView(topRow)

        val ctaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
        }
        ctaRow.addView(primaryBtn("+ Add Price Triggers (Single or Batch)", 1f) {
            openMultiTriggerDialog(prefill = currentTicker)
        })
        ctaRow.addView(secondaryBtn("↻", 0f, last = true) {
            loadTriggers(fetchQuotes = true)
        })
        root.addView(ctaRow)

        triggersListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(triggersListContainer)

        scroll.addView(root)
        return scroll
    }

    private fun loadTriggers(fetchQuotes: Boolean) {
        scope.launch(Dispatchers.IO) {
            val loaded = try {
                if (supabaseClient.isConfigured) {
                    val remote = supabaseClient.fetchPriceTriggers()
                    devicePrefs.mergeRemoteTriggers(remote)
                } else {
                    devicePrefs.localTriggers
                }
            } catch (_: Exception) {
                devicePrefs.localTriggers
            }

            val quotes = if (fetchQuotes) {
                val map = HashMap<String, Double>()
                loaded.filter { it.active }
                    .distinctBy { "${it.symbol}:${it.assetType}" }
                    .forEach { t ->
                        marketRepo.fetchSpotPrice(TickerItem(t.symbol, t.label, t.assetType))?.let { p ->
                            map[t.symbol.uppercase()] = p
                        }
                    }
                map
            } else {
                liveQuoteMap
            }

            withContext(Dispatchers.Main) {
                allTriggers = loaded
                liveQuoteMap = quotes
                updateBottomNavStyles()
                renderTriggersList()
                currentSnapshot?.let { renderChartSnapshot(it) }
            }
        }
    }

    private fun renderTriggersList() {
        val watching = OverlayService.isWatcherEnabled
        watcherStatusBadge.text = if (watching) "● LIVE WATCH" else "○ START WATCH"
        watcherStatusBadge.setTextColor(if (watching) DesignTokens.TRADING_UP else DesignTokens.PRIMARY)
        watcherStatusBadge.background = DesignTokens.roundedBg(
            this,
            if (watching) DesignTokens.TRADING_UP_BG else DesignTokens.AMBER_BG,
            if (watching) DesignTokens.TRADING_UP else DesignTokens.PRIMARY,
            8,
        )

        triggersListContainer.removeAllViews()
        if (allTriggers.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.HAIRLINE, 12)
                setPadding(dp(16), dp(18), dp(16), dp(18))
            }
            emptyCard.addView(TextView(this).apply {
                text = "No price triggers yet"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(DesignTokens.TEXT_STRONG)
            })
            emptyCard.addView(TextView(this).apply {
                text = "Tap '+ Add Price Triggers' to set one or multiple price alerts across Gold, Silver, Stocks, and Crypto at the same time."
                textSize = 12.5f
                setTextColor(DesignTokens.TEXT_MUTED_STRONG)
                setPadding(0, dp(4), 0, 0)
            })
            triggersListContainer.addView(emptyCard)
            return
        }

        val activeList = allTriggers.filter { it.active }
        val firedList = allTriggers.filterNot { it.active }

        if (activeList.isNotEmpty()) {
            triggersListContainer.addView(sectionHeader("Active Triggers (${activeList.size})"))
            activeList.forEach { triggersListContainer.addView(buildTriggerCard(it)) }
        }
        if (firedList.isNotEmpty()) {
            triggersListContainer.addView(sectionHeader("Triggered History (${firedList.size})"))
            firedList.forEach { triggersListContainer.addView(buildTriggerCard(it)) }
        }
    }

    private fun buildTriggerCard(trig: PriceTrigger): View {
        val dirColor = when (trig.direction) {
            "UP" -> DesignTokens.TRADING_UP
            "DOWN" -> DesignTokens.TRADING_DOWN
            else -> DesignTokens.PRIMARY
        }
        val arrow = when (trig.direction) {
            "UP" -> "↑ UP ≥"
            "DOWN" -> "↓ DOWN ≤"
            else -> "◎ TOUCH"
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DesignTokens.roundedBg(
                this@MainActivity,
                DesignTokens.SURFACE_CARD,
                if (trig.active) dirColor else DesignTokens.HAIRLINE,
                12,
            )
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(this).apply {
            text = "${trig.label} (${trig.symbol})"
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topRow.addView(TextView(this).apply {
            text = "$arrow $${formatPrice(trig.targetPrice)}"
            textSize = 13f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(dirColor)
        })
        card.addView(topRow)

        val liveP = liveQuoteMap[trig.symbol.uppercase()]
        val distStr = if (trig.active && liveP != null) {
            val pct = PriceTriggerMatcher.distancePercent(liveP, trig.targetPrice)
            val pctTxt = pct?.let { String.format(Locale.US, "%s%.2f%%", if (it >= 0) "+" else "", it) } ?: ""
            "Live: $${formatPrice(liveP)} ($pctTxt to target)"
        } else if (!trig.active) {
            "Triggered @ $${formatPrice(trig.triggeredPrice)} • ${(trig.triggeredAt ?: "").take(16).replace("T", " ")}"
        } else {
            "Type: ${trig.assetType.uppercase()} • Armed"
        }

        card.addView(TextView(this).apply {
            text = distStr + if (trig.note.isNotBlank()) "  •  ${trig.note}" else ""
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(0, dp(4), 0, dp(8))
        })

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(compactChip("Chart") {
            selectTab(0)
            selectAsset(TickerItem(trig.symbol, trig.label, trig.assetType))
        })
        if (!trig.active) {
            btnRow.addView(compactChip("Re-arm") { rearmTrigger(trig) })
        }
        btnRow.addView(compactChip("Delete") { deleteTrigger(trig) })
        card.addView(btnRow)
        return card
    }

    private data class DraftTrigger(
        val ticker: TickerItem,
        val direction: String,
        val targetPrice: Double,
        val note: String,
    )

    /**
     * Multi-asset batch trigger creator:
     * Users can queue one or multiple triggers across different stocks, crypto, and materials at once.
     */
    private fun openMultiTriggerDialog(
        prefill: TickerItem,
        prefillTargetPriceStr: String? = null,
        prefillDirection: String? = null,
        prefillNote: String = "",
    ) {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(8))
        }

        val queue = mutableListOf<DraftTrigger>()
        var chosenTicker = prefill

        val selectedLabel = TextView(this).apply {
            text = "Asset: ${chosenTicker.label} (${chosenTicker.symbol}) [${chosenTicker.categoryTag()}]"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.PRIMARY)
            setPadding(0, 0, 0, dp(6))
        }

        val assetQueryInput = EditText(this).apply {
            hint = "Switch asset: type silver, gold, nvda, btc, aapl…"
            isSingleLine = true
        }
        val quickMatchesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(8))
        }
        val quickMatchesScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(quickMatchesRow)
        }

        var userEditedPrice = false
        var programmaticPriceUpdate = false
        var quoteFetchJob: Job? = null

        val priceInput = EditText(this).apply {
            hint = "Target Price USD (e.g. 150.00)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            val initialText = prefillTargetPriceStr
                ?: currentSnapshot?.takeIf { it.ticker.symbol.equals(prefill.symbol, true) }?.livePrice?.let {
                    formatPrice(it).replace(",", "")
                }
            initialText?.let {
                programmaticPriceUpdate = true
                setText(it)
                programmaticPriceUpdate = false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (!programmaticPriceUpdate) userEditedPrice = true
                }
            })
        }

        val dirOptions = listOf("TOUCH (cross either way)", "UP (price rises ≥ target)", "DOWN (price drops ≤ target)")
        val dirCodes = listOf("TOUCH", "UP", "DOWN")
        val dirSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, dirOptions)
            val preIdx = dirCodes.indexOf(prefillDirection?.uppercase())
            if (preIdx >= 0) setSelection(preIdx)
        }

        val noteInput = EditText(this).apply {
            hint = "Optional note (e.g. breakout level, buy zone)"
            setText(prefillNote)
            isSingleLine = true
        }

        val queueHeader = TextView(this).apply {
            text = "Queued Triggers (0) — add more assets or tap Save All:"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(0, dp(10), 0, dp(4))
        }
        val queueListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun renderQueue() {
            queueHeader.text = "Queued Triggers (${queue.size}) — add more or tap Save All:"
            queueListContainer.removeAllViews()
            queue.forEachIndexed { idx, draft ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.CANVAS_DARK, DesignTokens.HAIRLINE, 6)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(4) }
                }
                row.addView(TextView(this).apply {
                    text = "${draft.ticker.label} ${draft.direction} $${formatPrice(draft.targetPrice)}" +
                        if (draft.note.isNotBlank()) " • ${draft.note}" else ""
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    setTextColor(DesignTokens.TEXT_PRIMARY)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(TextView(this).apply {
                    text = "✕"
                    textSize = 13f
                    setTextColor(DesignTokens.TRADING_DOWN)
                    setPadding(dp(8), dp(2), dp(4), dp(2))
                    setOnClickListener {
                        queue.removeAt(idx)
                        renderQueue()
                    }
                })
                queueListContainer.addView(row)
            }
        }

        fun renderAssetSuggestions(q: String) {
            scope.launch {
                val hits = withContext(Dispatchers.IO) {
                    if (q.isBlank()) devicePrefs.pinnedWatchlist else searchRepo.search(q, "ALL").take(8)
                }
                quickMatchesRow.removeAllViews()
                hits.forEach { item ->
                    quickMatchesRow.addView(compactChip("${item.label} (${item.symbol})") {
                        chosenTicker = item
                        selectedLabel.text = "Asset: ${item.label} (${item.symbol}) [${item.categoryTag()}]"
                        assetQueryInput.setText("")
                        quoteFetchJob?.cancel()
                        userEditedPrice = false
                        programmaticPriceUpdate = true
                        priceInput.setText("")
                        programmaticPriceUpdate = false
                        val requestedSymbol = item.symbol
                        quoteFetchJob = scope.launch(Dispatchers.IO) {
                            val live = marketRepo.fetchSpotPrice(item)
                            if (live != null) {
                                withContext(Dispatchers.Main) {
                                    if (chosenTicker.symbol.equals(requestedSymbol, true) && !userEditedPrice) {
                                        programmaticPriceUpdate = true
                                        priceInput.setText(formatPrice(live).replace(",", ""))
                                        programmaticPriceUpdate = false
                                    }
                                }
                            }
                        }
                    })
                }
            }
        }
        renderAssetSuggestions("")

        var dialogSearchJob: Job? = null
        assetQueryInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                dialogSearchJob?.cancel()
                dialogSearchJob = scope.launch {
                    delay(200L)
                    renderAssetSuggestions(s?.toString() ?: "")
                }
            }
        })

        fun addCurrentFormToQueue(silentIfEmpty: Boolean): Boolean {
            val rawPrice = priceInput.text.toString().trim().replace(",", "")
            val parsed = rawPrice.toDoubleOrNull()
            if (parsed == null || !parsed.isFinite() || parsed <= 0.0) {
                if (!silentIfEmpty) Toast.makeText(this, "Enter a valid positive target price", Toast.LENGTH_SHORT).show()
                return false
            }
            val dir = dirCodes[dirSpinner.selectedItemPosition]
            val note = noteInput.text.toString().trim()
            queue.add(DraftTrigger(chosenTicker, dir, parsed, note))
            priceInput.setText("")
            noteInput.setText("")
            renderQueue()
            return true
        }

        val addAnotherBtn = secondaryBtn("+ Queue Trigger & Add Another Asset", 0f, last = true) {
            addCurrentFormToQueue(silentIfEmpty = false)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        box.addView(selectedLabel)
        box.addView(assetQueryInput)
        box.addView(quickMatchesScroll)
        box.addView(TextView(this).apply { text = "Condition:"; textSize = 12f; setTextColor(DesignTokens.TEXT_MUTED_STRONG) })
        box.addView(dirSpinner)
        box.addView(priceInput)
        box.addView(noteInput)
        box.addView(addAnotherBtn)
        box.addView(queueHeader)
        box.addView(queueListContainer)
        scroll.addView(box)

        AlertDialog.Builder(this)
            .setTitle("Add Price Trigger(s)")
            .setView(scroll)
            .setPositiveButton("Save All") { _, _ ->
                if (priceInput.text.toString().trim().isNotEmpty()) {
                    addCurrentFormToQueue(silentIfEmpty = true)
                }
                if (queue.isEmpty()) {
                    Toast.makeText(this, "No valid triggers entered", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                saveBatchTriggers(queue.toList())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveBatchTriggers(drafts: List<DraftTrigger>) {
        // Request Android 13+ notification permission if needed so price alerts can show up.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }

        // Start watcher immediately while activity is in foreground to avoid ForegroundServiceStartNotAllowedException.
        try {
            val startIntent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_START_WATCHER
            }
            ContextCompat.startForegroundService(this, startIntent)
        } catch (_: Exception) {
        }

        val token = devicePrefs.ownerToken
        scope.launch(Dispatchers.IO) {
            var syncedCount = 0
            var localCount = 0
            val anchorCache = HashMap<String, Double?>()

            for (d in drafts) {
                val anchor = if (anchorCache.containsKey(d.ticker.symbol)) {
                    anchorCache[d.ticker.symbol]
                } else {
                    val p = marketRepo.fetchSpotPrice(d.ticker)
                    anchorCache[d.ticker.symbol] = p
                    p
                }

                val saved = if (supabaseClient.isConfigured && token.isNotBlank()) {
                    try {
                        val remote = supabaseClient.createPriceTrigger(
                            ownerToken = token,
                            symbol = d.ticker.symbol,
                            label = d.ticker.label,
                            assetType = d.ticker.assetType,
                            direction = d.direction,
                            targetPrice = d.targetPrice,
                            anchorPrice = anchor,
                            note = d.note,
                        )
                        syncedCount++
                        remote
                    } catch (_: Exception) {
                        localCount++
                        makeLocalTrigger(d, anchor)
                    }
                } else {
                    localCount++
                    makeLocalTrigger(d, anchor)
                }
                devicePrefs.upsertLocalTrigger(saved)
            }

            withContext(Dispatchers.Main) {
                if (OverlayService.isRunning) {
                    try {
                        startService(Intent(this@MainActivity, OverlayService::class.java).apply {
                            action = OverlayService.ACTION_REFRESH_TRIGGERS
                        })
                    } catch (_: Exception) {
                    }
                }

                val summary = when {
                    syncedCount > 0 && localCount == 0 -> "Saved $syncedCount trigger(s) to phone + cloud!"
                    syncedCount > 0 -> "Saved $syncedCount cloud + $localCount phone-only trigger(s)"
                    else -> "Saved $localCount phone trigger(s) (add Owner Token in Settings for cloud sync)"
                }
                Toast.makeText(this@MainActivity, summary, Toast.LENGTH_LONG).show()
                loadTriggers(fetchQuotes = true)
            }
        }
    }

    private fun makeLocalTrigger(d: DraftTrigger, anchor: Double?): PriceTrigger = PriceTrigger(
        id = -System.nanoTime(),
        symbol = d.ticker.symbol.uppercase(),
        label = d.ticker.label.uppercase(),
        assetType = d.ticker.assetType.lowercase(),
        direction = d.direction.uppercase(),
        targetPrice = d.targetPrice,
        anchorPrice = anchor,
        note = d.note,
        active = true,
    )

    private fun deleteTrigger(trig: PriceTrigger) {
        val token = devicePrefs.ownerToken
        if (trig.id > 0 && supabaseClient.isConfigured && token.isBlank()) {
            Toast.makeText(this, "Set Owner Token in Settings -> Device Keys to delete cloud triggers", Toast.LENGTH_LONG).show()
            return
        }
        scope.launch(Dispatchers.IO) {
            val result = try {
                if (trig.id > 0 && supabaseClient.isConfigured) {
                    supabaseClient.deletePriceTrigger(token, trig.id)
                }
                devicePrefs.removeLocalTrigger(trig.id)
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    Toast.makeText(this@MainActivity, "Removed ${trig.label} trigger", Toast.LENGTH_SHORT).show()
                    loadTriggers(fetchQuotes = false)
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, "Delete failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun rearmTrigger(trig: PriceTrigger) {
        val token = devicePrefs.ownerToken
        if (trig.id > 0 && supabaseClient.isConfigured && token.isBlank()) {
            Toast.makeText(this, "Set Owner Token in Settings -> Device Keys to re-arm cloud triggers", Toast.LENGTH_LONG).show()
            return
        }
        scope.launch(Dispatchers.IO) {
            val result = try {
                val anchor = marketRepo.fetchSpotPrice(TickerItem(trig.symbol, trig.label, trig.assetType))
                val updated = if (trig.id > 0 && supabaseClient.isConfigured) {
                    supabaseClient.rearmPriceTrigger(token, trig.id, anchor)
                } else {
                    trig.copy(
                        active = true,
                        armingGeneration = trig.armingGeneration + 1,
                        anchorPrice = anchor ?: trig.anchorPrice,
                        triggeredAt = null,
                        triggeredPrice = null,
                    )
                }
                devicePrefs.upsertLocalTrigger(updated)
                Result.success(updated)
            } catch (e: Exception) {
                Result.failure(e)
            }
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    Toast.makeText(this@MainActivity, "Re-armed ${trig.label} $${formatPrice(trig.targetPrice)}", Toast.LENGTH_SHORT).show()
                    loadTriggers(fetchQuotes = true)
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, "Re-arm failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // =========================================================================
    // TAB 2: 100-TRADE MANUAL JOURNAL
    // =========================================================================

    private fun buildJournalTab(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(DesignTokens.CANVAS_DARK)
            isFillViewport = true
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        root.addView(TextView(this).apply {
            text = "100-Trade Journal"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
            setPadding(0, 0, 0, dp(10))
        })

        val statsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.HAIRLINE, 12)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
        }
        statsText = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(DesignTokens.TEXT_PRIMARY)
            text = "Loading journal stats…"
        }
        statsCard.addView(statsText)
        root.addView(statsCard)

        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        filterRow.addView(secondaryBtn("All", 1f) { activeJournalFilter = "ALL"; renderSignals() })
        filterRow.addView(secondaryBtn("Pending", 1f) { activeJournalFilter = "PENDING"; renderSignals() })
        filterRow.addView(secondaryBtn("Logged", 1f) { activeJournalFilter = "LOGGED"; renderSignals() })
        filterRow.addView(secondaryBtn("↻", 0.6f, last = true) { loadSignals() })
        root.addView(filterRow)

        signalsListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(signalsListContainer)

        scroll.addView(root)
        return scroll
    }

    private fun loadSignals() {
        if (!supabaseClient.isConfigured) {
            statsText.text = "Supabase keys not embedded in this build."
            return
        }
        scope.launch(Dispatchers.IO) {
            val result = try {
                Result.success(supabaseClient.fetchRecentSignals(100))
            } catch (e: Exception) {
                Result.failure(e)
            }
            withContext(Dispatchers.Main) {
                result.onSuccess { list ->
                    allSignals = list
                    renderStats()
                    renderSignals()
                }.onFailure { err ->
                    statsText.text = "Failed to load signals: ${err.message}"
                }
            }
        }
    }

    private fun renderStats() {
        val taken = allSignals.filter { it.tradeOutcome in setOf("WIN", "LOSS", "BREAKEVEN") }
        val wins = taken.count { it.tradeOutcome == "WIN" }
        val losses = taken.count { it.tradeOutcome == "LOSS" }
        val winRate = if (taken.isNotEmpty()) (wins * 100.0 / taken.size) else 0.0
        val totalPnl = taken.sumOf { it.pnlUsd ?: 0.0 }
        val totalR = taken.sumOf { it.pnlR ?: 0.0 }
        statsText.text = String.format(
            Locale.US,
            "Progress: %d / 100 trades  |  W: %d  L: %d  (%.1f%%)\nNet PnL: %s$%.2f  |  Total R: %s%.2fR",
            taken.size,
            wins,
            losses,
            winRate,
            if (totalPnl >= 0) "+" else "-",
            abs(totalPnl),
            if (totalR >= 0) "+" else "-",
            abs(totalR),
        )
    }

    private fun renderSignals() {
        signalsListContainer.removeAllViews()
        val filtered = when (activeJournalFilter) {
            "PENDING" -> allSignals.filter { it.tradeOutcome == "PENDING" }
            "LOGGED" -> allSignals.filter { it.tradeOutcome != "PENDING" }
            else -> allSignals
        }
        if (filtered.isEmpty()) {
            signalsListContainer.addView(TextView(this).apply {
                text = "No signals yet in this filter. Shariah-verified strategy signals appear here automatically."
                textSize = 13f
                setTextColor(DesignTokens.TEXT_MUTED_STRONG)
                setPadding(dp(8), dp(14), dp(8), dp(14))
            })
            return
        }

        for (sig in filtered) {
            val accent = when (sig.tradeOutcome) {
                "WIN" -> DesignTokens.TRADING_UP
                "LOSS" -> DesignTokens.TRADING_DOWN
                else -> if (sig.tier == 2) DesignTokens.TRADING_UP else DesignTokens.PRIMARY
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, accent, 12)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(10) }
            }

            card.addView(TextView(this).apply {
                text = "#${sig.id}  •  ${sig.symbol}  •  TIER ${sig.tier}  •  ${sig.tradeOutcome}"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(accent)
            })
            card.addView(TextView(this).apply {
                text = "Halal: ${sig.shariahStatus}  |  ${sig.createdAt.take(16).replace("T", " ")} UTC  |  ${sig.providerUsed}"
                textSize = 11.5f
                setTextColor(DesignTokens.TEXT_MUTED_STRONG)
                setPadding(0, dp(2), 0, dp(6))
            })
            card.addView(TextView(this).apply {
                text = sig.reasonSummary
                textSize = 12.5f
                setTextColor(DesignTokens.TEXT_PRIMARY)
                setPadding(0, 0, 0, dp(6))
            })
            card.addView(TextView(this).apply {
                text = "Ref Entry: $${formatPrice(sig.entryPrice)} | SL: $${formatPrice(sig.stopLoss)} | 2R: $${formatPrice(sig.tp2r)} | Qty: ${formatPrice(sig.positionQty)}"
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            })

            if (sig.tradeOutcome != "PENDING") {
                val pnlStr = sig.pnlUsd?.let {
                    String.format(Locale.US, "%s$%.2f", if (it >= 0) "+" else "-", abs(it))
                } ?: "—"
                val rStr = sig.pnlR?.let {
                    String.format(Locale.US, " (%s%.2fR)", if (it >= 0) "+" else "-", abs(it))
                } ?: ""
                card.addView(TextView(this).apply {
                    text = "Logged: Buy $${formatPrice(sig.actualEntryPrice)} → Close $${formatPrice(sig.actualExitPrice)} | PnL: $pnlStr$rStr" +
                        if (!sig.tradeNotes.isNullOrBlank()) "\nNotes: ${sig.tradeNotes}" else ""
                    textSize = 12f
                    setTextColor(DesignTokens.TEXT_STRONG)
                    setPadding(0, dp(6), 0, dp(4))
                })
            }

            card.addView(secondaryBtn(
                if (sig.tradeOutcome == "PENDING") "Log Manual Trade" else "Edit Trade Log",
                0f,
                last = true,
            ) { openLogTradeDialog(sig) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) }
            })

            signalsListContainer.addView(card)
        }
    }

    private fun openLogTradeDialog(sig: Signal) {
        if (devicePrefs.ownerToken.isBlank()) {
            Toast.makeText(this, "Set your Mizan Owner Token in Settings -> Device Keys first", Toast.LENGTH_LONG).show()
            openDeviceKeysDialog()
            return
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }

        val outcomes = listOf("WIN", "LOSS", "BREAKEVEN", "SKIPPED", "EXPIRED", "PENDING")
        val outcomeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, outcomes)
            val idx = outcomes.indexOf(sig.tradeOutcome)
            if (idx >= 0) setSelection(idx)
        }

        fun numInput(hint: String, initial: Double?): EditText = EditText(this).apply {
            this.hint = hint
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(initial?.toString() ?: "")
        }

        val buyInput = numInput("Actual Buy Price", sig.actualEntryPrice ?: sig.entryPrice)
        val closeInput = numInput("Actual Close Price", sig.actualExitPrice)
        val pnlInput = numInput("Won / Lost Amount USD (e.g. 0.20 or -0.10)", sig.pnlUsd)
        val notesInput = EditText(this).apply {
            hint = "Notes (platform, fees, emotions, lessons)"
            setText(sig.tradeNotes ?: "")
        }

        container.addView(TextView(this).apply { text = "Outcome:" })
        container.addView(outcomeSpinner)
        container.addView(buyInput)
        container.addView(closeInput)
        container.addView(pnlInput)
        container.addView(notesInput)

        AlertDialog.Builder(this)
            .setTitle("Log Trade #${sig.id} (${sig.symbol})")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val outcome = outcomes[outcomeSpinner.selectedItemPosition]
                val actualBuy = buyInput.text.toString().toDoubleOrNull()
                val actualClose = closeInput.text.toString().toDoubleOrNull()
                var pnlUsd = pnlInput.text.toString().toDoubleOrNull()
                if (outcome == "LOSS" && pnlUsd != null && pnlUsd > 0) pnlUsd = -pnlUsd
                val risk = sig.riskUsd
                val pnlR = if (pnlUsd != null && risk != null && risk > 0.0) pnlUsd / risk else null
                val notes = notesInput.text.toString().trim()
                val token = devicePrefs.ownerToken

                scope.launch(Dispatchers.IO) {
                    val res = try {
                        supabaseClient.logTrade(sig.id, outcome, token, actualBuy, actualClose, pnlUsd, pnlR, notes)
                        Result.success(Unit)
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    withContext(Dispatchers.Main) {
                        res.onSuccess {
                            Toast.makeText(this@MainActivity, "Trade #${sig.id} logged!", Toast.LENGTH_SHORT).show()
                            loadSignals()
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, "Save failed: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // =========================================================================
    // TAB 4: SETTINGS (ACCOUNT SYNC, PERMISSIONS, FLOATING OVERLAY, KEYS)
    // =========================================================================

    private fun buildSettingsTab(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(DesignTokens.CANVAS_DARK)
            isFillViewport = true
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        root.addView(TextView(this).apply {
            text = "Settings & Cloud Sync"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
            setPadding(0, 0, 0, dp(10))
        })

        // --- Account & Cloud Sync Card ---
        val accountCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.HAIRLINE, 12)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
        }
        accountCard.addView(TextView(this).apply {
            text = "Mizan Account (Cloud Backup)"
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
            setPadding(0, 0, 0, dp(4))
        })
        accountStatusText = TextView(this).apply {
            textSize = 12f
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(0, 0, 0, dp(10))
        }
        accountCard.addView(accountStatusText)

        val authOutRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        accountSignInBtn = primaryBtn("Sign In", 1f) { openAuthDialog(isSignUp = false) }
        accountSignUpBtn = secondaryBtn("Create Account", 1f, last = true) { openAuthDialog(isSignUp = true) }
        authOutRow.addView(accountSignInBtn)
        authOutRow.addView(accountSignUpBtn)
        accountCard.addView(authOutRow)

        val authInRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        accountSyncBtn = primaryBtn("Sync Now", 1.2f) { syncAccountNow() }
        accountSignOutBtn = secondaryBtn("Sign Out", 0.8f, last = true) { signOutAccount() }
        authInRow.addView(accountSyncBtn)
        authInRow.addView(accountSignOutBtn)
        accountCard.addView(authInRow)

        accountCard.addView(secondaryBtn("✎ Manage Live Wishlist", 0f, last = true) {
            openWishlistManagerDialog()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        })
        root.addView(accountCard)

        // --- Overlay, Watcher & Permissions Card ---
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_CARD, DesignTokens.HAIRLINE, 12)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        overlayPermStatus = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(0, 0, 0, dp(12))
        }
        card.addView(overlayPermStatus)

        val permRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        permRow.addView(secondaryBtn("Overlay Perm", 1f) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        permRow.addView(secondaryBtn("Alerts Perm", 1f) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            } else {
                Toast.makeText(this, "Notifications enabled", Toast.LENGTH_SHORT).show()
            }
        })
        permRow.addView(secondaryBtn("Device Keys", 1f, last = true) {
            openDeviceKeysDialog()
        })
        card.addView(permRow)

        toggleOverlayBtn = primaryBtn("Start Floating Chat Head", 0f, last = true) {
            toggleOverlayBubble()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        card.addView(toggleOverlayBtn)

        toggleWatcherBtn = secondaryBtn("Start Background Price Alert Watcher", 0f, last = true) {
            toggleBackgroundWatcher()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        card.addView(toggleWatcherBtn)

        // Pinned Chat-Head Ticker selector
        val tickerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(10))
        }
        tickerRow.addView(TextView(this).apply {
            text = "Chat Head:"
            textSize = 12.5f
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            setPadding(0, 0, dp(8), 0)
        })
        tickerSpinner = Spinner(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        tickerRow.addView(tickerSpinner)
        tickerRow.addView(secondaryBtn("Pin", 0f, last = true) {
            val list = devicePrefs.pinnedWatchlist
            val pos = tickerSpinner.selectedItemPosition
            if (pos in list.indices) pinToChatHead(list[pos])
        })
        card.addView(tickerRow)

        val testRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        testRow.addView(secondaryBtn("Test Tier 1 Glow", 1f) {
            sendTestToOverlay(OverlayService.ACTION_TEST_TIER1)
        })
        testRow.addView(secondaryBtn("Test Tier 2 Glow", 1f, last = true) {
            sendTestToOverlay(OverlayService.ACTION_TEST_TIER2)
        })
        card.addView(testRow)

        root.addView(card)
        scroll.addView(root)
        return scroll
    }

    private fun refreshSettingsUi() {
        val signedIn = devicePrefs.isSignedIn
        val wlCount = devicePrefs.pinnedWatchlist.size
        if (::accountStatusText.isInitialized) {
            if (signedIn) {
                val syncedAt = devicePrefs.lastCloudSyncAt.ifBlank { "Ready" }
                accountStatusText.text =
                    "Signed in: ${devicePrefs.authEmail}\n" +
                    "Backed up: $wlCount wishlist asset(s) + Device Keys • Last sync: $syncedAt"
                accountStatusText.setTextColor(DesignTokens.TRADING_UP)
                accountSignInBtn.visibility = View.GONE
                accountSignUpBtn.visibility = View.GONE
                accountSyncBtn.visibility = View.VISIBLE
                accountSignOutBtn.visibility = View.VISIBLE
            } else {
                accountStatusText.text =
                    "Not signed in. Sign in with Email & Password to save your Wishlist, Owner Token, and Finnhub key privately online."
                accountStatusText.setTextColor(DesignTokens.TEXT_MUTED_STRONG)
                accountSignInBtn.visibility = View.VISIBLE
                accountSignUpBtn.visibility = View.VISIBLE
                accountSyncBtn.visibility = View.GONE
                accountSignOutBtn.visibility = View.GONE
            }
        }

        val hasOverlay = Settings.canDrawOverlays(this)
        val hasNotif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val hasOwner = devicePrefs.ownerToken.isNotBlank()
        overlayPermStatus.text =
            "Overlay: ${if (hasOverlay) "OK" else "REQ"} • Notif: ${if (hasNotif) "OK" else "REQ"} • Wishlist: $wlCount\n" +
            "Owner Key: ${if (hasOwner) "SET" else "NOT SET"} • Head: ${if (OverlayService.isBubbleVisible) "ON" else "OFF"} • Watch: ${if (OverlayService.isWatcherEnabled) "ON" else "OFF"}"
        toggleOverlayBtn.text = if (OverlayService.isBubbleVisible) "Stop Floating Chat Head" else "Start Floating Chat Head"
        toggleWatcherBtn.text = if (OverlayService.isWatcherEnabled) "Stop Background Price Watcher" else "Start Background Price Watcher"

        val list = devicePrefs.pinnedWatchlist
        val labels = list.map { "${it.label} (${it.symbol})" }
        tickerSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        renderTriggersList()
    }

    private fun openAuthDialog(isSignUp: Boolean) {
        if (!authClient.isConfigured) {
            Toast.makeText(this, "Supabase URL/Key not configured in this build", Toast.LENGTH_LONG).show()
            return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val emailInput = EditText(this).apply {
            hint = "Email address"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            isSingleLine = true
            setText(devicePrefs.authEmail)
        }
        val passwordInput = EditText(this).apply {
            hint = if (isSignUp) "Password (min 6 characters)" else "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
        box.addView(TextView(this).apply {
            text = if (isSignUp) {
                "Creates a private Mizan account on Supabase to back up your wishlist and device keys."
            } else {
                "Sign in to restore your saved wishlist, Owner Token, and Finnhub key."
            }
            textSize = 12f
            setPadding(0, 0, 0, dp(8))
        })
        box.addView(emailInput)
        box.addView(passwordInput)

        AlertDialog.Builder(this)
            .setTitle(if (isSignUp) "Create Mizan Account" else "Sign In to Mizan")
            .setView(box)
            .setPositiveButton(if (isSignUp) "Create Account" else "Sign In") { _, _ ->
                val email = emailInput.text.toString().trim()
                val pass = passwordInput.text.toString()
                if (!email.contains("@") || pass.length < 6) {
                    Toast.makeText(this, "Enter a valid email and password (6+ chars)", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, if (isSignUp) "Creating account…" else "Signing in…", Toast.LENGTH_SHORT).show()
                scope.launch(Dispatchers.IO) {
                    val outcome = try {
                        if (isSignUp) {
                            Result.success(authClient.signUp(email, pass))
                        } else {
                            Result.success(SignUpOutcome.SignedIn(authClient.signIn(email, pass)))
                        }
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    withContext(Dispatchers.Main) {
                        outcome.onSuccess { res ->
                            when (res) {
                                is SignUpOutcome.NeedsEmailConfirmation -> {
                                    AlertDialog.Builder(this@MainActivity)
                                        .setTitle("Confirm Your Email")
                                        .setMessage("Account created for ${res.email}. Open the confirmation email sent by Supabase, then tap Sign In.")
                                        .setPositiveButton("OK", null)
                                        .show()
                                }
                                is SignUpOutcome.SignedIn -> {
                                    devicePrefs.saveAuthSession(res.session)
                                    refreshSettingsUi()
                                    syncAccountFromCloud(silent = false)
                                }
                            }
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, err.message ?: "Auth failed", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Pulls profile from cloud if no local unsynced changes are pending; otherwise pushes local
     * pending changes first. Strictly guarded by authGeneration & localProfileRevision so a late
     * response can never overwrite a sign-out, different account, or newer local edit.
     */
    private fun syncAccountFromCloud(silent: Boolean) {
        val startAuthGen = devicePrefs.authGeneration
        val startLocalRev = devicePrefs.localProfileRevision
        val hasPendingLocal = devicePrefs.hasPendingCloudUpload

        scope.launch(Dispatchers.IO) {
            val result = try {
                val pair = authClient.ensureFreshSessionWithGeneration(devicePrefs)
                    ?: return@launch
                val (session, sessionGen) = pair
                if (sessionGen != startAuthGen) return@launch

                val nowLabel = java.time.Instant.now().toString().take(19).replace("T", " ") + " UTC"

                if (hasPendingLocal) {
                    // Local offline edits have not reached the cloud yet — upload them instead of clobbering.
                    val items = devicePrefs.pinnedWatchlist
                    val owner = devicePrefs.ownerToken
                    val finnhub = devicePrefs.finnhubApiKey
                    authClient.upsertProfile(session, CloudProfile(items, owner, finnhub))
                    if (owner.isNotBlank() && supabaseClient.isConfigured) {
                        try {
                            supabaseClient.updateWatchlist(items, owner)
                        } catch (_: Exception) {
                        }
                    }
                    if (devicePrefs.authGeneration == startAuthGen) {
                        devicePrefs.markProfileSynced(startLocalRev, nowLabel)
                    }
                    Result.success("Uploaded pending local wishlist & keys to your account")
                } else {
                    val remote = authClient.fetchProfile(session)
                    if (devicePrefs.authGeneration != startAuthGen) return@launch
                    if (remote != null) {
                        val applied = devicePrefs.applyRemoteProfileIfCurrent(
                            remote = remote,
                            expectedAuthGen = startAuthGen,
                            expectedLocalRev = startLocalRev,
                            syncedAtLabel = nowLabel,
                        )
                        if (!applied) return@launch

                        val needsMergePush =
                            remote.wishlist.isEmpty() ||
                            (remote.ownerToken.isBlank() && devicePrefs.ownerToken.isNotBlank()) ||
                            (remote.finnhubApiKey.isBlank() && devicePrefs.finnhubApiKey.isNotBlank())
                        if (needsMergePush) {
                            authClient.upsertProfile(
                                session,
                                CloudProfile(
                                    wishlist = devicePrefs.pinnedWatchlist,
                                    ownerToken = devicePrefs.ownerToken,
                                    finnhubApiKey = devicePrefs.finnhubApiKey,
                                ),
                            )
                        }
                        if (devicePrefs.ownerToken.isNotBlank() && supabaseClient.isConfigured) {
                            try {
                                supabaseClient.updateWatchlist(devicePrefs.pinnedWatchlist, devicePrefs.ownerToken)
                            } catch (_: Exception) {
                            }
                        }
                        Result.success("Synced wishlist & keys from your account")
                    } else {
                        // First sign-in on this account: upload local wishlist & keys
                        val items = devicePrefs.pinnedWatchlist
                        authClient.upsertProfile(
                            session,
                            CloudProfile(
                                wishlist = items,
                                ownerToken = devicePrefs.ownerToken,
                                finnhubApiKey = devicePrefs.finnhubApiKey,
                            ),
                        )
                        if (devicePrefs.authGeneration == startAuthGen) {
                            devicePrefs.markProfileSynced(startLocalRev, nowLabel)
                        }
                        Result.success("Backed up your wishlist & keys to your account")
                    }
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
            withContext(Dispatchers.Main) {
                if (devicePrefs.authGeneration != startAuthGen) return@withContext
                result.onSuccess { msg ->
                    onWishlistChanged(syncCloud = false)
                    loadTriggers(fetchQuotes = false)
                    if (!silent) Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    if (!silent) Toast.makeText(this@MainActivity, "Sync failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Pushes current local wishlist & keys via the serialized uploader. */
    private fun syncAccountNow() {
        Toast.makeText(this, "Syncing wishlist & keys…", Toast.LENGTH_SHORT).show()
        scheduleCloudUpload(notifyToast = true)
    }

    private fun signOutAccount() {
        val session = devicePrefs.loadAuthSession()
        devicePrefs.clearAuthSession()
        refreshSettingsUi()
        Toast.makeText(this, "Signed out (local device settings kept)", Toast.LENGTH_SHORT).show()
        if (session != null) {
            scope.launch(Dispatchers.IO) {
                authClient.signOut(session.accessToken)
            }
        }
    }

    private fun pinToChatHead(item: TickerItem) {
        if (!devicePrefs.isPinned(item.symbol)) {
            if (!devicePrefs.addToWishlist(item)) {
                Toast.makeText(this, "Wishlist limit reached (${DevicePrefs.MAX_WISHLIST_SIZE} max)", Toast.LENGTH_SHORT).show()
                return
            }
            onWishlistChanged(syncCloud = true)
        }
        if (OverlayService.isRunning) {
            val svc = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_SET_TICKER
                putExtra(OverlayService.EXTRA_SYMBOL, item.symbol)
                putExtra(OverlayService.EXTRA_LABEL, item.label)
                putExtra(OverlayService.EXTRA_TYPE, item.assetType)
            }
            startService(svc)
        }
        val token = devicePrefs.ownerToken
        if (token.isNotBlank()) {
            scope.launch(Dispatchers.IO) {
                try {
                    supabaseClient.updateOverlayConfig(item, token)
                } catch (_: Exception) {
                }
            }
        }
        Toast.makeText(this, "Pinned ${item.label} to Chat Head", Toast.LENGTH_SHORT).show()
    }

    private fun toggleOverlayBubble() {
        if (OverlayService.isBubbleVisible) {
            startService(Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_HIDE_BUBBLE
            })
            Toast.makeText(this, "Floating Chat Head hidden", Toast.LENGTH_SHORT).show()
            scope.launch {
                delay(200L)
                refreshSettingsUi()
            }
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Grant 'Display over other apps' permission first", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_SHOW_BUBBLE
        }
        ContextCompat.startForegroundService(this, intent)
        Toast.makeText(this, "Floating Chat Head started", Toast.LENGTH_SHORT).show()
        scope.launch {
            delay(300L)
            refreshSettingsUi()
        }
    }

    private fun toggleBackgroundWatcher() {
        if (OverlayService.isWatcherEnabled) {
            startService(Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_STOP_WATCHER
            })
            Toast.makeText(this, "Price Alert Watcher stopped", Toast.LENGTH_SHORT).show()
            scope.launch {
                delay(200L)
                refreshSettingsUi()
            }
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_START_WATCHER
        }
        ContextCompat.startForegroundService(this, intent)
        Toast.makeText(this, "Live Price Alert Watcher started", Toast.LENGTH_SHORT).show()
        scope.launch {
            delay(300L)
            refreshSettingsUi()
        }
    }

    private fun sendTestToOverlay(action: String) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Grant Overlay permission first", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, OverlayService::class.java).apply { this.action = action }
        ContextCompat.startForegroundService(this, intent)
        Toast.makeText(this, "Tap the glowing floating pill to inspect!", Toast.LENGTH_SHORT).show()
    }

    private fun openDeviceKeysDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val tokenInput = EditText(this).apply {
            hint = "Mizan Owner Token (from env.temp.txt)"
            setText(devicePrefs.ownerToken)
        }
        val finnhubInput = EditText(this).apply {
            hint = "Optional: Finnhub API Key (fallback quotes)"
            setText(devicePrefs.finnhubApiKey)
        }
        box.addView(TextView(this).apply { text = "Owner Token (syncs journal, triggers & chat-head pin):" })
        box.addView(tokenInput)
        box.addView(TextView(this).apply { text = "Finnhub Key (optional, stored on phone only):" })
        box.addView(finnhubInput)

        AlertDialog.Builder(this)
            .setTitle("Device Security & Keys")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                devicePrefs.saveDeviceKeys(tokenInput.text.toString(), finnhubInput.text.toString())
                refreshSettingsUi()
                loadTriggers(fetchQuotes = false)
                Toast.makeText(this, "Saved on device", Toast.LENGTH_SHORT).show()
                onWishlistChanged(syncCloud = true, notifyToast = devicePrefs.isSignedIn)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // =========================================================================
    // SHARED STYLED BUTTON / HEADER HELPERS
    // =========================================================================

    private fun sectionHeader(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(DesignTokens.TEXT_MUTED_STRONG)
        setPadding(dp(2), dp(8), dp(2), dp(6))
    }

    private fun primaryBtn(label: String, weight: Float, last: Boolean = false, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.ON_PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.PRIMARY, DesignTokens.PRIMARY, 8, 0)
            minimumHeight = dp(42)
            layoutParams = if (weight > 0f) {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
                    if (!last) marginEnd = dp(8)
                }
            } else {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            setOnClickListener { onClick() }
        }

    private fun secondaryBtn(label: String, weight: Float, last: Boolean = false, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12.5f
            setTextColor(DesignTokens.TEXT_PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_ELEVATED, DesignTokens.HAIRLINE, 8)
            minimumHeight = dp(40)
            layoutParams = if (weight > 0f) {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
                    if (!last) marginEnd = dp(8)
                }
            } else {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            setOnClickListener { onClick() }
        }
}
