package tr.jarvis.alarm

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Generated alarm sound, so it never depends on files or the network.
 * Four short beeps then ~1 s of silence: the gaps let the wake word be heard over the alarm.
 * Volume ramps up over the first ~30 s.
 */
class AlarmSound {
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "jarvis-alarm").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    private fun loop() {
        val rate = 22050
        val beep = tone(rate, 880.0, 0.14)
        val gap = ShortArray((rate * 0.09).toInt())
        val pause = ShortArray((rate * 1.0).toInt())
        @Suppress("DEPRECATION")
        val track = AudioTrack(AudioManager.STREAM_ALARM, rate, AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT, rate, AudioTrack.MODE_STREAM)
        track.play()
        val started = System.currentTimeMillis()
        try {
            while (running) {
                val gain = min(1f, 0.25f + (System.currentTimeMillis() - started) / 30_000f)
                @Suppress("DEPRECATION") track.setStereoVolume(gain, gain)
                repeat(4) {
                    if (!running) return
                    track.write(beep, 0, beep.size); track.write(gap, 0, gap.size)
                }
                if (running) track.write(pause, 0, pause.size)
            }
        } finally {
            track.pause(); track.flush(); track.stop(); track.release()
        }
    }

    private fun tone(rate: Int, freq: Double, seconds: Double): ShortArray {
        val n = (rate * seconds).toInt()
        val fade = rate / 200
        return ShortArray(n) { i ->
            val env = min(1.0, min(i, n - 1 - i).toDouble() / fade)
            (sin(2 * PI * freq * i / rate) * 0.8 * env * Short.MAX_VALUE).toInt().toShort()
        }
    }
}
