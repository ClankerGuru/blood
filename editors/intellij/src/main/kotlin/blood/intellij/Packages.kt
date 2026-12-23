package blood.intellij

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.execution.ParametersListUtil
import java.nio.file.Path
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.ListComboBox
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer

/** The dependencies of one package and everything `blood pkg` does with them. */
class Packages(private val project: Project, private val run: Runner) {
    /** The project's packages, by the folder each is in. */
    var folders by mutableStateOf<List<Path>>(emptyList())
        private set
    var chosen by mutableStateOf(0)
    var dependencies by mutableStateOf<List<Dependency>>(emptyList())
        private set
    val folder: Path? get() = folders.getOrNull(chosen)
    private val root = Toolchain.root(project)

    fun label(folder: Path): String = root?.relativize(folder)?.toString()?.ifEmpty { folder.fileName.toString() } ?: folder.toString()

    suspend fun refresh() {
        val root = root ?: return
        val found = readAction {
            val all = ArrayList<Path>()
            ProjectFileIndex.getInstance(project).iterateContent { file ->
                // Blood keeps fetched packages in .blood.
                val path = file.toNioPath()
                if (file.name == "package.blood" && path.startsWith(root) && root.relativize(path).none { it.toString().startsWith(".") }) all.add(path.parent)
                true
            }
            all.sorted()
        }
        if (found != folders) { folders = found; chosen = chosen.coerceIn(0, (found.size - 1).coerceAtLeast(0)) }
        val manifest = folder?.let(::manifest)
        dependencies = readAction { manifest?.let { Core.shipped?.dependencies(Sources.text(it).toString()) }.orEmpty() }
    }

    fun openManifest() { folder?.let(::manifest)?.let { OpenFileDescriptor(project, it).navigate(true) } }

    fun pkg(vararg args: String) = run.start("pkg", *args, folder = folder)

    fun add(args: List<String>) {
        val at = folder ?: return
        run.start("pkg", "add", *args.toTypedArray(), folder = at) { exit, text ->
            val asked = if (exit == 0) null else Core.shipped?.approval(text)
            when {
                asked != null -> {
                    run.say(Phase.FAILED, "${args[0]} asks for permissions")
                    run.next = Next("Review…") { approve(at, args, asked) }
                }
                exit == 0 && "--dry-run" in args -> run.next = Next("Add it") { add(args - "--dry-run") }
            }
        }
    }

    // Only a person may let a package use the network, files or C code.
    private fun approve(at: Path, args: List<String>, asked: Approval) {
        val list = asked.wants.joinToString("\n") { "•  $it" }
        if (!MessageDialogBuilder.okCancel("Allow This for ${args[0]}?", list).yesText("Allow and Add").asWarning().ask(project)) return
        val manifest = grantsManifest(at) ?: return
        val before = Sources.text(manifest).toString()
        if (asked.grants.isNotEmpty()) Core.shipped?.addGrants(before, asked.grants)?.let { write(manifest, it) }
        // The asked-for list holds what was given before too.
        val flags = ParametersListUtil.parse(asked.flags)
        val replaced = flags.filter { it.startsWith("--") }.toSet()
        val kept = ArrayList<String>()
        var i = 0
        while (i < args.size) { if (args[i] == "--caps" && "--caps" in replaced) i += 2 else kept.add(args[i++]) }
        val all = (kept - "--dry-run" + flags).toTypedArray()
        run.start("pkg", "add", *all, folder = at) { exit, _ -> if (exit != 0) write(manifest, before) }
    }

    fun remove(dependency: Dependency) {
        val at = folder ?: return
        if (!MessageDialogBuilder.okCancel("Remove ${dependency.name}?", "It leaves package.blood and package.lock.").yesText("Remove").ask(project)) return
        // Blood refuses while grants name it.
        val manifest = grantsManifest(at)
        val before = manifest?.let { Sources.text(it).toString() }
        val dropped = before?.let { Core.shipped?.dropGrants(it, dependency.name) }
        // Other members may rely on the same grants.
        val shared = manifest?.name == "workspace.blood" && folders.any { it != at && manifest(it)?.let { m -> Core.shipped?.dependencies(Sources.text(m).toString()) }.orEmpty().any { d -> d.name == dependency.name } }
        if (dropped != null && !shared) write(manifest, dropped)
        run.start(*listOfNotNull("pkg", "remove", dependency.name, "--test".takeIf { dependency.forTests }).toTypedArray(), folder = at) { exit, _ ->
            if (exit != 0 && dropped != null && !shared) write(manifest, before)
        }
    }

    private fun manifest(folder: Path): VirtualFile? = LocalFileSystem.getInstance().findFileByNioFile(folder.resolve("package.blood"))

    // Grants belong to the workspace when there is one.
    private fun grantsManifest(at: Path): VirtualFile? =
        root?.resolve("workspace.blood")?.let(LocalFileSystem.getInstance()::findFileByNioFile) ?: manifest(at)

    private fun write(file: VirtualFile, text: String) {
        val document = FileDocumentManager.getInstance().getDocument(file) ?: return
        WriteCommandAction.writeCommandAction(project).withName("Change Grants").run<RuntimeException> { document.setText(text) }
        FileDocumentManager.getInstance().saveDocument(document)
    }
}

@Composable
internal fun PackagesTab(project: Project, run: Runner) {
    val root = project.service<Commands>().root
    val packages = remember(root) { Packages(project, run) }
    LaunchedEffect(run.phase, packages.chosen, root) { packages.refresh() }
    val quiet = JewelTheme.globalColors.text.info
    val idle = run.phase != Phase.RUNNING
    Tab {
        if (packages.folders.isEmpty()) {
            Text("The project has no package.blood", color = quiet)
            return@Tab
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (packages.folders.size > 1) ListComboBox(packages.folders.map(packages::label), packages.chosen, { packages.chosen = it }, Modifier.width(180.dp))
            else Text(packages.label(packages.folders[0]))
            Link("package.blood", onClick = packages::openManifest)
        }
        Actions {
            DefaultButton(onClick = { AddPackageDialog.ask(project, packages.folder!!)?.let(packages::add) }, enabled = idle) { Text("Add…") }
            OutlinedButton(onClick = {
                run.start("pkg", "update", "--dry-run", folder = packages.folder) { exit, text ->
                    if (exit == 0 && "unchanged" !in text) run.next = Next("Update") { packages.pkg("update") }
                }
            }, enabled = idle) { Text("Update…") }
            OutlinedButton(onClick = { packages.pkg("lock") }, enabled = idle) { Text("Lock") }
            OutlinedButton(onClick = { packages.pkg("fetch") }, enabled = idle) { Text("Fetch") }
            if (!idle) OutlinedButton(onClick = run::stop) { Text("Stop") }
        }
        if (packages.dependencies.isEmpty()) Text("No dependencies", color = quiet)
        else VerticallyScrollableContainer(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
            Column(Modifier.padding(end = 12.dp), Arrangement.spacedBy(8.dp)) {
                for (one in packages.dependencies) Column {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                        Text(one.name)
                        Text(one.source + if (one.forTests) ", for tests" else "", color = quiet)
                    }
                    Actions {
                        Link("Info", onClick = { packages.pkg("info", one.name) }, enabled = idle)
                        Link("Why", onClick = { packages.pkg("why", one.name) }, enabled = idle)
                        Link("Update", onClick = { packages.pkg("update", one.name) }, enabled = idle)
                        Link("Remove…", onClick = { packages.remove(one) }, enabled = idle)
                    }
                }
            }
        }
        Result(project, run)
    }
}
