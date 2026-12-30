package com.mizan.overlay

import android.net.Uri
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class ChartSnapshot(
    val ticker: TickerItem,
    val timeframe: String, // "4H" | "1D"
    val candles: List<Candle>,
    val assessment: StrategyAssessment?,
    val livePrice: Double?,
    val providerUsed: String,
    val activeSetup: ActiveSetup? = null,
)

/**
 * Fetches live OHLCV candles and spot quotes across Materials (Gold/Silver/...), Stocks, and Crypto.
 * - Gold (XAUTUSDT): Bybit -> OKX
 * - Crypto (*USDT): Bybit -> Binance -> OKX
 * - Stocks & Materials (SI=F, GC=F, CL=F, NVDA, AAPL, ...): Yahoo Finance v8 (+ Finnhub quote fallback)
 */
class MarketDataRepository(
    private val finnhubKeyProvider: () -> String,
) {
    private val client = HttpClients.shared

    private fun getString(url: String, headers: Map<String, String> = emptyMap()): String? = try {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    } catch (_: Exception) {
        null
    }

    private fun getJson(url: String, headers: Map<String, String> = emptyMap()): JSONObject? = try {
        getString(url, headers)?.let { JSONObject(it) }
    } catch (_: Exception) {
        null
    }

    private fun toOkxInst(symbol: String): String =
        if (symbol.endsWith("USDT") && symbol.length > 4) "${symbol.removeSuffix("USDT")}-USDT" else symbol

    fun fetchCandles(item: TickerItem, timeframe: String = "4H"): Pair<List<Candle>, String> {
        val sym = item.symbol.uppercase()
        val isUsdtPair = (item.assetType == "crypto" || item.assetType == "gold") && sym.endsWith("USDT")
        val tf = timeframe.uppercase()

        if (isUsdtPair) {
            fetchBybitCandles(sym, tf)?.takeIf { it.size >= 35 }?.let { return it to "bybit" }
            if (item.assetType != "gold") {
                fetchBinanceCandles(sym, tf)?.takeIf { it.size >= 35 }?.let { return it to "binance" }
            }
            fetchOkxCandles(toOkxInst(sym), tf)?.takeIf { it.size >= 35 }?.let { return it to "okx" }
        }

        // Stocks, Yahoo commodity futures (SI=F, GC=F, PL=F, HG=F, CL=F), ETFs, or crypto fallback
        val yahooSym = if (isUsdtPair) "${sym.removeSuffix("USDT")}-USD" else sym
        fetchYahooCandles(yahooSym, tf)?.takeIf { it.isNotEmpty() }?.let { return it to "yahoo" }

        return emptyList<Candle>() to "unavailable"
    }

    fun fetchRegimeDailyCandles(item: TickerItem, ownCandles: List<Candle>, ownTf: String): Pair<List<Candle>, String> {
        return when (item.assetType.lowercase()) {
            "gold" -> {
                val (bars, _) = fetchCandles(TickerItem("XAUTUSDT", "GOLD", "gold"), "1D")
                bars to "XAUT"
            }
            "crypto" -> {
                val (bars, _) = fetchCandles(TickerItem("BTCUSDT", "BTC", "crypto"), "1D")
                bars to "BTC"
            }
            "stock" -> {
                val (bars, _) = fetchCandles(TickerItem("SPY", "SPY", "stock"), "1D")
                bars to "SPY"
            }
            else -> {
                if (ownTf.equals("1D", true) && ownCandles.size >= 30) {
                    ownCandles to item.label
                } else {
                    val (bars, _) = fetchCandles(item, "1D")
                    bars to item.label
                }
            }
        }
    }

    fun fetchSpotPrice(item: TickerItem): Double? {
        val sym = item.symbol.uppercase()
        val isUsdtPair = (item.assetType == "crypto" || item.assetType == "gold") && sym.endsWith("USDT")
        if (isUsdtPair) {
            fetchBybitQuote(sym)?.let { return it }
            if (item.assetType != "gold") fetchBinanceQuote(sym)?.let { return it }
            fetchOkxQuote(toOkxInst(sym))?.let { return it }
        }
        val yahooSym = if (isUsdtPair) "${sym.removeSuffix("USDT")}-USD" else sym
        fetchYahooQuote(yahooSym)?.let { return it }
        if (item.assetType == "stock") {
            fetchFinnhubQuote(sym)?.let { return it }
        }
        return null
    }

    private fun fetchBybitCandles(symbol: String, tf: String): List<Candle>? {
        val iv = if (tf == "1D") "D" else "240"
        val enc = Uri.encode(symbol)
        val json = getJson("https://api.bybit.com/v5/market/kline?category=spot&symbol=$enc&interval=$iv&limit=120")
            ?: return null
        if (json.optInt("retCode", -1) != 0) return null
        val list = json.optJSONObject("result")?.optJSONArray("list") ?: return null
        val out = ArrayList<Candle>(list.length())
        for (i in 0 until list.length()) {
            val row = list.optJSONArray(i) ?: continue
            if (row.length() < 6) continue
            val t = row.optString(0).toLongOrNull() ?: continue
            val o = row.optString(1).toDoubleOrNull() ?: continue
            val h = row.optString(2).toDoubleOrNull() ?: continue
            val l = row.optString(3).toDoubleOrNull() ?: continue
            val c = row.optString(4).toDoubleOrNull() ?: continue
            val v = row.optString(5).toDoubleOrNull() ?: 0.0
            out.add(Candle(t, o, h, l, c, v))
        }
        return out.sortedBy { it.timeMs }
    }

    private fun fetchBinanceCandles(symbol: String, tf: String): List<Candle>? {
        val iv = if (tf == "1D") "1d" else "4h"
        val enc = Uri.encode(symbol)
        val raw = getString("https://api.binance.com/api/v3/klines?symbol=$enc&interval=$iv&limit=120")
            ?: return null
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return null
        }
        val out = ArrayList<Candle>(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.optJSONArray(i) ?: continue
            if (row.length() < 6) continue
            val t = row.optLong(0, 0L)
            val o = row.optString(1).toDoubleOrNull() ?: continue
            val h = row.optString(2).toDoubleOrNull() ?: continue
            val l = row.optString(3).toDoubleOrNull() ?: continue
            val c = row.optString(4).toDoubleOrNull() ?: continue
            val v = row.optString(5).toDoubleOrNull() ?: 0.0
            out.add(Candle(t, o, h, l, c, v))
        }
        return out.sortedBy { it.timeMs }
    }

    private fun fetchOkxCandles(instId: String, tf: String): List<Candle>? {
        val bar = if (tf == "1D") "1Dutc" else "4H"
        val enc = Uri.encode(instId)
        val json = getJson("https://www.okx.com/api/v5/market/candles?instId=$enc&bar=$bar&limit=100")
            ?: return null
        if (json.optString("code") != "0") return null
        val data = json.optJSONArray("data") ?: return null
        val out = ArrayList<Candle>(data.length())
        for (i in 0 until data.length()) {
            val row = data.optJSONArray(i) ?: continue
            if (row.length() < 6) continue
            val t = row.optString(0).toLongOrNull() ?: continue
            val o = row.optString(1).toDoubleOrNull() ?: continue
            val h = row.optString(2).toDoubleOrNull() ?: continue
            val l = row.optString(3).toDoubleOrNull() ?: continue
            val c = row.optString(4).toDoubleOrNull() ?: continue
            val v = row.optString(5).toDoubleOrNull() ?: 0.0
            out.add(Candle(t, o, h, l, c, v))
        }
        return out.sortedBy { it.timeMs }
    }

    private fun fetchYahooCandles(symbol: String, tf: String): List<Candle>? {
        val enc = Uri.encode(symbol)
        val range = if (tf == "1D") "6mo" else "2mo"
        val interval = if (tf == "1D") "1d" else "1h"
        val json = getJson("https://query1.finance.yahoo.com/v8/finance/chart/$enc?range=$range&interval=$interval")
            ?: return null
        val result = json.optJSONObject("chart")?.optJSONArray("result")?.optJSONObject(0) ?: return null
        val timestamps = result.optJSONArray("timestamp") ?: return null
        val quote = result.optJSONObject("indicators")?.optJSONArray("quote")?.optJSONObject(0) ?: return null
        val opens = quote.optJSONArray("open") ?: return null
        val highs = quote.optJSONArray("high") ?: return null
        val lows = quote.optJSONArray("low") ?: return null
        val closes = quote.optJSONArray("close") ?: return null
        val vols = quote.optJSONArray("volume")

        val raw = ArrayList<Candle>(timestamps.length())
        for (i in 0 until timestamps.length()) {
            if (opens.isNull(i) || highs.isNull(i) || lows.isNull(i) || closes.isNull(i)) continue
            val o = opens.optDouble(i)
            val h = highs.optDouble(i)
            val l = lows.optDouble(i)
            val c = closes.optDouble(i)
            val v = if (vols == null || vols.isNull(i)) 0.0 else vols.optDouble(i, 0.0)
            if (!o.isFinite() || !h.isFinite() || !l.isFinite() || !c.isFinite()) continue
            raw.add(Candle(timestamps.optLong(i) * 1000L, o, h, l, c, if (v.isFinite()) v else 0.0))
        }
        if (tf == "1D" || raw.size < 4) return raw
        // Aggregate 1h bars into clean 4H buckets for intraday terminal viewing
        val bucketMs = 4L * 3600L * 1000L
        val grouped = LinkedHashMap<Long, MutableList<Candle>>()
        for (bar in raw) {
            val key = (bar.timeMs / bucketMs) * bucketMs
            grouped.getOrPut(key) { mutableListOf() }.add(bar)
        }
        return grouped.entries.map { (bucketTime, group) ->
            Candle(
                timeMs = bucketTime,
                open = group.first().open,
                high = group.maxOf { it.high },
                low = group.minOf { it.low },
                close = group.last().close,
                volume = group.sumOf { it.volume },
            )
        }.sortedBy { it.timeMs }
    }

    private fun fetchBybitQuote(symbol: String): Double? {
        val enc = Uri.encode(symbol)
        val json = getJson("https://api.bybit.com/v5/market/tickers?category=spot&symbol=$enc") ?: return null
        val list = json.optJSONObject("result")?.optJSONArray("list") ?: return null
        if (list.length() == 0) return null
        return list.getJSONObject(0).optString("lastPrice").toDoubleOrNull()?.takeIf { it > 0.0 }
    }

    private fun fetchBinanceQuote(symbol: String): Double? {
        val enc = Uri.encode(symbol)
        val json = getJson("https://api.binance.com/api/v3/ticker/price?symbol=$enc") ?: return null
        return json.optString("price").toDoubleOrNull()?.takeIf { it > 0.0 }
    }

    private fun fetchOkxQuote(instId: String): Double? {
        val enc = Uri.encode(instId)
        val json = getJson("https://www.okx.com/api/v5/market/ticker?instId=$enc") ?: return null
        val data = json.optJSONArray("data") ?: return null
        if (data.length() == 0) return null
        return data.getJSONObject(0).optString("last").toDoubleOrNull()?.takeIf { it > 0.0 }
    }

    private fun fetchYahooQuote(symbol: String): Double? {
        val enc = Uri.encode(symbol)
        val json = getJson("https://query1.finance.yahoo.com/v8/finance/chart/$enc?range=5d&interval=15m")
            ?: return null
        val result = json.optJSONObject("chart")?.optJSONArray("result")?.optJSONObject(0) ?: return null
        val metaPrice = result.optJSONObject("meta")?.optDouble("regularMarketPrice", 0.0) ?: 0.0
        if (metaPrice.isFinite() && metaPrice > 0.0) return metaPrice
        val closes = result.optJSONObject("indicators")?.optJSONArray("quote")?.optJSONObject(0)?.optJSONArray("close")
            ?: return null
        for (i in (closes.length() - 1) downTo 0) {
            if (!closes.isNull(i)) {
                val c = closes.optDouble(i, 0.0)
                if (c.isFinite() && c > 0.0) return c
            }
        }
        return null
    }

    private fun fetchFinnhubQuote(symbol: String): Double? {
        val key = finnhubKeyProvider().trim()
        if (key.isBlank()) return null
        val enc = Uri.encode(symbol)
        val json = getJson(
            "https://finnhub.io/api/v1/quote?symbol=$enc",
            headers = mapOf("X-Finnhub-Token" to key),
        ) ?: return null
        val price = json.optDouble("c", 0.0)
        return if (price.isFinite() && price > 0.0) price else null
    }
}
