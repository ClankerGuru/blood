package blood.intellij

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.dsl.builder.COLUMNS_MEDIUM
import com.intellij.ui.dsl.builder.bind
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import java.nio.file.Path

/** New > Blood Package: `blood new` in the selected folder, joined to the workspace around it. */
class NewPackageAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) { e.presentation.isEnabledAndVisible = e.project != null && folder(e) != null }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val parent = folder(e) ?: return
        val dialog = NewPackageDialog(project, parent.toNioPath())
        if (dialog.showAndGet()) scaffold(project, parent, parent.toNioPath().resolve(dialog.name), dialog.kind)
    }
}

/** Tools > Blood > Initialize Blood Project: `blood new` in an open project that has none. */
class InitializeAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isEnabledAndVisible = project != null && project.basePath != null && Toolchain.root(project) == null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        initialize(project)
    }
}

/** Asks what the project folder should become, then runs `blood new` in it. */
fun initialize(project: Project) {
    val folder = project.guessProjectDir() ?: return
    val dialog = InitializeDialog(project, folder.toNioPath())
    if (dialog.showAndGet()) scaffold(project, folder, folder.toNioPath(), dialog.kind, dialog.name)
}

private fun folder(e: AnActionEvent): VirtualFile? {
    val at = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: e.getData(LangDataKeys.IDE_VIEW)?.orChooseDirectory?.virtualFile ?: e.project?.guessProjectDir()
    return (if (at?.isDirectory == false) at.parent else at)?.takeIf { it.isInLocalFileSystem }
}

private fun scaffold(project: Project, refresh: VirtualFile, target: Path, kind: Kind, name: String = "") {
    val problem = ProgressManager.getInstance()
        .runProcessWithProgressSynchronously(ThrowableComputable<String?, RuntimeException> { Scaffold.create(target, kind, name) }, "Running blood new", false, project)
    if (problem != null) return Scaffold.report(project, problem)
    VfsUtil.markDirtyAndRefresh(false, true, true, refresh)
    project.guessProjectDir()?.findChild("workspace.blood")?.refresh(false, false)
    project.service<Commands>().refreshRoot()
    VfsUtil.findFile(target.resolve(kind.opens), true)?.let { OpenFileDescriptor(project, it).navigate(true) }
}

private class NewPackageDialog(project: Project, private val parent: Path) : DialogWrapper(project) {
    var name = ""
    var kind = Kind.APPLICATION

    init { title = "New Blood Package"; init() }

    override fun createCenterPanel(): DialogPanel = panel {
        row("Name:") {
            textField().bindText(::name).columns(COLUMNS_MEDIUM).focused()
                .comment("The folder, and the package’s name")
                .validationOnApply {
                    if (it.text.isEmpty()) error("Give the package a name")
                    else if (Scaffold.isBlood(parent.resolve(it.text))) error("${it.text} is a Blood project already")
                    else Scaffold.nameProblem(Scaffold.nameFor(it.text))?.let(::error)
                }
        }
        buttonsGroup {
            row("Create:") { for (k in listOf(Kind.APPLICATION, Kind.LIBRARY)) radioButton(k.label, k) }
        }.bind(::kind)
    }
}

private class InitializeDialog(project: Project, private val folder: Path) : DialogWrapper(project) {
    var name = Scaffold.nameFor(folder.fileName.toString())
    var kind = Kind.APPLICATION

    init { title = "Initialize Blood Project"; init() }

    override fun createCenterPanel(): DialogPanel = panel {
        row { text("Adds a manifest and a first file to ${folder.fileName}. Files that are there stay as they are.") }
        buttonsGroup { row("Create:") { for (k in Kind.entries) radioButton(k.label, k) } }.bind(::kind)
        row("Package name:") {
            textField().bindText(::name).columns(COLUMNS_MEDIUM).comment("Not used for a workspace").validationOnApply { field -> Scaffold.nameProblem(field.text)?.let(::error) }
        }
    }
}

/** New > Blood File: an empty file in the namespace of its folder. */
class NewFileAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) { e.presentation.isEnabledAndVisible = e.project != null && folder(e) != null }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val parent = folder(e) ?: return
        val valid = object : InputValidatorEx {
            override fun getErrorText(text: String): String? = when {
                text.isBlank() -> null
                !FILE.matches(text) -> "Use letters, digits, _ and -"
                parent.findChild(fileName(text)) != null -> "${fileName(text)} exists already"
                else -> null
            }
            override fun checkInput(text: String) = text.isNotBlank() && getErrorText(text) == null
        }
        val name = Messages.showInputDialog(project, "Name:", "New Blood File", null, "", valid) ?: return
        val namespace = namespaceOf(parent)
        val file = WriteCommandAction.writeCommandAction(project).withName("Create ${fileName(name)}").compute<VirtualFile, java.io.IOException> {
            parent.createChildData(this, fileName(name)).also { VfsUtil.saveText(it, if (namespace == null) "" else "namespace $namespace\n\n") }
        }
        OpenFileDescriptor(project, file, file.length.toInt()).navigate(true)
    }

    private fun fileName(text: String) = text.removeSuffix(".blood") + ".blood"

    private companion object {
        val FILE = Regex("[A-Za-z0-9_-]+(\\.blood)?")
        val NAMESPACE = Regex("^\\s*namespace\\s+([A-Za-z0-9_.]+)", RegexOption.MULTILINE)
        val NAME = Regex("\\bname\\s*:\\s*\"([^\"]+)\"")

        /** What the files beside it say; without any, the package's name, which its folders share. */
        fun namespaceOf(folder: VirtualFile): String? {
            folder.children.firstNotNullOfOrNull { f ->
                if (f.extension == "blood") NAMESPACE.find(VfsUtil.loadText(f))?.groupValues?.get(1) else null
            }?.let { return it }
            val root = generateSequence(folder) { it.parent }.firstOrNull { it.findChild("package.blood") != null } ?: return null
            return NAME.find(VfsUtil.loadText(root.findChild("package.blood")!!))?.groupValues?.get(1)
        }
    }
}
