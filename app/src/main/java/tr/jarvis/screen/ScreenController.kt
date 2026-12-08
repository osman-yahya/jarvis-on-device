package tr.jarvis.screen

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import tr.jarvis.AppState
import tr.jarvis.data.Prefs
import tr.jarvis.ui.MainActivity

/**
 * Decides whether the screen is lit and how bright, every 10 s:
 *  - forced on: alarm ringing, camera in use, "ekranı aç";
 *  - off: "ekranı kapat", dark room, or [Prefs.idleMinutes] without interaction;
 *  - conversations light the screen only when the room is not dark (night stays at zero light).
 * Turning off = the UI drops KEEP_SCREEN_ON and the system timeout (set to 10 s) blanks the panel.
 * Light is estimated with the front camera (no light sensor on this tablet).
 */
class ScreenController(private val ctx: Context, private val onPresence: () -> Unit = {}) {
    private val prefs = Prefs(ctx)
    private val sampler = LightSampler()
    private val thread = HandlerThread("jarvis-screen").apply { start() }
    private val handler = Handler(thread.looper)
    private val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var lastSample = 0L
    private var lastWanted = true
    private var lastBrightness = -1f
    /** Brightness step (0..4) actually in use; moves only after two samples agree (no flicker on noise). */
    private var level = -1
    private var pendingLevel = -1

    fun start() {
        if (Settings.System.canWrite(ctx)) {
            Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, SYSTEM_TIMEOUT_MS)
        } else Log.w(TAG, "no WRITE_SETTINGS: screen turns off after the system timeout instead of ${SYSTEM_TIMEOUT_MS / 1000} s")
        handler.post(tick)
    }

    /** Re-evaluate now (after a command, wake word, alarm...). */
    fun poke() { handler.removeCallbacks(tick); handler.post(tick) }

    private val tick = object : Runnable {
        override fun run() {
            try { evaluate() } catch (t: Throwable) { Log.e(TAG, "evaluate failed", t) }
            handler.postDelayed(this, 10_000)
        }
    }

    private fun evaluate() {
        val now = System.currentTimeMillis()
        val conversation = AppState.mode != AppState.Mode.IDLE
        // Opening the camera makes this panel's backlight flicker, so while the screen is lit sample rarely,
        // and often only when someone is waiting to be noticed ("gördüğünde hatırlat" / due reminders).
        val interval = when {
            !AppState.screenWanted -> SAMPLE_OFF_MS
            !AppState.dark && presenceWanted() -> SAMPLE_PRESENCE_MS
            else -> SAMPLE_ON_MS
        }
        if (prefs.lightSampling && !AppState.locked && now - lastSample > interval && !conversation &&
            AppState.cameraRequest == null && !AppState.alarmRinging) {
            lastSample = now
            sampler.sampleFull(1200, faces = true)?.let {
                onLight(it.luma)
                if (it.faces > 0) {
                    Log.i(TAG, "face seen (${it.faces})")
                    AppState.lastFaceAt = now; AppState.lastInteraction = now
                    onPresence()
                }
            }
        }

        val manualOn = AppState.manualOnUntil > now
        // A real touch / knock lights the screen (dimly) even in the dark; voice alone keeps the night dark.
        val physical = now - AppState.physicalTouchAt < PHYSICAL_ON_MS
        val wanted = when {
            AppState.alarmRinging || AppState.cameraRequest != null || manualOn || physical -> true
            AppState.manualOff -> false
            conversation -> true                 // "Hey Jarvis" lights the screen, dimly if the room is dark
            prefs.darkOff && AppState.dark -> false
            prefs.idleMinutes > 0 && now - AppState.lastInteraction > prefs.idleMinutes * 60_000L -> false
            else -> true
        }
        AppState.brightness = when {
            prefs.brightness in 1..100 -> prefs.brightness / 100f
            else -> autoBrightness()
        }
        if (wanted != lastWanted) Log.i(TAG, "screen ${if (wanted) "ON" else "OFF"} (luma=${AppState.luma} dark=${AppState.dark} manualOff=${AppState.manualOff})")
        if (wanted && !pm.isInteractive) wake()
        lastWanted = wanted
        val bChanged = AppState.brightness != lastBrightness
        lastBrightness = AppState.brightness
        if (AppState.screenWanted != wanted || bChanged) { AppState.screenWanted = wanted; AppState.changed() }
    }

    private val db = tr.jarvis.data.JarvisDb.get(ctx)

    private fun presenceWanted(): Boolean {
        val now = System.currentTimeMillis()
        return db.seenReminders(now).isNotEmpty() || db.dueUnmentioned(now, startOfDay()).isNotEmpty()
    }

    private fun startOfDay() = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun levelFor(luma: Float) = when {
        luma < DARK_BELOW -> 0
        luma < 35 -> 1
        luma < 70 -> 2
        luma < 120 -> 3
        else -> 4
    }

    private fun onLight(luma: Float) {
        val l = levelFor(luma)
        when {
            level < 0 || kotlin.math.abs(l - level) >= 2 -> { level = l; pendingLevel = -1 }
            l != level -> if (pendingLevel == l) { level = l; pendingLevel = -1 } else pendingLevel = l
            else -> pendingLevel = -1
        }
        val wasDark = AppState.dark
        AppState.luma = luma
        AppState.dark = if (wasDark) luma < LIT_ABOVE else luma < DARK_BELOW   // hysteresis
        if (wasDark && !AppState.dark) { AppState.manualOff = false; AppState.lastInteraction = System.currentTimeMillis() }
        Log.i(TAG, "light luma=%.1f dark=%s".format(luma, AppState.dark))
    }

    @Suppress("DEPRECATION")
    private fun wake() {
        pm.newWakeLock(PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:screen").acquire(3000)
        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    /** Camera exposure flattens differences, so this is coarse: five steps. */
    private fun autoBrightness(): Float = when (level) {
        -1 -> 0.5f
        0 -> 0.12f      // dark room, screen lit on purpose (touch / "Hey Jarvis"): dim but readable
        1 -> 0.3f
        2 -> 0.5f
        3 -> 0.7f
        else -> 0.9f
    }

    companion object {
        private const val TAG = "JarvisScreen"
        private const val SYSTEM_TIMEOUT_MS = 10_000
        private const val SAMPLE_ON_MS = 10 * 60_000L
        private const val SAMPLE_OFF_MS = 3 * 60_000L
        private const val SAMPLE_PRESENCE_MS = 90_000L
        private const val PHYSICAL_ON_MS = 60_000L
        private const val DARK_BELOW = 14f
        private const val LIT_ABOVE = 22f
    }
}
