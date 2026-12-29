package com.mizan.overlay

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Live spot price fetcher for the floating chat head:
 * Gold -> pure XAUT (Bybit -> OKX)
 * Crypto -> Bybit -> Binance -> OKX
 * Stocks -> Finnhub
 */
class PriceFetcher {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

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

    private fun getJson(url: String): JSONObject? = try {
        val req = Request.Builder().url(url).header("User-Agent", "mizan-android/1.0").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null else JSONObject(resp.body?.string() ?: return null)
        }
    } catch (_: Exception) {
        null
    }

    private fun fetchBybit(symbol: String): Double? {
        val json = getJson("https://api.bybit.com/v5/market/tickers?category=spot&symbol=$symbol") ?: return null
        val list = json.optJSONObject("result")?.optJSONArray("list") ?: return null
        if (list.length() == 0) return null
        return list.getJSONObject(0).optString("lastPrice").toDoubleOrNull()
    }

    private fun fetchBinance(symbol: String): Double? {
        val json = getJson("https://api.binance.com/api/v3/ticker/price?symbol=$symbol") ?: return null
        return json.optString("price").toDoubleOrNull()
    }

    private fun fetchOkx(instId: String): Double? {
        val json = getJson("https://www.okx.com/api/v5/market/ticker?instId=$instId") ?: return null
        val data = json.optJSONArray("data") ?: return null
        if (data.length() == 0) return null
        return data.getJSONObject(0).optString("last").toDoubleOrNull()
    }

    private fun fetchFinnhub(symbol: String): Double? {
        val key = BuildConfig.FINNHUB_API_KEY
        if (key.isBlank()) return null
        val json = getJson("https://finnhub.io/api/v1/quote?symbol=$symbol&token=$key") ?: return null
        val price = json.optDouble("c", 0.0)
        return if (price > 0.0) price else null
    }
}
