package com.example.screentranslator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.TypedValue
import android.view.View

class TranslationOverlayView(context: Context) : View(context) {

    data class TranslationRenderItem(
        val bounds: Rect,
        val translatedText: String
    )

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 18, 18, 18)
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = spToPx(16f)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    private val items = mutableListOf<TranslationRenderItem>()

    fun setItems(newItems: List<TranslationRenderItem>) {
        items.clear()
        items.addAll(newItems)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        items.forEach { item ->
            val rect = RectF(item.bounds)
            canvas.drawRoundRect(rect, dpToPx(8f), dpToPx(8f), backgroundPaint)

            val text = item.translatedText
            val horizontalPadding = dpToPx(8f)
            val verticalPadding = dpToPx(6f)

            // Scale text to fit tight bounding boxes while preserving readability.
            val availableWidth = (rect.width() - horizontalPadding * 2).coerceAtLeast(dpToPx(24f))
            val targetSize = estimateTextSize(text, availableWidth)
            textPaint.textSize = targetSize

            val baseline = rect.top + verticalPadding - textPaint.ascent()
            canvas.drawText(
                text,
                rect.left + horizontalPadding,
                baseline.coerceAtMost(rect.bottom - verticalPadding),
                textPaint
            )
        }
    }

    private fun estimateTextSize(text: String, availableWidth: Float): Float {
        val minSize = spToPx(10f)
        val maxSize = spToPx(20f)
        var size = maxSize

        while (size > minSize) {
            textPaint.textSize = size
            if (textPaint.measureText(text) <= availableWidth) break
            size -= spToPx(1f)
        }

        return size.coerceAtLeast(minSize)
    }

    private fun dpToPx(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            resources.displayMetrics
        )
    }

    private fun spToPx(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            value,
            resources.displayMetrics
        )
    }
}
