package info.schnecki.cloudcap

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import java.io.File
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var statusText: TextView
    private lateinit var recordButton: Button
    private lateinit var stopButton: Button
    private lateinit var playButton: Button
    private var api: SessionApi? = null
    private var recorder: LiveRecorder? = null
    private var player: MediaPlayer? = null
    private var lastState: LiveRecorder.State? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        statusText = findViewById(R.id.statusText)
        recordButton = findViewById(R.id.recordButton)
        stopButton = findViewById(R.id.stopButton)
        playButton = findViewById(R.id.playButton)

        val token = BuildConfig.AUTH_TOKEN
        if (token.isBlank()) {
            showFatal("Token fehlt. cloudcap.properties anlegen und die App neu bauen.")
            return
        }
        val sessionApi = try {
            SessionApi(BuildConfig.SERVER_URL, token)
        } catch (e: Exception) {
            showFatal(e.message ?: "Server-URL ungültig")
            return
        }
        api = sessionApi
        val live = LiveRecorder(sessionApi, BuildConfig.CHUNK_SECONDS) { state ->
            lastState = state
            render(state)
        }
        recorder = live

        recordButton.setOnClickListener {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
                return@setOnClickListener
            }
            stopPlayback()
            live.start()
        }
        stopButton.setOnClickListener { live.stop() }
        playButton.setOnClickListener { play(sessionApi) }
        setEnabled(stopButton, false)
        setEnabled(playButton, false)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_AUDIO) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            recordButton.performClick()
        } else {
            statusText.text = "Mikrofon-Freigabe fehlt"
        }
    }

    override fun onDestroy() {
        recorder?.stop()
        stopPlayback()
        super.onDestroy()
    }

    private fun render(state: LiveRecorder.State) {
        val lines = mutableListOf(state.detail)
        if (state.ackedChunks > 0) {
            lines += "${state.ackedChunks} Chunks · ${formatBytes(state.ackedBytes)} auf dem Server"
        }
        state.sessionId?.let { lines += it }
        statusText.text = lines.joinToString("\n")

        val active = state.phase == LiveRecorder.Phase.STARTING ||
            state.phase == LiveRecorder.Phase.RECORDING ||
            state.phase == LiveRecorder.Phase.STOPPING
        setEnabled(recordButton, !active)
        setEnabled(stopButton, state.phase == LiveRecorder.Phase.STARTING || state.phase == LiveRecorder.Phase.RECORDING)
        setEnabled(
            playButton,
            state.playableSessionId != null && state.phase != LiveRecorder.Phase.STOPPING,
        )
        if (active) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun play(sessionApi: SessionApi) {
        val id = lastState?.playableSessionId ?: return
        stopPlayback()
        setEnabled(playButton, false)
        statusText.text = "Lade Aufnahme…"
        Thread {
            val file = File(cacheDir, "play.wav")
            try {
                sessionApi.download(id, file)
                runOnUiThread { startPlayer(file) }
            } catch (e: Exception) {
                file.delete()
                runOnUiThread {
                    statusText.text = e.message ?: "Wiedergabe fehlgeschlagen"
                    lastState?.let { render(it) }
                }
            }
        }.start()
    }

    private fun startPlayer(file: File) {
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener {
                file.delete()
                it.release()
                if (player === it) player = null
                lastState?.let { state -> render(state) } ?: run {
                    statusText.text = "Wiedergabe beendet"
                }
            }
            mp.setOnErrorListener { m, _, _ ->
                file.delete()
                m.release()
                if (player === m) player = null
                statusText.text = "Datei ist nicht abspielbar"
                true
            }
            mp.prepare()
            mp.start()
            statusText.text = "Wiedergabe"
        } catch (e: Exception) {
            file.delete()
            mp.release()
            if (player === mp) player = null
            statusText.text = e.message ?: "Wiedergabe fehlgeschlagen"
            lastState?.let { render(it) }
        }
    }

    private fun stopPlayback() {
        player?.run {
            try {
                stop()
            } catch (_: Exception) {
            }
            release()
        }
        player = null
        File(cacheDir, "play.wav").delete()
    }

    private fun showFatal(message: String) {
        statusText.text = message
        setEnabled(recordButton, false)
        setEnabled(stopButton, false)
        setEnabled(playButton, false)
    }

    private fun setEnabled(button: Button, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.35f
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.GERMAN, "%.0f KB", kb)
        return String.format(Locale.GERMAN, "%.1f MB", kb / 1024.0)
    }

    companion object {
        private const val REQUEST_AUDIO = 1
    }
}
