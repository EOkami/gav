package com.example.simpleyolo.camera

import android.content.Context
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executors

/**
 * Configure CameraX et démarre la caméra arrière.
 *
 * [onFrame] est appelé pour chaque nouvelle frame sur un thread de fond.
 * Responsabilité de l'appelant : fermer [ImageProxy] après traitement (image.close()).
 */
class CameraHelper(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: PreviewView
) {
    // Thread dédié à l'analyse des frames — séparé du thread UI
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    fun start(onFrame: (ImageProxy) -> Unit) {
        val future = ProcessCameraProvider.getInstance(context)

        // addListener avec getMainExecutor : le callback s'exécute sur le thread UI,
        // ce qui est requis pour bindToLifecycle()
        future.addListener({
            val provider = future.get()
            bindCamera(provider, onFrame)
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bindCamera(provider: ProcessCameraProvider, onFrame: (ImageProxy) -> Unit) {
        // COMPATIBLE = TextureView au lieu de SurfaceView (défaut).
        // SurfaceView échoue silencieusement sur beaucoup d'émulateurs → écran noir.
        // TextureView fonctionne partout, y compris sur les émulateurs sans GPU dédié.
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE

        // Preview = flux vidéo affiché dans PreviewView
        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }

        // ImageAnalysis = flux de frames pour l'inférence IA
        // STRATEGY_KEEP_ONLY_LATEST : si on est en retard, on saute les vieilles frames
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build().also {
                it.setAnalyzer(analysisExecutor, onFrame)
            }

        try {
            provider.unbindAll()
            provider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis
            )
        } catch (e: Exception) {
            Log.e("CameraHelper", "Impossible de démarrer la caméra", e)
        }
    }

    fun shutdown() {
        analysisExecutor.shutdown()
    }
}
