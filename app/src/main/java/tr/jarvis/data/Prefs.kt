package tr.jarvis.data

import android.content.Context

/** Small persistent settings Jarvis can change by voice. */
class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    /** Minutes without interaction before the screen turns off (0 = never). */
    var idleMinutes: Int
        get() = sp.getInt("idle_minutes", 15)
        set(v) = sp.edit().putInt("idle_minutes", v).apply()

    /** Turn the screen off when the room is dark. */
    var darkOff: Boolean
        get() = sp.getBoolean("dark_off", true)
        set(v) = sp.edit().putBoolean("dark_off", v).apply()

    /** Fixed brightness 1..100, or -1 for automatic (from the light estimate). */
    var brightness: Int
        get() = sp.getInt("brightness", -1)
        set(v) = sp.edit().putInt("brightness", v).apply()

    /** Estimate ambient light with the front camera every few minutes. */
    var lightSampling: Boolean
        get() = sp.getBoolean("light_sampling", true)
        set(v) = sp.edit().putBoolean("light_sampling", v).apply()

    /** Locked: microphone, camera sampling and voice are off until unlocked on screen. */
    var locked: Boolean
        get() = sp.getBoolean("locked", false)
        set(v) = sp.edit().putBoolean("locked", v).apply()

    /** The pinned card as JSON (title, text, html, live) or null. */
    var pinnedJson: String?
        get() = sp.getString("pinned", null)
        set(v) = sp.edit().putString("pinned", v).apply()

    /** Contacts for mail: lowercase name → address. Defaults: "ben"/"kendim"/"iş" and "icloud" from local.properties. */
    var contacts: Map<String, String>
        get() = runCatching {
            val o = org.json.JSONObject(sp.getString("contacts", "{}"))
            o.keys().asSequence().associateWith { o.getString(it) }
        }.getOrDefault(emptyMap())
        set(v) = sp.edit().putString("contacts", org.json.JSONObject(v).toString()).apply()

    /** Home-screen shortcut buttons: (label, command for Jarvis). */
    var shortcuts: List<Pair<String, String>>
        get() = runCatching {
            val arr = org.json.JSONArray(sp.getString("shortcuts", "[]"))
            (0 until arr.length()).map { arr.getJSONObject(it).let { o -> o.getString("l") to o.getString("c") } }
        }.getOrDefault(emptyList())
        set(v) = sp.edit().putString("shortcuts", org.json.JSONArray(v.map { org.json.JSONObject().put("l", it.first).put("c", it.second) }).toString()).apply()
}
