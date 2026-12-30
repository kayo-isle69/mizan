package com.mizan.overlay

import org.json.JSONObject

data class TickerItem(
    val symbol: String,
    val label: String,
    val assetType: String, // gold | material | crypto | stock
    val name: String = label,
) {
    fun categoryTag(): String = when (assetType.lowercase()) {
        "gold", "material" -> "MATERIAL"
        "crypto" -> "CRYPTO"
        else -> "STOCK"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("symbol", symbol)
        .put("label", label)
        .put("asset_type", assetType)
        .put("name", name)

    companion object {
        fun fromJson(obj: JSONObject): TickerItem {
            val sym = obj.optString("symbol", "XAUTUSDT").trim().uppercase().ifBlank { "XAUTUSDT" }
            val lbl = obj.optString("label", sym).trim().uppercase().ifBlank { sym }
            val rawType = obj.optString("asset_type", "stock").trim().lowercase()
            val validType = if (rawType in setOf("gold", "material", "crypto", "stock")) rawType else "stock"
            return TickerItem(
                symbol = sym,
                label = lbl,
                assetType = validType,
                name = obj.optString("name", lbl).trim().ifBlank { lbl },
            )
        }
    }
}

object WatchlistDefaults {
    val items = listOf(
        TickerItem("XAUTUSDT", "GOLD", "gold", "Gold Spot (XAUT)"),
        TickerItem("SI=F", "SILVER", "material", "Silver Futures"),
        TickerItem("BTCUSDT", "BTC", "crypto", "Bitcoin"),
        TickerItem("ETHUSDT", "ETH", "crypto", "Ethereum"),
        TickerItem("SOLUSDT", "SOL", "crypto", "Solana"),
        TickerItem("NVDA", "NVDA", "stock", "NVIDIA Corp."),
        TickerItem("MSFT", "MSFT", "stock", "Microsoft Corp."),
        TickerItem("GOOGL", "GOOGL", "stock", "Alphabet Inc."),
    )
}

data class ActiveSetup(
    val symbol: String,
    val assetType: String,
    val breakoutLevel: Double,
    val retestLow: Double?,
    val candlesSince: Int,
    val retested: Boolean,
) {
    companion object {
        fun fromJson(obj: JSONObject): ActiveSetup = ActiveSetup(
            symbol = obj.optString("symbol", ""),
            assetType = obj.optString("asset_type", "stock"),
            breakoutLevel = obj.optDouble("breakout_level", 0.0),
            retestLow = if (obj.isNull("retest_low") || !obj.has("retest_low")) null else obj.optDouble("retest_low"),
            candlesSince = obj.optInt("candles_since", 0),
            retested = obj.optBoolean("retested", false),
        )
    }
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
    if (value == null || !value.isFinite()) return "—"
    return when {
        kotlin.math.abs(value) >= 10.0 -> String.format(java.util.Locale.US, "%,.2f", value)
        kotlin.math.abs(value) >= 1.0 -> String.format(java.util.Locale.US, "%.4f", value)
        else -> String.format(java.util.Locale.US, "%.6f", value)
    }
}
