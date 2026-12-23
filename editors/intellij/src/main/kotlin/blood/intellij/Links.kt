package blood.intellij

import com.intellij.execution.filters.ConsoleFilterProvider
import com.intellij.execution.filters.Filter
import com.intellij.execution.filters.OpenFileHyperlinkInfo
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile

/** The places in Blood's output: `main.blood:5:12`. */
object Links {
    private val PLACE = Regex("([A-Za-z0-9_./+-]+\\.blood):(\\d+)(?::(\\d+))?")

    data class Link(val range: IntRange, val path: String, val line: Int, val column: Int)

    fun find(line: String): List<Link> = PLACE.findAll(line)
        .map { m -> Link(m.range, m.groupValues[1], m.groupValues[2].toIntOrNull() ?: 1, m.groupValues[3].toIntOrNull() ?: 1) }.toList()

    /** Blood names files from the folder it ran in. */
    fun file(project: Project, path: String): VirtualFile? =
        Toolchain.root(project)?.resolve(path)?.let(LocalFileSystem.getInstance()::findFileByNioFile)
}

/** Makes those places clickable in the Run window. */
class BloodConsoleFilters : ConsoleFilterProvider {
    override fun getDefaultFilters(project: Project): Array<Filter> =
        if (Toolchain.root(project) == null) Filter.EMPTY_ARRAY else arrayOf(PlaceFilter(project))
}

class PlaceFilter(private val project: Project) : Filter, DumbAware {
    override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
        val start = entireLength - line.length
        val items = Links.find(line).mapNotNull { link ->
            val file = Links.file(project, link.path) ?: return@mapNotNull null
            Filter.ResultItem(start + link.range.first, start + link.range.last + 1, OpenFileHyperlinkInfo(project, file, link.line - 1, link.column - 1))
        }
        return if (items.isEmpty()) null else Filter.Result(items)
    }
}
