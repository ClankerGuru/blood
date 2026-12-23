package blood.intellij

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import com.intellij.ide.plugins.PluginManager
import com.intellij.openapi.project.Project
import java.nio.file.Path
import kotlin.io.path.isExecutable
import kotlin.io.path.isRegularFile

/** The Blood toolchain on this machine and the Blood project it runs in. */
object Toolchain {
    const val MISSING = "blood was not found on PATH or in ~/.blood/bin"

    /** `blood` on PATH, then where Blood's installer puts it. */
    fun find(): Path? =
        PathEnvironmentVariableUtil.findFirst("blood")
            ?: Path.of(System.getProperty("user.home"), ".blood", "bin", "blood").takeIf { it.isExecutable() }

    /** The project folder when it is a Blood package or workspace; `blood` refuses any other. */
    fun root(project: Project): Path? =
        project.basePath?.let(Path::of)
            ?.takeIf { it.resolve("package.blood").isRegularFile() || it.resolve("workspace.blood").isRegularFile() }

    fun command(blood: Path, root: Path, vararg args: String): GeneralCommandLine =
        GeneralCommandLine(blood.toString(), *args)
            .withWorkingDirectory(root)
            .withCharset(Charsets.UTF_8)

    /** A folder the plugin ships next to its jar. */
    fun pluginFolder(name: String): Path =
        PluginManager.getPluginByClass(Toolchain::class.java)!!.pluginPath.resolve(name)
}
