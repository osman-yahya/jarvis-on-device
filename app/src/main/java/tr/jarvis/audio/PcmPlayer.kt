package tr.jarvis.audio

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingQueue

/** Streams PCM16 mono audio (24 kHz from Gemini) to the speaker on its own thread. */
class PcmPlayer(private val sampleRate: Int = 24000, private val onLevel: (Float) -> Unit = {}) {
    private val queue = LinkedBlockingQueue<ByteArray>()
    private val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
    @Suppress("DEPRECATION")
    private val track = AudioTrack(
        AudioManager.STREAM_MUSIC, sampleRate, AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, sampleRate / 5 * 2), AudioTrack.MODE_STREAM)
    @Volatile private var running = true
    @Volatile private var writtenFrames = 0L
    @Volatile private var lastWriteAt = 0L
    private val thread = Thread({
        track.play()
        while (running) {
            val chunk = queue.take()
            if (!running) break
            if (chunk.isEmpty()) continue
            onLevel(level(chunk))
            track.write(chunk, 0, chunk.size)
            writtenFrames += chunk.size / 2
            lastWriteAt = SystemClock.elapsedRealtime()
        }
    }, "jarvis-play").apply { start() }

    fun enqueue(pcm: ByteArray) = queue.put(pcm)

    private fun level(b: ByteArray): Float {
        var sq = 0.0
        var i = 0
        while (i + 1 < b.size) { val v = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xff)).toShort().toDouble(); sq += v * v; i += 2 }
        val rms = kotlin.math.sqrt(sq / (b.size / 2).coerceAtLeast(1))
        return (rms / 8000.0).toFloat().coerceIn(0f, 1f)
    }

    /** Drops anything not yet played (used when the model's turn is interrupted). */
    fun flush() {
        queue.clear()
        track.pause(); track.flush(); track.play()
        writtenFrames = track.playbackHeadPosition.toLong().and(0xffffffffL)
    }

    /** True while queued or buffered audio is still coming out of the speaker. */
    val isPlaying: Boolean
        get() {
            if (queue.isNotEmpty()) return true
            val head = track.playbackHeadPosition.toLong() and 0xffffffffL
            return head < writtenFrames && SystemClock.elapsedRealtime() - lastWriteAt < 3000
        }

    fun release() {
        running = false
        queue.put(ByteArray(0))
        thread.join(500)
        track.stop(); track.release()
    }
}
