package blood.intellij

import java.nio.file.Path
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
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
        assertEquals("0 lint findings", core.summarize("lint", 0, "ok: 0 lint findings\n")!!.headline)
    }

    @Test fun `the name at the caret`() {
        val text = "std.sys.Stdio.write_out(greet(1))"
        assertEquals("std.sys.Stdio", Sources.nameAt(text, 10))
        assertEquals("std.sys.Stdio.write_out", Sources.nameAt(text, 23))
        assertEquals("greet", Sources.nameAt(text, 24))
        assertEquals(null, Sources.nameAt(text, 30))
        assertEquals(null, Sources.nameAt("", 0))
    }

    @Test fun `topics, packages and versions as this Blood lists them`() {
        val topics = Guide.topics(blood("guide", "list"))
        assertTrue("std" in topics.map { it.first } && topics.size > 10, "$topics")
        val known = AddPackageDialog.known(blood("guide", "packages")).map { it.name }
        assertTrue(known.containsAll(listOf("csv", "http", "http.tls", "ui")), "$known")
        assertTrue(Installed.read(blood("toolchain", "list")).any { it.default })
        assertEquals(listOf(Installed("0.0.18", false, false), Installed("0.0.19", true, true)), Installed.read("  0.0.18\n* 0.0.19 (default)\n"))
    }

    @Test fun `every pkg subcommand is one the Packages tab runs`() {
        val listed = arguments.first { it.verb == "pkg" }.value.split('|').toSet()
        assertEquals(setOf("add", "remove", "update", "lock", "fetch", "why", "info"), listed)
    }

    @Test fun `the Add Package dialog has a control for every option of pkg`() {
        val listed = blood("pkg", "--help").lines().first { it.startsWith("flags: ") }
        val flags = Regex("--[a-z-]+").findAll(listed).map { it.value }.toSet()
        val dialog = File("src/main/kotlin/blood/intellij/AddPackageDialog.kt").readText()
        // Tag, branch and revision are the choices of one box.
        val offered = Regex("\"(--[a-z-]+)\"").findAll(dialog).map { it.groupValues[1] }.toSet() + setOf("--tag", "--branch", "--rev")
        assertEquals(flags, offered)
    }

    @Test fun `grants through the library`() {
        val grant = "Grant { via: [\"http\", \"tls\"], caps: [.Fs] }"
        val asked = core.approval("pkg: authority approval required (no files modified)\n  direct dependency 'http' requires caps: [.Fs]\n    flags:    --caps Fs\n    grants:   $grant\n", "http", emptyList())!!
        assertEquals(Approval("--caps Fs", grant, listOf("direct dependency 'http' requires caps: [.Fs]"), emptyList()), asked)
        val added = core.addGrants("Workspace { members: [\"a\"] }", asked.grants)!!
        assertTrue(grant in added)
        assertTrue("http" !in core.dropGrants(added, "http")!!)
        assertEquals(listOf(Dependency("csv", "Blood", false)), core.dependencies("Package { name: \"a\", deps: [Dep { name: \"csv\", source: .Blood }] }"))
    }
}
