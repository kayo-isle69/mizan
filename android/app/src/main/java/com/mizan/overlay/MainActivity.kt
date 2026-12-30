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
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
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
    private val searchRepo = AssetSearchRepository()
    private lateinit var devicePrefs: DevicePrefs
    private lateinit var marketRepo: MarketDataRepository

    // Navigation
    private var activeTab = 0 // 0=Chart, 1=Alerts, 2=Journal, 3=Settings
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

    // Tab 1: Price Alerts
    private lateinit var watcherStatusBadge: TextView
    private lateinit var triggersListContainer: LinearLayout
    private var allTriggers: List<PriceTrigger> = emptyList()
    private var liveQuoteMap: Map<String, Double> = emptyMap()

    // Tab 2: Journal
    private lateinit var statsText: TextView
    private lateinit var signalsListContainer: LinearLayout
    private var allSignals: List<Signal> = emptyList()
    private var activeJournalFilter = "ALL"

    // Tab 3: Settings
    private lateinit var overlayPermStatus: TextView
    private lateinit var toggleOverlayBtn: Button
    private lateinit var toggleWatcherBtn: Button
    private lateinit var tickerSpinner: Spinner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        devicePrefs = DevicePrefs(this)
        marketRepo = MarketDataRepository { devicePrefs.finnhubApiKey }

        val savedSym = devicePrefs.lastSelectedSymbol
        currentTicker = devicePrefs.pinnedWatchlist.firstOrNull { it.symbol.equals(savedSym, true) }
            ?: devicePrefs.pinnedWatchlist.firstOrNull()
            ?: WatchlistDefaults.items[0]
        currentTimeframe = defaultTimeframeFor(currentTicker)

        setContentView(buildRootUi())
        selectTab(0)
        rebuildWatchlistChips()
        loadChartFor(currentTicker, currentTimeframe)
        loadTriggers(fetchQuotes = false)
        loadSignals()
        refreshSettingsUi()
    }

    override fun onResume() {
        super.onResume()
        refreshSettingsUi()
        loadTriggers(fetchQuotes = activeTab == 1)
        if (activeTab == 2) loadSignals()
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
        val alertsTab = buildAlertsTab()
        val journalTab = buildJournalTab()
        val settingsTab = buildSettingsTab()

        tabContainers = listOf(chartTab, alertsTab, journalTab, settingsTab)
        tabContainers.forEach { contentFrame.addView(it) }

        bottomNavBar = buildBottomNav()

        root.addView(contentFrame)
        root.addView(bottomNavBar)

        // Android 15 (targetSdk 35) edge-to-edge inset safety
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            contentFrame.setPadding(bars.left, bars.top, bars.right, 0)
            bottomNavBar.setPadding(bars.left, dp(6), bars.right, dp(6) + bars.bottom)
            insets
        }

        return root
    }

    private fun buildBottomNav(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(DesignTokens.SURFACE_CARD)
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val labels = listOf("Chart", "Alerts", "Journal", "Settings")
        val buttons = mutableListOf<TextView>()
        labels.forEachIndexed { idx, title ->
            val tv = TextView(this).apply {
                text = title
                gravity = Gravity.CENTER
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(4), dp(10), dp(4), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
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
            1 -> loadTriggers(fetchQuotes = true)
            2 -> loadSignals()
            3 -> refreshSettingsUi()
        }
    }

    private fun updateBottomNavStyles() {
        val activeTriggerCount = allTriggers.count { it.active }
        val titles = listOf(
            "Chart",
            if (activeTriggerCount > 0) "Alerts ($activeTriggerCount)" else "Alerts",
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
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(20))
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
        val catRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        val cats = listOf("ALL" to "All", "MATERIALS" to "Materials", "STOCKS" to "Stocks", "CRYPTO" to "Crypto")
        val catMap = LinkedHashMap<String, TextView>()
        cats.forEach { (key, label) ->
            val chip = TextView(this).apply {
                text = label
                textSize = 11.5f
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
        searchResultsCard.addView(catRow)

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

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val nameCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val symBadgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        assetSymbolTitle = TextView(this).apply {
            text = currentTicker.label
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
        }
        assetCategoryBadge = TextView(this).apply {
            text = currentTicker.categoryTag()
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.AMBER_BG, DesignTokens.PRIMARY, 4, 1)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(8) }
        }
        symBadgeRow.addView(assetSymbolTitle)
        symBadgeRow.addView(assetCategoryBadge)

        assetSubtitle = TextView(this).apply {
            text = "${currentTicker.symbol} • ${currentTicker.name}"
            textSize = 11.5f
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
        }
        nameCol.addView(symBadgeRow)
        nameCol.addView(assetSubtitle)

        val priceCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        assetPriceText = TextView(this).apply {
            text = "$—"
            textSize = 22f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(DesignTokens.TEXT_STRONG)
        }
        assetChangeText = TextView(this).apply {
            text = "Loading…"
            textSize = 12f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
        }
        priceCol.addView(assetPriceText)
        priceCol.addView(assetChangeText)

        titleRow.addView(nameCol)
        titleRow.addView(priceCol)
        headerCard.addView(titleRow)

        // Action & Timeframe Row
        val actionRow = LinearLayout(this).apply {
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
        actionRow.addView(tf4hBtn)
        actionRow.addView(tf1dBtn)

        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        actionRow.addView(spacer)

        val addAlertBtn = TextView(this).apply {
            text = "+ Price Alert"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.ON_PRIMARY)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.PRIMARY, DesignTokens.PRIMARY, 6, 0)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(6) }
            setOnClickListener { openMultiTriggerDialog(prefill = currentTicker) }
        }
        pinWatchlistBtn = compactChip("Pin") {
            val pinned = devicePrefs.togglePinned(currentTicker)
            rebuildWatchlistChips()
            updatePinButtonState()
            Toast.makeText(
                this,
                if (pinned) "Pinned ${currentTicker.label} to Watchlist" else "Removed ${currentTicker.label} from Watchlist",
                Toast.LENGTH_SHORT,
            ).show()
        }
        val pinHeadBtn = compactChip("Head") {
            pinToChatHead(currentTicker)
        }
        val refreshBtn = compactChip("↻") {
            loadChartFor(currentTicker, currentTimeframe)
        }

        actionRow.addView(addAlertBtn)
        actionRow.addView(pinWatchlistBtn)
        actionRow.addView(pinHeadBtn)
        actionRow.addView(refreshBtn)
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
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        scoreStatusBadge = TextView(this).apply {
            text = "LOADING"
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_MUTED_STRONG)
            background = DesignTokens.roundedBg(this@MainActivity, DesignTokens.SURFACE_ELEVATED, DesignTokens.HAIRLINE, 6)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(10) }
        }
        scorePercentText = TextView(this).apply {
            text = "—%"
            textSize = 22f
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
        pinWatchlistBtn.text = if (pinned) "Pinned" else "Pin"
        pinWatchlistBtn.setTextColor(if (pinned) DesignTokens.PRIMARY else DesignTokens.TEXT_PRIMARY)
    }

    private fun selectAsset(item: TickerItem) {
        currentTicker = item
        devicePrefs.lastSelectedSymbol = item.symbol
        currentTimeframe = defaultTimeframeFor(item)
        rebuildWatchlistChips()
        loadChartFor(item, currentTimeframe)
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
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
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
    // TAB 1: MULTI-ASSET PRICE TRIGGERS (UP / DOWN / TOUCH)
    // =========================================================================

    private fun buildAlertsTab(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(DesignTokens.CANVAS_DARK)
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(24))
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
    private fun openMultiTriggerDialog(prefill: TickerItem) {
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
            currentSnapshot?.takeIf { it.ticker.symbol.equals(prefill.symbol, true) }?.livePrice?.let {
                programmaticPriceUpdate = true
                setText(formatPrice(it).replace(",", ""))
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
        }

        val noteInput = EditText(this).apply {
            hint = "Optional note (e.g. breakout level, buy zone)"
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
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(24))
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
    // TAB 3: SETTINGS (PERMISSIONS, FLOATING CHAT HEAD, WATCHER, KEYS)
    // =========================================================================

    private fun buildSettingsTab(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(DesignTokens.CANVAS_DARK)
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(24))
        }

        root.addView(TextView(this).apply {
            text = "Settings & Overlay"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DesignTokens.TEXT_STRONG)
            setPadding(0, 0, 0, dp(10))
        })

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
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasNotif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val hasOwner = devicePrefs.ownerToken.isNotBlank()
        overlayPermStatus.text =
            "Overlay: ${if (hasOverlay) "OK" else "REQ"} • Notif: ${if (hasNotif) "OK" else "REQ"}\n" +
            "Owner Key: ${if (hasOwner) "SET" else "NOT SET"} • Head: ${if (OverlayService.isBubbleVisible) "ON" else "OFF"} • Watch: ${if (OverlayService.isWatcherEnabled) "ON" else "OFF"}"
        toggleOverlayBtn.text = if (OverlayService.isBubbleVisible) "Stop Floating Chat Head" else "Start Floating Chat Head"
        toggleWatcherBtn.text = if (OverlayService.isWatcherEnabled) "Stop Background Price Watcher" else "Start Background Price Watcher"

        val list = devicePrefs.pinnedWatchlist
        val labels = list.map { "${it.label} (${it.symbol})" }
        tickerSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        renderTriggersList()
    }

    private fun pinToChatHead(item: TickerItem) {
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
                devicePrefs.ownerToken = tokenInput.text.toString()
                devicePrefs.finnhubApiKey = finnhubInput.text.toString()
                refreshSettingsUi()
                loadTriggers(fetchQuotes = false)
                Toast.makeText(this, "Saved on device", Toast.LENGTH_SHORT).show()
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
