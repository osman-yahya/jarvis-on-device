package tr.jarvis.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Camera
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import tr.jarvis.AppState
import tr.jarvis.BuildConfig
import tr.jarvis.JarvisService
import tr.jarvis.data.JarvisDb
import tr.jarvis.data.Prefs
import tr.jarvis.tools.Lists
import tr.jarvis.audio.Earcons
import tr.jarvis.alarm.AlarmScheduler
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The home screen. Portrait and landscape layouts; a time-of-day sky behind an orb that shows the
 * conversation state; panels for the next alarm, reminders and notes; cards Jarvis puts on screen
 * (text, photo or free-form HTML); camera viewfinder; lock with PIN pad.
 * Tap the orb to talk, tap the camera button to show Jarvis something.
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val tr = Locale("tr", "TR")
    private val accent = Color.parseColor("#3FD0FF")
    private val dim = Color.parseColor("#8A9AB0")
    private val panelBg = Color.parseColor("#B30E1522")

    private lateinit var status: TextView
    private lateinit var userLine: TextView
    private lateinit var jarvisLine: TextView
    private lateinit var alarmText: TextView
    private lateinit var notesText: TextView
    private lateinit var remindText: TextView
    private lateinit var offline: TextView
    private lateinit var orb: OrbView
    private lateinit var lockBtn: ImageButton
    private lateinit var camBtn: ImageButton
    private lateinit var card: LinearLayout
    private lateinit var cardTitle: TextView
    private lateinit var cardText: TextView
    private lateinit var cardImage: ImageView
    private lateinit var cardCaption: TextView
    private lateinit var pinnedPanel: LinearLayout
    private lateinit var pinnedTitle: TextView
    private lateinit var pinnedText: TextView
    private lateinit var cardWeb: FrameLayout
    private var web: WebView? = null
    private var shownHtml: String? = null
    private lateinit var camLayer: FrameLayout
    private lateinit var camView: TextureView
    private lateinit var camLabel: TextView
    private lateinit var camCount: TextView
    private lateinit var pinLayer: LinearLayout
    private lateinit var pinDots: TextView
    private lateinit var blackout: View
    private lateinit var confirmCard: LinearLayout
    private lateinit var confirmTitle: TextView
    private lateinit var confirmHeadline: TextView
    private lateinit var confirmDetail: TextView
    private lateinit var confirmStatus: TextView
    private lateinit var confirmButtons: LinearLayout
    private lateinit var confirmProgress: android.widget.ProgressBar
    private var confirmBorder: GradientDrawable? = null
    private var pulse: android.animation.ValueAnimator? = null
    private var shownConfirm: AppState.Confirm? = null
    private var shownPhase: AppState.Confirm.Phase? = null
    private lateinit var timersRow: LinearLayout
    private lateinit var shortcutsRow: LinearLayout
    private var shownTimers = ""
    private var shownShortcuts = ""

    private var camera: Camera? = null
    private var camRetry = 0
    private var activeRequest: AppState.CameraRequest? = null
    private var idleSince = 0L
    private var pin = StringBuilder()
    private val listener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
        setContentView(buildUi())
        startService(Intent(this, JarvisService::class.java))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (activeRequest != null) return   // keep the viewfinder alive mid-capture
        web = null; shownHtml = null; appliedWanted = null; targetBrightness = -1f
        setContentView(buildUi())
        refresh()
    }

    override fun onResume() {
        super.onResume()
        immersive()
        AppState.addListener(listener)
        refresh()
        main.post(ticker)
    }

    override fun onPause() {
        AppState.removeListener(listener)
        main.removeCallbacks(ticker)
        closeCamera()
        activeRequest?.let { it.error = "Ekran arka planda."; it.done.countDown() }
        activeRequest = null
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        AppState.physicalTouch()
        if (!AppState.screenWanted) { AppState.screenWanted = true; AppState.changed() }
    }

    /** Fast while a countdown is visible, slow otherwise; also clears stale transcripts and cards. */
    private val ticker = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (AppState.mode == AppState.Mode.IDLE && idleSince > 0 && now - idleSince > 20_000 &&
                (AppState.userText.isNotEmpty() || AppState.jarvisText.isNotEmpty())) {
                AppState.userText = ""; AppState.jarvisText = ""
            }
            // an unanswered confirmation (e.g. a mail draft) expires after 3 minutes
            AppState.confirm?.let { if (it.phase == AppState.Confirm.Phase.ASK && System.currentTimeMillis() - it.createdAt > 3 * 60_000) AppState.confirm = null }
            AppState.card?.let { if (System.currentTimeMillis() - it.shownAt > 5 * 60_000 && AppState.mode == AppState.Mode.IDLE && !AppState.dictating) AppState.card = null }
            refresh()
            val fast = AppState.listenDeadline > 0 || now - AppState.sessionEndedAt < 5000 || shownTimers.isNotEmpty()
            main.postDelayed(this, if (fast) 500 else 10_000)
        }
    }

    // --- screen ---

    private var appliedWanted: Boolean? = null
    private var appliedBrightness = -1f
    private var targetBrightness = -1f

    private fun setBrightness(b: Float) {
        appliedBrightness = b
        window.attributes = window.attributes.apply { screenBrightness = b }
    }

    /** Glide to the target over ~1.5 s instead of jumping. */
    private val fade = object : Runnable {
        override fun run() {
            val d = targetBrightness - appliedBrightness
            if (kotlin.math.abs(d) < 0.02f) { setBrightness(targetBrightness); return }
            setBrightness(appliedBrightness + d * 0.25f)
            main.postDelayed(this, 60)
        }
    }

    private fun applyScreen() {
        val wanted = AppState.screenWanted
        if (wanted != appliedWanted) {
            appliedWanted = wanted
            if (wanted) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            blackout.visibility = if (wanted) View.GONE else View.VISIBLE
        }
        // Going dark: keep the current backlight level behind the black overlay until the system turns the panel off.
        // (Dropping to ~1 % made this panel's backlight PWM flicker visibly.)
        if (!wanted) return
        val b = AppState.brightness.coerceIn(0.05f, 1f)
        if (b != targetBrightness) {
            targetBrightness = b
            if (appliedBrightness < 0) setBrightness(b) else { main.removeCallbacks(fade); main.post(fade) }
        }
    }

    // --- state → views ---

    private fun refresh() {
        applyScreen()
        val mode = AppState.mode
        val now = SystemClock.elapsedRealtime()
        if (mode == AppState.Mode.IDLE) { if (idleSince == 0L) idleSince = now } else idleSince = 0L

        status.text = when {
            AppState.locked -> "Kilitli · açmak için kilide dokun"
            mode == AppState.Mode.IDLE && now - AppState.sessionEndedAt < 4000 -> "Konuşma bitti · yeniden “Hey Jarvis” de"
            mode == AppState.Mode.IDLE -> if (AppState.online) "“Hey Jarvis” de ya da küreye dokun" else "Çevrimdışı"
            mode == AppState.Mode.CONNECTING -> "Bağlanıyor… konuşmaya başlayabilirsin"
            mode == AppState.Mode.LISTENING && AppState.listenDeadline > 0 -> {
                val left = ((AppState.listenDeadline - now) / 1000).coerceAtLeast(0)
                "Dinliyorum · ${left} sn · “Hey Jarvis” demeden devam edebilirsin"
            }
            mode == AppState.Mode.LISTENING -> "Dinliyorum…"
            mode == AppState.Mode.THINKING -> "Düşünüyor…"
            else -> "Konuşuyor · sözümü kesmek için “Hey Jarvis” de"
        }
        status.setTextColor(if (mode == AppState.Mode.IDLE || AppState.locked) dim else accent)
        val cardShown = AppState.card != null
        userLine.text = if (cardShown || AppState.locked) "" else AppState.userText.let { if (it.isEmpty()) "" else "“$it”" }
        jarvisLine.text = if (cardShown || AppState.locked) "" else AppState.jarvisText
        offline.visibility = if (AppState.online || AppState.locked) View.GONE else View.VISIBLE
        lockBtn.setImageResource(if (AppState.locked) android.R.drawable.ic_lock_lock else android.R.drawable.ic_lock_idle_lock)
        lockBtn.alpha = if (AppState.locked) 1f else 0.55f
        camBtn.visibility = if (AppState.locked) View.GONE else View.VISIBLE
        orb.alpha = if (AppState.locked) 0.35f else 1f

        val db = JarvisDb.get(this)
        val next = db.activeAlarms().firstOrNull()
        alarmText.text = if (next == null) "Kurulu alarm yok" else buildString {
            append(SimpleDateFormat("HH:mm", tr).format(Date(next.time)))
            append("  ·  ").append(dayLabel(next.time))
            if (next.label.isNotBlank()) append("\n").append(next.label)
        }
        val wall = System.currentTimeMillis()
        val reminders = db.openReminders()
        remindText.text = if (reminders.isEmpty()) "Hatırlatma yok" else reminders.take(3).joinToString("\n") { r ->
            val whenTxt = when {
                r.due <= wall -> "bugün"
                r.hasTime -> dayLabel(r.due) + " " + SimpleDateFormat("HH:mm", tr).format(Date(r.due))
                else -> dayLabel(r.due)
            }
            (if (r.due <= wall) "● " else "○ ") + r.text.take(40) + "  ·  " + whenTxt
        }
        val notes = db.notes(3)
        notesText.text = if (notes.isEmpty()) "Henüz not yok" else notes.joinToString("\n") { "• " + it.text.take(70) }

        showCard(AppState.card)
        showPinned(AppState.pinned)
        showConfirm(AppState.confirm)
        showTimers(db)
        showShortcuts()

        val req = AppState.cameraRequest
        if (req != null && req !== activeRequest) startCapture(req)
    }

    /** Animated yes/no card for actions that need the user's approval (sending mail). */
    private fun showConfirm(c: AppState.Confirm?) {
        if (c == null || AppState.locked) {
            confirmCard.visibility = View.GONE; pulse?.cancel(); shownConfirm = null; shownPhase = null; return
        }
        if (c !== shownConfirm) {
            shownConfirm = c; shownPhase = null
            confirmTitle.text = c.title; confirmHeadline.text = c.headline; confirmDetail.text = c.detail
            confirmCard.visibility = View.VISIBLE
            confirmCard.alpha = 0f; confirmCard.translationY = dp(40).toFloat()
            confirmCard.animate().alpha(1f).translationY(0f).setDuration(350).start()
        }
        if (c.phase == shownPhase) return
        shownPhase = c.phase
        pulse?.cancel()
        when (c.phase) {
            AppState.Confirm.Phase.ASK -> {
                confirmButtons.visibility = View.VISIBLE; confirmProgress.visibility = View.GONE
                confirmStatus.text = "Göndermem için “evet” de ya da dokun"; confirmStatus.setTextColor(dim)
                // breathing glow on the border while waiting for the answer
                pulse = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1100; repeatMode = android.animation.ValueAnimator.REVERSE; repeatCount = android.animation.ValueAnimator.INFINITE
                    addUpdateListener { v ->
                        val f = v.animatedValue as Float
                        confirmBorder?.setStroke(dp(2) + (f * dp(2)).toInt(), Color.argb((90 + 165 * f).toInt(), 63, 208, 255))
                        confirmCard.scaleX = 1f + 0.012f * f; confirmCard.scaleY = 1f + 0.012f * f
                    }
                    start()
                }
            }
            AppState.Confirm.Phase.WORKING -> {
                confirmButtons.visibility = View.GONE; confirmProgress.visibility = View.VISIBLE
                confirmStatus.text = "Gönderiliyor…"; confirmStatus.setTextColor(accent)
                confirmBorder?.setStroke(dp(2), accent); confirmCard.scaleX = 1f; confirmCard.scaleY = 1f
            }
            AppState.Confirm.Phase.DONE -> {
                confirmButtons.visibility = View.GONE; confirmProgress.visibility = View.GONE
                confirmStatus.text = "✓  Gönderildi"; confirmStatus.setTextColor(Color.parseColor("#5BE49B"))
                confirmStatus.scaleX = 0.4f; confirmStatus.scaleY = 0.4f
                confirmStatus.animate().scaleX(1.2f).scaleY(1.2f).setDuration(250).withEndAction {
                    confirmStatus.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                }.start()
                confirmBorder?.setStroke(dp(3), Color.parseColor("#5BE49B"))
            }
            AppState.Confirm.Phase.FAILED -> {
                confirmButtons.visibility = View.VISIBLE; confirmProgress.visibility = View.GONE
                confirmStatus.text = "Gönderilemedi: " + c.message; confirmStatus.setTextColor(Color.parseColor("#FF7A7A"))
                confirmBorder?.setStroke(dp(3), Color.parseColor("#FF7A7A"))
            }
        }
    }

    /** Live countdowns for timer alarms (sayac_baslat / "10 dakika sonra"), with a cancel button each. */
    private fun showTimers(db: JarvisDb) {
        val now = System.currentTimeMillis()
        val timers = if (AppState.locked) emptyList() else db.activeAlarms().filter { it.timer && it.time > now }
        val key = timers.joinToString { it.id.toString() }
        if (key != shownTimers) {
            shownTimers = key
            timersRow.removeAllViews()
            for (t in timers) {
                val chip = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(6), dp(8), dp(6)); background = round(Color.parseColor("#CC12304A"), 22); tag = t.id
                }
                chip.addView(text("", 24f, Color.WHITE).apply { tag = "time" })
                chip.addView(ImageButton(this).apply {
                    setImageResource(android.R.drawable.ic_menu_close_clear_cancel); setColorFilter(dim); background = null
                    setOnClickListener { AlarmScheduler(this@MainActivity).cancel(t.id); AppState.changed() }
                }, LinearLayout.LayoutParams(dp(40), dp(40)))
                timersRow.addView(chip, LinearLayout.LayoutParams(WRAP, WRAP).apply { setMargins(dp(6), dp(8), dp(6), 0) })
            }
        }
        for (i in 0 until timersRow.childCount) {
            val chip = timersRow.getChildAt(i) as LinearLayout
            val t = timers.firstOrNull { it.id == chip.tag } ?: continue
            val left = ((t.time - now) / 1000).coerceAtLeast(0)
            val txt = (if (t.label.isNotBlank()) t.label + "  " else "⏱  ") +
                (if (left >= 3600) "%d:%02d:%02d".format(left / 3600, left / 60 % 60, left % 60) else "%02d:%02d".format(left / 60, left % 60))
            (chip.findViewWithTag<TextView>("time"))?.text = txt
        }
    }

    /** Buttons Jarvis added with kisayol_ekle: tap runs the command, long-press removes it. */
    private fun showShortcuts() {
        val list = if (AppState.locked) emptyList() else Prefs(this).shortcuts
        val key = list.joinToString("|") { it.first + "=" + it.second }
        if (key == shownShortcuts) return
        shownShortcuts = key
        shortcutsRow.removeAllViews()
        for ((label, cmd) in list) {
            shortcutsRow.addView(Button(this).apply {
                text = label; isAllCaps = false; textSize = 16f; setTextColor(Color.WHITE)
                background = round(Color.parseColor("#CC1A2A40"), 22); setPadding(dp(18), 0, dp(18), 0)
                setOnClickListener {
                    startService(Intent(this@MainActivity, JarvisService::class.java).putExtra("shortcut_label", label).putExtra("shortcut_cmd", cmd))
                }
                setOnLongClickListener {
                    val p = Prefs(this@MainActivity); p.shortcuts = p.shortcuts.filter { it.first != label }; AppState.changed(); true
                }
            }, LinearLayout.LayoutParams(WRAP, dp(48)).apply { setMargins(dp(6), 0, dp(6), dp(10)) })
        }
        shortcutsRow.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    /** The pinned card lives in its own panel beside/under the clock area, so it never covers the clock. */
    private fun showPinned(p: AppState.Card?) {
        if (p == null || AppState.locked) { pinnedPanel.visibility = View.GONE; return }
        pinnedPanel.visibility = View.VISIBLE
        pinnedTitle.text = "📌 " + p.title.uppercase(tr)
        pinnedText.text = p.live?.let { Lists.body(this, it) }
            ?: p.html?.let { android.text.Html.fromHtml(it).toString().trim() } ?: p.text
    }

    private var slideIndex = 0
    private var slidesOf: AppState.Card? = null
    /** Cycles through a card's photos every 4 s with a cross-fade. */
    private val slideshow = object : Runnable {
        override fun run() {
            val c = slidesOf ?: return
            if (AppState.card !== c || c.slides.size < 2) return
            slideIndex = (slideIndex + 1) % c.slides.size
            cardImage.animate().alpha(0f).setDuration(300).withEndAction {
                val (bmp, cap) = c.slides[slideIndex]
                cardImage.setImageBitmap(bmp); cardCaption.text = "${slideIndex + 1}/${c.slides.size} · $cap"
                cardImage.animate().alpha(1f).setDuration(400).start()
            }.start()
            main.postDelayed(this, 4000)
        }
    }

    private fun showCard(c: AppState.Card?) {
        if (c == null || AppState.locked) { card.visibility = View.GONE; return }
        card.visibility = View.VISIBLE
        cardTitle.text = c.title
        if (c.slides.isNotEmpty()) {
            if (slidesOf !== c) {
                slidesOf = c; slideIndex = 0
                cardImage.setImageBitmap(c.slides[0].first); cardImage.alpha = 1f; cardImage.visibility = View.VISIBLE
                cardCaption.visibility = View.VISIBLE; cardCaption.text = "1/${c.slides.size} · ${c.slides[0].second}"
                main.removeCallbacks(slideshow); main.postDelayed(slideshow, 4000)
            }
            cardWeb.visibility = View.GONE; cardText.visibility = View.VISIBLE; cardText.text = c.text
            return
        }
        slidesOf = null; cardCaption.visibility = View.GONE
        if (c.html != null) {
            cardText.visibility = View.GONE; cardImage.visibility = View.GONE; cardWeb.visibility = View.VISIBLE
            if (c.html != shownHtml) { webView().loadDataWithBaseURL(null, wrapHtml(c.html), "text/html", "utf-8", null); shownHtml = c.html }
        } else {
            cardWeb.visibility = View.GONE; cardText.visibility = View.VISIBLE
            cardText.text = c.live?.let { Lists.body(this, it) } ?: c.text
            if (c.image != null) { cardImage.setImageBitmap(c.image); cardImage.visibility = View.VISIBLE } else cardImage.visibility = View.GONE
        }
    }

    /** Lazily created: WebView costs memory, and most cards are plain text. JavaScript stays off. */
    private fun webView(): WebView = web ?: WebView(this).also { w ->
        w.setBackgroundColor(Color.TRANSPARENT)
        w.settings.javaScriptEnabled = false
        w.settings.loadsImagesAutomatically = true
        w.isVerticalScrollBarEnabled = false
        cardWeb.addView(w, FrameLayout.LayoutParams(MATCH, MATCH))
        web = w
    }

    private fun wrapHtml(body: String) = """
        <html><head><meta name="viewport" content="width=device-width, initial-scale=1">
        <style>
          body{margin:0;color:#EAF2FF;font-family:sans-serif;font-size:19px;line-height:1.35;background:transparent}
          h1,h2,h3{color:#3FD0FF;margin:.3em 0} table{border-collapse:collapse;width:100%}
          td,th{border-bottom:1px solid #2A3B55;padding:6px 4px;text-align:left} th{color:#8A9AB0;font-weight:normal}
          img{max-width:100%;border-radius:12px} .big{font-size:64px;font-weight:200;color:#fff}
        </style></head><body>$body</body></html>""".trimIndent()

    private fun dayLabel(t: Long): String {
        val d = SimpleDateFormat("yyyyMMdd", tr)
        val today = d.format(Date()); val tomorrow = d.format(Date(System.currentTimeMillis() + 86_400_000))
        return when (d.format(Date(t))) {
            today -> "bugün"
            tomorrow -> "yarın"
            else -> SimpleDateFormat("d MMMM EEEE", tr).format(Date(t))
        }
    }

    // --- lock ---

    private fun onLockTap() {
        if (!AppState.locked) {
            startService(Intent(this, JarvisService::class.java).putExtra("lock", true))
        } else if (BuildConfig.JARVIS_PIN.isBlank()) {
            status.text = "PIN tanımlı değil · kilidi açmak için 3 sn basılı tut"
        } else {
            pin.clear(); pinDots.text = ""; pinLayer.visibility = View.VISIBLE
        }
    }

    private fun unlock() {
        pinLayer.visibility = View.GONE
        startService(Intent(this, JarvisService::class.java).putExtra("lock", false))
    }

    private fun onPinKey(k: String) {
        when (k) {
            "⌫" -> if (pin.isNotEmpty()) pin.setLength(pin.length - 1)
            "✕" -> { pinLayer.visibility = View.GONE; return }
            else -> pin.append(k)
        }
        pinDots.text = "●".repeat(pin.length)
        if (pin.length >= BuildConfig.JARVIS_PIN.length) {
            if (pin.toString() == BuildConfig.JARVIS_PIN) unlock()
            else { pin.clear(); pinDots.text = "Yanlış PIN" }
        }
    }

    // --- camera (Camera1: this ROM's Camera2 path crashes the HAL) ---

    @Suppress("DEPRECATION")
    private fun displayDegrees(): Int = when (windowManager.defaultDisplay.rotation) {
        Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0
    }

    @Suppress("DEPRECATION")
    private fun startCapture(req: AppState.CameraRequest) {
        if (activeRequest !== req) camRetry = 0
        activeRequest = req
        camLayer.visibility = View.VISIBLE
        camLabel.text = if (req.front) "Ekrana doğru tut…" else "Arka kameraya tut…"
        val open = { st: SurfaceTexture ->
            try {
                val id = (0 until Camera.getNumberOfCameras()).firstOrNull {
                    val info = Camera.CameraInfo(); Camera.getCameraInfo(it, info)
                    info.facing == if (req.front) Camera.CameraInfo.CAMERA_FACING_FRONT else Camera.CameraInfo.CAMERA_FACING_BACK
                } ?: 0
                val info = Camera.CameraInfo().also { Camera.getCameraInfo(id, it) }
                val cam = Camera.open(id); camera = cam
                val p = cam.parameters
                val prev = p.supportedPreviewSizes.filter { it.width <= 1280 }.maxBy { it.width * it.height }
                p.setPreviewSize(prev.width, prev.height)
                val pic = p.supportedPictureSizes.maxBy { it.width * it.height }
                p.setPictureSize(pic.width, pic.height)
                p.jpegQuality = 90
                // Rotation math from the Camera docs, using how the display is rotated right now.
                val deg = displayDegrees()
                val front = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                val deviceOrient = (360 - deg) % 360
                p.setRotation(if (front) (info.orientation - deviceOrient + 360) % 360 else (info.orientation + deviceOrient) % 360)
                if (p.supportedFocusModes?.contains(Camera.Parameters.FOCUS_MODE_AUTO) == true) p.focusMode = Camera.Parameters.FOCUS_MODE_AUTO
                cam.parameters = p
                cam.setDisplayOrientation(if (front) (360 - (info.orientation + deg) % 360) % 360 else (info.orientation - deg + 360) % 360)
                cam.setPreviewTexture(st)
                cam.startPreview()
                countdown(req, 3)
            } catch (t: Throwable) {
                if (camRetry++ < 3) { Log.w(TAG, "camera busy, retrying"); main.postDelayed({ if (activeRequest === req) startCapture(req) }, 1500) }
                else { Log.e(TAG, "camera open failed", t); finishCapture(req, null, "Kamera açılamadı: ${t.message}") }
            }
        }
        if (camView.isAvailable) open(camView.surfaceTexture!!) else camView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { open(st) }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    /** 3-2-1 with a tick each second; tapping the viewfinder shoots right away. */
    private fun countdown(req: AppState.CameraRequest, n: Int) {
        if (activeRequest !== req || camera == null) return
        if (n == 0) { camCount.visibility = View.GONE; camLabel.text = "Çekiyorum…"; focusAndShoot(req); return }
        camCount.visibility = View.VISIBLE
        camCount.text = n.toString()
        camCount.scaleX = 1.6f; camCount.scaleY = 1.6f; camCount.alpha = 0f
        camCount.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(350).start()
        Earcons.yourTurn()
        camLabel.text = if (req.front) "Ekrana doğru tut · dokun = hemen çek" else "Arka kameraya tut · dokun = hemen çek"
        main.postDelayed({ countdown(req, n - 1) }, 1000)
    }

    private var shooting = false

    @Suppress("DEPRECATION")
    private fun focusAndShoot(req: AppState.CameraRequest) {
        val cam = camera ?: return
        if (shooting) return
        shooting = true
        main.removeCallbacksAndMessages(null); main.post(ticker)
        camCount.visibility = View.GONE
        var shot = false
        val shoot = {
            if (!shot) {
                shot = true
                try {
                    cam.takePicture(null, null) { data, _ -> finishCapture(req, data, null) }
                } catch (t: Throwable) { finishCapture(req, null, "Fotoğraf çekilemedi: ${t.message}") }
            }
        }
        try { cam.autoFocus { _, _ -> main.post(shoot) } } catch (_: Throwable) { shoot() }
        main.postDelayed(shoot, 2500)   // some HALs never call back from autoFocus
    }

    private fun finishCapture(req: AppState.CameraRequest, jpeg: ByteArray?, error: String?) {
        shooting = false
        req.jpeg = jpeg; req.error = error
        req.done.countDown()
        closeCamera()
        camLayer.visibility = View.GONE
        if (activeRequest === req) activeRequest = null
    }

    @Suppress("DEPRECATION")
    private fun closeCamera() {
        camera?.let { runCatching { it.stopPreview() }; it.release() }
        camera = null
    }

    // --- layout ---

    private fun buildUi(): View {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val root = FrameLayout(this)
        root.addView(SkyView(this), FrameLayout.LayoutParams(MATCH, MATCH))

        offline = text("İnternet yok — sesli komutlar çalışmaz, alarmlar çalar", 15f, Color.WHITE).apply {
            gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(10))
            background = round(Color.parseColor("#8A2232"), 20)
        }
        val clock = TextClock(this).apply {
            format24Hour = "HH:mm"; format12Hour = "HH:mm"; setTextColor(Color.WHITE); textSize = if (land) 72f else 84f
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL); gravity = Gravity.CENTER
        }
        val date = TextClock(this).apply {
            format24Hour = "d MMMM EEEE"; format12Hour = "d MMMM EEEE"; setTextColor(dim); textSize = 20f; gravity = Gravity.CENTER
        }
        orb = OrbView(this).apply { setOnClickListener { if (!AppState.locked) talk() } }
        camBtn = iconButton(android.R.drawable.ic_menu_camera) { if (!AppState.locked) photo() }
        lockBtn = iconButton(android.R.drawable.ic_lock_idle_lock) { onLockTap() }
        lockBtn.setOnLongClickListener {
            if (AppState.locked && BuildConfig.JARVIS_PIN.isBlank()) { unlock(); true } else false
        }
        val orbBox = FrameLayout(this).apply {
            addView(orb, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(camBtn, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(4), dp(4)) })
        }
        status = text("", 18f, dim).apply { gravity = Gravity.CENTER; letterSpacing = 0.03f }
        userLine = text("", 17f, dim).apply { gravity = Gravity.CENTER; setTypeface(typeface, Typeface.ITALIC); maxLines = 2 }
        jarvisLine = text("", 19f, Color.WHITE).apply { gravity = Gravity.CENTER; maxLines = 4 }
        alarmText = text("", 17f, Color.WHITE).apply { maxLines = 3 }
        remindText = text("", 14f, Color.WHITE).apply { maxLines = 3 }
        notesText = text("", 14f, Color.WHITE).apply { maxLines = 3 }

        // pinned card: a scrollable panel (max ~5 lines tall) that sits with the other panels
        pinnedTitle = text("", 12f, accent).apply { letterSpacing = 0.15f }
        pinnedText = text("", 14f, Color.WHITE)
        pinnedPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)); background = round(panelBg, 18)
            visibility = View.GONE
            addView(pinnedTitle)
            addView(ScrollView(this@MainActivity).apply { addView(pinnedText) }, LinearLayout.LayoutParams(MATCH, dp(if (land) 150 else 110)).apply { topMargin = dp(6) })
            setOnLongClickListener { AppState.pinned = null; Prefs(this@MainActivity).pinnedJson = null; AppState.changed(); true }
        }
        val stage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stage.addView(offline, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) })
        stage.addView(clock, LinearLayout.LayoutParams(MATCH, WRAP))
        stage.addView(date, LinearLayout.LayoutParams(MATCH, WRAP))
        timersRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL }
        stage.addView(timersRow, LinearLayout.LayoutParams(MATCH, WRAP))
        shownTimers = ""; shownShortcuts = ""
        stage.addView(orbBox, LinearLayout.LayoutParams(MATCH, 0, 1f))
        stage.addView(status, LinearLayout.LayoutParams(MATCH, WRAP))
        stage.addView(userLine, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        stage.addView(jarvisLine, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4); bottomMargin = dp(12) })
        shortcutsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE }
        stage.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(shortcutsRow) },
            LinearLayout.LayoutParams(MATCH, WRAP))

        if (land) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(24), dp(20), dp(24), dp(20)) }
            row.addView(stage, LinearLayout.LayoutParams(0, MATCH, 1.25f))
            val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
            side.addView(pinnedPanel, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
            side.addView(panel("SIRADAKİ ALARM", alarmText), LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
            side.addView(panel("HATIRLATMALAR", remindText), LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
            side.addView(panel("SON NOTLAR", notesText), LinearLayout.LayoutParams(MATCH, WRAP))
            row.addView(side, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dp(20) })
            root.addView(row, FrameLayout.LayoutParams(MATCH, MATCH))
        } else {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(24), dp(24), dp(20)) }
            col.addView(stage, LinearLayout.LayoutParams(MATCH, 0, 1f))
            col.addView(pinnedPanel, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            top.addView(panel("SIRADAKİ ALARM", alarmText), LinearLayout.LayoutParams(0, MATCH, 0.8f).apply { rightMargin = dp(6) })
            top.addView(panel("HATIRLATMALAR", remindText), LinearLayout.LayoutParams(0, MATCH, 1.6f).apply { leftMargin = dp(6) })
            col.addView(top, LinearLayout.LayoutParams(MATCH, dp(112)).apply { bottomMargin = dp(12) })
            col.addView(panel("SON NOTLAR", notesText), LinearLayout.LayoutParams(MATCH, dp(104)))
            root.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        root.addView(lockBtn, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(14), dp(14), 0) })

        // card overlay (ekrana_yaz / ekrana_ciz / photo results); tap to close
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(18), dp(22), dp(22)); visibility = View.GONE
            background = GradientDrawable().apply { setColor(Color.parseColor("#F00C1422")); cornerRadius = dp(22).toFloat(); setStroke(dp(1), Color.parseColor("#2A3B55")) }
            // tap closes a temporary card; a pinned one is removed with a long press
            setOnClickListener { if (AppState.card != null) { AppState.card = null; AppState.changed() } }
            setOnLongClickListener {
                if (AppState.card == null && AppState.pinned != null) {
                    AppState.pinned = null; Prefs(this@MainActivity).pinnedJson = null; AppState.changed(); true
                } else false
            }
        }
        cardTitle = text("", 15f, accent).apply { letterSpacing = 0.1f }
        cardImage = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.CENTER_CROP }
        cardText = text("", 19f, Color.WHITE).apply { setLineSpacing(0f, 1.15f) }
        cardWeb = FrameLayout(this)
        card.addView(cardTitle)
        card.addView(cardImage, LinearLayout.LayoutParams(MATCH, dp(220)).apply { topMargin = dp(10) })
        cardCaption = text("", 12f, dim).apply { visibility = View.GONE; setPadding(0, dp(4), 0, 0) }
        card.addView(cardCaption)
        card.addView(ScrollView(this).apply { addView(cardText) }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        card.addView(cardWeb, LinearLayout.LayoutParams(MATCH, dp(if (land) 280 else 380)).apply { topMargin = dp(8) })
        // keep the status line under the orb visible: the card sits over the orb, not over the status
        root.addView(card, if (land) FrameLayout.LayoutParams(0, 0).apply { }.let {
            FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP or Gravity.START).apply { setMargins(dp(24), dp(20), dp(24), 0); width = (resources.displayMetrics.widthPixels * 0.55f).toInt() }
        } else FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP).apply { setMargins(dp(20), dp(110), dp(20), 0) })

        // confirmation card (above everything but the camera / PIN / blackout)
        confirmBorder = GradientDrawable().apply { setColor(Color.parseColor("#F20A1624")); cornerRadius = dp(26).toFloat(); setStroke(dp(2), accent) }
        confirmCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(20), dp(24), dp(20)); visibility = View.GONE
            background = confirmBorder; isClickable = true
        }
        confirmTitle = text("", 15f, accent).apply { letterSpacing = 0.12f }
        confirmHeadline = text("", 24f, Color.WHITE).apply { setPadding(0, dp(8), 0, dp(8)) }
        confirmDetail = text("", 16f, Color.parseColor("#C8D4E6")).apply { maxLines = 8 }
        confirmStatus = text("", 17f, dim).apply { gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(6)) }
        confirmProgress = android.widget.ProgressBar(this).apply { visibility = View.GONE; isIndeterminate = true }
        confirmButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        confirmButtons.addView(Button(this).apply {
            text = "İptal"; textSize = 20f; isAllCaps = false; setTextColor(Color.WHITE); background = round(Color.parseColor("#1A2230"), 30)
            setOnClickListener { AppState.confirm = null; AppState.changed() }
        }, LinearLayout.LayoutParams(0, dp(64), 1f).apply { rightMargin = dp(8) })
        confirmButtons.addView(Button(this).apply {
            text = "Gönder"; textSize = 20f; isAllCaps = false; setTextColor(Color.parseColor("#05070D")); background = round(accent, 30)
            setOnClickListener { AppState.confirm?.let { c -> Thread { AppState.runConfirm(c) }.start() } }
        }, LinearLayout.LayoutParams(0, dp(64), 1.4f).apply { leftMargin = dp(8) })
        confirmCard.addView(confirmTitle); confirmCard.addView(confirmHeadline); confirmCard.addView(confirmDetail)
        confirmCard.addView(confirmStatus, LinearLayout.LayoutParams(MATCH, WRAP))
        confirmCard.addView(confirmProgress, LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL })
        confirmCard.addView(confirmButtons, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        root.addView(confirmCard, FrameLayout.LayoutParams(if (land) dp(560) else MATCH, WRAP, Gravity.CENTER).apply {
            setMargins(dp(22), dp(40), dp(22), dp(40))
        })
        shownConfirm = null

        // camera viewfinder
        camLayer = FrameLayout(this).apply { visibility = View.GONE; setBackgroundColor(Color.BLACK) }
        camView = TextureView(this)
        camLayer.addView(camView, FrameLayout.LayoutParams(MATCH, MATCH))
        camLabel = text("", 24f, Color.WHITE).apply {
            gravity = Gravity.CENTER; setPadding(dp(16), dp(12), dp(16), dp(12)); background = round(Color.parseColor("#99000000"), 18)
        }
        camLayer.addView(camLabel, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(60) })
        camCount = text("", 150f, Color.WHITE).apply {
            gravity = Gravity.CENTER; visibility = View.GONE; setShadowLayer(24f, 0f, 0f, Color.BLACK)
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        }
        camLayer.addView(camCount, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        camLayer.setOnClickListener { activeRequest?.let { if (camera != null) focusAndShoot(it) } }
        root.addView(camLayer, FrameLayout.LayoutParams(MATCH, MATCH))

        // PIN pad
        pinLayer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            setBackgroundColor(Color.parseColor("#F205070D")); isClickable = true
        }
        pinLayer.addView(text("PIN", 16f, dim).apply { gravity = Gravity.CENTER; letterSpacing = 0.3f })
        pinDots = text("", 30f, Color.WHITE).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(20)) }
        pinLayer.addView(pinDots, LinearLayout.LayoutParams(MATCH, WRAP))
        val grid = GridLayout(this).apply { columnCount = 3 }
        for (k in listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "✕", "0", "⌫")) {
            grid.addView(Button(this).apply {
                text = k; textSize = 26f; setTextColor(Color.WHITE); background = round(Color.parseColor("#1A2230"), 40)
                setOnClickListener { onPinKey(k) }
            }, GridLayout.LayoutParams().apply { width = dp(84); height = dp(84); setMargins(dp(8), dp(8), dp(8), dp(8)) })
        }
        pinLayer.addView(grid, LinearLayout.LayoutParams(WRAP, WRAP))
        root.addView(pinLayer, FrameLayout.LayoutParams(MATCH, MATCH))

        // shown while the screen is supposed to be dark (until the system timeout blanks the panel)
        blackout = View(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE; isClickable = true }
        root.addView(blackout, FrameLayout.LayoutParams(MATCH, MATCH))
        return root
    }

    private fun talk() = startService(Intent(this, JarvisService::class.java).putExtra("talk", true))
    private fun photo() = startService(Intent(this, JarvisService::class.java).putExtra("photo", true))

    private fun iconButton(icon: Int, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon); setColorFilter(Color.WHITE)
        background = round(Color.parseColor("#661A2230"), 28)
        setOnClickListener { onClick() }
    }

    private fun panel(title: String, body: TextView): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12))
        background = round(panelBg, 18)
        addView(text(title, 12f, dim).apply { letterSpacing = 0.15f })
        addView(body, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
    }

    private fun round(color: Int, radiusDp: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radiusDp).toFloat() }

    private fun text(s: String, sp: Float, color: Int) = TextView(this).apply { text = s; textSize = sp; setTextColor(color) }

    @Suppress("DEPRECATION")
    private fun immersive() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val TAG = "JarvisUi"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
