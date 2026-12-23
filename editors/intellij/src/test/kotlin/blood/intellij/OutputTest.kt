package blood.intellij

import kotlin.test.Test
import kotlin.test.assertEquals

class OutputTest {
    @Test
    fun `chunks join into lines`() {
        val output = Output() + "one\ntw" + "o\n" + "three\r\n" + "" + "four"
        assertEquals(listOf("one", "two", "three", "four"), output.lines)
    }

    @Test
    fun `a newline of its own ends the line`() {
        assertEquals(listOf("one", "two", "", "x"), (Output() + "one" + "\n" + "two\n" + "\n" + "x").lines)
    }

    @Test
    fun `old lines are dropped and counted`() {
        val output = (0 until Output.MAX_LINES + 5).fold(Output()) { all, i -> all + "line $i\n" }
        assertEquals(Output.MAX_LINES, output.lines.size)
        assertEquals(5, output.dropped)
        assertEquals("line 5", output.lines.first())
    }
}
