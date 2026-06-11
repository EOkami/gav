// Vue transparente superposée au flux vidéo ; dessine les boîtes englobantes des détections.
package com.example.simpleyolo.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.example.simpleyolo.detector.Detection

class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val boxPaint = Paint().apply {
        color       = Color.RED
        style       = Paint.Style.STROKE
        strokeWidth = 5f
        isAntiAlias = true
    }

    private val labelBackgroundPaint = Paint().apply {
        color = Color.RED
        alpha = 210
    }

    private val labelTextPaint = Paint().apply {
        color       = Color.WHITE
        textSize    = 40f
        isAntiAlias = true
    }

    private val debugTextPaint = Paint().apply {
        color       = Color.YELLOW
        textSize    = 36f
        isAntiAlias = true
        setShadowLayer(4f, 0f, 2f, Color.BLACK)
    }

    private var currentFrame = RenderFrame(emptyList(), 1, 1, "Démarrage...")

    // Facteurs d'échelle de l'espace image vers l'espace écran, recalculés à chaque redessin.
    private var scaleX = 1f
    private var scaleY = 1f

    /** Doit être appelé depuis le thread UI (via runOnUiThread). */
    fun update(frame: RenderFrame) {
        currentFrame = frame
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val debugLine = "détections=${currentFrame.detections.size} | ${currentFrame.debugText}"
        canvas.drawText(debugLine, 16f, 56f, debugTextPaint)

        scaleX = width.toFloat()  / currentFrame.imageWidth
        scaleY = height.toFloat() / currentFrame.imageHeight

        for (detection in currentFrame.detections) {
            drawDetectionBox(canvas, detection)
        }
    }

    private fun drawDetectionBox(canvas: Canvas, detection: Detection) {
        val scaledRect = RectF(
            detection.rect.left   * scaleX,
            detection.rect.top    * scaleY,
            detection.rect.right  * scaleX,
            detection.rect.bottom * scaleY
        )
        canvas.drawRect(scaledRect, boxPaint)
        drawDetectionLabel(canvas, detection, scaledRect)
    }

    private fun drawDetectionLabel(canvas: Canvas, detection: Detection, box: RectF) {
        val text  = "${detection.label}  ${(detection.confidence * 100).toInt()}%"
        val textW = labelTextPaint.measureText(text)
        val textH = labelTextPaint.textSize

        val bgRect = RectF(box.left, box.top - textH - 4f, box.left + textW + 14f, box.top)
        canvas.drawRect(bgRect, labelBackgroundPaint)
        canvas.drawText(text, box.left + 7f, box.top - 5f, labelTextPaint)
    }
}
