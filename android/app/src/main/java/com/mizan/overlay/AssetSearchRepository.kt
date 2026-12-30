package com.mizan.overlay

import android.net.Uri
import okhttp3.Request
import org.json.JSONObject

/**
 * Universal asset search across Materials (Gold, Silver, Platinum, Copper, Oil...), Stocks, and Crypto.
 * Combines instant local catalog matches with live Yahoo Finance search and dynamic USDT crypto resolution.
 */
class AssetSearchRepository {

    private val client = HttpClients.shared

    private val curatedCatalog: List<TickerItem> = listOf(
        // Materials & Commodities
        TickerItem("XAUTUSDT", "GOLD", "gold", "Gold Spot (Tether Gold XAUT)"),
        TickerItem("GC=F", "GOLD FUT", "material", "Gold Futures (COMEX)"),
        TickerItem("SI=F", "SILVER", "material", "Silver Futures (COMEX)"),
        TickerItem("PL=F", "PLATINUM", "material", "Platinum Futures"),
        TickerItem("PA=F", "PALLADIUM", "material", "Palladium Futures"),
        TickerItem("HG=F", "COPPER", "material", "Copper Futures"),
        TickerItem("CL=F", "CRUDE OIL", "material", "WTI Crude Oil Futures"),
        TickerItem("BZ=F", "BRENT OIL", "material", "Brent Crude Oil Futures"),
        TickerItem("NG=F", "NAT GAS", "material", "Natural Gas Futures"),
        TickerItem("GLD", "GLD", "material", "SPDR Gold Shares ETF"),
        TickerItem("SLV", "SLV", "material", "iShares Silver Trust ETF"),
        // Crypto
        TickerItem("BTCUSDT", "BTC", "crypto", "Bitcoin"),
        TickerItem("ETHUSDT", "ETH", "crypto", "Ethereum"),
        TickerItem("SOLUSDT", "SOL", "crypto", "Solana"),
        TickerItem("BNBUSDT", "BNB", "crypto", "BNB"),
        TickerItem("XRPUSDT", "XRP", "crypto", "XRP"),
        TickerItem("ADAUSDT", "ADA", "crypto", "Cardano"),
        TickerItem("AVAXUSDT", "AVAX", "crypto", "Avalanche"),
        TickerItem("LINKUSDT", "LINK", "crypto", "Chainlink"),
        TickerItem("DOTUSDT", "DOT", "crypto", "Polkadot"),
        TickerItem("NEARUSDT", "NEAR", "crypto", "NEAR Protocol"),
        TickerItem("SUIUSDT", "SUI", "crypto", "Sui"),
        TickerItem("TONUSDT", "TON", "crypto", "Toncoin"),
        TickerItem("LTCUSDT", "LTC", "crypto", "Litecoin"),
        TickerItem("ATOMUSDT", "ATOM", "crypto", "Cosmos"),
        TickerItem("ARBUSDT", "ARB", "crypto", "Arbitrum"),
        TickerItem("DOGEUSDT", "DOGE", "crypto", "Dogecoin"),
        TickerItem("HBARUSDT", "HBAR", "crypto", "Hedera"),
        TickerItem("APTUSDT", "APT", "crypto", "Aptos"),
        // Large-Cap Stocks
        TickerItem("NVDA", "NVDA", "stock", "NVIDIA Corp."),
        TickerItem("MSFT", "MSFT", "stock", "Microsoft Corp."),
        TickerItem("GOOGL", "GOOGL", "stock", "Alphabet Inc."),
        TickerItem("AAPL", "AAPL", "stock", "Apple Inc."),
        TickerItem("AMZN", "AMZN", "stock", "Amazon.com Inc."),
        TickerItem("META", "META", "stock", "Meta Platforms"),
        TickerItem("TSLA", "TSLA", "stock", "Tesla Inc."),
        TickerItem("AMD", "AMD", "stock", "Advanced Micro Devices"),
        TickerItem("AVGO", "AVGO", "stock", "Broadcom Inc."),
        TickerItem("TSM", "TSM", "stock", "Taiwan Semiconductor"),
        TickerItem("ASML", "ASML", "stock", "ASML Holding"),
        TickerItem("PLTR", "PLTR", "stock", "Palantir Technologies"),
        TickerItem("ARM", "ARM", "stock", "Arm Holdings"),
        TickerItem("ORCL", "ORCL", "stock", "Oracle Corp."),
        TickerItem("QCOM", "QCOM", "stock", "Qualcomm Inc."),
        TickerItem("COST", "COST", "stock", "Costco Wholesale"),
        TickerItem("LLY", "LLY", "stock", "Eli Lilly and Co."),
    )

    fun popularByCategory(categoryFilter: String): List<TickerItem> =
        curatedCatalog.filter { matchesCategory(it, categoryFilter) }.take(14)

    fun search(rawQuery: String, categoryFilter: String = "ALL"): List<TickerItem> {
        val q = rawQuery.trim()
        if (q.isEmpty()) return popularByCategory(categoryFilter)

        val qUpper = q.uppercase()
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<TickerItem>()

        fun addUnique(item: TickerItem) {
            if (!matchesCategory(item, categoryFilter)) return
            val key = "${item.symbol.uppercase()}:${item.assetType}"
            if (seen.add(key)) results.add(item)
        }

        // 1. Instant local matches (Materials, Crypto, Popular Stocks)
        curatedCatalog.filter {
            it.symbol.contains(qUpper, true) ||
                it.label.contains(qUpper, true) ||
                it.name.contains(q, true)
        }.forEach { addUnique(it) }

        // 2. Live Yahoo Finance global search (Stocks, ETFs, Futures/Materials, Crypto)
        if (q.length >= 2) {
            fetchYahooSearch(q).forEach { addUnique(it) }
        }

        // 3. Direct custom Crypto spot pair fallback (e.g. typing "INJ" -> INJUSDT)
        val cleanTicker = qUpper.replace(Regex("[^A-Z0-9]"), "")
        if ((categoryFilter == "ALL" || categoryFilter == "CRYPTO") && cleanTicker.length in 2..8) {
            val pair = if (cleanTicker.endsWith("USDT")) cleanTicker else "${cleanTicker}USDT"
            val base = pair.removeSuffix("USDT")
            if (base.isNotEmpty() && results.none { it.symbol.equals(pair, true) }) {
                addUnique(TickerItem(pair, base, "crypto", "$base / USDT Spot"))
            }
        }

        return results.take(20)
    }

    private fun matchesCategory(item: TickerItem, categoryFilter: String): Boolean = when (categoryFilter.uppercase()) {
        "MATERIALS" -> item.assetType == "gold" || item.assetType == "material"
        "STOCKS" -> item.assetType == "stock"
        "CRYPTO" -> item.assetType == "crypto"
        else -> true
    }

    private fun fetchYahooSearch(query: String): List<TickerItem> {
        val enc = Uri.encode(query)
        val url = "https://query2.finance.yahoo.com/v1/finance/search?q=$enc&quotesCount=12&newsCount=0"
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val json = JSONObject(resp.body?.string() ?: return emptyList())
                val quotes = json.optJSONArray("quotes") ?: return emptyList()
                val out = mutableListOf<TickerItem>()
                for (i in 0 until quotes.length()) {
                    val obj = quotes.optJSONObject(i) ?: continue
                    val rawSym = obj.optString("symbol", "").trim().uppercase()
                    if (rawSym.isBlank() || rawSym.length > 20) continue
                    val quoteType = obj.optString("quoteType", "").uppercase()
                    val name = obj.optString("shortname")
                        .ifBlank { obj.optString("longname") }
                        .ifBlank { rawSym }

                    when (quoteType) {
                        "EQUITY", "ETF" -> {
                            out.add(TickerItem(rawSym, rawSym.take(12), "stock", name))
                        }
                        "FUTURE" -> {
                            val lbl = name.split(" ").firstOrNull()?.uppercase()?.take(12) ?: rawSym
                            out.add(TickerItem(rawSym, lbl, "material", name))
                        }
                        "CRYPTOCURRENCY" -> {
                            val base = rawSym.substringBefore("-")
                            if (base.isNotBlank() && base.length <= 10) {
                                out.add(TickerItem("${base}USDT", base, "crypto", name))
                            }
                        }
                    }
                }
                out
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
