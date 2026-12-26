package info.schnecki.cloudcap

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class LiveRecorder(
    private val api: SessionApi,
    private val chunkSeconds: Int,
    private val listener: (State) -> Unit,
) {
    enum class Phase { IDLE, STARTING, RECORDING, STOPPING, ERROR }

    data class State(
        val phase: Phase,
        val sessionId: String?,
        val playableSessionId: String?,
        val ackedChunks: Int,
        val ackedBytes: Long,
        val detail: String,
    )

    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayBlockingQueue<ByteArray>(16)
    private val phase = AtomicReference(Phase.IDLE)

    @Volatile private var stopRequested = false
    @Volatile private var captureFinished = false
    @Volatile private var sessionId: String? = null
    @Volatile private var playableSessionId: String? = null
    @Volatile private var ackedChunks = 0
    @Volatile private var ackedBytes = 0L

    private var capture: PcmCapture? = null
    private var worker: Thread? = null

    fun start() {
        val existing = worker
        if (existing != null && existing.isAlive) return
        stopRequested = false
        captureFinished = false
        ackedChunks = 0
        ackedBytes = 0L
        queue.clear()
        phase.set(Phase.STARTING)
        publish("Verbinde…")
        worker = Thread({
            runSession()
        }, "cloudcap-session").also { it.start() }
    }

    fun stop() {
        val now = phase.get()
        if (now != Phase.STARTING && now != Phase.RECORDING) return
        stopRequested = true
        phase.set(Phase.STOPPING)
        capture?.requestStop()
        publish("Stoppe…")
    }

    private fun runSession() {
        var slow = false
        var micError: String? = null
        try {
            val id = api.start()
            sessionId = id
            val pcm = PcmCapture(
                chunkSeconds = chunkSeconds,
                onChunk = { bytes ->
                    val accepted = queue.offer(bytes, 2, TimeUnit.SECONDS)
                    if (!accepted) slow = true
                    accepted
                },
                onError = { error ->
                    micError = error.message ?: "Mikrofonfehler"
                    stopRequested = true
                },
                onStopped = { captureFinished = true },
            )
            capture = pcm
            pcm.start()
            if (stopRequested) pcm.requestStop()
            if (phase.get() == Phase.STARTING) {
                phase.set(Phase.RECORDING)
                publish("Aufnahme läuft")
            }
            var index = 0
            while (true) {
                val item = queue.poll(250, TimeUnit.MILLISECONDS)
                if (item != null) {
                    ackedBytes = api.chunk(id, index, item)
                    index += 1
                    ackedChunks = index
                    playableSessionId = id
                    val label = if (phase.get() == Phase.STOPPING) "Stoppe…" else "Aufnahme läuft"
                    publish(label)
                } else if (captureFinished && queue.isEmpty()) {
                    break
                }
            }
            val finished = api.finish(id)
            ackedBytes = finished.bytes
            phase.set(Phase.IDLE)
            val note = when {
                slow -> "Upload zu langsam. Gesicherter Teil liegt auf dem Server."
                micError != null -> "Mikrofon unterbrochen. Gesicherter Teil liegt auf dem Server."
                else -> "Fertig. Datei liegt auf dem Server."
            }
            publish(note)
        } catch (e: Exception) {
            capture?.requestStop()
            phase.set(Phase.ERROR)
            val kept = if (ackedChunks > 0) {
                "Bereits gesicherte Chunks liegen auf dem Server. "
            } else {
                ""
            }
            publish(kept + (e.message ?: "Fehler"))
        } finally {
            capture?.requestStop()
        }
    }

    private fun publish(detail: String) {
        val state = State(
            phase = phase.get(),
            sessionId = sessionId,
            playableSessionId = playableSessionId,
            ackedChunks = ackedChunks,
            ackedBytes = ackedBytes,
            detail = detail,
        )
        handler.post { listener(state) }
    }
}
