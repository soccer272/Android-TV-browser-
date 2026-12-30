package tv.couchbrowser.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class Slot(val name: String, val url: String) {
    val isEmpty get() = url.isEmpty()

    companion object {
        val EMPTY = Slot("", "")
    }
}

class Settings(context: Context) {
    private val store = context.getSharedPreferences("browser", Context.MODE_PRIVATE)

    var cursorOn: Boolean
        get() = store.getBoolean("cursor", true)
        set(value) = store.edit { putBoolean("cursor", value) }

    /** Index into the slow, normal and fast speeds. */
    var cursorSpeed: Int
        get() = store.getInt("cursor_speed", 1).coerceIn(0, 2)
        set(value) = store.edit { putInt("cursor_speed", value) }

    var slots: List<Slot>
        get() {
            val saved = store.getString("slots", null) ?: return defaults
            return try {
                val array = JSONArray(saved)
                List(SLOTS) { i ->
                    val item = array.optJSONObject(i) ?: return@List Slot.EMPTY
                    Slot(item.optString("name"), item.optString("url"))
                }
            } catch (_: JSONException) {
                defaults
            }
        }
        set(value) = store.edit {
            val array = JSONArray()
            value.forEach { array.put(JSONObject().put("name", it.name).put("url", it.url)) }
            putString("slots", array.toString())
        }

    fun shieldsOn(site: String?): Boolean = site == null || site !in unshielded()

    fun setShields(site: String, on: Boolean) = store.edit {
        putStringSet("unshielded", if (on) unshielded() - site else unshielded() + site)
    }

    /** The list of sites with blocking off is a trace of what was visited. */
    fun forgetSites() = store.edit { remove("unshielded") }

    private fun unshielded(): Set<String> = store.getStringSet("unshielded", emptySet()).orEmpty()

    private companion object {
        const val SLOTS = 8
        val defaults = listOf(
            Slot("Internet Archive", "https://archive.org/details/movies"),
            Slot("Tubi", "https://tubitv.com"),
            Slot("Pluto TV", "https://pluto.tv"),
            Slot("PBS", "https://www.pbs.org/video"),
            Slot("Red Bull TV", "https://www.redbull.com/int-en/tv"),
            Slot("DuckDuckGo", "https://duckduckgo.com"),
            Slot.EMPTY,
            Slot.EMPTY,
        )
    }
}
