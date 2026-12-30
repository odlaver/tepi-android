package io.github.odlaver.tepi

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Small, private on-device archive of notifications surfaced to Tepi. */
class InboxHistory(context: Context) {
    data class Entry(val id: String, val app: String, val title: String, val text: String, val at: Long)

    private val sp = context.getSharedPreferences("inbox.history", Context.MODE_PRIVATE)

    @Synchronized
    fun add(id: String, app: String, title: String, text: String, at: Long) {
        val items = read()
        // Updates to one notification replace its previous copy.
        items.removeAll { it.id == id }
        items.add(Entry(id, app, title, text, at))
        val out = JSONArray()
        items.takeLast(MAX).forEach { out.put(JSONObject().put("id", it.id).put("app", it.app).put("title", it.title).put("text", it.text).put("at", it.at)) }
        sp.edit().putString(DATA, out.toString()).apply()
    }

    @Synchronized
    fun all(): List<Entry> = read().asReversed()

    @Synchronized
    fun remove(id: String) {
        val items = read().filterNot { it.id == id }
        val out = JSONArray()
        items.forEach { out.put(JSONObject().put("id", it.id).put("app", it.app).put("title", it.title).put("text", it.text).put("at", it.at)) }
        sp.edit().putString(DATA, out.toString()).apply()
    }

    @Synchronized
    fun clear() { sp.edit().remove(DATA).apply() }

    private fun read(): MutableList<Entry> = try {
        val a = JSONArray(sp.getString(DATA, "[]"))
        MutableList(a.length()) { i -> a.getJSONObject(i).let { Entry(it.optString("id"), it.optString("app"), it.optString("title"), it.optString("text"), it.optLong("at")) } }
    } catch (_: Exception) { mutableListOf() }

    private companion object {
        const val DATA = "entries"
        const val MAX = 120
    }
}
