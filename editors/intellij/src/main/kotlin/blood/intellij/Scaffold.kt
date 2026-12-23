package blood.intellij

import com.intellij.execution.ExecutionException
import com.intellij.execution.util.ExecUtil
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.io.path.writeText

/** What `blood new` makes. [flag] is what tells it so, [opens] the file to start in. */
enum class Kind(val label: String, val flag: String?, val opens: String) {
    APPLICATION("Application", null, "main.blood"),
    LIBRARY("Library", "--lib", "lib.blood"),
    WORKSPACE("Workspace", "--workspace", "workspace.blood"),
}

/** Makes Blood packages and workspaces with `blood new`. Nothing here may run on the UI thread. */
object Scaffold {
    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*")

    /** Why [name] cannot be a package's, or null. Blood refuses a few more, such as its keywords, and then says so. */
    fun nameProblem(name: String): String? =
        if (NAME.matches(name)) null else "Use letters, digits and _, starting with a letter; dots separate parts"

    /** The name `blood new` takes from a folder. */
    fun nameFor(folder: String): String = folder.replace('-', '_')

    /**
     * Runs `blood new` for [folder], which may exist but must hold no Blood project. A package inside
     * a workspace also joins its members. Returns why it failed, or null.
     */
    fun create(folder: Path, kind: Kind, name: String = ""): String? {
        val blood = Toolchain.find() ?: return Toolchain.MISSING
        // An absolute path would put the user's folders into the generated files' messages.
        val parent = folder.toAbsolutePath().parent ?: return "$folder is not a folder for a project"
        val args = listOfNotNull("new", folder.fileName.toString(), kind.flag) + if (name.isEmpty() || kind == Kind.WORKSPACE) emptyList() else listOf("--name", name)
        try {
            parent.createDirectories()
            val done = ExecUtil.execAndGetOutput(Toolchain.command(blood, parent, *args.toTypedArray()), 30_000)
            if (done.isTimeout) return "blood new did not finish"
            if (done.exitCode != 0) return done.stderr.ifBlank { done.stdout }.trim().removePrefix("error: ")
            if (kind != Kind.WORKSPACE) join(folder.toAbsolutePath())
        } catch (e: ExecutionException) {
            return e.message ?: "blood did not start"
        } catch (e: java.io.IOException) {
            return e.toString()
        }
        return null
    }

    // `blood new` leaves the workspace's list to the user.
    private fun join(folder: Path) {
        val root = generateSequence(folder.parent) { it.parent }.firstOrNull { it.resolve("workspace.blood").isRegularFile() } ?: return
        val manifest = root.resolve("workspace.blood")
        val member = folder.relativeTo(root).invariantSeparatorsPathString
        Core.shipped?.addMember(manifest.readText(), member)?.let(manifest::writeText)
    }

    /** Whether [folder] is a Blood package or workspace already. */
    fun isBlood(folder: Path) = folder.resolve("package.blood").exists() || folder.resolve("workspace.blood").exists()

    fun report(project: Project, problem: String) =
        NotificationGroupManager.getInstance().getNotificationGroup("Blood").createNotification("Blood", problem, NotificationType.ERROR).notify(project)
}
