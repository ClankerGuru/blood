package blood.intellij

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import java.util.function.Function
import javax.swing.JComponent

/** The Blood menus of the editor and the Project view, there for Blood files and folders only. */
class BloodGroup : DefaultActionGroup(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT
    override fun update(e: AnActionEvent) { e.presentation.isEnabledAndVisible = subject(e) != null }
}

/** The file or folder an action is about, named from the project folder. */
private fun subject(e: AnActionEvent): String? {
    val project = e.project ?: return null
    val root = Toolchain.root(project) ?: return null
    val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return null
    if (!file.isDirectory && file.extension != "blood") return null
    return relative(root, file)?.ifEmpty { "." }
}

/** Runs one command on the selected file or folder and shows it in the Code tab. */
abstract class OnFile(private vararg val args: String) : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT
    override fun update(e: AnActionEvent) { e.presentation.isEnabledAndVisible = subject(e) != null }
    override fun actionPerformed(e: AnActionEvent) {
        // `map .` lists the standard library too; without a path it is the project alone.
        val at = subject(e) ?: return
        e.project?.service<Commands>()?.show(*args, *if (at == "." && args[0] == "map") emptyArray() else arrayOf(at))
    }
}

class CheckFile : OnFile("check")
class LintFile : OnFile("lint")
class OutlineFile : OnFile("map", "--outline", "--sig")

/** Runs `blood show` on the name at the caret. */
abstract class OnName(private vararg val args: String) : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) { e.presentation.isEnabledAndVisible = subject(e) != null && name(e) != null }

    override fun actionPerformed(e: AnActionEvent) {
        val commands = e.project?.service<Commands>() ?: return
        val name = name(e) ?: return
        // Several packages may have the name: this file's own comes first.
        val own = e.getData(CommonDataKeys.EDITOR)?.document?.immutableCharSequence?.let(Sources::namespace)
        if (own == null || name.startsWith("$own.")) return commands.show("show", *args, name)
        commands.show("show", *args, "$own.$name") { exit, text ->
            if (exit != 0 && "not found" in text) commands.code.start("show", *args, name)
        }
    }

    private fun name(e: AnActionEvent): String? {
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return null
        return Sources.nameAt(editor.document.immutableCharSequence, editor.caretModel.offset)
    }
}

class ShowSource : OnName()
class ShowDocs : OnName("--sig", "--docs")
class ShowCallers : OnName("--callers", "--kind", "all")
class ShowExpanded : OnName("--expanded")

/** Offers `blood new` over a Blood file that belongs to no package, and the Packages tab over a manifest. */
class BloodBanner : EditorNotificationProvider, DumbAware {
    override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
        if (file.extension != "blood" || !file.isInLocalFileSystem) return null
        val folder = project.guessProjectDir() ?: return null
        if (!VfsUtil.isAncestor(folder, file, true)) return null
        if (Toolchain.root(project) == null) {
            if (generateSequence(file.parent) { it.parent }.any { it.findChild("package.blood") != null || it.findChild("workspace.blood") != null }) return null
            return Function { editor ->
                EditorNotificationPanel(editor, EditorNotificationPanel.Status.Warning).apply {
                    text = "This project has no package.blood, so Blood cannot check it"
                    createActionLabel("Initialize…") { initialize(project) }
                }
            }
        }
        if (file.name != "package.blood") return null
        return Function { editor ->
            EditorNotificationPanel(editor, EditorNotificationPanel.Status.Info).apply {
                text = "Blood package"
                createActionLabel("Packages") {
                    val window = ToolWindowManager.getInstance(project).getToolWindow("Blood")
                    window?.activate { window.contentManager.contents.firstOrNull { it.displayName == "Packages" }?.let(window.contentManager::setSelectedContent) }
                }
            }
        }
    }
}
