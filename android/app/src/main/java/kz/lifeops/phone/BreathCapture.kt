package kz.lifeops.phone

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder.AudioSource
import kotlin.concurrent.thread

/**
 * The only place that reads the microphone: from [start] to [stop], while the
 * owner has a set counted or calibrates. Each frame becomes one loudness number
 * and is overwritten by the next; no sound leaves this class, and nothing here
 * writes, sends or logs (docs/SECURITY_PRIVACY.md, "Microphone"; checked by
 * BreathCaptureRuleTest). The caller has the permission already.
 */
class BreathCapture {
    @Volatile private var running = false
    private var worker: Thread? = null

    /** Both callbacks come on the capture's own thread; [onFailed] when the microphone does not answer. */
    fun start(onLevel: (Float) -> Unit, onFailed: () -> Unit) {
        running = true
        worker = thread(name = "breath") {
            val ended = runCatching { listen(onLevel) }.getOrDefault(false)
            if (!ended && running) onFailed()
        }
    }

    /** The microphone is released when this returns, a frame later at most. */
    fun stop() {
        running = false
        worker?.join(STOP_WAIT_MILLIS)
        worker = null
    }

    /** False when the microphone could not be opened or stopped answering. */
    @SuppressLint("MissingPermission")
    private fun listen(onLevel: (Float) -> Unit): Boolean {
        val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (least <= 0) return false
        val frame = ShortArray(RATE * Loudness.FRAME_MILLIS / 1000)
        // VOICE_RECOGNITION: no automatic gain, which would make a quiet room as loud as an exhale.
        val microphone = AudioRecord(
            AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(least, frame.size * 8),
        )
        try {
            if (microphone.state != AudioRecord.STATE_INITIALIZED) return false
            microphone.startRecording()
            while (running) {
                var filled = 0
                while (filled < frame.size) {
                    val got = microphone.read(frame, filled, frame.size - filled)
                    if (got <= 0) return false
                    filled += got
                }
                if (running) onLevel(Loudness.of(frame))
            }
            return true
        } finally {
            runCatching { microphone.stop() }
            microphone.release()
            frame.fill(0)
        }
    }

    private companion object {
        const val RATE = 16_000
        const val STOP_WAIT_MILLIS = 500L
    }
}
