package tr.jarvis.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import tr.jarvis.AppState
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The animated orb. Colour and motion follow [AppState.mode]:
 *  idle = slow dim breathing, listening = cyan, reacts to the mic, thinking = violet with orbiting arcs,
 *  speaking = bright, pulses with Jarvis's voice, offline = grey.
 * Redraws at ~30 fps to keep the old CPU/GPU cool.
 */
class OrbView(ctx: Context) : View(ctx) {
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val arc = RectF()
    private var level = 0f
    private var colorNow = floatArrayOf(0.25f, 0.82f, 1f)
    private var intensity = 0.3f
    private val start = SystemClock.uptimeMillis()
    // Shaders are built at unit size and placed with a matrix each frame; rebuilt only when the colour changes.
    private var shaderKey = -1
    private var glowShader: RadialGradient? = null
    private var coreShader: RadialGradient? = null
    private val m = android.graphics.Matrix()

    private val frame = object : Runnable {
        override fun run() { invalidate(); postDelayed(this, 33) }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(frame) }
    override fun onDetachedFromWindow() { removeCallbacks(frame); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val mode = AppState.mode
        val offline = !AppState.online && mode == AppState.Mode.IDLE

        val target = when {
            offline -> floatArrayOf(0.45f, 0.48f, 0.52f)
            mode == AppState.Mode.THINKING || mode == AppState.Mode.CONNECTING -> floatArrayOf(0.62f, 0.42f, 1f)
            mode == AppState.Mode.SPEAKING -> floatArrayOf(0.55f, 0.92f, 1f)
            else -> floatArrayOf(0.25f, 0.82f, 1f)
        }
        val targetIntensity = when {
            offline -> 0.15f
            mode == AppState.Mode.IDLE -> 0.35f
            else -> 1f
        }
        for (i in 0..2) colorNow[i] += (target[i] - colorNow[i]) * 0.08f
        intensity += (targetIntensity - intensity) * 0.06f

        val raw = when (mode) {
            AppState.Mode.LISTENING -> AppState.micLevel
            AppState.Mode.SPEAKING -> AppState.outLevel
            else -> 0f
        }
        level = max(raw, level * 0.85f)   // fast attack, slow release

        val cx = width / 2f; val cy = height / 2f
        val base = min(width, height) * 0.2f
        val breathe = when (mode) {
            AppState.Mode.IDLE -> sin(t * 1.3f) * 0.03f
            AppState.Mode.THINKING, AppState.Mode.CONNECTING -> sin(t * 4f) * 0.04f
            else -> sin(t * 2f) * 0.02f
        }
        val r = base * (1f + breathe + level * 0.35f)
        val col = Color.rgb((colorNow[0] * 255).toInt(), (colorNow[1] * 255).toInt(), (colorNow[2] * 255).toInt())

        val key = (Color.red(col) / 8 shl 16) or (Color.green(col) / 8 shl 8) or (Color.blue(col) / 8) or ((intensity * 31).toInt() shl 24)
        if (key != shaderKey) {
            shaderKey = key
            glowShader = RadialGradient(0f, 0f, 1f,
                intArrayOf(withAlpha(col, (110 * intensity).toInt()), withAlpha(col, (35 * intensity).toInt()), Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            coreShader = RadialGradient(0f, 0f, 1f,
                intArrayOf(withAlpha(Color.WHITE, (230 * intensity).toInt()), withAlpha(col, (220 * intensity).toInt()),
                    withAlpha(darker(col), (200 * intensity).toInt())),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        }
        // outer glow
        val gr = r * 2.3f
        m.setScale(gr, gr); m.postTranslate(cx, cy); glowShader!!.setLocalMatrix(m)
        glow.shader = glowShader
        c.drawCircle(cx, cy, gr, glow)

        // core sphere: bright centre (upper left) fading to the edge
        m.setScale(r * 1.25f, r * 1.25f); m.postTranslate(cx - r * 0.25f, cy - r * 0.3f); coreShader!!.setLocalMatrix(m)
        core.shader = coreShader
        c.drawCircle(cx, cy, r, core)

        // thin rings
        ring.strokeWidth = max(2f, r * 0.012f)
        ring.color = withAlpha(col, (90 * intensity).toInt())
        c.drawCircle(cx, cy, r * 1.35f, ring)
        if (mode == AppState.Mode.THINKING || mode == AppState.Mode.CONNECTING) {
            ring.strokeWidth = r * 0.05f
            ring.color = withAlpha(col, 200)
            arc.set(cx - r * 1.35f, cy - r * 1.35f, cx + r * 1.35f, cy + r * 1.35f)
            val a = (t * 200f) % 360f
            c.drawArc(arc, a, 70f, false, ring)
            c.drawArc(arc, a + 180f, 70f, false, ring)
        } else if (mode == AppState.Mode.LISTENING && AppState.listenDeadline > 0) {
            // follow-up window: the ring empties as the time to answer (without the wake word) runs out
            val left = ((AppState.listenDeadline - SystemClock.elapsedRealtime()) / 8000f).coerceIn(0f, 1f)
            ring.strokeWidth = r * 0.06f
            ring.color = withAlpha(col, 220)
            arc.set(cx - r * 1.45f, cy - r * 1.45f, cx + r * 1.45f, cy + r * 1.45f)
            c.drawArc(arc, -90f, 360f * left, false, ring)
            ring.strokeWidth = max(2f, r * 0.012f)
            ring.color = withAlpha(col, (140 * (0.3f + level)).toInt().coerceAtMost(255))
            c.drawCircle(cx, cy, r * (1.65f + 0.1f * sin(t * 3f)), ring)
        } else if (mode == AppState.Mode.LISTENING || mode == AppState.Mode.SPEAKING) {
            ring.color = withAlpha(col, (140 * (0.3f + level)).toInt().coerceAtMost(255))
            c.drawCircle(cx, cy, r * (1.55f + 0.15f * sin(t * 3f * PI.toFloat() / 2)), ring)
        }
    }

    private fun withAlpha(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
    private fun darker(c: Int) = Color.rgb(Color.red(c) / 4, Color.green(c) / 4, Color.blue(c) / 3)
}
