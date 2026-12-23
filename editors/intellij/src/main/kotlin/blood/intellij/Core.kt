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

/** The tool window's logic, written in Blood: editors/intellij/core. */
class Core(path: Path) {
    private val library = BloodLibrary(path)
    private val summarize =
        library.function("blood_intellij_summarize", JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val isProblem = library.function("blood_intellij_is_problem", JAVA_BOOLEAN, ADDRESS, JAVA_LONG)

    /** Reads the [output] of `blood [verb]`; null when the core cannot. */
    fun summarize(verb: String, exit: Int, output: String): Summary? = Arena.ofConfined().use { arena ->
        val text = arena.bytes(output)
        var record = arena.allocate(4096)
        fun call() = summarize.invokeWithArguments(
            VERBS.indexOf(verb), exit, text, text.byteSize(), record, record.byteSize(),
        ) as Int
        var size = call()
        if (size > record.byteSize()) { record = arena.allocate(size.toLong()); size = call() }
        if (size == 0 || library.trap() != null) return null
        val (headline, message, file, line, column) = String(record.asSlice(0, size.toLong()).toArray(JAVA_BYTE), Charsets.UTF_8).split("\n")
        Summary(headline, message, file, line.toIntOrNull() ?: 0, column.toIntOrNull() ?: 0)
    }

    fun isProblem(line: String): Boolean = Arena.ofConfined().use { arena ->
        val text = arena.bytes(line)
        isProblem.invokeWithArguments(text, text.byteSize()) as Boolean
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
