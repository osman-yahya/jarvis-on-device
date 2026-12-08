package tr.jarvis.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import tr.jarvis.data.Alarm
import tr.jarvis.data.JarvisDb
import tr.jarvis.ui.MainActivity
import java.util.Calendar

/** Schedules alarms with AlarmManager.setAlarmClock: exact, wakes the device, works offline. */
class AlarmScheduler(private val ctx: Context) {
    private val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val db = JarvisDb.get(ctx)

    fun create(time: Long, hour: Int, minute: Int, label: String, daily: Boolean, timer: Boolean = false): Alarm {
        val a = db.addAlarm(time, hour, minute, label, daily, timer)
        schedule(a)
        return a
    }

    fun cancel(id: Long): Boolean {
        am.cancel(pending(id))
        return db.disableAlarm(id)
    }

    /** Called when an alarm fires: daily ones move to tomorrow, one-shots are disabled. */
    fun onFired(id: Long) {
        val a = db.alarm(id) ?: return
        if (a.daily) {
            val next = nextOccurrence(a.hour, a.minute, after = System.currentTimeMillis() + 60_000)
            db.updateAlarmTime(id, next)
            schedule(a.copy(time = next))
        } else db.disableAlarm(id)
    }

    fun snooze(minutes: Int, label: String) {
        val t = System.currentTimeMillis() + minutes * 60_000L
        val c = Calendar.getInstance().apply { timeInMillis = t }
        create(t, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), label, false)
    }

    /** After boot or app start: re-register everything; ring alarms missed by < 15 min, drop older ones. */
    fun rescheduleAll() {
        val now = System.currentTimeMillis()
        for (a in db.activeAlarms()) {
            when {
                a.time > now -> schedule(a)
                a.daily -> {
                    val next = nextOccurrence(a.hour, a.minute, after = now)
                    db.updateAlarmTime(a.id, next); schedule(a.copy(time = next))
                }
                now - a.time < 15 * 60_000 -> schedule(a.copy(time = now + 2_000))
                else -> db.disableAlarm(a.id)
            }
        }
        for (r in db.openReminders()) if (r.hasTime && r.due > now) scheduleReminder(r.id, r.due)
        Log.i(TAG, "rescheduled ${db.activeAlarms().size} alarms")
    }

    /** Timed reminders: a quiet wake-up at [time]; Jarvis then says the reminder (no alarm screen). */
    fun scheduleReminder(id: Long, time: Long) {
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, reminderPending(id))
        Log.i(TAG, "scheduled reminder $id at $time")
    }

    fun cancelReminder(id: Long) = am.cancel(reminderPending(id))

    private fun reminderPending(id: Long): PendingIntent = PendingIntent.getBroadcast(
        ctx, 100_000 + id.toInt(),
        Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_REMIND).putExtra(EXTRA_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun schedule(a: Alarm) {
        val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(a.time, show), pending(a.id))
        Log.i(TAG, "scheduled alarm ${a.id} at ${a.time}")
    }

    private fun pending(id: Long): PendingIntent = PendingIntent.getBroadcast(
        ctx, id.toInt(),
        Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_FIRE).putExtra(EXTRA_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    companion object {
        private const val TAG = "JarvisAlarm"
        const val ACTION_FIRE = "tr.jarvis.ALARM_FIRE"
        const val ACTION_REMIND = "tr.jarvis.REMIND"
        const val EXTRA_ID = "id"

        /** Next time (strictly after [after]) the clock shows [hour]:[minute]. */
        fun nextOccurrence(hour: Int, minute: Int, after: Long = System.currentTimeMillis()): Long {
            val c = Calendar.getInstance().apply {
                timeInMillis = after
                set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            if (c.timeInMillis <= after) c.add(Calendar.DAY_OF_YEAR, 1)
            return c.timeInMillis
        }
    }
}
