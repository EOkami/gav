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

class CameraHelper(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: PreviewView
) {
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null

    // Protège contre une race condition où stop() est appelé avant que le callback async du provider se déclenche.
    @Volatile private var stopRequested = false

    fun start(onFrame: (ImageProxy) -> Unit) {
        stopRequested = false
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopRequested) return@addListener
            val provider = future.get()
            cameraProvider = provider
            bindCamera(provider, onFrame)
        }, ContextCompat.getMainExecutor(context))
    }

    fun stop() {
        stopRequested = true
        cameraProvider?.unbindAll()
        cameraProvider = null
    }

    private fun bindCamera(provider: ProcessCameraProvider, onFrame: (ImageProxy) -> Unit) {
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE

        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }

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
        stop()
        analysisExecutor.shutdown()
    }
}
