package tr.jarvis.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import tr.jarvis.AppState
import java.util.Calendar
import kotlin.math.sin
import kotlin.random.Random

/**
 * Dim background sky that follows the time of day: starry night, violet-orange dawn,
 * deep teal day, warm dusk. Kept dark so the orb stays the focus.
 * The gradient is rendered into a bitmap once a minute; only the stars twinkle (~7 fps).
 */
class SkyView(ctx: Context) : View(ctx) {
    /** hour, top colour, bottom colour, horizon glow (with alpha), star visibility 0..1 */
    private data class Key(val h: Float, val top: Int, val bottom: Int, val glow: Int, val stars: Float)

    private val keys = listOf(
        Key(0f, c("#02030A"), c("#080D1E"), c("#00000000"), 1f),
        Key(5f, c("#03040E"), c("#0B1124"), c("#00000000"), 0.9f),
        Key(6.5f, c("#0A0E2A"), c("#2A1736"), c("#557A3B2E"), 0.3f),
        Key(8f, c("#06101F"), c("#0D2433"), c("#22405060"), 0f),
        Key(13f, c("#06131F"), c("#0F2B3B"), c("#22507080"), 0f),
        Key(17.5f, c("#081022"), c("#1A1C33"), c("#33604040"), 0f),
        Key(19f, c("#0A0C24"), c("#33182E"), c("#556B2E1F"), 0.2f),
        Key(21f, c("#040510"), c("#0A0D20"), c("#00000000"), 0.8f),
        Key(24f, c("#02030A"), c("#080D1E"), c("#00000000"), 1f),
    )
    private val bg = Paint()
    private val glowP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val rnd = Random(7)
    private val stars = List(90) { floatArrayOf(rnd.nextFloat(), rnd.nextFloat() * 0.75f, 0.6f + rnd.nextFloat() * 1.6f, rnd.nextFloat() * 6.28f) }
    private val start = SystemClock.uptimeMillis()
    private var cache: Bitmap? = null
    private var cacheMinute = -1
    private var starVis = 0f

    private val frame = object : Runnable {
        override fun run() { if (AppState.screenWanted && starVis > 0.02f) invalidate(); postDelayed(this, 150) }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(frame) }
    override fun onDetachedFromWindow() { removeCallbacks(frame); cache?.recycle(); cache = null; super.onDetachedFromWindow() }

    override fun onDraw(cv: Canvas) {
        if (width == 0 || height == 0) return
        val cal = Calendar.getInstance()
        val minute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        var bmp = cache
        if (bmp == null || bmp.width != width || bmp.height != height || minute != cacheMinute) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            renderBackground(Canvas(bmp), cal)
            cache = bmp; cacheMinute = minute
        }
        cv.drawBitmap(bmp, 0f, 0f, null)
        if (starVis > 0.02f) {
            val now = (SystemClock.uptimeMillis() - start) / 1000f
            val w = width.toFloat(); val ht = height.toFloat()
            for (s in stars) {
                val tw = 0.55f + 0.45f * sin(now * (0.6f + s[2] * 0.3f) + s[3])
                starP.alpha = (255 * starVis * tw * 0.7f).toInt().coerceIn(0, 255)
                cv.drawCircle(s[0] * w, s[1] * ht, s[2], starP)
            }
        }
    }

    private fun renderBackground(cv: Canvas, cal: Calendar) {
        val h = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f
        val i = keys.indexOfLast { it.h <= h }.coerceIn(0, keys.size - 2)
        val a = keys[i]; val b = keys[i + 1]
        val t = ((h - a.h) / (b.h - a.h)).coerceIn(0f, 1f)
        val top = mix(a.top, b.top, t); val bottom = mix(a.bottom, b.bottom, t); val glow = mix(a.glow, b.glow, t)
        starVis = a.stars + (b.stars - a.stars) * t
        val w = width.toFloat(); val ht = height.toFloat()
        bg.shader = LinearGradient(0f, 0f, 0f, ht, top, bottom, Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w, ht, bg)
        if (Color.alpha(glow) > 0) {
            // light near the horizon, drifting slowly through the day
            val gx = w * (0.5f + 0.25f * sin(h * 0.8f))
            glowP.shader = RadialGradient(gx, ht * 1.05f, ht * 0.75f, glow, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w, ht, glowP)
        }
    }

    private fun mix(x: Int, y: Int, t: Float): Int = Color.argb(
        (Color.alpha(x) + (Color.alpha(y) - Color.alpha(x)) * t).toInt(),
        (Color.red(x) + (Color.red(y) - Color.red(x)) * t).toInt(),
        (Color.green(x) + (Color.green(y) - Color.green(x)) * t).toInt(),
        (Color.blue(x) + (Color.blue(y) - Color.blue(x)) * t).toInt())

    private fun c(hex: String) = Color.parseColor(hex)
}
