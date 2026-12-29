package com.mizan.overlay

import android.net.Uri
import okhttp3.Request
import org.json.JSONObject

/**
 * Live spot price fetcher for the floating chat head:
 * Gold -> pure XAUT (Bybit -> OKX)
 * Crypto -> Bybit -> Binance -> OKX
 * Stocks -> Finnhub (using on-device Finnhub API key, never baked into public CI APK)
 */
class PriceFetcher(
    private val finnhubKeyProvider: () -> String,
) {
    private val client = HttpClients.shared

    fun fetchPrice(item: TickerItem): Double? {
        return when (item.assetType) {
            "gold" -> fetchBybit(item.symbol) ?: fetchOkx(toOkxInst(item.symbol))
            "crypto" -> fetchBybit(item.symbol)
                ?: fetchBinance(item.symbol)
                ?: fetchOkx(toOkxInst(item.symbol))
            "stock" -> fetchFinnhub(item.symbol)
            else -> null
        }
    }

    private fun toOkxInst(symbol: String): String =
        if (symbol.endsWith("USDT")) "${symbol.removeSuffix("USDT")}-USDT" else symbol

    private fun getJson(url: String, extraHeader: Pair<String, String>? = null): JSONObject? = try {
        val builder = Request.Builder().url(url).header("User-Agent", "mizan-android/1.0")
        if (extraHeader != null) builder.header(extraHeader.first, extraHeader.second)
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) null else JSONObject(resp.body?.string() ?: return null)
        }
    } catch (_: Exception) {
        null
    }

    private fun fetchBybit(symbol: String): Double? {
        val enc = Uri.encode(symbol)
        val json = getJson("https://api.bybit.com/v5/market/tickers?category=spot&symbol=$enc") ?: return null
        val list = json.optJSONObject("result")?.optJSONArray("list") ?: return null
        if (list.length() == 0) return null
        return list.getJSONObject(0).optString("lastPrice").toDoubleOrNull()
    }

    private fun fetchBinance(symbol: String): Double? {
        val enc = Uri.encode(symbol)
        val json = getJson("https://api.binance.com/api/v3/ticker/price?symbol=$enc") ?: return null
        return json.optString("price").toDoubleOrNull()
    }

    private fun fetchOkx(instId: String): Double? {
        val enc = Uri.encode(instId)
        val json = getJson("https://www.okx.com/api/v5/market/ticker?instId=$enc") ?: return null
        val data = json.optJSONArray("data") ?: return null
        if (data.length() == 0) return null
        return data.getJSONObject(0).optString("last").toDoubleOrNull()
    }

    private fun fetchFinnhub(symbol: String): Double? {
        val key = finnhubKeyProvider().trim()
        if (key.isBlank()) return null
        val enc = Uri.encode(symbol)
        val json = getJson(
            "https://finnhub.io/api/v1/quote?symbol=$enc",
            extraHeader = "X-Finnhub-Token" to key,
        ) ?: return null
        val price = json.optDouble("c", 0.0)
        return if (price > 0.0) price else null
    }
}
