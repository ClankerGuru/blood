package blood.intellij

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Compares the plugin with the `blood` on this machine. */
class UsageTest {
    private val core = Core(Path.of(System.getProperty("blood.core")))
    private fun blood(vararg args: String): String =
        ProcessBuilder(Toolchain.find().toString(), *args).redirectErrorStream(true).start().inputStream.bufferedReader().readText()
    private val arguments by lazy { core.arguments(blood("--help-all")) }

    @Test fun `every verb has a place in the plugin`() =
        assertEquals(Usage.PLACES.keys.sorted(), arguments.map { it.verb }.filter(String::isNotEmpty).distinct().sorted())

    // `blood VERB --help` lists the flags once more, by themselves; test's list is in its usage line only.
    @Test fun `every flag of every runnable verb is read from the usage line`() {
        for (verb in Usage.RUNNABLE) {
            val listed = blood(verb, "--help").lines().firstOrNull { it.startsWith("flags: ") }?.removePrefix("flags: ") ?: continue
            val wanted = listed.split(' ').map { it.substringBefore('=').removeSuffix("...") }.toSet()
            assertEquals(wanted, arguments.filter { it.verb == verb && it.flag.isNotEmpty() }.map { it.flag }.toSet(), verb)
        }
        assertTrue(arguments.count { it.verb == "test" && it.flag.isNotEmpty() } > 25)
    }

    @Test fun `options become a command line`() {
        assertEquals(
            listOf("test", "--guard=underflow", "-k", "a b", "-k", "c", "--seeds", "20", "-x", "app.it works"),
            BloodRun.commandLine("test", linkedMapOf("--guard" to "=underflow", "-k" to "\"a b\" c", "--seeds" to "20"), "\"app.it works\"", "-x", ""),
        )
        assertEquals(listOf("lint", "--fix", "--dry-run"), BloodRun.commandLine("lint", linkedMapOf("--fix" to "", "--fix --dry-run" to ""), "", "", ""))
        assertEquals(listOf("run", "app.main", "--", "x"), BloodRun.commandLine("run", emptyMap(), "app.main", "", "x"))
    }

    @Test fun `what can be run is found with its name`() {
        val text = "/// namespace no\nnamespace app.parts\n\npub fn main() needs { X } {\n    test()\n}\n\ntest \"says \\\"hi\\\"\" { assert true }\npub fn bench_sum(mut b: std.perf.Bencher) -> u64 {\n    1\n}\n    test \"inside\" {}\nfn mainly() {}\n"
        val found = Sources.entries(text)
        assertEquals(listOf("run app.parts.main", "test app.parts.says \"hi\"", "bench app.parts.bench_sum"), found.map { "${it.verb} ${it.name}" })
        assertEquals("pub fn main(", found[0].mark.substring(text))
        assertTrue(text.substring(0, found[0].end).endsWith("}"))
        assertEquals("app.parts", TestNames.suite("app.parts.says \"hi\""))
        assertEquals("", TestNames.suite("request"))
    }

    @Test fun `places in output`() {
        assertEquals(listOf("app/main.blood" to 5, "b.blood" to 7), Links.find("at app/main.blood:5:12 and (b.blood:7)").map { it.path to it.line })
        assertEquals(12, Links.find("  --> lib.blood:12:12").single().column)
        assertEquals(emptyList(), Links.find("main.blood: no line"))
    }

    @Test fun `the report of a real run`() {
        assertEquals(emptyList(), core.tested("ok listed=0"))
        val one = core.tested("{\"choices\":[{\"name\":\"a.b\",\"observation\":{\"stop\":\"Failed\",\"detail\":\"blood failure: no (a.blood:3)\\nmore\"}}]}").single()
        assertEquals(Triple("failed", "a.blood", 3), Triple(one.outcome, one.file, one.line))
        assertNull(core.summarize("map", 0, ""))
    }
}
