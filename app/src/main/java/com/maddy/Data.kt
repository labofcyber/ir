package com.maddy
import android.content.Context
import org.json.*

data class Command(val device: String, val name: String, val signal: String, val aliases: String)

class Store(c: Context) {
    private val p = c.getSharedPreferences("maddy", Context.MODE_PRIVATE)
    fun get(k: String, d: String = "") = p.getString(k, d) ?: d
    fun set(k: String, v: String) = p.edit().putString(k, v).apply()
    val wake get() = get("wake", "maddy").trim().lowercase().ifEmpty { "maddy" }
    val timeoutMs get() = (get("timeout", "15").toLongOrNull() ?: 15L).coerceIn(5, 600) * 1000
    fun on(k: String) = get(k, "on") == "on"

    fun commands(): List<Command> = parse(get("commands", "[]"))
    fun parse(s: String) = JSONArray(s).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map {
        Command(it.getString("device"), it.getString("name"), it.getString("signal"), it.optString("aliases"))
    } }
    fun export() = get("commands", "[]")
    fun save(list: List<Command>) = set("commands", JSONArray(list.map {
        JSONObject().put("device", it.device).put("name", it.name).put("signal", it.signal).put("aliases", it.aliases)
    }).toString())
    fun find(device: String, name: String) =
        commands().find { it.device.equals(device, true) && it.name.equals(name, true) }
    fun match(text: String) = matchCommands(commands(), text)
}
