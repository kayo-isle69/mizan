package com.mizan.overlay

import org.json.JSONObject

data class TickerItem(
    val symbol: String,
    val label: String,
    val assetType: String,
)

object WatchlistDefaults {
    val items = listOf(
        TickerItem("XAUTUSDT", "GOLD", "gold"),
        TickerItem("BTCUSDT", "BTC", "crypto"),
        TickerItem("ETHUSDT", "ETH", "crypto"),
        TickerItem("SOLUSDT", "SOL", "crypto"),
        TickerItem("NVDA", "NVDA", "stock"),
        TickerItem("MSFT", "MSFT", "stock"),
        TickerItem("GOOGL", "GOOGL", "stock"),
    )
}

data class Signal(
    val id: Long,
    val createdAt: String,
    val tier: Int,
    val symbol: String,
    val assetType: String,
    val shariahStatus: String,
    val entryPrice: Double,
    val stopLoss: Double?,
    val tp2r: Double?,
    val atr14: Double,
    val rsi14: Double,
    val volumeRatio: Double,
    val reasonSummary: String,
    val positionQty: Double?,
    val riskUsd: Double?,
    val providerUsed: String,
    val acknowledged: Boolean,
    val tradeOutcome: String = "PENDING",
    val actualEntryPrice: Double? = null,
    val actualExitPrice: Double? = null,
    val pnlUsd: Double? = null,
    val pnlR: Double? = null,
    val tradeNotes: String? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): Signal {
            fun optNullableDouble(key: String): Double? =
                if (obj.isNull(key) || !obj.has(key)) null else obj.optDouble(key)

            return Signal(
                id = obj.optLong("id", -1L),
                createdAt = obj.optString("created_at", ""),
                tier = obj.optInt("tier", 1),
                symbol = obj.optString("symbol", "UNKNOWN"),
                assetType = obj.optString("asset_type", "gold"),
                shariahStatus = obj.optString("shariah_status", "shariah"),
                entryPrice = obj.optDouble("entry_price", 0.0),
                stopLoss = optNullableDouble("stop_loss"),
                tp2r = optNullableDouble("tp_2r"),
                atr14 = obj.optDouble("atr14", 0.0),
                rsi14 = obj.optDouble("rsi14", 0.0),
                volumeRatio = obj.optDouble("volume_ratio", 0.0),
                reasonSummary = obj.optString("reason_summary", ""),
                positionQty = optNullableDouble("position_qty"),
                riskUsd = optNullableDouble("risk_usd"),
                providerUsed = obj.optString("provider_used", ""),
                acknowledged = obj.optBoolean("acknowledged", false),
                tradeOutcome = obj.optString("trade_outcome", "PENDING"),
                actualEntryPrice = optNullableDouble("actual_entry_price"),
                actualExitPrice = optNullableDouble("actual_exit_price"),
                pnlUsd = optNullableDouble("pnl_usd"),
                pnlR = optNullableDouble("pnl_r"),
                tradeNotes = if (obj.isNull("trade_notes")) null else obj.optString("trade_notes", ""),
            )
        }
    }
}

fun formatPrice(value: Double?): String {
    if (value == null) return "—"
    return if (kotlin.math.abs(value) >= 10.0) {
        String.format(java.util.Locale.US, "%,.2f", value)
    } else {
        String.format(java.util.Locale.US, "%.4f", value)
    }
}
