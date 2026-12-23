package blood.intellij

import com.intellij.execution.ExecutionException
import com.intellij.execution.util.ExecUtil
import java.nio.file.Path
import kotlin.io.path.getLastModifiedTime

/** What the installed `blood` can do, read from its own `--help-all`, so that an update brings its new options along. */
object Usage {
    /** Verbs that run in a run configuration. The others have a place of their own: see [PLACES]. */
    val RUNNABLE = listOf("run", "test", "build", "check", "lint", "bench", "profile", "map", "show", "load")

    /** Where the plugin offers each verb. A test compares this with the installed Blood. */
    val PLACES = mapOf(
        "check" to "Blood window", "test" to "Blood window", "build" to "Blood window", "run" to "Blood window", "lint" to "Blood window",
        "bench" to "Blood window", "profile" to "Blood window", "map" to "Blood window", "show" to "editor menu", "load" to "Blood window",
        "new" to "New Project", "pkg" to "Packages tab", "cache" to "Toolchain tab", "toolchain" to "Toolchain tab",
        "update" to "Toolchain tab", "daemon" to "Toolchain tab", "guide" to "Guide tab", "lsp" to "starts with the first .blood file",
    )

    private data class Known(val blood: Path, val changed: Long, val arguments: List<Argument>)
    @Volatile private var known: Known? = null

    /** All arguments, those of every verb last and with an empty verb. Runs `blood`, so not on the UI thread. */
    fun arguments(): List<Argument> {
        val blood = Toolchain.find() ?: return emptyList()
        val changed = blood.toRealPath().getLastModifiedTime().toMillis()
        known?.takeIf { it.blood == blood && it.changed == changed }?.let { return it.arguments }
        val help = try {
            ExecUtil.execAndGetOutput(Toolchain.command(blood, blood.parent, "--help-all"), 10_000).stdout
        } catch (_: ExecutionException) {
            return emptyList()
        }
        return Core.shipped?.arguments(help).orEmpty().also { if (it.isNotEmpty()) known = Known(blood, changed, it) }
    }

    /** Global options that would change how output is written, which the plugin decides itself. */
    val OURS = setOf("--json", "--color", "--no-color", "--format", "--self-profile-json")
}
