package com.example.simpleyolo.detector

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Charge le modèle TFLite et exécute la détection YOLO sur un Bitmap.
 *
 * Format de sortie YOLOv8 standard : [1, 4+numClasses, 8400]
 *   - lignes 0-3 : cx, cy, w, h (coordonnées dans l'espace 640×640)
 *   - lignes 4+  : score de chaque classe (déjà sigmoid, valeurs [0, 1])
 *
 * ATTENTION : certains exports TFLite sont transposés → [1, 8400, 4+numClasses].
 * Les logs au démarrage indiquent la vraie forme du tenseur de sortie.
 */
class YoloDetector(context: Context) {

    companion object {
        private const val TAG            = "YoloDetector"
        private const val MODEL_FILE     = "UnionPlus_Yolo26n_float32.tflite"
        private const val INPUT_SIZE     = 640
        private const val CONF_THRESHOLD = 0.35f   // seuil relevé pour réduire les faux positifs
        private const val IOU_THRESHOLD  = 0.45f
        private const val MAX_BOX_AREA   = 0.60f   // ignore les boîtes couvrant > 60 % de l'image
        private const val LOG_EVERY_N    = 60      // log détaillé toutes les 60 frames

        // Classe 0 = Drone, classe 1 = Avion
        // (confirmé par logcat : photos de drones → score élevé sur classe 0)
        private val CLASS_NAMES = listOf("Drone", "Avion")
    }

    private var interpreter: Interpreter? = null

    // Forme du tenseur de sortie (lue une fois au chargement)
    private var outRows = 0   // = 4 + numClasses  (si format standard)
    private var outCols = 0   // = 8400            (si format standard)
    private var transposed = false  // true si le modèle sort [1, 8400, 4+numClasses]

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
    // Public API
    // -------------------------------------------------------------------------

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    fun detect(bitmap: Bitmap): List<Detection> {
        val interp = interpreter ?: return emptyList()
        frameCount++

        val input  = preprocess(bitmap)
        val output = allocateOutputBuffer(interp)
        interp.run(input, output)

        val detections = postprocess(output[0], bitmap.width, bitmap.height)

        // Log périodique pour le debug
        if (frameCount % LOG_EVERY_N == 0) {
            logRawOutput(output[0])
            Log.i(TAG, "Frame $frameCount → ${detections.size} détection(s) après NMS")
        }
        if (detections.isNotEmpty()) {
            Log.i(TAG, "DÉTECTION : ${detections.map { "${it.label} ${(it.confidence*100).toInt()}%" }}")
        }

        return detections
    }

    /** Résumé lisible pour l'overlay de debug. */
    fun debugSummary(): String = buildString {
        if (interpreter == null) { append("Modèle NON chargé"); return@buildString }
        append("frames=$frameCount | ")
        append(if (transposed) "layout=transposé [8400,${outRows}]"
               else            "layout=standard [${outRows},8400]")
    }

    // -------------------------------------------------------------------------
    // Chargement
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
        val inShape  = interp.getInputTensor(0).shape()
        val outShape = interp.getOutputTensor(0).shape()

        Log.i(TAG, "=== Tenseur ENTRÉE  : ${inShape.contentToString()} ===")
        Log.i(TAG, "=== Tenseur SORTIE  : ${outShape.contentToString()} ===")

        // outShape = [1, dim1, dim2]
        val dim1 = outShape[1]
        val dim2 = outShape[2]

        // Heuristique : la dimension = 4+classes est petite (≤ ~100),
        //               la dimension = nombre d'ancres est grande (8400 typiquement).
        if (dim1 > dim2) {
            // [1, 8400, 4+classes] → transposé
            transposed = true
            outRows = dim2   // 4+classes
            outCols = dim1   // 8400
        } else {
            // [1, 4+classes, 8400] → standard
            transposed = false
            outRows = dim1
            outCols = dim2
        }

        val numClasses = outRows - 4
        Log.i(TAG, "Layout : ${if (transposed) "TRANSPOSÉ" else "STANDARD"} | " +
                   "numClasses=$numClasses | numAnchors=$outCols")
        Log.i(TAG, "Classes attendues : $CLASS_NAMES")
    }

    // -------------------------------------------------------------------------
    // Preprocessing
    // -------------------------------------------------------------------------

    /**
     * Redimensionne à 640×640 et convertit en ByteBuffer float32 [0, 1].
     * L'ordre des canaux est RGB (comme PyTorch/YOLO, pas BGR comme OpenCV).
     */
    private fun preprocess(bitmap: Bitmap): ByteBuffer {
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
    // Buffer de sortie
    // -------------------------------------------------------------------------

    private fun allocateOutputBuffer(interp: Interpreter): Array<Array<FloatArray>> {
        val shape = interp.getOutputTensor(0).shape() // [1, dim1, dim2]
        return Array(shape[0]) { Array(shape[1]) { FloatArray(shape[2]) } }
    }

    // -------------------------------------------------------------------------
    // Post-processing
    // -------------------------------------------------------------------------

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun postprocess(
        raw: Array<FloatArray>,
        imageWidth: Int,
        imageHeight: Int
    ): List<Detection> {
        val numClasses = outRows - 4
        val numAnchors = outCols
        // Coordonnées normalisées [0,1] → on multiplie par la taille réelle de l'image.
        val scaleX = imageWidth.toFloat()
        val scaleY = imageHeight.toFloat()

        val candidates = mutableListOf<Detection>()

        for (i in 0 until numAnchors) {
            val cx: Float; val cy: Float; val w: Float; val h: Float
            val (score, classIdx) = if (transposed) {
                // raw[anchorIdx][feat]
                cx = raw[i][0]; cy = raw[i][1]; w = raw[i][2]; h = raw[i][3]
                bestScoreTransposed(raw, anchorIdx = i, numClasses = numClasses)
            } else {
                // raw[feat][anchorIdx]
                cx = raw[0][i]; cy = raw[1][i]; w = raw[2][i]; h = raw[3][i]
                bestScoreStandard(raw, anchorIdx = i, numClasses = numClasses)
            }
            if (score < CONF_THRESHOLD) continue
            // Filtre boîtes aberrantes : si w*h > MAX_BOX_AREA de l'image, c'est
            // probablement un faux positif plein-écran dû aux grandes ancres YOLO.
            if (w * h > MAX_BOX_AREA) continue

            val rect = RectF(
                ((cx - w / 2f) * scaleX).coerceAtLeast(0f),
                ((cy - h / 2f) * scaleY).coerceAtLeast(0f),
                ((cx + w / 2f) * scaleX).coerceAtMost(imageWidth.toFloat()),
                ((cy + h / 2f) * scaleY).coerceAtMost(imageHeight.toFloat())
            )
            candidates.add(Detection(
                rect       = rect,
                label      = CLASS_NAMES.getOrElse(classIdx) { "class$classIdx" },
                confidence = score
            ))
        }

        return applyNms(candidates)
    }

    private fun bestScoreStandard(raw: Array<FloatArray>, anchorIdx: Int, numClasses: Int): Pair<Float, Int> {
        var maxScore = 0f; var bestIdx = 0
        for (c in 0 until numClasses) {
            val s = raw[4 + c][anchorIdx]
            if (s > maxScore) { maxScore = s; bestIdx = c }
        }
        return maxScore to bestIdx
    }

    private fun bestScoreTransposed(raw: Array<FloatArray>, anchorIdx: Int, numClasses: Int): Pair<Float, Int> {
        var maxScore = 0f; var bestIdx = 0
        for (c in 0 until numClasses) {
            val s = raw[anchorIdx][4 + c]
            if (s > maxScore) { maxScore = s; bestIdx = c }
        }
        return maxScore to bestIdx
    }

    // -------------------------------------------------------------------------
    // NMS
    // -------------------------------------------------------------------------

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun applyNms(detections: List<Detection>): List<Detection> {
        val sorted = detections.sortedByDescending { it.confidence }.toMutableList()
        val result = mutableListOf<Detection>()
        while (sorted.isNotEmpty()) {
            val best = sorted.removeFirst()
            result.add(best)
            sorted.removeAll { iou(best.rect, it.rect) > IOU_THRESHOLD }
        }
        return result
    }

    private fun iou(a: RectF, b: RectF): Float {
        val iL = maxOf(a.left, b.left);   val iT = maxOf(a.top, b.top)
        val iR = minOf(a.right, b.right); val iB = minOf(a.bottom, b.bottom)
        if (iR <= iL || iB <= iT) return 0f
        val inter = (iR - iL) * (iB - iT)
        return inter / (a.width() * a.height() + b.width() * b.height() - inter)
    }

    // -------------------------------------------------------------------------
    // Debug
    // -------------------------------------------------------------------------

    /**
     * Loggue les valeurs brutes des 3 premières ancres et le score max global.
     * Permet de vérifier :
     *   1. que les valeurs ne sont pas toutes à 0 (modèle chargé correctement)
     *   2. l'ordre de grandeur des coordonnées (pixels 0-640 ou normalisé 0-1)
     *   3. l'ordre de grandeur des scores (pour ajuster CONF_THRESHOLD)
     */
    private fun logRawOutput(raw: Array<FloatArray>) {
        var globalMax = 0f
        val numClasses = outRows - 4

        if (transposed) {
            for (i in 0 until minOf(3, outCols)) {
                Log.d(TAG, "  ancre[$i] cx=${raw[i][0]} cy=${raw[i][1]} " +
                           "w=${raw[i][2]} h=${raw[i][3]} " +
                           "scores=${(0 until numClasses).map { raw[i][4+it] }}")
            }
            for (i in 0 until outCols)
                for (c in 0 until numClasses)
                    if (raw[i][4+c] > globalMax) globalMax = raw[i][4+c]
        } else {
            for (i in 0 until minOf(3, outCols)) {
                Log.d(TAG, "  ancre[$i] cx=${raw[0][i]} cy=${raw[1][i]} " +
                           "w=${raw[2][i]} h=${raw[3][i]} " +
                           "scores=${(0 until numClasses).map { raw[4+it][i] }}")
            }
            for (i in 0 until outCols)
                for (c in 0 until numClasses)
                    if (raw[4+c][i] > globalMax) globalMax = raw[4+c][i]
        }

        Log.i(TAG, "Score MAX global sur ${outCols} ancres = $globalMax  " +
                   "(seuil actuel = $CONF_THRESHOLD)")
    }
}
