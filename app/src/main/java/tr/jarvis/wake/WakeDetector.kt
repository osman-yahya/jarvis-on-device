package tr.jarvis.wake

/** A wake-word detector fed 16 kHz mono PCM16 in [WakeWordEngine.CHUNK]-sample chunks. */
interface WakeDetector : AutoCloseable {
    /** Returns a score in [0,1] (>= 0.5 means "wake"), or -1 while warming up. */
    fun process(pcm: ShortArray): Float
    fun reset()
    /** Per-stage timing of the last call, in ms. */
    val stageMs: DoubleArray
}
