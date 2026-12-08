package tr.jarvis.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Locale

data class Note(val id: Long, val text: String, val created: Long)

/** Something to bring up on/after [due]. [hasTime] = also announce at that exact time. */
data class Reminder(
    val id: Long,
    val text: String,
    val due: Long,
    val hasTime: Boolean,
    val done: Boolean,
    val lastMentioned: Long,
    /** "time" (date/time), "talk" (next conversation), "seen" (next time the user is seen or talks). */
    val trigger: String = "time",
)

/** One line of a conversation, kept on the device so Jarvis (and debugging) can look back. */
data class Turn(val time: Long, val who: String, val text: String)

/** [daily] alarms repeat every day at [hour]:[minute]; [time] is always the next ring time. */
data class Alarm(
    val id: Long,
    val time: Long,
    val hour: Int,
    val minute: Int,
    val label: String,
    val daily: Boolean,
    val enabled: Boolean,
    /** Countdown timers ("10 dakika sayaç") are alarms shown as a live countdown on screen. */
    val timer: Boolean = false,
)

/** On-device storage for notes and alarms (plain SQLite, no extra libraries). */
class JarvisDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "jarvis.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, created INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE alarms (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, hour INTEGER NOT NULL, " +
                "minute INTEGER NOT NULL, label TEXT NOT NULL DEFAULT '', daily INTEGER NOT NULL DEFAULT 0, " +
                "enabled INTEGER NOT NULL DEFAULT 1)")
        createReminders(db)
        upgradeTo3(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createReminders(db)
        if (oldVersion < 3) upgradeTo3(db)
    }

    private fun upgradeTo3(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE reminders ADD COLUMN trigger TEXT NOT NULL DEFAULT 'time'")
        db.execSQL("ALTER TABLE alarms ADD COLUMN timer INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE TABLE turns (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, who TEXT NOT NULL, text TEXT NOT NULL)")
    }

    // --- conversation log ---

    fun addTurn(who: String, text: String, time: Long = System.currentTimeMillis()) {
        writableDatabase.insert("turns", null, ContentValues().apply { put("time", time); put("who", who); put("text", text) })
        // keep 60 days
        writableDatabase.delete("turns", "time < ?", arrayOf((time - 60L * 86_400_000).toString()))
    }

    /** Most recent first; optional case-insensitive text filter and time window. */
    fun turns(query: String?, since: Long, limit: Int): List<Turn> {
        val tr = Locale("tr", "TR")
        val all = readableDatabase.rawQuery("SELECT time, who, text FROM turns WHERE time >= ? ORDER BY time DESC LIMIT 2000",
            arrayOf(since.toString())).use { c -> buildList { while (c.moveToNext()) add(Turn(c.getLong(0), c.getString(1), c.getString(2))) } }
        val q = query?.lowercase(tr)?.trim().orEmpty()
        return (if (q.isEmpty()) all else all.filter { it.text.lowercase(tr).contains(q) }).take(limit)
    }

    private fun createReminders(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE reminders (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, due INTEGER NOT NULL, " +
            "has_time INTEGER NOT NULL DEFAULT 0, done INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL, " +
            "last_mentioned INTEGER NOT NULL DEFAULT 0)")
    }

    // --- reminders ---

    fun addReminder(text: String, due: Long, hasTime: Boolean, trigger: String = "time"): Reminder {
        val id = writableDatabase.insert("reminders", null, ContentValues().apply {
            put("text", text); put("due", due); put("has_time", if (hasTime) 1 else 0)
            put("created", System.currentTimeMillis()); put("trigger", trigger)
        })
        return Reminder(id, text, due, hasTime, false, 0, trigger)
    }

    fun reminder(id: Long): Reminder? = remindersWhere("id = ?", arrayOf(id.toString())).firstOrNull()

    /** Not done, ordered by due time. */
    fun openReminders(): List<Reminder> = remindersWhere("done = 0", null)

    /** Due (due <= now), not done, and not yet mentioned since [sinceMs]. Timed ones are announced at their time instead. */
    fun dueUnmentioned(now: Long, sinceMs: Long): List<Reminder> =
        remindersWhere("done = 0 AND due <= ? AND last_mentioned < ?", arrayOf(now.toString(), sinceMs.toString()))

    /** "Next time you see me": the only kind a face sighting announces on its own. */
    fun seenReminders(now: Long): List<Reminder> = remindersWhere("done = 0 AND trigger = 'seen' AND due <= ?", arrayOf(now.toString()))

    /** Once Jarvis has said a reminder it counts as delivered (done), so it is not repeated on later days. */
    fun markMentioned(ids: Collection<Long>, at: Long) {
        for (id in ids) writableDatabase.update("reminders", ContentValues().apply { put("last_mentioned", at); put("done", 1) },
            "id = ?", arrayOf(id.toString()))
    }

    fun completeReminder(id: Long): Boolean =
        writableDatabase.update("reminders", ContentValues().apply { put("done", 1) }, "id = ? AND done = 0", arrayOf(id.toString())) > 0

    fun deleteReminder(id: Long): Boolean = writableDatabase.delete("reminders", "id = ?", arrayOf(id.toString())) > 0

    private fun remindersWhere(where: String, args: Array<String>?): List<Reminder> =
        readableDatabase.query("reminders", arrayOf("id", "text", "due", "has_time", "done", "last_mentioned", "trigger"),
            where, args, null, null, "due ASC").use { c ->
            buildList {
                while (c.moveToNext()) add(Reminder(c.getLong(0), c.getString(1), c.getLong(2), c.getInt(3) == 1,
                    c.getInt(4) == 1, c.getLong(5), c.getString(6)))
            }
        }

    // --- notes ---

    fun addNote(text: String): Note {
        val now = System.currentTimeMillis()
        val id = writableDatabase.insert("notes", null, ContentValues().apply {
            put("text", text); put("created", now)
        })
        return Note(id, text, now)
    }

    fun notes(limit: Int = 50): List<Note> =
        readableDatabase.rawQuery("SELECT id, text, created FROM notes ORDER BY created DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            buildList { while (c.moveToNext()) add(Note(c.getLong(0), c.getString(1), c.getLong(2))) }
        }

    /** Turkish-aware, case-insensitive search: notes containing any query word, best matches first. */
    fun searchNotes(query: String): List<Note> {
        val tr = Locale("tr", "TR")
        val words = query.lowercase(tr).split(Regex("\\s+")).filter { it.length >= 2 }
        if (words.isEmpty()) return emptyList()
        return notes(1000)
            .map { n -> n to words.count { n.text.lowercase(tr).contains(it) } }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Note, Int>> { it.second }.thenByDescending { it.first.created })
            .map { it.first }
    }

    fun deleteNote(id: Long): Boolean = writableDatabase.delete("notes", "id = ?", arrayOf(id.toString())) > 0

    // --- alarms ---

    fun addAlarm(time: Long, hour: Int, minute: Int, label: String, daily: Boolean, timer: Boolean = false): Alarm {
        val id = writableDatabase.insert("alarms", null, ContentValues().apply {
            put("time", time); put("hour", hour); put("minute", minute)
            put("label", label); put("daily", if (daily) 1 else 0); put("enabled", 1); put("timer", if (timer) 1 else 0)
        })
        return Alarm(id, time, hour, minute, label, daily, true, timer)
    }

    fun alarm(id: Long): Alarm? = alarmsWhere("id = ?", arrayOf(id.toString())).firstOrNull()

    fun activeAlarms(): List<Alarm> = alarmsWhere("enabled = 1", null)

    fun updateAlarmTime(id: Long, time: Long) {
        writableDatabase.update("alarms", ContentValues().apply { put("time", time) }, "id = ?", arrayOf(id.toString()))
    }

    fun disableAlarm(id: Long): Boolean =
        writableDatabase.update("alarms", ContentValues().apply { put("enabled", 0) }, "id = ? AND enabled = 1", arrayOf(id.toString())) > 0

    private fun alarmsWhere(where: String, args: Array<String>?): List<Alarm> =
        readableDatabase.query("alarms", arrayOf("id", "time", "hour", "minute", "label", "daily", "enabled", "timer"),
            where, args, null, null, "time ASC").use { c ->
            buildList {
                while (c.moveToNext()) add(Alarm(c.getLong(0), c.getLong(1), c.getInt(2), c.getInt(3),
                    c.getString(4), c.getInt(5) == 1, c.getInt(6) == 1, c.getInt(7) == 1))
            }
        }

    companion object {
        @Volatile private var instance: JarvisDb? = null
        fun get(ctx: Context): JarvisDb = instance ?: synchronized(this) {
            instance ?: JarvisDb(ctx.applicationContext).also { instance = it }
        }
    }
}
