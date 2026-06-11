// Charge le modèle TFLite YOLO et exécute la détection d'objets sur un Bitmap.
package com.example.simpleyolo.detector

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Le tenseur de sortie est soit [1, 4+numClasses, 8400] (standard) soit [1, 8400, 4+numClasses] (transposé).
 * Coordonnées normalisées [0,1] en format xyxy : x1, y1, x2, y2.
 * Les scores sont déjà en sigmoid, dans la plage [0,1].
 * Le layout est auto-détecté au chargement à partir des dimensions du tenseur.
 */
class YoloDetector(context: Context) {

    companion object {
        private const val TAG                = "YoloDetector"
        private const val MODEL_FILE         = "UnionPlus_Yolo26n_float32.tflite"
        private const val INPUT_SIZE         = 640
        private const val CONF_THRESHOLD     = 0.35f
        private const val IOU_THRESHOLD      = 0.45f
        private const val MAX_BOX_AREA_RATIO = 0.60f   // rejette les boîtes couvrant > 60 % de l'image
        private const val LOG_EVERY_N_FRAMES = 60

        // Classe 0 = Drone, classe 1 = Avion — confirmé par logcat sur des photos de drones
        private val CLASS_NAMES = listOf("Drone", "Avion")
    }

    private var interpreter: Interpreter? = null

    // Dimensions du tenseur de sortie — lues une seule fois au chargement
    private var numFeaturesPerAnchor = 0   // = 4 + nombre de classes
    private var numAnchors           = 0   // = 8400 en général
    private var transposed           = false  // true si le modèle sort [1, 8400, 4+numClasses]

    private var frameCount = 0

    init {
        try {
            interpreter = loadInterpreter(context)
            readOutputShape()
        } catch (e: Exception) {
            Log.e(TAG, "Impossible de charger le modèle", e)
        }
    }

    // -------------------------------------------------------------------------
    // API publique
    // -------------------------------------------------------------------------

    fun detect(bitmap: Bitmap): List<Detection> {
        val interp = interpreter ?: return emptyList()
        frameCount++

        val input  = preprocessBitmap(bitmap)
        val output = allocateOutputBuffer(interp)
        interp.run(input, output)

        val detections = postprocess(output[0], bitmap.width, bitmap.height)

        if (frameCount % LOG_EVERY_N_FRAMES == 0) {
            logRawOutput(output[0])
            Log.i(TAG, "Frame $frameCount → ${detections.size} détection(s) après NMS")
        }
        if (detections.isNotEmpty()) {
            Log.i(TAG, "DÉTECTION : ${detections.map { "${it.label} ${(it.confidence*100).toInt()}%" }}")
        }

        return detections
    }

    fun debugSummary(): String = buildString {
        if (interpreter == null) { append("Modèle NON chargé"); return@buildString }
        append("frames=$frameCount | ")
        append(
            if (transposed) "layout=transposé [8400,${numFeaturesPerAnchor}]"
            else            "layout=standard [${numFeaturesPerAnchor},8400]"
        )
    }

    // -------------------------------------------------------------------------
    // Chargement du modèle
    // -------------------------------------------------------------------------

    private fun loadInterpreter(context: Context): Interpreter {
        val fd  = context.assets.openFd(MODEL_FILE)
        val buf = FileInputStream(fd.fileDescriptor).channel.map(
            FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength
        )
        return Interpreter(buf)
    }

    private fun readOutputShape() {
        val interp = interpreter ?: return
        val inputShape  = interp.getInputTensor(0).shape()
        val outputShape = interp.getOutputTensor(0).shape()

        Log.i(TAG, "=== Tenseur ENTRÉE  : ${inputShape.contentToString()} ===")
        Log.i(TAG, "=== Tenseur SORTIE  : ${outputShape.contentToString()} ===")

        val dim1 = outputShape[1]
        val dim2 = outputShape[2]

        // La dimension des ancres est grande (~8400) ; celle des features est petite (4 + numClasses ≤ ~100).
        if (dim1 > dim2) {
            transposed           = true
            numFeaturesPerAnchor = dim2
            numAnchors           = dim1
        } else {
            transposed           = false
            numFeaturesPerAnchor = dim1
            numAnchors           = dim2
        }

        val numClasses = numFeaturesPerAnchor - 4
        Log.i(TAG, "Layout : ${if (transposed) "TRANSPOSÉ" else "STANDARD"} | " +
                   "numClasses=$numClasses | numAnchors=$numAnchors")
        Log.i(TAG, "Classes attendues : $CLASS_NAMES")
    }

    // -------------------------------------------------------------------------
    // Prétraitement
    // -------------------------------------------------------------------------

    /** Redimensionne à 640×640 et remplit un ByteBuffer avec des float32 RGB [0,1]. */
    private fun preprocessBitmap(bitmap: Bitmap): ByteBuffer {
        val scaled = Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
        val buffer = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3 * 4)
        buffer.order(ByteOrder.nativeOrder())

        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)

        for (px in pixels) {
            buffer.putFloat(((px shr 16) and 0xFF) / 255f) // R
            buffer.putFloat(((px shr 8)  and 0xFF) / 255f) // G
            buffer.putFloat(( px         and 0xFF) / 255f) // B
        }
        buffer.rewind()
        return buffer
    }

    // -------------------------------------------------------------------------
    // Tampon de sortie
    // -------------------------------------------------------------------------

    private fun allocateOutputBuffer(interp: Interpreter): Array<Array<FloatArray>> {
        val shape = interp.getOutputTensor(0).shape()
        return Array(shape[0]) { Array(shape[1]) { FloatArray(shape[2]) } }
    }

    // -------------------------------------------------------------------------
    // Post-traitement
    // -------------------------------------------------------------------------

    private fun postprocess(
        raw: Array<FloatArray>,
        imageWidth: Int,
        imageHeight: Int
    ): List<Detection> {
        val numClasses = numFeaturesPerAnchor - 4
        val scaleX     = imageWidth.toFloat()
        val scaleY     = imageHeight.toFloat()

        val candidates = mutableListOf<Detection>()

        for (i in 0 until numAnchors) {
            val x1: Float; val y1: Float; val x2: Float; val y2: Float
            val (score, classIdx) = if (transposed) {
                x1 = raw[i][0]; y1 = raw[i][1]; x2 = raw[i][2]; y2 = raw[i][3]
                bestScoreTransposed(raw, anchorIdx = i, numClasses = numClasses)
            } else {
                x1 = raw[0][i]; y1 = raw[1][i]; x2 = raw[2][i]; y2 = raw[3][i]
                bestScoreStandard(raw, anchorIdx = i, numClasses = numClasses)
            }
            if (score < CONF_THRESHOLD) continue
            if ((x2 - x1) * (y2 - y1) > MAX_BOX_AREA_RATIO) continue

            candidates.add(Detection(
                rect       = RectF(x1 * scaleX, y1 * scaleY, x2 * scaleX, y2 * scaleY),
                label      = CLASS_NAMES.getOrElse(classIdx) { "class$classIdx" },
                confidence = score
            ))
        }

        return applyNms(candidates)
    }

    private fun bestScoreStandard(
        raw: Array<FloatArray>,
        anchorIdx: Int,
        numClasses: Int
    ): Pair<Float, Int> {
        var maxScore = 0f
        var bestIdx  = 0
        for (c in 0 until numClasses) {
            val s = raw[4 + c][anchorIdx]
            if (s > maxScore) { maxScore = s; bestIdx = c }
        }
        return maxScore to bestIdx
    }

    private fun bestScoreTransposed(
        raw: Array<FloatArray>,
        anchorIdx: Int,
        numClasses: Int
    ): Pair<Float, Int> {
        var maxScore = 0f
        var bestIdx  = 0
        for (c in 0 until numClasses) {
            val s = raw[anchorIdx][4 + c]
            if (s > maxScore) { maxScore = s; bestIdx = c }
        }
        return maxScore to bestIdx
    }

    // -------------------------------------------------------------------------
    // NMS (suppression des non-maximums)
    // -------------------------------------------------------------------------

    private fun applyNms(detections: List<Detection>): List<Detection> {
        val sorted = detections.sortedByDescending { it.confidence }.toMutableList()
        val result = mutableListOf<Detection>()
        while (sorted.isNotEmpty()) {
            val best = sorted.removeFirst()
            result.add(best)
            sorted.removeAll { computeIou(best.rect, it.rect) > IOU_THRESHOLD }
        }
        return result
    }

    private fun computeIou(a: RectF, b: RectF): Float {
        val intersectLeft   = maxOf(a.left,   b.left)
        val intersectTop    = maxOf(a.top,    b.top)
        val intersectRight  = minOf(a.right,  b.right)
        val intersectBottom = minOf(a.bottom, b.bottom)
        if (intersectRight <= intersectLeft || intersectBottom <= intersectTop) return 0f
        val intersectArea = (intersectRight - intersectLeft) * (intersectBottom - intersectTop)
        return intersectArea / (a.width() * a.height() + b.width() * b.height() - intersectArea)
    }

    // -------------------------------------------------------------------------
    // Journalisation de debug
    // -------------------------------------------------------------------------

    /**
     * Journalise les valeurs brutes des 3 premières ancres et le score max global.
     * Utile pour vérifier : modèle chargé (valeurs non toutes à 0), échelle des coordonnées, plage des scores pour ajuster le seuil.
     */
    private fun logRawOutput(raw: Array<FloatArray>) {
        var globalMaxScore = 0f
        val numClasses     = numFeaturesPerAnchor - 4

        if (transposed) {
            for (i in 0 until minOf(3, numAnchors)) {
                Log.d(TAG, "  ancre[$i] x1=${raw[i][0]} y1=${raw[i][1]} " +
                           "x2=${raw[i][2]} y2=${raw[i][3]} " +
                           "scores=${(0 until numClasses).map { raw[i][4 + it] }}")
            }
            for (i in 0 until numAnchors)
                for (c in 0 until numClasses)
                    if (raw[i][4 + c] > globalMaxScore) globalMaxScore = raw[i][4 + c]
        } else {
            for (i in 0 until minOf(3, numAnchors)) {
                Log.d(TAG, "  ancre[$i] x1=${raw[0][i]} y1=${raw[1][i]} " +
                           "x2=${raw[2][i]} y2=${raw[3][i]} " +
                           "scores=${(0 until numClasses).map { raw[4 + it][i] }}")
            }
            for (i in 0 until numAnchors)
                for (c in 0 until numClasses)
                    if (raw[4 + c][i] > globalMaxScore) globalMaxScore = raw[4 + c][i]
        }

        Log.i(TAG, "Score MAX global sur $numAnchors ancres = $globalMaxScore  " +
                   "(seuil actuel = $CONF_THRESHOLD)")
    }
}
