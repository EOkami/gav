package com.example.simpleyolo

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.os.Bundle
import android.view.TextureView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageProxy
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.example.simpleyolo.camera.CameraHelper
import com.example.simpleyolo.camera.RtspPlayerCallbacks
import com.example.simpleyolo.camera.RtspStatus
import com.example.simpleyolo.camera.RtspStreamPlayer
import com.example.simpleyolo.ui.RenderFrame
import com.example.simpleyolo.detector.YoloDetector
import com.example.simpleyolo.ui.OverlayView
import com.google.android.material.button.MaterialButton

class MainActivity : AppCompatActivity() {

    private enum class StreamMode { WIFI, USB, CAMERA }

    private lateinit var detector    : YoloDetector
    private lateinit var cameraHelper: CameraHelper
    private lateinit var rtspPlayer  : RtspStreamPlayer
    private lateinit var overlayView : OverlayView
    private lateinit var previewView : PreviewView
    private lateinit var rtspView    : TextureView
    private lateinit var toggleBtn   : MaterialButton
    private lateinit var reloadBtn   : MaterialButton
    private lateinit var diagBtn     : MaterialButton
    private lateinit var statusText  : TextView
    private lateinit var diagScroll  : ScrollView
    private lateinit var diagText    : TextView

    private var currentMode = StreamMode.WIFI
    private var firstResume = true
    private var diagVisible = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else { toast("Permission caméra refusée — retour WiFi"); switchMode(StreamMode.WIFI) }
    }

    // -------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        overlayView = findViewById(R.id.overlayView)
        previewView = findViewById(R.id.previewView)
        rtspView    = findViewById(R.id.rtspView)
        toggleBtn   = findViewById(R.id.toggleBtn)
        reloadBtn   = findViewById(R.id.reloadBtn)
        diagBtn     = findViewById(R.id.diagBtn)
        statusText  = findViewById(R.id.statusText)
        diagScroll  = findViewById(R.id.diagScroll)
        diagText    = findViewById(R.id.diagText)

        detector     = YoloDetector(this)
        cameraHelper = CameraHelper(context = this, lifecycleOwner = this, previewView = previewView)
        rtspPlayer   = RtspStreamPlayer(
            context     = this,
            textureView = rtspView,
            callbacks   = RtspPlayerCallbacks(
                onFrame  = ::onRtspFrame,
                onStatus = ::onRtspStatus,
                onError  = { msg -> runOnUiThread { toast("RTSP: $msg") } }
            )
        )

        toggleBtn.setOnClickListener { onToggle() }
        reloadBtn.setOnClickListener { reconnect() }
        diagBtn.setOnClickListener   { toggleDiag() }

        DiagLogger.listener = { text ->
            runOnUiThread {
                diagText.text = text
                diagScroll.post { diagScroll.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }

        applyWindowInsets()
    }

    override fun onResume() {
        super.onResume()
        if (firstResume) {
            firstResume = false
            applyMode(currentMode)
        } else if (currentMode != StreamMode.CAMERA) {
            rtspPlayer.start(currentMode.rtspUrl())
        }
    }

    override fun onPause() {
        super.onPause()
        if (currentMode != StreamMode.CAMERA) rtspPlayer.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        DiagLogger.listener = null
        rtspPlayer.release()
        cameraHelper.shutdown()
    }

    // -------------------------------------------------------------------------

    private fun onToggle() {
        switchMode(when (currentMode) {
            StreamMode.WIFI   -> StreamMode.USB
            StreamMode.USB    -> StreamMode.CAMERA
            StreamMode.CAMERA -> StreamMode.WIFI
        })
    }

    private fun reconnect() {
        DiagLogger.clear()
        DiagLogger.log("BTN ", "Reconnexion manuelle")
        if (currentMode == StreamMode.CAMERA) {
            cameraHelper.stop(); requestCameraPermission()
        } else {
            rtspPlayer.start(currentMode.rtspUrl())
        }
        // Affiche automatiquement le diag en cas de reconnexion
        if (!diagVisible) toggleDiag()
    }

    private fun toggleDiag() {
        diagVisible = !diagVisible
        diagScroll.isVisible = diagVisible
        diagBtn.text = if (diagVisible) "Fermer" else "Diag"
        if (diagVisible) {
            diagText.text = DiagLogger.get().ifEmpty { "Appuie sur ↺ pour tester la connexion." }
            diagScroll.post { diagScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun switchMode(newMode: StreamMode) {
        when (currentMode) {
            StreamMode.CAMERA -> cameraHelper.stop()
            else              -> rtspPlayer.stop()
        }
        currentMode = newMode
        applyMode(newMode)
    }

    private fun applyMode(mode: StreamMode) {
        previewView.isVisible = (mode == StreamMode.CAMERA)
        rtspView.isVisible    = (mode != StreamMode.CAMERA)

        toggleBtn.text = when (mode) {
            StreamMode.WIFI   -> "Jumelles WiFi"
            StreamMode.USB    -> "Jumelles USB"
            StreamMode.CAMERA -> "Caméra tablette"
        }

        when (mode) {
            StreamMode.WIFI, StreamMode.USB -> rtspPlayer.start(mode.rtspUrl())
            StreamMode.CAMERA               -> requestCameraPermission()
        }
    }

    private fun StreamMode.rtspUrl() = when (this) {
        StreamMode.WIFI   -> RtspStreamPlayer.URL_WIFI
        StreamMode.USB    -> RtspStreamPlayer.URL_USB
        StreamMode.CAMERA -> error("pas d'URL RTSP pour la caméra")
    }

    // -------------------------------------------------------------------------
    // Statut RTSP
    // -------------------------------------------------------------------------

    private fun onRtspStatus(status: RtspStatus) {
        val (label, color) = when (status) {
            RtspStatus.IDLE       -> "● Inactif"    to Color.GRAY
            RtspStatus.CONNECTING -> "● Connexion…" to Color.YELLOW
            RtspStatus.BUFFERING  -> "● Tampon…"    to Color.parseColor("#FFA500")
            RtspStatus.PLAYING    -> "● Lecture"    to Color.GREEN
            RtspStatus.ERROR      -> "● Erreur"     to Color.RED
        }
        runOnUiThread {
            statusText.text = label
            statusText.setTextColor(color)
            // Ouvre le diag automatiquement en cas d'erreur
            if (status == RtspStatus.ERROR && !diagVisible) toggleDiag()
        }
    }

    // -------------------------------------------------------------------------
    // Frames RTSP (thread de capture)
    // -------------------------------------------------------------------------

    private fun onRtspFrame(bitmap: Bitmap) {
        val detections = detector.detect(bitmap)
        val mode = currentMode
        runOnUiThread {
            overlayView.update(RenderFrame(detections, bitmap.width, bitmap.height,
                "${mode.name} | ${detector.debugSummary()}"))
        }
    }

    // -------------------------------------------------------------------------
    // Caméra tablette
    // -------------------------------------------------------------------------

    private fun requestCameraPermission() {
        val ok = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        if (ok) startCamera() else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    @OptIn(ExperimentalGetImage::class)
    private fun startCamera() {
        statusText.text = "● Caméra"
        statusText.setTextColor(Color.CYAN)
        cameraHelper.start(::onFrame)
    }

    @ExperimentalGetImage
    private fun onFrame(image: ImageProxy) {
        val bitmap     = rotateBitmap(image.toBitmap(), image.imageInfo.rotationDegrees)
        val detections = detector.detect(bitmap)
        runOnUiThread {
            overlayView.update(RenderFrame(detections, bitmap.width, bitmap.height,
                "Caméra | ${detector.debugSummary()}"))
        }
        image.close()
    }

    private fun rotateBitmap(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    // -------------------------------------------------------------------------

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
