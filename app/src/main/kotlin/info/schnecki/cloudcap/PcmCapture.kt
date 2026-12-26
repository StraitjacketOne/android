package info.schnecki.cloudcap

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import java.io.ByteArrayOutputStream

/**
 * Reads mic PCM and hands off fixed-size chunks. Returning false from [onChunk]
 * stops the capture without sending the leftover tail.
 */
class PcmCapture(
    private val chunkSeconds: Int,
    private val onChunk: (ByteArray) -> Boolean,
    private val onError: (Exception) -> Unit,
    private val onStopped: () -> Unit,
) {
    @Volatile
    private var running = false
    private var thread: Thread? = null

    fun start() {
        val min = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (min <= 0) {
            throw IllegalStateException("Mikrofon-Puffer nicht verfügbar ($min)")
        }
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min * 2, SAMPLE_RATE * 2),
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IllegalStateException("Mikrofon nicht verfügbar")
        }
        running = true
        thread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {
            }
            capture(recorder)
        }, "pcm-capture").also { it.start() }
    }

    fun requestStop() {
        running = false
    }

    fun join(timeoutMs: Long) {
        thread?.join(timeoutMs)
    }

    private fun capture(recorder: AudioRecord) {
        val chunkBytes = SAMPLE_RATE * 2 * chunkSeconds
        val readBuf = ByteArray(maxOf(4096, minOf(recorder.bufferSizeInFrames * 2, chunkBytes)))
        val acc = ByteArrayOutputStream(chunkBytes)
        var sendTail = true
        try {
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("Aufnahme startet nicht")
            }
            while (running) {
                val read = recorder.read(readBuf, 0, readBuf.size)
                if (read < 0) throw IllegalStateException("AudioRecord $read")
                if (read == 0) continue
                acc.write(readBuf, 0, read)
                while (acc.size() >= chunkBytes && running) {
                    val all = acc.toByteArray()
                    acc.reset()
                    if (all.size > chunkBytes) {
                        acc.write(all, chunkBytes, all.size - chunkBytes)
                    }
                    if (!onChunk(all.copyOf(chunkBytes))) {
                        sendTail = false
                        running = false
                    }
                }
            }
            if (sendTail) {
                val tail = acc.toByteArray()
                val even = tail.size - (tail.size % 2)
                if (even > 0 && !onChunk(tail.copyOf(even))) {
                    running = false
                }
            }
        } catch (e: Exception) {
            onError(e)
        } finally {
            try {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop()
                }
            } catch (_: Exception) {
            }
            recorder.release()
            onStopped()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
    }
}
