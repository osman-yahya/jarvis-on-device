package tr.jarvis.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import tr.jarvis.AppState
import tr.jarvis.JarvisService
import tr.jarvis.data.JarvisDb

/** Fires the alarm screen; also re-arms alarms and starts the listener after boot. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> {
                Log.i(TAG, "re-arm on ${intent.action}")
                AlarmScheduler(ctx).rescheduleAll()
                ctx.startService(Intent(ctx, JarvisService::class.java))
            }
            AlarmScheduler.ACTION_REMIND -> {
                val id = intent.getLongExtra(AlarmScheduler.EXTRA_ID, -1)
                Log.i(TAG, "reminder $id due")
                ctx.startService(Intent(ctx, JarvisService::class.java).putExtra(JarvisService.EXTRA_REMIND_ID, id))
            }
            AlarmScheduler.ACTION_FIRE -> {
                val id = intent.getLongExtra(AlarmScheduler.EXTRA_ID, -1)
                val alarm = JarvisDb.get(ctx).alarm(id)
                Log.i(TAG, "alarm $id fired")
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
                @Suppress("DEPRECATION")
                pm.newWakeLock(PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:alarm")
                    .acquire(10_000)
                AlarmScheduler(ctx).onFired(id)
                AppState.changed()
                ctx.startActivity(Intent(ctx, AlarmActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                    .putExtra(AlarmActivity.EXTRA_LABEL, when {
                        alarm?.timer == true && alarm.label.isNotBlank() -> "Süre doldu · " + alarm.label
                        alarm?.timer == true -> "Süre doldu"
                        else -> alarm?.label ?: ""
                    }))
            }
        }
    }

    companion object { private const val TAG = "JarvisAlarm" }
}
