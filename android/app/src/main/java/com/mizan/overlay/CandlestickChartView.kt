package com.mizan.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight native Canvas candlestick chart styled with Mizan DESIGN.md tokens:
 * - OHLC candlesticks (#0ECB81 up / #F6465D down)
 * - EMA 7 (#FCD535), EMA 14 (#2DBDB6), EMA 28 (#9B8AFB)
 * - 20-bar high breakout resistance line
 * - Active user Price Trigger horizontal lines (UP / DOWN / TOUCH)
 * - Interactive touch crosshair HUD
 */
class CandlestickChartView(context: Context) : View(context) {

    private var candles: List<Candle> = emptyList()
    private var ema7: DoubleArray = DoubleArray(0)
    private var ema14: DoubleArray = DoubleArray(0)
    private var ema28: DoubleArray = DoubleArray(0)
    private var high20: Double? = null
    private var triggers: List<PriceTrigger> = emptyList()
    private var selectedIndex: Int? = null
    private var loadingMessage: String? = "Loading live candles…"

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.HAIRLINE
        strokeWidth = dp(0.75f)
        style = Paint.Style.STROKE
    }

    private val axisTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.TEXT_MUTED
        textSize = dp(10f)
        typeface = Typeface.MONOSPACE
    }

    private val upPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.TRADING_UP
        style = Paint.Style.FILL
        strokeWidth = dp(1.2f)
    }

    private val downPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.TRADING_DOWN
        style = Paint.Style.FILL
        strokeWidth = dp(1.2f)
    }

    private val ema7Paint = makeLinePaint(DesignTokens.EMA7_COLOR, 1.5f)
    private val ema14Paint = makeLinePaint(DesignTokens.EMA14_COLOR, 1.4f)
    private val ema28Paint = makeLinePaint(DesignTokens.EMA28_COLOR, 1.4f)

    private val high20Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.TEXT_MUTED_STRONG
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        pathEffect = DashPathEffect(floatArrayOf(dp(5f), dp(4f)), 0f)
    }

    private val triggerLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.PRIMARY
        style = Paint.Style.STROKE
        strokeWidth = dp(1.3f)
        pathEffect = DashPathEffect(floatArrayOf(dp(7f), dp(4f)), 0f)
    }

    private val triggerTagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.PRIMARY
        style = Paint.Style.FILL
    }

    private val triggerTagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.ON_PRIMARY
        textSize = dp(9.5f)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.TEXT_MUTED_STRONG
        strokeWidth = dp(0.9f)
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(4f)), 0f)
    }

    private val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE61E2329.toInt()
        style = Paint.Style.FILL
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.TEXT_PRIMARY
        textSize = dp(10.5f)
        typeface = Typeface.MONOSPACE
    }

    private val emptyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DesignTokens.TEXT_MUTED_STRONG
        textSize = dp(13f)
        textAlign = Paint.Align.CENTER
    }

    private val linePath = Path()
    private val tagRect = RectF()

    private fun makeLinePaint(col: Int, widthDp: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = col
        style = Paint.Style.STROKE
        strokeWidth = dp(widthDp)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    fun setLoading(message: String) {
        loadingMessage = message
        candles = emptyList()
        selectedIndex = null
        invalidate()
    }

    fun setData(
        allCandles: List<Candle>,
        assessment: StrategyAssessment?,
        activeTriggers: List<PriceTrigger>,
    ) {
        loadingMessage = if (allCandles.isEmpty()) "No candle data available for this asset" else null
        candles = allCandles
        ema7 = assessment?.ema7Series ?: DoubleArray(0)
        ema14 = assessment?.ema14Series ?: DoubleArray(0)
        ema28 = assessment?.ema28Series ?: DoubleArray(0)
        high20 = assessment?.high20
        triggers = activeTriggers.filter { it.active }
        selectedIndex = null
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (candles.isEmpty()) return super.onTouchEvent(event)
        val visibleCount = min(candles.size, MAX_VISIBLE_BARS)
        val startIdx = candles.size - visibleCount
        val padLeft = dp(8f)
        val padRight = dp(76f)
        val chartW = (width - padLeft - padRight).coerceAtLeast(1f)

        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val rel = ((event.x - padLeft) / chartW).coerceIn(0f, 0.9999f)
                selectedIndex = startIdx + (rel * visibleCount).toInt().coerceIn(0, visibleCount - 1)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                selectedIndex = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawColor(DesignTokens.CANVAS_DARK)

        val msg = loadingMessage
        if (msg != null || candles.isEmpty()) {
            canvas.drawText(msg ?: "No chart data", w / 2f, h / 2f, emptyTextPaint)
            return
        }

        val visibleCount = min(candles.size, MAX_VISIBLE_BARS)
        val startIdx = candles.size - visibleCount

        val padLeft = dp(8f)
        val padRight = dp(76f)
        val padTop = dp(26f)
        val padBottom = dp(14f)
        val chartW = (w - padLeft - padRight).coerceAtLeast(1f)
        val chartH = (h - padTop - padBottom).coerceAtLeast(1f)

        var minP = Double.POSITIVE_INFINITY
        var maxP = Double.NEGATIVE_INFINITY
        for (i in startIdx until candles.size) {
            val c = candles[i]
            if (c.low < minP) minP = c.low
            if (c.high > maxP) maxP = c.high
            if (i < ema7.size && ema7[i].isFinite()) {
                minP = min(minP, ema7[i]); maxP = max(maxP, ema7[i])
            }
            if (i < ema28.size && ema28[i].isFinite()) {
                minP = min(minP, ema28[i]); maxP = max(maxP, ema28[i])
            }
        }
        high20?.takeIf { it.isFinite() }?.let {
            minP = min(minP, it); maxP = max(maxP, it)
        }
        // Include nearby triggers within ±25% of visible range so distant triggers don't squash candles
        val midRef = (minP + maxP) / 2.0
        for (t in triggers) {
            if (t.targetPrice > 0.0 && kotlin.math.abs(t.targetPrice - midRef) / midRef <= 0.25) {
                minP = min(minP, t.targetPrice)
                maxP = max(maxP, t.targetPrice)
            }
        }

        val rawSpan = (maxP - minP).coerceAtLeast(maxP * 0.004)
        minP -= rawSpan * 0.08
        maxP += rawSpan * 0.08
        val span = (maxP - minP).coerceAtLeast(1e-9)

        fun yFor(price: Double): Float = padTop + ((maxP - price) / span * chartH).toFloat()
        val slotW = chartW / visibleCount
        fun xFor(idx: Int): Float = padLeft + (idx - startIdx + 0.5f) * slotW

        // 1. Horizontal grid & right price axis (4 lines)
        val gridRows = 4
        for (g in 0..gridRows) {
            val frac = g.toFloat() / gridRows
            val y = padTop + frac * chartH
            val pVal = maxP - frac * span
            canvas.drawLine(padLeft, y, w - padRight, y, gridPaint)
            canvas.drawText(formatPrice(pVal), w - padRight + dp(5f), y + dp(3.5f), axisTextPaint)
        }

        // 2. 20-bar breakout high resistance line
        high20?.takeIf { it.isFinite() && it in minP..maxP }?.let { h20 ->
            val y = yFor(h20)
            canvas.drawLine(padLeft, y, w - padRight, y, high20Paint)
            val labelY = (y - dp(3f)).coerceAtLeast(padTop + dp(10f))
            canvas.drawText("H20 ${formatPrice(h20)}", padLeft + dp(4f), labelY, axisTextPaint)
        }

        // 3. Candlesticks
        val bodyHalf = (slotW * 0.34f).coerceIn(dp(1.2f), dp(6f))
        for (i in startIdx until candles.size) {
            val c = candles[i]
            val x = xFor(i)
            val isUp = c.close >= c.open
            val paint = if (isUp) upPaint else downPaint
            val yHigh = yFor(c.high)
            val yLow = yFor(c.low)
            val yOpen = yFor(c.open)
            val yClose = yFor(c.close)
            canvas.drawLine(x, yHigh, x, yLow, paint)
            val top = min(yOpen, yClose)
            val bottom = max(yOpen, yClose).coerceAtLeast(top + dp(1.2f))
            canvas.drawRect(x - bodyHalf, top, x + bodyHalf, bottom, paint)
        }

        // 4. EMA 7 / 14 / 28 curves
        drawSeries(canvas, ema28, startIdx, ema28Paint, ::xFor, ::yFor)
        drawSeries(canvas, ema14, startIdx, ema14Paint, ::xFor, ::yFor)
        drawSeries(canvas, ema7, startIdx, ema7Paint, ::xFor, ::yFor)

        // 5. Active Price Trigger lines (de-conflict overlapping axis labels vertically)
        val visibleTriggers = triggers
            .filter { it.targetPrice in minP..maxP }
            .sortedByDescending { it.targetPrice }
        var lastTagBottom = padTop - dp(2f)
        for (trig in visibleTriggers) {
            val tp = trig.targetPrice
            val y = yFor(tp)
            val color = when (trig.direction) {
                "UP" -> DesignTokens.TRADING_UP
                "DOWN" -> DesignTokens.TRADING_DOWN
                else -> DesignTokens.PRIMARY
            }
            triggerLinePaint.color = color
            triggerTagBgPaint.color = color
            triggerTagTextPaint.color = if (trig.direction == "TOUCH") DesignTokens.ON_PRIMARY else DesignTokens.TEXT_STRONG

            canvas.drawLine(padLeft, y, w - padRight, y, triggerLinePaint)
            val arrow = when (trig.direction) {
                "UP" -> "↑"
                "DOWN" -> "↓"
                else -> "◎"
            }
            val label = "$arrow${formatPrice(tp)}"
            val tagHalfH = dp(8f)
            val tagCenterY = (y).coerceIn(lastTagBottom + tagHalfH + dp(2f), h - padBottom - tagHalfH)
            tagRect.set(w - padRight + dp(2f), tagCenterY - tagHalfH, w - dp(2f), tagCenterY + tagHalfH)
            lastTagBottom = tagRect.bottom
            canvas.drawRoundRect(tagRect, dp(3f), dp(3f), triggerTagBgPaint)
            canvas.save()
            canvas.clipRect(tagRect)
            canvas.drawText(label, tagRect.left + dp(3f), tagCenterY + dp(3.5f), triggerTagTextPaint)
            canvas.restore()
        }

        // 6. Touch Crosshair HUD
        val sel = selectedIndex
        if (sel != null && sel in startIdx until candles.size) {
            val c = candles[sel]
            val cx = xFor(sel)
            val cy = yFor(c.close)
            canvas.drawLine(cx, padTop, cx, h - padBottom, crosshairPaint)
            canvas.drawLine(padLeft, cy, w - padRight, cy, crosshairPaint)

            val hudText = "O:${formatPrice(c.open)} H:${formatPrice(c.high)} L:${formatPrice(c.low)} C:${formatPrice(c.close)}"
            val textW = hudTextPaint.measureText(hudText)
            tagRect.set(padLeft, dp(3f), (padLeft + textW + dp(12f)).coerceAtMost(w - dp(4f)), dp(20f))
            canvas.drawRoundRect(tagRect, dp(4f), dp(4f), hudBgPaint)
            canvas.drawText(hudText, padLeft + dp(6f), dp(15f), hudTextPaint)
        }
    }

    private fun drawSeries(
        canvas: Canvas,
        series: DoubleArray,
        startIdx: Int,
        paint: Paint,
        xFor: (Int) -> Float,
        yFor: (Double) -> Float,
    ) {
        if (series.size < candles.size) return
        linePath.reset()
        var started = false
        for (i in startIdx until candles.size) {
            val v = series[i]
            if (!v.isFinite()) continue
            val x = xFor(i)
            val y = yFor(v)
            if (!started) {
                linePath.moveTo(x, y)
                started = true
            } else {
                linePath.lineTo(x, y)
            }
        }
        if (started) canvas.drawPath(linePath, paint)
    }

    companion object {
        private const val MAX_VISIBLE_BARS = 55
    }
}
