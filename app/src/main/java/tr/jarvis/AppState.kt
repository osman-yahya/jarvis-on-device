package tr.jarvis

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-process state shared by the service (producer) and the UI (consumer).
 * Listeners are always called on the main thread.
 */
object AppState {
    enum class Mode { IDLE, CONNECTING, LISTENING, THINKING, SPEAKING }

    /** Something Jarvis put on screen: a text card, optionally with a photo. */
    /** [live] = a list kind from tools.Lists, re-rendered on every refresh (stays current while pinned). */
    data class Card(val title: String, val text: String, val image: Bitmap? = null, val html: String? = null,
                    val live: String? = null, val slides: List<Pair<Bitmap, String>> = emptyList(),
                    val shownAt: Long = System.currentTimeMillis())

    /**
     * Something that needs the user's yes before it happens (sending mail). Shown as an animated card;
     * a tap on "Gönder" or the user's spoken yes (→ tool) runs [onYes] on a worker thread.
     */
    class Confirm(val id: String, val title: String, val headline: String, val detail: String, val onYes: () -> String?) {
        enum class Phase { ASK, WORKING, DONE, FAILED }
        @Volatile var phase = Phase.ASK
        @Volatile var message = ""
        val createdAt = System.currentTimeMillis()
    }
    @Volatile var confirm: Confirm? = null

    /** Runs the confirmed action once; returns null on success or an error message. */
    fun runConfirm(c: Confirm): String? {
        synchronized(c) {
            if (c.phase != Confirm.Phase.ASK) return if (c.phase == Confirm.Phase.DONE) null else c.message.ifBlank { "zaten işlemde" }
            c.phase = Confirm.Phase.WORKING
        }
        changed()
        val err = try { c.onYes() } catch (t: Throwable) { t.message ?: t.javaClass.simpleName }
        c.phase = if (err == null) Confirm.Phase.DONE else Confirm.Phase.FAILED
        c.message = err ?: "Gönderildi"
        changed()
        main.postDelayed({ if (confirm === c && c.phase != Confirm.Phase.ASK) { confirm = null; changed() } }, if (err == null) 4000 else 8000)
        return err
    }

    /** A card the user asked to keep ("sabitle"); persisted in Prefs, shown whenever no temporary card is up. */
    @Volatile var pinned: Card? = null

    /** A photo the service wants; the UI owns the camera preview and fulfils it. */
    class CameraRequest(val front: Boolean) {
        @Volatile var jpeg: ByteArray? = null
        @Volatile var error: String? = null
        val done = java.util.concurrent.CountDownLatch(1)
    }

    @Volatile var mode = Mode.IDLE
    @Volatile var userText = ""
    @Volatile var jarvisText = ""
    @Volatile var card: Card? = null
    @Volatile var online = true
    @Volatile var alarmRinging = false
    /** 0..1 levels for the orb animation; read every frame, no notifications. */
    @Volatile var micLevel = 0f
    @Volatile var outLevel = 0f
    @Volatile var cameraRequest: CameraRequest? = null
    /** While listening for a follow-up: elapsedRealtime when the session will close (0 = not counting). */
    @Volatile var listenDeadline = 0L
    /** elapsedRealtime when the last conversation ended (for the "konuşma bitti" hint). */
    @Volatile var sessionEndedAt = 0L
    /** Last time a face was seen by the front camera (System.currentTimeMillis), 0 = never. */
    @Volatile var lastFaceAt = 0L
    /** Locked mode (mirrors Prefs.locked): no listening, no voice, no camera sampling. */
    @Volatile var locked = false
    /** Meeting-note dictation in progress (Jarvis is silent, the user's words go into the note). */
    @Volatile var dictating = false

    // --- screen ---
    /** Whether the screen should be lit (the UI holds KEEP_SCREEN_ON while true). */
    @Volatile var screenWanted = true
    /** Window brightness 0.01..1 for the UI. */
    @Volatile var brightness = 0.5f
    /** Last ambient light estimate (mean luma 0..255), or -1 if unknown. */
    @Volatile var luma = -1f
    @Volatile var dark = false
    /** Last time the user did something (touch, wake word, conversation). */
    @Volatile var lastInteraction = System.currentTimeMillis()
    /** "Ekranı kapat": stay off until the next touch / wake word / lights coming on. */
    @Volatile var manualOff = false
    /** "Ekranı aç": stay on (even in the dark) until this time. */
    @Volatile var manualOnUntil = 0L

    fun touch() { lastInteraction = System.currentTimeMillis(); manualOff = false }
    /** Last real touch or knock on the tablet (lights the screen even in the dark). */
    @Volatile var physicalTouchAt = 0L
    fun physicalTouch() { touch(); physicalTouchAt = System.currentTimeMillis() }
    /** Set by the alarm screen; the service calls it when the wake word is heard during an alarm. */
    @Volatile var dismissAlarm: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    /** Notes, alarms, mode, texts or card changed: let the UI refresh. */
    fun changed() {
        main.post { for (l in listeners) l() }
    }
}
