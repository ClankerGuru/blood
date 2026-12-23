package blood.intellij

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Calls the real library. What it makes of Blood's output is tested in core/summary_tests.blood. */
class CoreTest {
    private val core = Core(Path.of(System.getProperty("blood.core")))
    private val refusal = "[check] rejected type_mismatch: expected `i64`, found `str` (hello.wrong) at wrong.blood:5:5 (expr 0)"

    @Test fun `a refusal comes back with its place`() {
        val summary = core.summarize("check", 1, "$refusal\nerror: 1 definition(s) refused\n")!!
        assertEquals(Triple("wrong.blood", 5, 5), Triple(summary.file, summary.line, summary.column))
        assertTrue("expected `i64`" in summary.message, summary.message)
    }

    @Test fun `a record longer than the first buffer still arrives`() {
        val long = refusal.replace("found `str`", "found `" + "x".repeat(9000) + "`")
        assertTrue(core.summarize("check", 1, long)!!.message.length > 9000)
    }

    @Test fun `an unknown command has no summary and empty text is no problem`() {
        assertNull(core.summarize("bench", 0, ""))
        assertFalse(core.isProblem(""))
        assertTrue(core.isProblem(refusal))
    }
}
