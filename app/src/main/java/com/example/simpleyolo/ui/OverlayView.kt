package com.example.simpleyolo.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.example.simpleyolo.detector.Detection

/**
 * Vue transparente superposée à la caméra.
 * Dessine une boîte rouge + étiquette pour chaque [Detection].
 */
class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    // Paint = configuration du "pinceau" Android (couleur, épaisseur, style…)
    private val boxPaint = Paint().apply {
        color       = Color.RED
        style       = Paint.Style.STROKE  // contour seulement, pas rempli
        strokeWidth = 5f
        isAntiAlias = true
    }

    private val labelBgPaint = Paint().apply {
        color = Color.RED
        alpha = 210            // légèrement transparent
    }

    private val labelTextPaint = Paint().apply {
        color       = Color.WHITE
        textSize    = 40f
        isAntiAlias = true
    }

    private var detections: List<Detection> = emptyList()
    private var imageWidth  = 1
    private var imageHeight = 1
    private var debugText   = "Démarrage..."

    private val debugPaint = Paint().apply {
        color       = Color.YELLOW
        textSize    = 36f
        isAntiAlias = true
        setShadowLayer(4f, 0f, 2f, Color.BLACK) // lisible sur n'importe quel fond
    }

    /**
     * Met à jour les détections et déclenche un redessin.
     * Doit être appelé depuis le thread UI (via runOnUiThread).
     */
    fun update(detections: List<Detection>, imageWidth: Int, imageHeight: Int, debug: String = "") {
        this.detections  = detections
        this.imageWidth  = imageWidth
        this.imageHeight = imageHeight
        this.debugText   = "détections=${detections.size} | $debug"
        invalidate()  // demande à Android d'appeler onDraw() au prochain VSync
    }

    /**
     * Appelé par Android à chaque redessin.
     * [width] et [height] ici = dimensions réelles de la View sur l'écran.
     */
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Bandeau de debug en haut de l'écran (toujours visible)
        canvas.drawText(debugText, 16f, 56f, debugPaint)

        // Les coordonnées des détections sont en pixels IMAGE (ex : 1080×1920).
        // La View occupe tout l'écran (ex : 1080×2340).
        // On calcule un facteur d'échelle pour passer d'un espace à l'autre.
        val scaleX = width.toFloat()  / imageWidth
        val scaleY = height.toFloat() / imageHeight

        for (det in detections) {
            drawBox(canvas, det, scaleX, scaleY)
        }
    }

    private fun drawBox(canvas: Canvas, det: Detection, scaleX: Float, scaleY: Float) {
        val scaled = RectF(
            det.rect.left   * scaleX,
            det.rect.top    * scaleY,
            det.rect.right  * scaleX,
            det.rect.bottom * scaleY
        )

        canvas.drawRect(scaled, boxPaint)
        drawLabel(canvas, det, scaled)
    }

    private fun drawLabel(canvas: Canvas, det: Detection, box: RectF) {
        val text      = "${det.label}  ${(det.confidence * 100).toInt()}%"
        val textW     = labelTextPaint.measureText(text)
        val textH     = labelTextPaint.textSize

        val bgRect = RectF(box.left, box.top - textH - 4f, box.left + textW + 14f, box.top)
        canvas.drawRect(bgRect, labelBgPaint)
        canvas.drawText(text, box.left + 7f, box.top - 5f, labelTextPaint)
    }
}
