package tr.jarvis.wake

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.nio.FloatBuffer
import kotlin.math.sqrt

/**
 * openWakeWord pipeline on ONNX Runtime:
 *  16 kHz PCM16 in 1280-sample (80 ms) chunks → melspectrogram (x/10+2) → speech embedding over the last 76 mel frames
 *  → wake-word classifier over the last 16 embeddings → score in [0,1].
 *
 * Energy gate: the mel spectrogram (cheap) always runs, so mel history stays continuous. The embedding model
 * (~80 % of the cost) only runs while there is sound. When sound starts, embeddings for the previous
 * [BACKFILL] chunks are computed from the mel history so the classifier still sees the whole phrase.
 */
class WakeWordEngine(
    ctx: Context,
    modelAsset: String = "oww/hey_jarvis_v0.1.onnx",
    threads: Int = 1,
    xnnpack: Boolean = true,
    private val gate: Boolean = true,
) : WakeDetector {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(if (xnnpack) 1 else threads)
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        if (xnnpack) addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
    }
    /** Per-stage timing of the last call, in ms: mel, embedding, classifier. */
    override val stageMs = DoubleArray(3)
    private val mel = env.createSession(ctx.assets.open("oww/melspectrogram.onnx").use { it.readBytes() }, opts)
    private val emb = env.createSession(ctx.assets.open("oww/embedding_model.onnx").use { it.readBytes() }, opts)
    private val kw = env.createSession(ctx.assets.open(modelAsset).use { it.readBytes() }, opts)
    private val melIn = mel.inputNames.first()
    private val embIn = emb.inputNames.first()
    private val kwIn = kw.inputNames.first()

    private val tail = FloatArray(TAIL)          // previous 480 samples, so mel frames line up across chunks
    private val melFrames = ArrayDeque<FloatArray>()
    private var melBase = 0L                     // absolute index of melFrames[0]
    private val chunkEnds = ArrayDeque<Long>()   // absolute mel index (exclusive) at the end of each recent chunk
    private val features = ArrayDeque<FloatArray>()
    private var chunks = 0

    // gate state
    private var noiseFloor = 150.0
    private var quietChunks = Int.MAX_VALUE / 2
    /** True while the embedding model is running (sound present recently). */
    var active = !gate
        private set

    init {
        repeat(MEL_WINDOW) { melFrames.addLast(FloatArray(MEL_BINS) { 1f }) }
        Log.i(TAG, "models: mel=${mel.inputInfo} emb=${emb.inputInfo} kw=${kw.inputInfo}")
    }

    /** Feeds exactly [CHUNK] samples; returns the wake score, or -1 while warming up or idle. */
    override fun process(pcm: ShortArray): Float {
        require(pcm.size == CHUNK)
        stageMs.fill(0.0)
        val x = FloatArray(TAIL + CHUNK)
        System.arraycopy(tail, 0, x, 0, TAIL)
        var sq = 0.0
        for (i in 0 until CHUNK) { val v = pcm[i].toFloat(); x[TAIL + i] = v; sq += v * v }
        System.arraycopy(x, CHUNK, tail, 0, TAIL)
        val rms = sqrt(sq / CHUNK)

        var t = System.nanoTime()
        runMel(x)
        chunkEnds.addLast(melBase + melFrames.size)
        while (chunkEnds.size > BACKFILL + 1) chunkEnds.removeFirst()
        stageMs[0] = (System.nanoTime() - t) / 1e6

        if (gate) {
            val loud = rms > maxOf(MIN_RMS, noiseFloor * 3)
            if (loud) quietChunks = 0 else {
                quietChunks++
                noiseFloor += (rms - noiseFloor) * 0.02   // learn the room's background level while quiet
            }
            val shouldBeActive = quietChunks < HOLD
            if (shouldBeActive && !active) {
                active = true
                features.clear(); chunks = 0
                t = System.nanoTime()
                for (end in chunkEnds.toList().dropLast(1)) embedAt(end)   // backfill the lead-in
                stageMs[1] += (System.nanoTime() - t) / 1e6
            } else if (!shouldBeActive && active) {
                active = false
                features.clear(); chunks = 0
            }
            if (!active) return -1f
        }

        t = System.nanoTime()
        embedAt(melBase + melFrames.size)
        stageMs[1] += (System.nanoTime() - t) / 1e6

        chunks++
        if (features.size < FEAT_WINDOW || chunks < WARMUP) return -1f

        // classifier over the last 16 embeddings
        t = System.nanoTime()
        val fw = FloatArray(FEAT_WINDOW * EMB_DIM)
        var o = 0
        for (i in features.size - FEAT_WINDOW until features.size) {
            System.arraycopy(features[i], 0, fw, o, EMB_DIM); o += EMB_DIM
        }
        val score = OnnxTensor.createTensor(env, FloatBuffer.wrap(fw), longArrayOf(1, FEAT_WINDOW.toLong(), EMB_DIM.toLong())).use { tt ->
            kw.run(mapOf(kwIn to tt)).use { r -> (r[0].value as Array<FloatArray>)[0][0] }
        }
        stageMs[2] = (System.nanoTime() - t) / 1e6
        return score
    }

    private fun runMel(x: FloatArray) {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, x.size.toLong())).use { tt ->
            mel.run(mapOf(melIn to tt)).use { r ->
                val out = (r[0].value as Array<Array<Array<FloatArray>>>)[0][0]
                for (f in out) {
                    for (k in f.indices) f[k] = f[k] / 10f + 2f
                    melFrames.addLast(f)
                }
            }
        }
        while (melFrames.size > MEL_MAX) { melFrames.removeFirst(); melBase++ }
    }

    /** Computes one embedding from the 76 mel frames ending at absolute index [end]. */
    private fun embedAt(end: Long) {
        val endRel = (end - melBase).toInt()
        if (endRel < MEL_WINDOW || endRel > melFrames.size) return
        val win = FloatArray(MEL_WINDOW * MEL_BINS)
        var o = 0
        for (i in endRel - MEL_WINDOW until endRel) {
            System.arraycopy(melFrames[i], 0, win, o, MEL_BINS); o += MEL_BINS
        }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(win), longArrayOf(1, MEL_WINDOW.toLong(), MEL_BINS.toLong(), 1)).use { tt ->
            emb.run(mapOf(embIn to tt)).use { r ->
                features.addLast((r[0].value as Array<Array<Array<FloatArray>>>)[0][0][0])
            }
        }
        while (features.size > FEAT_MAX) features.removeFirst()
    }

    /** Clears history after a detection so the same utterance does not fire twice. */
    override fun reset() {
        features.clear()
        chunks = 0
    }

    override fun close() {
        kw.close(); emb.close(); mel.close(); opts.close()
    }

    companion object {
        const val TAG = "JarvisWake"
        const val SAMPLE_RATE = 16000
        const val CHUNK = 1280
        private const val TAIL = 480
        private const val MEL_BINS = 32
        private const val MEL_WINDOW = 76
        private const val MEL_MAX = 970
        private const val EMB_DIM = 96
        private const val FEAT_WINDOW = 16
        private const val FEAT_MAX = 120
        private const val WARMUP = 5
        private const val BACKFILL = 20        // chunks (1.6 s) re-embedded when sound starts
        private const val HOLD = 38            // chunks (~3 s) to stay active after the last loud chunk
        private const val MIN_RMS = 250.0
    }
}
