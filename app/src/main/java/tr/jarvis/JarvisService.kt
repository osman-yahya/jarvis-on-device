package tr.jarvis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import tr.jarvis.alarm.AlarmScheduler
import tr.jarvis.wake.WakeWordEngine

/** Always-on listener: keeps the mic open and runs the wake-word engine on every 80 ms chunk. */
class JarvisService : Service() {
    @Volatile private var running = false
    @Volatile private var generation = 0
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var assistant: Assistant
    private lateinit var screen: tr.jarvis.screen.ScreenController
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIF_ID, buildNotification())
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:listen").apply { acquire() }
        // Wi-Fi power save adds seconds to every TLS handshake on this tablet: keep the radio awake.
        @Suppress("DEPRECATION")
        wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager)
            .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "jarvis:wifi").apply { acquire() }
        screen = tr.jarvis.screen.ScreenController(this) { maybeGreet() }
        AppState.locked = tr.jarvis.data.Prefs(this).locked
        tr.jarvis.data.Prefs(this).pinnedJson?.let { j ->
            runCatching {
                val o = org.json.JSONObject(j)
                AppState.pinned = AppState.Card(o.getString("t"), o.optString("x"),
                    html = o.optString("h").ifEmpty { null }.takeIf { o.has("h") && !o.isNull("h") },
                    live = o.optString("l").ifEmpty { null }.takeIf { o.has("l") && !o.isNull("l") })
            }
        }
        assistant = Assistant(this, onModeChange = { screen.poke() }, onLock = { setLocked(true) })
        screen.start()
        startKnockDetector()
        AlarmScheduler(this).rescheduleAll()
        watchNetwork()
    }

    private var threads = 1
    private var xnnpack = true
    private var gate = true

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        var changed = worker == null
        intent?.let {
            val t = it.getIntExtra("threads", threads); val x = it.getBooleanExtra("xnnpack", xnnpack)
            val g = it.getBooleanExtra("gate", gate)
            if (t != threads || x != xnnpack || g != gate) { threads = t; xnnpack = x; gate = g; changed = true }
        }
        if (changed) startListener()
        // Debug hooks: start a conversation without the wake word, optionally with a typed request.
        intent?.getStringExtra("model")?.let { assistant.model = "models/$it" }
        if (intent?.hasExtra("lock") == true) setLocked(intent.getBooleanExtra("lock", false))
        if (AppState.locked && (intent?.getBooleanExtra("talk", false) == true || intent?.getBooleanExtra("photo", false) == true)) return START_STICKY
        intent?.getLongExtra(EXTRA_REMIND_ID, -1L)?.takeIf { it > 0 }?.let { remind(it) }
        if (intent?.getBooleanExtra("lightprobe", false) == true) Thread {
            val t = SystemClock.elapsedRealtime()
            val l = tr.jarvis.screen.LightSampler().sample(intent.getLongExtra("settle", 1200))
            Log.i(TAG, "lightprobe luma=$l in ${SystemClock.elapsedRealtime() - t} ms")
        }.start()
        intent?.getStringExtra("shortcut_cmd")?.let { cmd ->
            if (assistant.state == Assistant.State.IDLE && !AppState.locked) {
                AppState.touch(); screen.poke()
                assistant.start("[Sistem: kullanıcı ekrandaki '${intent.getStringExtra("shortcut_label")}' kısayoluna dokundu] Şunu hemen yap: $cmd")
            }
        }
        if (intent?.getBooleanExtra("photo", false) == true && assistant.state == Assistant.State.IDLE) {
            AppState.touch(); screen.poke()
            assistant.start("[Sistem: kullanıcı ekrandaki kamera düğmesine bastı] Hemen foto_cek aracını ön kamerayla çağır " +
                "(soru: 'Bu ne? Kısaca tanımla.'). Sonucu kısaca söyle ve ne öğrenmek istediğini sor.")
        }
        if (intent?.getBooleanExtra("talk", false) == true) {
            AppState.touch(); screen.poke()
            assistant.start()
            intent.getStringExtra("text")?.let { t -> Thread { waitReadyAndSend(t) }.start() }
        }
        return START_STICKY
    }

    /** Starts a fresh listener thread; any previous one sees a stale generation and exits. */
    private fun startListener() {
        val gen = ++generation
        worker?.join(5000)
        running = true
        worker = Thread({ listenLoop(gen) }, "jarvis-listen").apply { start() }
    }

    /**
     * Knock-to-wake: once the panel is really off Android ignores touches, so a tap on the glass is
     * picked up by the accelerometer instead (high-pass spike).
     */
    private fun startKnockDetector() {
        val sm = getSystemService(SENSOR_SERVICE) as android.hardware.SensorManager
        val acc = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) ?: return
        val g = FloatArray(3)
        var primed = 0
        var lastKnock = 0L
        sm.registerListener(object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                var m2 = 0f
                for (i in 0..2) { g[i] = 0.85f * g[i] + 0.15f * e.values[i]; val h = e.values[i] - g[i]; m2 += h * h }
                if (primed < 50) { primed++; return }
                val m = kotlin.math.sqrt(m2)
                val now = SystemClock.elapsedRealtime()
                if (m > KNOCK_MS2 && now - lastKnock > 1500) {
                    lastKnock = now
                    Log.i(TAG, "knock %.2f m/s² (screenWanted=%s)".format(m, AppState.screenWanted))
                    if (!AppState.screenWanted) { AppState.physicalTouch(); screen.poke() }
                }
            }
            override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
        }, acc, android.hardware.SensorManager.SENSOR_DELAY_GAME)
    }

    /** Lock: mic off (listen loop stops recording), no voice, no camera sampling. Alarms still ring. */
    private fun setLocked(v: Boolean) {
        if (AppState.locked == v) return
        Log.i(TAG, "locked=$v")
        tr.jarvis.data.Prefs(this).locked = v
        AppState.locked = v
        if (v) { assistant.end(); AppState.card = null }
        AppState.touch()
        AppState.changed(); screen.poke()
    }

    private var lastGreetAt = 0L

    /**
     * Someone is in front of the screen: if there are reminders waiting for today, ask "orada mısın?"
     * and tell them only if the user answers. At most every 2 hours, never at night or mid-conversation.
     */
    private fun maybeGreet() {
        val now = System.currentTimeMillis()
        if (now - lastGreetAt < 10 * 60_000L) return
        if (AppState.locked || !AppState.online || AppState.dark || AppState.alarmRinging || assistant.state != Assistant.State.IDLE) return
        val startOfDay = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val due = tr.jarvis.data.JarvisDb.get(this).dueUnmentioned(now, startOfDay)
        if (due.isEmpty()) return
        // "Gördüğünde hatırlat" may greet again soon after; other reminders at most every 2 hours.
        if (due.none { it.trigger == "seen" } && now - lastGreetAt < 2 * 60 * 60_000L) return
        lastGreetAt = now
        Log.i(TAG, "presence greeting (${due.size} due reminders)")
        assistant.start("[Sistem: ön kamerada birini gördün ve bugün için hatırlatmalar var] Kısa ve doğal biçimde " +
            "'Orada mısın?' diye sor. Kullanıcı cevap verirse vakti gelmiş hatırlatmaları söyle. Cevap vermezse bir şey ekleme.",
            requireReply = true)
    }

    /** A timed reminder is due: Jarvis says it (or shows it if offline / busy). */
    private fun remind(id: Long) {
        val r = tr.jarvis.data.JarvisDb.get(this).reminder(id) ?: return
        if (r.done || AppState.locked) return   // locked: stays pending, said after unlocking
        Log.i(TAG, "reminder $id: speaking")
        if (AppState.online && assistant.state == Assistant.State.IDLE && !AppState.alarmRinging) {
            assistant.start("[Sistem: zamanlı hatırlatma] Şu hatırlatmayı kullanıcıya şimdi doğrudan ve doğal biçimde söyle " +
                "(ör. 'Çayı demleme zamanı geldi.'); 'hatırlatmam gerekiyordu' gibi kendinden bahseden ifadeler kullanma, soru sorma: " +
                "\"${r.text}\" (hatırlatma id ${r.id}).")
        } else {
            AppState.card = AppState.Card("Hatırlatma", r.text)
            AppState.manualOnUntil = System.currentTimeMillis() + 60_000
            screen.poke()
        }
    }

    /** Keeps [AppState.online] in sync: a network with validated internet access. */
    private fun watchNetwork() {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        fun update() {
            val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            val on = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (on != AppState.online) { AppState.online = on; Log.i(TAG, "online=$on"); AppState.changed() }
        }
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = update()
            override fun onLost(network: Network) = update()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = update()
        })
        update()
    }

    private fun waitReadyAndSend(text: String) {
        repeat(300) {
            if (assistant.state == Assistant.State.LISTENING) { assistant.sendDebugText(text); return }
            Thread.sleep(100)
        }
    }

    override fun onDestroy() {
        running = false
        worker?.join(1000)
        assistant.release()
        wakeLock?.release()
        wifiLock?.release()
        super.onDestroy()
    }

    private fun listenLoop(gen: Int) {
        val alive = { running && gen == generation }
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val minBuf = AudioRecord.getMinBufferSize(
            WakeWordEngine.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, WakeWordEngine.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, WakeWordEngine.SAMPLE_RATE * 2 * 3))  // 3 s: absorbs the ~1.2 s backfill burst
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord init failed"); return
        }
        val engine = WakeWordEngine(this, threads = threads, xnnpack = xnnpack, gate = gate)
        Log.i(TAG, "engine threads=$threads xnnpack=$xnnpack gate=$gate")
        var activeChunks = 0
        val stages = DoubleArray(3)
        val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
        val buf = ShortArray(WakeWordEngine.CHUNK)
        var n = 0; var totalMs = 0.0; var maxMs = 0.0; var maxScore = 0f; var peak = 0
        var windowStart = SystemClock.elapsedRealtime()
        val cpuStart = Process.getElapsedCpuTime()
        var cpuWindow = cpuStart
        rec.startRecording()
        Log.i(TAG, "listening")
        try {
            var recording = true
            while (alive()) {
                if (AppState.locked) {
                    if (recording) { rec.stop(); recording = false; AppState.micLevel = 0f; Log.i(TAG, "mic off (locked)") }
                    Thread.sleep(300); continue
                } else if (!recording) {
                    rec.startRecording(); recording = true; engine.reset(); Log.i(TAG, "mic on")
                }
                var got = 0
                while (got < buf.size && alive()) {
                    val r = rec.read(buf, got, buf.size - got)
                    if (r < 0) { Log.e(TAG, "read error $r"); return }
                    got += r
                }
                var sq = 0.0
                for (s in buf) { val v = s.toInt(); val a = kotlin.math.abs(v); if (a > peak) peak = a; sq += (v * v).toDouble() }
                AppState.micLevel = (kotlin.math.sqrt(sq / buf.size) / 3000.0).toFloat().coerceIn(0f, 1f)
                if (assistant.state != Assistant.State.IDLE) {
                    val speaking = assistant.state == Assistant.State.SPEAKING
                    assistant.feedMic(buf)
                    // Barge-in: the speaker's echo never says "Hey Jarvis", so the wake word is a safe interrupt.
                    if (speaking && engine.process(buf) >= THRESHOLD) {
                        Log.i(TAG, "wake word while speaking → interrupt"); engine.reset(); assistant.interrupt()
                    }
                    if (assistant.state == Assistant.State.IDLE) engine.reset()
                    continue
                }
                val t0 = SystemClock.elapsedRealtimeNanos()
                val score = engine.process(buf)
                val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
                for (k in 0..2) stages[k] += engine.stageMs[k]
                if (engine.active) activeChunks++
                n++; totalMs += ms; if (ms > maxMs) maxMs = ms; if (score > maxScore) maxScore = score
                if (score >= THRESHOLD) {
                    Log.i(TAG, "WAKE score=%.3f".format(score))
                    engine.reset()
                    AppState.touch(); screen.poke()
                    val dismiss = AppState.dismissAlarm
                    when {
                        AppState.alarmRinging && dismiss != null -> { Log.i(TAG, "wake word → dismiss alarm"); dismiss() }
                        !AppState.online -> { Log.i(TAG, "wake word while offline"); tr.jarvis.audio.Earcons.error() }
                        else -> assistant.start()
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (now - windowStart >= 10_000 && n > 0) {
                    val cpu = Process.getElapsedCpuTime()
                    Log.i(TAG, "perf chunks=%d avg=%.1fms max=%.1fms load=%.0f%% procCpu=%.0f%% mel=%.1f emb=%.1f kw=%.1f maxScore=%.3f peak=%d active=%d%%".format(
                        java.util.Locale.US, n, totalMs / n, maxMs, 100 * totalMs / (n * 80.0),
                        100.0 * (cpu - cpuWindow) / (now - windowStart),
                        stages[0] / n, stages[1] / n, stages[2] / n, maxScore, peak, 100 * activeChunks / n))
                    activeChunks = 0
                    stages.fill(0.0)
                    n = 0; totalMs = 0.0; maxMs = 0.0; maxScore = 0f; peak = 0
                    windowStart = now; cpuWindow = cpu
                }
            }
        } finally {
            rec.stop(); rec.release(); engine.close(); tone.release()
        }
    }

    private fun buildNotification(): Notification {
        val b = if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Jarvis", NotificationManager.IMPORTANCE_MIN))
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this).setPriority(Notification.PRIORITY_MIN)
        }
        return b.setContentTitle("Jarvis dinliyor")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val TAG = "JarvisWake"
        private const val THRESHOLD = 0.4f
        const val EXTRA_REMIND_ID = "remind_id"
        private const val KNOCK_MS2 = 1.2f
        private const val NOTIF_ID = 1
        private const val CHANNEL = "jarvis"
    }
}
