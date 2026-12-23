package blood.intellij

import com.intellij.openapi.diagnostic.logger
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BOOLEAN
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.nio.file.Path

/** What a finished command came to: a headline and the first error with its place, if any. */
data class Summary(val headline: String, val message: String, val file: String, val line: Int, val column: Int)

/** A package's name, the folders of its path dependencies, and its manifest with the preview's needs added. */
data class StagedManifest(val name: String, val paths: List<String>, val manifest: String)

/** The plugin's logic, written in Blood: editors/intellij/core. */
class Core(path: Path) {
    private val library = BloodLibrary(path)
    private val summarize =
        library.function("blood_intellij_summarize", JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val stage = library.function("blood_intellij_stage", JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val isProblem = library.function("blood_intellij_is_problem", JAVA_BOOLEAN, ADDRESS, JAVA_LONG)

    /** Reads the [output] of `blood [verb]`; null when the core cannot. */
    fun summarize(verb: String, exit: Int, output: String): Summary? = Arena.ofConfined().use { arena ->
        val text = arena.bytes(output)
        val record = arena.record { out, size ->
            summarize.invokeWithArguments(VERBS.indexOf(verb), exit, text, text.byteSize(), out, size) as Int
        } ?: return null
        val (headline, message, file, line, column) = record.split("\n")
        Summary(headline, message, file, line.toIntOrNull() ?: 0, column.toIntOrNull() ?: 0)
    }

    /** Prepares the text of a package.blood for the preview; null when it is not a package's. */
    fun stage(manifest: String): StagedManifest? = Arena.ofConfined().use { arena ->
        val text = arena.bytes(manifest)
        val record = arena.record { out, size -> stage.invokeWithArguments(text, text.byteSize(), out, size) as Int } ?: return null
        val lines = record.split("\n")
        val paths = lines.drop(2).take(lines[1].toInt())
        StagedManifest(lines[0], paths, lines.drop(2 + paths.size).joinToString("\n"))
    }

    fun isProblem(line: String): Boolean = Arena.ofConfined().use { arena ->
        val text = arena.bytes(line)
        isProblem.invokeWithArguments(text, text.byteSize()) as Boolean
    }

    /** Calls [fill], again with more room when its answer did not fit; null when it answered 0 or trapped. */
    private fun Arena.record(fill: (MemorySegment, Long) -> Int): String? {
        var out = allocate(4096)
        var size = fill(out, out.byteSize())
        if (size > out.byteSize()) { out = allocate(size.toLong()); size = fill(out, out.byteSize()) }
        if (size == 0 || library.trap() != null) return null
        return String(out.asSlice(0, size.toLong()).toArray(JAVA_BYTE), Charsets.UTF_8)
    }

    private fun Arena.bytes(text: String): MemorySegment = text.toByteArray().let { bytes ->
        allocate(bytes.size.toLong().coerceAtLeast(1)).asSlice(0, bytes.size.toLong()).also { it.copyFrom(MemorySegment.ofArray(bytes)) }
    }

    companion object {
        private val VERBS = listOf("check", "test", "run")

        /** Null where the library does not load: it is built for Apple silicon only. */
        val shipped: Core? by lazy {
            runCatching { Core(Toolchain.pluginFolder("native").resolve("libblood_intellij.dylib")) }
                .onFailure { logger<Core>().warn("The Blood core did not load", it) }.getOrNull()
        }
    }
}
