package tr.jarvis.audio

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Short generated cues so the user always knows where the conversation is:
 *  [listen]  rising two-tone: "I'm listening, talk now" (after the wake word / tap)
 *  [yourTurn] soft single tick: "I finished, you can answer without the wake word"
 *  [end]     falling two-tone: "conversation over, say Hey Jarvis next time"
 *  [error]   low buzz: offline / failed
 */
object Earcons {
    private const val RATE = 22050

    private val listenPcm = chord(listOf(660.0 to 0.07, 990.0 to 0.11), 0.55)
    private val yourTurnPcm = chord(listOf(880.0 to 0.05), 0.25)
    private val endPcm = chord(listOf(880.0 to 0.08, 560.0 to 0.13), 0.45)
    private val errorPcm = chord(listOf(220.0 to 0.12, 220.0 to 0.12), 0.5)

    fun listen() = play(listenPcm)
    fun yourTurn() = play(yourTurnPcm)
    fun end() = play(endPcm)
    fun error() = play(errorPcm)

    private fun play(pcm: ShortArray) {
        Thread {
            @Suppress("DEPRECATION")
            val t = AudioTrack(AudioManager.STREAM_MUSIC, RATE, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT, pcm.size * 2, AudioTrack.MODE_STATIC)
            t.write(pcm, 0, pcm.size)
            t.play()
            Thread.sleep(pcm.size * 1000L / RATE + 80)
            t.release()
        }.start()
    }

    /** Sequential notes (frequency, seconds) with short fades, at [gain]. */
    private fun chord(notes: List<Pair<Double, Double>>, gain: Double): ShortArray {
        val out = ArrayList<Short>()
        for ((f, sec) in notes) {
            val n = (RATE * sec).toInt(); val fade = RATE / 150
            for (i in 0 until n) {
                val env = min(1.0, min(i, n - 1 - i).toDouble() / fade)
                out.add((sin(2 * PI * f * i / RATE) * gain * env * Short.MAX_VALUE).toInt().toShort())
            }
        }
        return out.toShortArray()
    }
}
