package blood.intellij

import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile

/** Something in a file that Blood can run: `fn main`, a test or a benchmark. [verb] is what runs it. */
data class Entry(val verb: String, val name: String, val label: String, val mark: TextRange, val end: Int)

/** Finds what can be run in Blood source. The names are what `blood run`, `test` and `bench` take. */
object Sources {
    private val NAMESPACE = Regex("^\\s*namespace\\s+([A-Za-z0-9_.]+)", RegexOption.MULTILINE)
    private val ENTRY = Regex("^(?:(?:pub |priv )?fn (main|bench_[A-Za-z0-9_]+)\\s*\\(|test\\s+\"((?:[^\"\\\\]|\\\\.)*)\")", RegexOption.MULTILINE)

    fun namespace(text: CharSequence): String? = NAMESPACE.find(text)?.groupValues?.get(1)

    fun entries(text: CharSequence): List<Entry> {
        val namespace = namespace(text) ?: return emptyList()
        return ENTRY.findAll(text).map { m ->
            val function = m.groupValues[1]
            val test = m.groupValues[2].replace("\\\"", "\"").replace("\\\\", "\\")
            val verb = when { function == "main" -> "run"; function.isNotEmpty() -> "bench"; else -> "test" }
            val label = function.ifEmpty { test }
            // Blood's formatter puts the closing brace of a top-level item at the start of its line.
            val close = text.indexOf("\n}", m.range.last).let { if (it < 0) text.length else it + 2 }
            val line = text.indexOf('\n', m.range.last).let { if (it < 0) text.length else it }
            Entry(verb, "$namespace.$label", label, TextRange(m.range.first, m.range.last + 1), if (text.substring(m.range.last, line).trimEnd().endsWith("}")) line else close)
        }.toList()
    }

    /** The name at [offset], with what stands before it: `std.sys.Stdio` for a caret in `Stdio`. */
    fun nameAt(text: CharSequence, offset: Int): String? {
        fun word(i: Int) = i in text.indices && (text[i].isLetterOrDigit() || text[i] == '_')
        var end = offset
        while (word(end)) end++
        var start = offset
        while (word(start - 1) || (start > 0 && text[start - 1] == '.' && word(start - 2))) start--
        return text.substring(start, end).trim('.').takeIf { it.isNotEmpty() && !it[0].isDigit() }
    }

    fun text(file: VirtualFile): CharSequence = FileDocumentManager.getInstance().getCachedDocument(file)?.immutableCharSequence ?: VfsUtil.loadText(file)

    /** The file and place of the test called [name], as Blood reports it. Needs read access. */
    fun test(project: Project, name: String): Pair<VirtualFile, Int>? {
        var found: Pair<VirtualFile, Int>? = null
        ProjectFileIndex.getInstance(project).iterateContent { file ->
            if (!file.isDirectory && file.extension == "blood") {
                val text = text(file)
                if (namespace(text)?.let { name.startsWith("$it.") } == true) {
                    entries(text).firstOrNull { it.verb == "test" && it.name == name }?.let { found = file to it.mark.startOffset }
                }
            }
            found == null
        }
        return found
    }
}
