package com.lspledger.app.overlay

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * Crisp Canvas-drawn vector icons for the native WindowManager floating overlay,
 * matching CategoryIcons keys so icons stay razor-sharp at any DPI without bitmap blur.
 */
class OverlayVectorIcon(
    private val iconKey: String,
    private val tintColor: Int,
    private val sizePx: Int
) : Drawable() {

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tintColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tintColor
        style = Paint.Style.FILL
    }

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat().takeIf { it > 0f } ?: sizePx.toFloat()
        val h = bounds.height().toFloat().takeIf { it > 0f } ?: sizePx.toFloat()
        val s = minOf(w, h)
        val ox = bounds.left + (w - s) / 2f
        val oy = bounds.top + (h - s) / 2f
        strokePaint.strokeWidth = s * 0.095f

        when (iconKey) {
            "restaurant", "fastfood", "cafe", "bar" -> {
                // Fork & bowl/cup motif
                canvas.drawLine(ox + s * 0.30f, oy + s * 0.16f, ox + s * 0.30f, oy + s * 0.84f, strokePaint)
                canvas.drawLine(ox + s * 0.22f, oy + s * 0.16f, ox + s * 0.22f, oy + s * 0.42f, strokePaint)
                canvas.drawLine(ox + s * 0.38f, oy + s * 0.16f, ox + s * 0.38f, oy + s * 0.42f, strokePaint)
                canvas.drawLine(ox + s * 0.22f, oy + s * 0.42f, ox + s * 0.38f, oy + s * 0.42f, strokePaint)
                canvas.drawLine(ox + s * 0.70f, oy + s * 0.16f, ox + s * 0.70f, oy + s * 0.84f, strokePaint)
                canvas.drawArc(
                    RectF(ox + s * 0.56f, oy + s * 0.16f, ox + s * 0.76f, oy + s * 0.54f),
                    -90f, 180f, false, strokePaint
                )
            }
            "transit", "car", "flight" -> {
                // Rounded transit / vehicle body
                canvas.drawRoundRect(
                    RectF(ox + s * 0.18f, oy + s * 0.20f, ox + s * 0.82f, oy + s * 0.72f),
                    s * 0.12f, s * 0.12f, strokePaint
                )
                canvas.drawLine(ox + s * 0.20f, oy + s * 0.46f, ox + s * 0.80f, oy + s * 0.46f, strokePaint)
                canvas.drawCircle(ox + s * 0.32f, oy + s * 0.60f, s * 0.045f, fillPaint)
                canvas.drawCircle(ox + s * 0.68f, oy + s * 0.60f, s * 0.045f, fillPaint)
                canvas.drawLine(ox + s * 0.30f, oy + s * 0.72f, ox + s * 0.24f, oy + s * 0.84f, strokePaint)
                canvas.drawLine(ox + s * 0.70f, oy + s * 0.72f, ox + s * 0.76f, oy + s * 0.84f, strokePaint)
            }
            "shopping", "clothes" -> {
                // Shopping bag
                canvas.drawRoundRect(
                    RectF(ox + s * 0.20f, oy + s * 0.34f, ox + s * 0.80f, oy + s * 0.84f),
                    s * 0.10f, s * 0.10f, strokePaint
                )
                canvas.drawArc(
                    RectF(ox + s * 0.34f, oy + s * 0.14f, ox + s * 0.66f, oy + s * 0.48f),
                    180f, 180f, false, strokePaint
                )
            }
            "home", "electric" -> {
                // House roof + body
                val roof = Path().apply {
                    moveTo(ox + s * 0.14f, oy + s * 0.48f)
                    lineTo(ox + s * 0.50f, oy + s * 0.16f)
                    lineTo(ox + s * 0.86f, oy + s * 0.48f)
                }
                canvas.drawPath(roof, strokePaint)
                canvas.drawRoundRect(
                    RectF(ox + s * 0.24f, oy + s * 0.46f, ox + s * 0.76f, oy + s * 0.84f),
                    s * 0.06f, s * 0.06f, strokePaint
                )
            }
            "redpacket", "gift_heart" -> {
                // Gift / Red packet box with ribbon
                canvas.drawRoundRect(
                    RectF(ox + s * 0.18f, oy + s * 0.30f, ox + s * 0.82f, oy + s * 0.84f),
                    s * 0.10f, s * 0.10f, strokePaint
                )
                canvas.drawLine(ox + s * 0.50f, oy + s * 0.30f, ox + s * 0.50f, oy + s * 0.84f, strokePaint)
                canvas.drawLine(ox + s * 0.18f, oy + s * 0.50f, ox + s * 0.82f, oy + s * 0.50f, strokePaint)
                canvas.drawCircle(ox + s * 0.40f, oy + s * 0.22f, s * 0.08f, strokePaint)
                canvas.drawCircle(ox + s * 0.60f, oy + s * 0.22f, s * 0.08f, strokePaint)
            }
            "salary", "savings", "money", "bonus", "work" -> {
                // Wallet
                canvas.drawRoundRect(
                    RectF(ox + s * 0.16f, oy + s * 0.24f, ox + s * 0.84f, oy + s * 0.78f),
                    s * 0.12f, s * 0.12f, strokePaint
                )
                canvas.drawRoundRect(
                    RectF(ox + s * 0.58f, oy + s * 0.42f, ox + s * 0.84f, oy + s * 0.60f),
                    s * 0.06f, s * 0.06f, strokePaint
                )
                canvas.drawCircle(ox + s * 0.67f, oy + s * 0.51f, s * 0.04f, fillPaint)
            }
            "invest" -> {
                // Upward trend line
                val trend = Path().apply {
                    moveTo(ox + s * 0.16f, oy + s * 0.72f)
                    lineTo(ox + s * 0.40f, oy + s * 0.48f)
                    lineTo(ox + s * 0.58f, oy + s * 0.60f)
                    lineTo(ox + s * 0.84f, oy + s * 0.26f)
                }
                canvas.drawPath(trend, strokePaint)
                canvas.drawLine(ox + s * 0.68f, oy + s * 0.26f, ox + s * 0.84f, oy + s * 0.26f, strokePaint)
                canvas.drawLine(ox + s * 0.84f, oy + s * 0.26f, ox + s * 0.84f, oy + s * 0.42f, strokePaint)
            }
            "medical" -> {
                // Medical cross
                canvas.drawRoundRect(
                    RectF(ox + s * 0.18f, oy + s * 0.18f, ox + s * 0.82f, oy + s * 0.82f),
                    s * 0.14f, s * 0.14f, strokePaint
                )
                canvas.drawLine(ox + s * 0.50f, oy + s * 0.32f, ox + s * 0.50f, oy + s * 0.68f, strokePaint)
                canvas.drawLine(ox + s * 0.32f, oy + s * 0.50f, ox + s * 0.68f, oy + s * 0.50f, strokePaint)
            }
            "entertainment", "movie", "music", "fitness" -> {
                // Play / media circle
                canvas.drawCircle(ox + s * 0.50f, oy + s * 0.50f, s * 0.34f, strokePaint)
                val tri = Path().apply {
                    moveTo(ox + s * 0.42f, oy + s * 0.36f)
                    lineTo(ox + s * 0.66f, oy + s * 0.50f)
                    lineTo(ox + s * 0.42f, oy + s * 0.64f)
                    close()
                }
                canvas.drawPath(tri, fillPaint)
            }
            "study" -> {
                // Open book
                canvas.drawRoundRect(
                    RectF(ox + s * 0.18f, oy + s * 0.22f, ox + s * 0.82f, oy + s * 0.78f),
                    s * 0.08f, s * 0.08f, strokePaint
                )
                canvas.drawLine(ox + s * 0.50f, oy + s * 0.22f, ox + s * 0.50f, oy + s * 0.78f, strokePaint)
            }
            else -> {
                // Receipt / tag icon
                canvas.drawRoundRect(
                    RectF(ox + s * 0.22f, oy + s * 0.16f, ox + s * 0.78f, oy + s * 0.84f),
                    s * 0.10f, s * 0.10f, strokePaint
                )
                canvas.drawLine(ox + s * 0.34f, oy + s * 0.38f, ox + s * 0.66f, oy + s * 0.38f, strokePaint)
                canvas.drawLine(ox + s * 0.34f, oy + s * 0.54f, ox + s * 0.58f, oy + s * 0.54f, strokePaint)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
        fillPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
