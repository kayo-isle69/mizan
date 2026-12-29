package com.mizan.overlay

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val supabaseClient = SupabaseClient()
    private lateinit var devicePrefs: DevicePrefs

    private lateinit var overlayPermStatus: TextView
    private lateinit var toggleOverlayBtn: Button
    private lateinit var tickerSpinner: Spinner
    private lateinit var statsText: TextView
    private lateinit var signalsListContainer: LinearLayout

    private var allSignals: List<Signal> = emptyList()
    private var activeFilter: String = "ALL" // ALL | PENDING | LOGGED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        devicePrefs = DevicePrefs(this)
        setContentView(buildUi())
        refreshPermissionUi()
        syncPinnedTickerSelection()
        loadSignals()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionUi()
        loadSignals()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun cardBg(fill: String = "#1A1C23", stroke: String = "#2A2D34", radius: Int = 14): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radius).toFloat()
            setColor(Color.parseColor(fill))
            setStroke(dp(1), Color.parseColor(stroke))
        }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#111216"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(28))
        }

        // Android 15 (targetSdk 35) edge-to-edge inset safety
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            root.setPadding(
                dp(16) + bars.left,
                dp(20) + bars.top,
                dp(16) + bars.right,
                dp(28) + bars.bottom,
            )
            insets
        }

        // Title Header
        root.addView(TextView(this).apply {
            text = "MIZAN"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F5F1E8"))
        })
        root.addView(TextView(this).apply {
            text = "Halal Spot Signal Eye • Chat Head & 100-Trade Manual Journal"
            textSize = 13f
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(0, dp(2), 0, dp(16))
        })

        // --- Card 1: Floating Chat Head Controls ---
        val controlCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = cardBg()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) }
        }

        controlCard.addView(sectionTitle("Floating Chat Head"))
        overlayPermStatus = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(4), 0, dp(10))
        }
        controlCard.addView(overlayPermStatus)

        val permRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        permRow.addView(styledBtn("Overlay Perm", "#1F2937", "#F5F1E8", 1f) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            startActivity(intent)
        })
        permRow.addView(styledBtn("Alerts Perm", "#1F2937", "#F5F1E8", 1f) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            } else {
                Toast.makeText(this, "Notifications already enabled", Toast.LENGTH_SHORT).show()
            }
        })
        permRow.addView(styledBtn("Device Keys", "#1F2937", "#F59E0B", 1f, last = true) {
            openDeviceKeysDialog()
        })
        controlCard.addView(permRow)

        toggleOverlayBtn = styledBtn("Start Floating Chat Head", "#10B981", "#09120E", 0f, last = true) {
            toggleOverlay()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        controlCard.addView(toggleOverlayBtn)

        // Default Pinned Ticker selector
        val tickerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(8))
        }
        tickerRow.addView(TextView(this).apply {
            text = "Pinned Ticker:"
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 0, dp(10), 0)
        })
        tickerSpinner = Spinner(this).apply {
            val labels = WatchlistDefaults.items.map { "${it.label} (${it.symbol})" }
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, labels)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        tickerRow.addView(tickerSpinner)
        tickerRow.addView(styledBtn("Pin", "#272A34", "#F5F1E8", 0f, last = true) {
            val chosen = WatchlistDefaults.items[tickerSpinner.selectedItemPosition]
            val svc = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_SET_TICKER
                putExtra(OverlayService.EXTRA_SYMBOL, chosen.symbol)
            }
            if (OverlayService.isRunning) startService(svc)
            val token = devicePrefs.ownerToken
            if (token.isNotBlank()) {
                scope.launch(Dispatchers.IO) {
                    try {
                        supabaseClient.updateOverlayConfig(chosen, token)
                    } catch (_: Exception) {
                    }
                }
            }
            Toast.makeText(this, "Pinned ${chosen.label}", Toast.LENGTH_SHORT).show()
        })
        controlCard.addView(tickerRow)

        // Test Glow buttons
        val testRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        testRow.addView(styledBtn("Test Tier 1 Glow", "#2A2212", "#F59E0B", 1f) {
            sendTestToOverlay(OverlayService.ACTION_TEST_TIER1)
        })
        testRow.addView(styledBtn("Test Tier 2 Glow", "#0E2920", "#10B981", 1f, last = true) {
            sendTestToOverlay(OverlayService.ACTION_TEST_TIER2)
        })
        controlCard.addView(testRow)
        root.addView(controlCard)

        // --- Card 2: 100-Trade Manual Validation Stats ---
        val statsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = cardBg()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) }
        }
        statsCard.addView(sectionTitle("100-Trade Validation Journal"))
        statsText = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E5E7EB"))
            setPadding(0, dp(6), 0, 0)
            text = "Loading journal stats…"
        }
        statsCard.addView(statsText)
        root.addView(statsCard)

        // --- Card 3: Filter bar + Signal History ---
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        filterRow.addView(styledBtn("All", "#1F2937", "#F5F1E8", 1f) {
            activeFilter = "ALL"; renderSignals()
        })
        filterRow.addView(styledBtn("Pending", "#1F2937", "#F59E0B", 1f) {
            activeFilter = "PENDING"; renderSignals()
        })
        filterRow.addView(styledBtn("Logged", "#1F2937", "#10B981", 1f) {
            activeFilter = "LOGGED"; renderSignals()
        })
        filterRow.addView(styledBtn("Refresh", "#272A34", "#F5F1E8", 1f, last = true) {
            loadSignals()
        })
        root.addView(filterRow)

        signalsListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(signalsListContainer)

        scroll.addView(root)
        return scroll
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#F5F1E8"))
    }

    private fun styledBtn(
        label: String,
        bgHex: String,
        fgHex: String,
        weight: Float,
        last: Boolean = false,
        onClick: () -> Unit = {},
    ): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 12.5f
        setTextColor(Color.parseColor(fgHex))
        background = cardBg(bgHex, "#2A2D34", 10)
        minimumHeight = dp(40)
        layoutParams = if (weight > 0f) {
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
                if (!last) marginEnd = dp(8)
            }
        } else {
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        setOnClickListener { onClick() }
    }

    private fun refreshPermissionUi() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasNotif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val hasOwner = devicePrefs.ownerToken.isNotBlank()
        overlayPermStatus.text =
            "Overlay: ${if (hasOverlay) "OK" else "REQ"} • " +
            "Notif: ${if (hasNotif) "OK" else "OPT"} • " +
            "Owner Key: ${if (hasOwner) "SET" else "NOT SET"} • " +
            "Head: ${if (OverlayService.isRunning) "ON" else "OFF"}"
        toggleOverlayBtn.text = if (OverlayService.isRunning) "Stop Floating Chat Head" else "Start Floating Chat Head"
    }

    private fun syncPinnedTickerSelection() {
        scope.launch(Dispatchers.IO) {
            val cfg = try {
                supabaseClient.fetchOverlayConfig()
            } catch (_: Exception) {
                null
            }
            if (cfg != null) {
                val idx = WatchlistDefaults.items.indexOfFirst { it.symbol.equals(cfg.symbol, true) }
                if (idx >= 0) {
                    withContext(Dispatchers.Main) { tickerSpinner.setSelection(idx) }
                }
            }
        }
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
            hint = "Optional: Finnhub API Key (for live stock overlay quotes)"
            setText(devicePrefs.finnhubApiKey)
        }
        box.addView(TextView(this).apply { text = "Owner Token (unlocks trade journal & ack):" })
        box.addView(tokenInput)
        box.addView(TextView(this).apply { text = "Finnhub Key (optional, stored on phone only):" })
        box.addView(finnhubInput)

        AlertDialog.Builder(this)
            .setTitle("Device Security & Keys")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                devicePrefs.ownerToken = tokenInput.text.toString()
                devicePrefs.finnhubApiKey = finnhubInput.text.toString()
                refreshPermissionUi()
                Toast.makeText(this, "Saved on device", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toggleOverlay() {
        if (OverlayService.isRunning) {
            stopService(Intent(this, OverlayService::class.java))
            toggleOverlayBtn.text = "Start Floating Chat Head"
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Grant 'Display over other apps' permission first", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        ContextCompat.startForegroundService(this, Intent(this, OverlayService::class.java))
        toggleOverlayBtn.text = "Stop Floating Chat Head"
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
            kotlin.math.abs(totalPnl),
            if (totalR >= 0) "+" else "-",
            kotlin.math.abs(totalR),
        )
    }

    private fun renderSignals() {
        signalsListContainer.removeAllViews()
        val filtered = when (activeFilter) {
            "PENDING" -> allSignals.filter { it.tradeOutcome == "PENDING" }
            "LOGGED" -> allSignals.filter { it.tradeOutcome != "PENDING" }
            else -> allSignals
        }
        if (filtered.isEmpty()) {
            signalsListContainer.addView(TextView(this).apply {
                text = "No signals yet in this filter. Signals appear automatically when Mizan detects a Shariah-verified setup."
                textSize = 13f
                setTextColor(Color.parseColor("#9CA3AF"))
                setPadding(dp(8), dp(14), dp(8), dp(14))
            })
            return
        }

        for (sig in filtered) {
            val accent = when (sig.tradeOutcome) {
                "WIN" -> "#10B981"
                "LOSS" -> "#EF4444"
                else -> if (sig.tier == 2) "#10B981" else "#F59E0B"
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = cardBg("#1A1C23", accent, 12)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(10) }
            }

            val topLine = TextView(this).apply {
                text = "#${sig.id}  •  ${sig.symbol}  •  TIER ${sig.tier}  •  ${sig.tradeOutcome}"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(accent))
            }
            val metaLine = TextView(this).apply {
                text = "🕌 ${sig.shariahStatus}  |  ${sig.createdAt.take(16).replace("T", " ")} UTC  |  ${sig.providerUsed}"
                textSize = 11.5f
                setTextColor(Color.parseColor("#9CA3AF"))
                setPadding(0, dp(2), 0, dp(6))
            }
            val reasonLine = TextView(this).apply {
                text = sig.reasonSummary
                textSize = 12.5f
                setTextColor(Color.parseColor("#E5E7EB"))
                setPadding(0, 0, 0, dp(6))
            }
            val levelsLine = TextView(this).apply {
                text = "Ref Entry: $${formatPrice(sig.entryPrice)} | SL: $${formatPrice(sig.stopLoss)} | 2R: $${formatPrice(sig.tp2r)} | Qty: ${formatPrice(sig.positionQty)}"
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                setTextColor(Color.parseColor("#CBD5E1"))
            }

            card.addView(topLine)
            card.addView(metaLine)
            card.addView(reasonLine)
            card.addView(levelsLine)

            if (sig.tradeOutcome != "PENDING") {
                val pnlStr = sig.pnlUsd?.let {
                    String.format(Locale.US, "%s$%.2f", if (it >= 0) "+" else "-", kotlin.math.abs(it))
                } ?: "—"
                val rStr = sig.pnlR?.let {
                    String.format(Locale.US, " (%s%.2fR)", if (it >= 0) "+" else "-", kotlin.math.abs(it))
                } ?: ""
                val journalLine = TextView(this).apply {
                    text = "Logged: Buy $${formatPrice(sig.actualEntryPrice)} → Close $${formatPrice(sig.actualExitPrice)} | PnL: $pnlStr$rStr" +
                        if (!sig.tradeNotes.isNullOrBlank()) "\nNotes: ${sig.tradeNotes}" else ""
                    textSize = 12f
                    setTextColor(Color.parseColor("#F5F1E8"))
                    setPadding(0, dp(6), 0, dp(4))
                }
                card.addView(journalLine)
            }

            val logBtn = styledBtn(
                if (sig.tradeOutcome == "PENDING") "Log Manual Trade" else "Edit Trade Log",
                "#272A34",
                "#F5F1E8",
                0f,
                last = true,
            ) {
                openLogTradeDialog(sig)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) }
            }
            card.addView(logBtn)

            signalsListContainer.addView(card)
        }
    }

    private fun openLogTradeDialog(sig: Signal) {
        if (devicePrefs.ownerToken.isBlank()) {
            Toast.makeText(this, "Set your Mizan Owner Token in Device Keys first", Toast.LENGTH_LONG).show()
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
}
