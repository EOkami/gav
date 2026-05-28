package com.example.simpleyolo

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageProxy
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.simpleyolo.camera.CameraHelper
import com.example.simpleyolo.detector.YoloDetector
import com.example.simpleyolo.ui.OverlayView

/**
 * Point d'entrée de l'app.
 * Responsabilités :
 *   1. Demander la permission caméra
 *   2. Démarrer [CameraHelper]
 *   3. Pour chaque frame : rotation → détection → affichage
 */
class MainActivity : AppCompatActivity() {

    private lateinit var detector    : YoloDetector
    private lateinit var cameraHelper: CameraHelper
    private lateinit var overlayView : OverlayView

    // Launcher pour demander la permission caméra (API moderne, remplace onRequestPermissionsResult)
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else toast("Permission caméra refusée")
    }

    // -------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        overlayView  = findViewById(R.id.overlayView)
        detector     = YoloDetector(this)
        cameraHelper = CameraHelper(
            context        = this,
            lifecycleOwner = this,
            previewView    = findViewById(R.id.previewView)
        )

        applyWindowInsets()
        requestCameraPermission()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraHelper.shutdown()
    }

    // -------------------------------------------------------------------------

    private fun requestCameraPermission() {
        val hasPerm = ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED

        if (hasPerm) startCamera()
        else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    @ExperimentalGetImage
    @OptIn(ExperimentalGetImage::class)
    private fun startCamera() {
        cameraHelper.start(::onFrame)
    }

    // Appelé sur le thread d'analyse de CameraHelper (pas le thread UI)
    @ExperimentalGetImage
    private fun onFrame(image: ImageProxy) {
        val bitmap     = rotateBitmap(image.toBitmap(), image.imageInfo.rotationDegrees)
        val detections = detector.detect(bitmap)

        // Mise à jour de la vue uniquement depuis le thread UI
        runOnUiThread { overlayView.update(detections, bitmap.width, bitmap.height, detector.debugSummary()) }

        // OBLIGATOIRE : libère la frame pour que CameraX puisse en livrer une autre
        image.close()
    }

    /**
     * Fait pivoter un Bitmap du nombre de degrés indiqué.
     * Nécessaire car le capteur caméra capture toujours en mode paysage,
     * même si l'appareil est tenu en portrait.
     */
    private fun rotateBitmap(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
