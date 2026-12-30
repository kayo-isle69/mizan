package com.mizan.overlay

import org.json.JSONObject
import kotlin.math.abs

data class PriceTrigger(
    val id: Long,
    val symbol: String,
    val label: String,
    val assetType: String, // gold | material | crypto | stock
    val direction: String, // UP | DOWN | TOUCH
    val targetPrice: Double,
    val anchorPrice: Double? = null,
    val note: String = "",
    val active: Boolean = true,
    val armingGeneration: Int = 1,
    val triggeredAt: String? = null,
    val triggeredPrice: Double? = null,
    val createdAt: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("symbol", symbol)
        .put("label", label)
        .put("asset_type", assetType)
        .put("direction", direction)
        .put("target_price", targetPrice)
        .put("anchor_price", anchorPrice ?: JSONObject.NULL)
        .put("note", note)
        .put("active", active)
        .put("arming_generation", armingGeneration)
        .put("triggered_at", triggeredAt ?: JSONObject.NULL)
        .put("triggered_price", triggeredPrice ?: JSONObject.NULL)
        .put("created_at", createdAt)

    companion object {
        fun fromJson(obj: JSONObject): PriceTrigger {
            fun optNullableDouble(key: String): Double? =
                if (obj.isNull(key) || !obj.has(key)) null else obj.optDouble(key)

            fun optNullableString(key: String): String? =
                if (obj.isNull(key) || !obj.has(key)) null else obj.optString(key)

            val sym = obj.optString("symbol", "").uppercase()
            return PriceTrigger(
                id = obj.optLong("id", -System.currentTimeMillis()),
                symbol = sym,
                label = obj.optString("label", sym).uppercase(),
                assetType = obj.optString("asset_type", "stock").lowercase(),
                direction = obj.optString("direction", "TOUCH").uppercase(),
                targetPrice = obj.optDouble("target_price", 0.0),
                anchorPrice = optNullableDouble("anchor_price"),
                note = obj.optString("note", ""),
                active = obj.optBoolean("active", true),
                armingGeneration = obj.optInt("arming_generation", 1),
                triggeredAt = optNullableString("triggered_at"),
                triggeredPrice = optNullableDouble("triggered_price"),
                createdAt = obj.optString("created_at", ""),
            )
        }
    }
}

object PriceTriggerMatcher {
    const val TOUCH_BAND_RATIO = 0.0015 // 0.15% touch band, mirrors scanner/price_triggers.py

    fun isHit(
        direction: String,
        targetPrice: Double,
        currentPrice: Double,
        anchorPrice: Double? = null,
        touchBandRatio: Double = TOUCH_BAND_RATIO,
    ): Boolean {
        if (!targetPrice.isFinite() || targetPrice <= 0.0 || !currentPrice.isFinite() || currentPrice <= 0.0) {
            return false
        }
        return when (direction.uppercase().trim()) {
            "UP" -> currentPrice >= targetPrice
            "DOWN" -> currentPrice <= targetPrice
            "TOUCH" -> {
                if (abs(currentPrice - targetPrice) / targetPrice <= touchBandRatio) {
                    true
                } else if (anchorPrice != null && anchorPrice.isFinite() && anchorPrice > 0.0) {
                    (anchorPrice < targetPrice && currentPrice >= targetPrice) ||
                        (anchorPrice > targetPrice && currentPrice <= targetPrice)
                } else {
                    false
                }
            }
            else -> false
        }
    }

    fun distancePercent(currentPrice: Double, targetPrice: Double): Double? {
        if (!currentPrice.isFinite() || currentPrice <= 0.0 || !targetPrice.isFinite() || targetPrice <= 0.0) {
            return null
        }
        return ((targetPrice - currentPrice) / currentPrice) * 100.0
    }
}
