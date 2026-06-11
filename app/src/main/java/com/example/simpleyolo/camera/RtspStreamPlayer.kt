// Lit un flux RTSP via ExoPlayer et extrait des frames à 10 fps pour l'inférence YOLO.
package com.example.simpleyolo.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.TextureView
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.example.simpleyolo.DiagLogger
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

enum class RtspStatus { IDLE, CONNECTING, BUFFERING, PLAYING, ERROR }

@OptIn(UnstableApi::class)
class RtspStreamPlayer(
    private val context: Context,
    private val textureView: TextureView,
    private val callbacks: RtspPlayerCallbacks
) {
    companion object {
        private const val TAG               = "RtspStreamPlayer"
        const val  URL_WIFI                 = "rtsp://192.168.1.1:8554/virtuose"
        const val  URL_USB                  = "rtsp://192.168.1.17:8554/virtuose"
        private const val FRAME_INTERVAL_MS    = 100L
        private const val TCP_PROBE_TIMEOUT    = 3000
    }

    private var player: ExoPlayer? = null
    private var playerListener: Player.Listener? = null
    private val workerThread  = HandlerThread("rtsp-worker").apply { start() }
    private val workerHandler = Handler(workerThread.looper)
    @Volatile private var capturing = false

    @MainThread
    fun start(rtspUrl: String) {
        stop()
        callbacks.onStatus(RtspStatus.CONNECTING)
        DiagLogger.log("RTSP", "--- Tentative : $rtspUrl ---")
        workerHandler.post { runNetworkProbe(rtspUrl) }

        if (textureView.isAvailable) {
            startPlayer(rtspUrl)
        } else {
            DiagLogger.log("VIEW", "Surface pas encore prête, attente...")
            textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) {
                    DiagLogger.log("VIEW", "Surface disponible (${w}x${h})")
                    textureView.surfaceTextureListener = null
                    startPlayer(rtspUrl)
                }
                override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
            }
        }
    }

    @MainThread
    fun stop() {
        stopCapture()
        player?.apply {
            playerListener?.let { removeListener(it) }
            playerListener = null
            clearVideoTextureView(textureView)
            stop()
            release()
        }
        player = null
        callbacks.onStatus(RtspStatus.IDLE)
    }

    fun release() {
        stop()
        workerThread.quitSafely()
    }

    // -------------------------------------------------------------------------
    // Démarrage ExoPlayer
    // -------------------------------------------------------------------------

    private fun startPlayer(rtspUrl: String) {
        DiagLogger.log("EXO ", "Création du player")
        val exo = ExoPlayer.Builder(context).build().also { player = it }

        exo.setVideoTextureView(textureView)
        val source = RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .createMediaSource(MediaItem.fromUri(Uri.parse(rtspUrl)))

        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                val label = when (state) {
                    Player.STATE_IDLE      -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY     -> "READY"
                    Player.STATE_ENDED     -> "ENDED"
                    else                   -> "UNKNOWN($state)"
                }
                DiagLogger.log("EXO ", "State → $label")
                when (state) {
                    Player.STATE_BUFFERING -> callbacks.onStatus(RtspStatus.BUFFERING)
                    Player.STATE_ENDED,
                    Player.STATE_IDLE      -> callbacks.onStatus(RtspStatus.IDLE)
                    else                   -> {}
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                DiagLogger.log("EXO ", "isPlaying → $isPlaying")
                if (isPlaying) {
                    callbacks.onStatus(RtspStatus.PLAYING)
                    startCapture()
                } else {
                    stopCapture()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val cause = error.cause?.javaClass?.simpleName ?: "?"
                val code  = error.errorCode
                val msg   = error.message ?: "inconnue"
                DiagLogger.log("ERR ", "ExoPlayer: [$cause] code=$code $msg")
                Log.e(TAG, "Erreur RTSP", error)
                callbacks.onStatus(RtspStatus.ERROR)
                callbacks.onError(msg)
            }
        }
        playerListener = listener
        exo.addListener(listener)
        exo.setMediaSource(source)
        exo.prepare()
        exo.playWhenReady = true
    }

    // -------------------------------------------------------------------------
    // Diagnostic réseau (s'exécute sur le workerThread)
    // -------------------------------------------------------------------------

    private fun runNetworkProbe(rtspUrl: String) {
        logActiveNetworkInterfaces()
        probeTcpConnection(rtspUrl)
    }

    private fun logActiveNetworkInterfaces() {
        try {
            val activeInterfaces = NetworkInterface.getNetworkInterfaces()?.toList()
                ?.filter { it.isUp && !it.isLoopback }
            if (activeInterfaces.isNullOrEmpty()) {
                DiagLogger.log("NET ", "Aucune interface réseau active !")
                return
            }
            activeInterfaces.forEach { iface ->
                val ipAddresses = iface.inetAddresses.toList()
                    .filterNot { it.isLoopbackAddress }
                    .mapNotNull { it.hostAddress }
                val label = if (ipAddresses.isEmpty()) "(pas d'IP)" else ipAddresses.joinToString()
                DiagLogger.log("NET ", "${iface.name}: $label")
            }
        } catch (e: Exception) {
            DiagLogger.log("NET ", "Lecture interfaces: ${e.message}")
        }
    }

    private fun probeTcpConnection(rtspUrl: String) {
        val uri  = Uri.parse(rtspUrl)
        val host = uri.host ?: run { DiagLogger.log("TCP ", "Host introuvable dans l'URL"); return }
        val port = if (uri.port > 0) uri.port else 554
        DiagLogger.log("TCP ", "Test $host:$port (timeout ${TCP_PROBE_TIMEOUT}ms)...")
        val startTime = System.currentTimeMillis()
        try {
            Socket().use { s -> s.connect(InetSocketAddress(host, port), TCP_PROBE_TIMEOUT) }
            DiagLogger.log("TCP ", "$host:$port → JOIGNABLE (${System.currentTimeMillis() - startTime}ms)")
        } catch (e: Exception) {
            DiagLogger.log("TCP ", "$host:$port → ECHEC: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Capture de frames
    // -------------------------------------------------------------------------

    private fun startCapture() {
        if (capturing) return
        capturing = true
        DiagLogger.log("CAP ", "Capture démarrée")
        scheduleNextCapture()
    }

    private fun stopCapture() {
        if (capturing) DiagLogger.log("CAP ", "Capture arrêtée")
        capturing = false
        workerHandler.removeCallbacksAndMessages(null)
    }

    private fun scheduleNextCapture() {
        workerHandler.postDelayed({
            if (!capturing) return@postDelayed
            try {
                textureView.getBitmap()?.let { callbacks.onFrame(it) }
            } catch (e: Exception) {
                Log.w(TAG, "Erreur capture frame", e)
            }
            if (capturing) scheduleNextCapture()
        }, FRAME_INTERVAL_MS)
    }
}
