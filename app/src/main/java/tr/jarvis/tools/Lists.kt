package tr.jarvis.tools

import android.content.Context
import tr.jarvis.data.JarvisDb
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Renders the full lists Jarvis can show (and keep pinned, live) on screen. */
object Lists {
    val kinds = listOf("notlar", "hatirlatmalar", "alarmlar", "konusmalar")

    fun title(kind: String) = when (kind) {
        "notlar" -> "Notlar"; "hatirlatmalar" -> "Hatırlatmalar"; "alarmlar" -> "Alarmlar"; else -> "Bugünkü konuşmalar"
    }

    fun body(ctx: Context, kind: String): String {
        val db = JarvisDb.get(ctx)
        val tr = Locale("tr", "TR")
        val full = SimpleDateFormat("d MMMM EEEE HH:mm", tr)
        val text = when (kind) {
            "notlar" -> db.notes(200).joinToString("\n\n") { "• " + it.text + "\n   " + SimpleDateFormat("d MMMM HH:mm", tr).format(Date(it.created)) }
            "hatirlatmalar" -> db.openReminders().joinToString("\n") { r ->
                "• " + r.text + "  ·  " + when (r.trigger) {
                    "talk" -> "sonraki konuşmada"; "seen" -> "görünce"
                    else -> if (r.hasTime) full.format(Date(r.due)) else SimpleDateFormat("d MMMM EEEE", tr).format(Date(r.due))
                }
            }
            "alarmlar" -> db.activeAlarms().joinToString("\n") {
                "• " + full.format(Date(it.time)) + (if (it.label.isNotBlank()) "  ·  " + it.label else "") + (if (it.daily) "  (her gün)" else "")
            }
            else -> db.turns(null, System.currentTimeMillis() - 86_400_000, 80).reversed()
                .joinToString("\n") { SimpleDateFormat("HH:mm", tr).format(Date(it.time)) + "  " + it.who + ": " + it.text }
        }
        return text.ifBlank { "Boş." }
    }
}
