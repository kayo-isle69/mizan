package com.mizan.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable

/**
 * Mizan Design Tokens adapted from DESIGN.md (Binance Dark Terminal).
 */
object DesignTokens {
    val CANVAS_DARK: Int = Color.parseColor("#0B0E11")
    val SURFACE_CARD: Int = Color.parseColor("#1E2329")
    val SURFACE_ELEVATED: Int = Color.parseColor("#2B3139")
    val HAIRLINE: Int = Color.parseColor("#2B3139")

    val PRIMARY: Int = Color.parseColor("#FCD535")
    val PRIMARY_ACTIVE: Int = Color.parseColor("#F0B90B")
    val ON_PRIMARY: Int = Color.parseColor("#181A20")

    val TEXT_STRONG: Int = Color.parseColor("#FFFFFF")
    val TEXT_PRIMARY: Int = Color.parseColor("#EAECEF")
    val TEXT_MUTED_STRONG: Int = Color.parseColor("#929AA5")
    val TEXT_MUTED: Int = Color.parseColor("#707A8A")

    val TRADING_UP: Int = Color.parseColor("#0ECB81")
    val TRADING_UP_BG: Int = Color.parseColor("#102920")
    val TRADING_DOWN: Int = Color.parseColor("#F6465D")
    val TRADING_DOWN_BG: Int = Color.parseColor("#2E1419")
    val AMBER_BG: Int = Color.parseColor("#2B2410")

    val EMA7_COLOR: Int = Color.parseColor("#FCD535")
    val EMA14_COLOR: Int = Color.parseColor("#2DBDB6")
    val EMA28_COLOR: Int = Color.parseColor("#9B8AFB")

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun roundedBg(
        context: Context,
        fillColor: Int = SURFACE_CARD,
        strokeColor: Int = HAIRLINE,
        radiusDp: Int = 12,
        strokeDp: Int = 1,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(context, radiusDp).toFloat()
        setColor(fillColor)
        if (strokeDp > 0) setStroke(dp(context, strokeDp), strokeColor)
    }

    fun pillBg(
        context: Context,
        fillColor: Int,
        strokeColor: Int = HAIRLINE,
        strokeDp: Int = 1,
    ): GradientDrawable = roundedBg(context, fillColor, strokeColor, radiusDp = 999, strokeDp = strokeDp)
}
