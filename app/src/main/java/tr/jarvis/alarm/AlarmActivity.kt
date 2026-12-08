package tr.jarvis.alarm

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import tr.jarvis.AppState

/** Full-screen ringing alarm. Dismiss: tap "Kapat" or say the wake word ("Hey Jarvis"). */
class AlarmActivity : Activity() {
    private val sound = AlarmSound()
    private val main = Handler(Looper.getMainLooper())
    private var label = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
        label = intent.getStringExtra(EXTRA_LABEL).orEmpty()

        val accent = Color.parseColor("#3FD0FF")
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#05070D"))
            setPadding(48, 48, 48, 48)
        }
        root.addView(TextView(this).apply {
            text = "ALARM"; setTextColor(accent); textSize = 22f; letterSpacing = 0.4f; gravity = Gravity.CENTER
        })
        root.addView(TextClock(this).apply {
            format24Hour = "HH:mm"; setTextColor(Color.WHITE); textSize = 96f
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL); gravity = Gravity.CENTER
        })
        if (label.isNotBlank()) root.addView(TextView(this).apply {
            text = label; setTextColor(Color.WHITE); textSize = 28f; gravity = Gravity.CENTER; setPadding(0, 16, 0, 48)
        })
        root.addView(TextView(this).apply {
            text = "Kapatmak için dokun ya da \"Hey Jarvis\" de"
            setTextColor(Color.parseColor("#8899AA")); textSize = 16f; gravity = Gravity.CENTER; setPadding(0, 32, 0, 32)
        })
        root.addView(button("Kapat", accent, Color.parseColor("#05070D")) { dismiss() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 160).apply { setMargins(0, 24, 0, 24) })
        root.addView(button("5 dk ertele", Color.parseColor("#1A2230"), Color.WHITE) {
            AlarmScheduler(this).snooze(5, label); AppState.changed(); dismiss()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 130))
        setContentView(root)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN

        AppState.alarmRinging = true
        AppState.dismissAlarm = { main.post { dismiss() } }
        sound.start()
        main.postDelayed({ dismiss() }, 10 * 60_000L)   // give up after 10 minutes
    }

    private fun button(text: String, bg: Int, fg: Int, onClick: () -> Unit) = Button(this).apply {
        this.text = text; setTextColor(fg); textSize = 24f; isAllCaps = false
        background = GradientDrawable().apply { setColor(bg); cornerRadius = 80f }
        setOnClickListener { onClick() }
    }

    private fun dismiss() {
        sound.stop()
        AppState.alarmRinging = false
        AppState.dismissAlarm = null
        AppState.changed()
        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        sound.stop()
        AppState.alarmRinging = false
        AppState.dismissAlarm = null
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Deprecated("Back does not silence the alarm") override fun onBackPressed() {}

    companion object { const val EXTRA_LABEL = "label" }
}
