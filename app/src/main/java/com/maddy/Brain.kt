package com.maddy
import kotlinx.coroutines.*
import org.json.*
import java.net.*

/** Gemini generateContent with the control_device tool. The key is sent in a header only. */
class Brain(private val store: Store, private val control: suspend (String, String) -> String) {
    private val history = mutableListOf<JSONObject>()
    fun reset() = history.clear()
    private fun obj(vararg p: Pair<String, Any>) = JSONObject().apply { p.forEach { put(it.first, it.second) } }
    private fun arr(vararg v: Any) = JSONArray().apply { v.forEach { put(it) } }

    suspend fun ask(text: String): String {
        if (store.get("key").isBlank()) return "Add your Gemini API key in Settings."
        val start = history.size
        history += obj("role" to "user", "parts" to arr(obj("text" to text)))
        try {
            repeat(5) {
                val content = withContext(Dispatchers.IO) { call() }
                history += content // kept unchanged so thought signatures survive
                val parts = content.getJSONArray("parts")
                val all = (0 until parts.length()).map { parts.getJSONObject(it) }
                val calls = all.mapNotNull { it.optJSONObject("functionCall") }
                if (calls.isEmpty())
                    return all.filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }
                val replies = JSONArray()
                for (c in calls) {
                    val a = c.optJSONObject("args") ?: JSONObject()
                    val result = control(a.optString("device_name"), a.optString("command_name"))
                    val r = obj("name" to c.getString("name"), "response" to obj("result" to result))
                    if (c.has("id")) r.put("id", c.getString("id"))
                    replies.put(obj("functionResponse" to r))
                }
                history += obj("role" to "user", "parts" to replies)
            }
            return "I stopped after too many device actions."
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            while (history.size > start) history.removeAt(history.lastIndex)
            return "I couldn't reach Gemini. ${e.message.orEmpty().take(120)} Exact saved commands still work offline."
        }
    }

    private fun call(): JSONObject {
        val devices = store.commands().joinToString("\n") { "${it.device} | ${it.name} | ${it.aliases}" }
        val system = "You are MADDY, a friendly voice assistant. Reply briefly in plain spoken language (${store.get("lang", "en-IN")}). " +
            "Control appliances only with control_device, using exact names from this list (device | command | aliases):\n$devices\n" +
            "If several devices could match, ask which one. If nothing matches, say: Sorry, that command is not configured. " +
            "Claim success only if the tool result says Sent."
        val str = obj("type" to "STRING")
        val tool = obj("name" to "control_device", "description" to "Send a saved IR command",
            "parameters" to obj("type" to "OBJECT", "properties" to obj("device_name" to str, "command_name" to str),
                "required" to arr("device_name", "command_name")))
        val body = obj("systemInstruction" to obj("parts" to arr(obj("text" to system))),
            "contents" to JSONArray(history), "tools" to arr(obj("functionDeclarations" to arr(tool))))
        val con = URL("https://generativelanguage.googleapis.com/v1beta/models/${store.get("model", "gemini-3.8-flash")}:generateContent")
            .openConnection() as HttpURLConnection
        con.requestMethod = "POST"; con.doOutput = true; con.connectTimeout = 10000; con.readTimeout = 45000
        con.setRequestProperty("Content-Type", "application/json")
        con.setRequestProperty("x-goog-api-key", store.get("key"))
        con.outputStream.use { it.write(body.toString().toByteArray()) }
        if (con.responseCode != 200) error("Error ${con.responseCode}.")
        return JSONObject(con.inputStream.bufferedReader().readText())
            .getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
    }
}
