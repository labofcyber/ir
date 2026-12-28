package com.maddy

fun normalize(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N} ]"), "").trim()

/** Offline match: exact command name or alias. Returns every hit so ambiguity can be asked about. */
fun matchCommands(list: List<Command>, text: String): List<Command> {
    val t = normalize(text)
    if (t.isEmpty()) return emptyList()
    return list.filter { c -> (c.aliases.split(",") + c.name + "${c.name} ${c.device}").any { normalize(it) == t } }
}

fun isGoodbye(text: String) = normalize(text) in setOf("stop", "goodbye", "bye", "go to sleep", "bye maddy")
fun isTimeQuestion(text: String) = normalize(text) in setOf("what time is it", "whats the time", "what is the time")

/** A scene is several signals separated by ';'. */
fun steps(signal: String) = if (';' in signal) signal.split(';').map { it.trim() }.filter { it.isNotEmpty() } else listOf(signal)
