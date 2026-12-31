package io.github.odlaver.tepi

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Small, private on-device archive of notifications surfaced to Tepi. */
class InboxHistory(context: Context) {
    data class Entry(val id: String, val app: String, val title: String, val text: String, val at: Long)

    private val sp = context.getSharedPreferences("inbox.history", Context.MODE_PRIVATE)

    fun add(id: String, app: String, title: String, text: String, at: Long) = synchronized(LOCK) {
        val items = read().toMutableList()
        // Updates to one notification replace its previous copy.
        items.removeAll { it.id == id }
        items.add(Entry(id, app, title, text, at))
        save(items.takeLast(MAX))
    }

    fun all(): List<Entry> = synchronized(LOCK) { read().asReversed() }

    fun remove(id: String) = synchronized(LOCK) { save(read().filterNot { it.id == id }) }

    fun clear() = synchronized(LOCK) { save(emptyList()) }

    private fun save(items: List<Entry>) {
        kept = items
        val out = JSONArray()
        items.forEach { out.put(JSONObject().put("id", it.id).put("app", it.app).put("title", it.title).put("text", it.text).put("at", it.at)) }
        sp.edit().putString(DATA, out.toString()).apply()
    }

    // Parsed once; the island reads every frame
    private fun read(): List<Entry> = kept ?: parse().also { kept = it }

    private fun parse(): List<Entry> = try {
        val a = JSONArray(sp.getString(DATA, "[]"))
        List(a.length()) { i -> a.getJSONObject(i).let { Entry(it.optString("id"), it.optString("app"), it.optString("title"), it.optString("text"), it.optLong("at")) } }
            // Codes saved by 2.6.2 go
            .map { if (Otp.find("${it.title}\n${it.text}") == null) it else it.copy(title = "", text = "") }
    } catch (_: Exception) { emptyList() }

    private companion object {
        const val DATA = "entries"
        const val MAX = 120
        val LOCK = Any()
        var kept: List<Entry>? = null
    }
}
