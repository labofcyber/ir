package com.maddy
import org.junit.Assert.*
import org.junit.Test

class LogicTest {
    private val list = listOf(Command("Bedroom Fan", "Turn on fan", "NEC,F300,96", "fan on"),
        Command("Hall Fan", "Turn on fan", "NEC,F300,11", ""))
    @Test fun matching() {
        assertEquals(1, matchCommands(list, "Fan on!").size)
        assertEquals(2, matchCommands(list, "turn on fan").size)
        assertTrue(matchCommands(list, "open door").isEmpty())
        assertTrue(matchCommands(list, "").isEmpty())
    }
    @Test fun scenes() {
        assertEquals(listOf("NEC,F300,96"), steps("NEC,F300,96"))
        assertEquals(listOf("A", "B"), steps("A; B;"))
    }
    @Test fun builtins() { assertTrue(isGoodbye("Goodbye.")); assertTrue(isTimeQuestion("What's the time?")) }
}
