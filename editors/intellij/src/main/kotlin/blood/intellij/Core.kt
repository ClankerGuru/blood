package blood.intellij

import com.intellij.openapi.diagnostic.logger
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BOOLEAN
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.nio.file.Path

/** What a finished command came to: a headline and the first error with its place, if any. */
data class Summary(val headline: String, val message: String, val file: String, val line: Int, val column: Int)

/** A package's name, the folders of its path dependencies, and its manifest with the preview's needs added. */
data class StagedManifest(val name: String, val paths: List<String>, val manifest: String)

/** One argument of a verb, as Blood's own usage line names it: see `Argument` in core/usage.blood. */
data class Argument(
    val verb: String, val shape: String, val flag: String, val value: String, val many: Boolean, val group: Int, val needs: String,
)

/** One test of a finished run: see `Tested` in core/report.blood. */
data class Tested(
    val name: String, val outcome: String, val cached: Boolean, val message: String, val detail: String, val printed: String,
    val file: String, val line: Int, val column: Int,
)

/** One dependency of a package; [source] is worded for people. */
data class Dependency(val name: String, val source: String, val forTests: Boolean)

/** What `blood pkg add` wants allowed first: see `Approval` in core/packages.blood. */
data class Approval(val flags: String, val grants: String, val wants: List<String>, val others: List<String>)

/** The plugin's logic, written in Blood: editors/intellij/core. */
class Core(path: Path) {
    private val library = BloodLibrary(path)
    private val summarize =
        library.function("blood_intellij_summarize", JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val stage = library.function("blood_intellij_stage", JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val addMember =
        library.function("blood_intellij_add_member", JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val stateTypes =
        library.function("blood_intellij_state_types", JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val arguments = library.function("blood_intellij_arguments", JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val tested = library.function("blood_intellij_tested", JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val dependencies = library.function("blood_intellij_dependencies", JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val approval = library.function("blood_intellij_approval", JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val grants =
        library.function("blood_intellij_grants", JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG, JAVA_BOOLEAN, ADDRESS, JAVA_LONG)
    private val isProblem = library.function("blood_intellij_is_problem", JAVA_BOOLEAN, ADDRESS, JAVA_LONG)

    /** Reads the [output] of `blood [verb]`; null when the core cannot. */
    fun summarize(verb: String, exit: Int, output: String): Summary? = Arena.ofConfined().use { arena ->
        val text = arena.text(output)
        val record = library.record(arena) { out, size ->
            summarize.invokeWithArguments(VERBS.indexOf(verb).let { if (it < 0) VERBS.size else it }, exit, text, text.byteSize(), out, size) as Int
        } ?: return null
        val (headline, message, file, line, column) = record.split("\n")
        Summary(headline, message, file, line.toIntOrNull() ?: 0, column.toIntOrNull() ?: 0)
    }

    /** Prepares the text of a package.blood for the preview; null when it is not a package's. */
    fun stage(manifest: String): StagedManifest? = Arena.ofConfined().use { arena ->
        val text = arena.text(manifest)
        val record = library.record(arena) { out, size -> stage.invokeWithArguments(text, text.byteSize(), out, size) as Int } ?: return null
        val lines = record.split("\n")
        val paths = lines.drop(2).take(lines[1].toInt())
        StagedManifest(lines[0], paths, lines.drop(2 + paths.size).joinToString("\n"))
    }

    /** A workspace.blood with the folder [member] added, or null when it is covered already. */
    fun addMember(manifest: String, member: String): String? = Arena.ofConfined().use { arena ->
        val text = arena.text(manifest)
        val folder = arena.text(member)
        library.record(arena) { out, size ->
            addMember.invokeWithArguments(text, text.byteSize(), folder, folder.byteSize(), out, size) as Int
        }
    }

    /** The types that need a Json encoding to carry a view's `Model` over, or null when that cannot be done. */
    fun stateTypes(namespace: String, sources: List<String>): List<String>? = Arena.ofConfined().use { arena ->
        val home = arena.text(namespace)
        val text = arena.text(sources.joinToString("\u0000"))
        library.record(arena) { out, size ->
            stateTypes.invokeWithArguments(home, home.byteSize(), text, text.byteSize(), out, size) as Int
        }?.lines()?.filter(String::isNotEmpty)
    }

    /** The arguments of every verb in the text of `blood --help-all`. */
    fun arguments(help: String): List<Argument> = fields(arguments, help, 7).map { (verb, shape, flag, value, many, group, needs) ->
        Argument(verb, shape, flag, value, many == "1", group.toInt(), needs)
    }

    /** The tests in what `blood test --json` printed; none when it is something else. */
    fun tested(report: String): List<Tested> = fields(tested, report, 9).map {
        Tested(it[0], it[1], it[2] == "1", it[3], it[4], it[5], it[6], it[7].toInt(), it[8].toInt())
    }

    /** The dependencies a package.blood lists. */
    fun dependencies(manifest: String): List<Dependency> = fields(dependencies, manifest, 3).map { (name, source, test) -> Dependency(name, source, test == "1") }

    /**
     * What the [output] of `blood pkg add` asks to be allowed, or null. [name] is the package being added,
     * empty when only its address is known, and [known] the dependencies there are.
     */
    fun approval(output: String, name: String, known: List<String>): Approval? = Arena.ofConfined().use { arena ->
        val text = arena.text(output)
        val names = arena.text((listOf(name) + known).joinToString("\n"))
        val record = library.record(arena) { out, size -> approval.invokeWithArguments(text, text.byteSize(), names, names.byteSize(), out, size) as Int } ?: return null
        val (flags, grants, wants, others) = record.split('\u0000')
        Approval(flags, grants, wants.lines(), others.lines().filter(String::isNotEmpty))
    }

    /** A manifest with [grants], one per line, added; null when they are there already. */
    fun addGrants(manifest: String, grants: String): String? = editGrants(manifest, grants, true)

    /** A manifest without the grants that start at the dependency [name]; null when there are none. */
    fun dropGrants(manifest: String, name: String): String? = editGrants(manifest, name, false)

    private fun editGrants(manifest: String, change: String, add: Boolean): String? = Arena.ofConfined().use { arena ->
        val text = arena.text(manifest)
        val what = arena.text(change)
        library.record(arena) { out, size -> grants.invokeWithArguments(text, text.byteSize(), what, what.byteSize(), add, out, size) as Int }
    }

    // Records of [count] fields, each ended by a NUL.
    private fun fields(function: MethodHandle, input: String, count: Int): List<List<String>> = Arena.ofConfined().use { arena ->
        val text = arena.text(input)
        val record = library.record(arena) { out, size -> function.invokeWithArguments(text, text.byteSize(), out, size) as Int } ?: return emptyList()
        record.split('\u0000').dropLast(1).chunked(count)
    }

    private operator fun <T> List<T>.component6() = this[5]
    private operator fun <T> List<T>.component7() = this[6]

    fun isProblem(line: String): Boolean = Arena.ofConfined().use { arena ->
        val text = arena.text(line)
        isProblem.invokeWithArguments(text, text.byteSize()) as Boolean
    }

    companion object {
        // By wire code; every other verb has the next one.
        private val VERBS = listOf("check", "test", "run")

        /** Null where the library does not load: it is built for Apple silicon only. */
        val shipped: Core? by lazy {
            runCatching { Core(Toolchain.pluginFolder("native").resolve("libblood_intellij.dylib")) }
                .onFailure { logger<Core>().warn("The Blood core did not load", it) }.getOrNull()
        }
    }
}
