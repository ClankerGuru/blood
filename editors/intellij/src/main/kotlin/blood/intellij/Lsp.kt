package blood.intellij

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.ProjectWideLspClientDescriptor
import com.intellij.platform.lsp.api.lsWidget.LspClientWidgetItem
import java.nio.file.Path

/** Starts one `blood lsp` per project when the first `.blood` file opens. */
class BloodLspProvider : LspIntegrationProvider {
    override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspIntegrationProvider.LspClientStarter) {
        if (file.extension != "blood") return
        // Without a manifest the server only answers "manifest missing: package.blood".
        val root = Toolchain.root(project) ?: return
        clientStarter.ensureClientStarted(BloodLspDescriptor(project, root))
    }

    override fun createWidgetItem(lspClient: LspClient, currentFile: VirtualFile?) =
        LspClientWidgetItem(lspClient, currentFile, ICON)

    private companion object {
        val ICON = IconLoader.getIcon("/icons/blood.svg", BloodLspProvider::class.java)
    }
}

class BloodLspDescriptor(project: Project, private val root: Path) : ProjectWideLspClientDescriptor(project, "Blood") {
    override fun isSupportedFile(file: VirtualFile) = file.extension == "blood"

    override fun getLanguageId(file: VirtualFile) = "blood"

    override fun createCommandLine(): GeneralCommandLine =
        Toolchain.command(Toolchain.find() ?: throw ExecutionException(Toolchain.MISSING), root, "lsp")
}

/** Ends `blood lsp` and starts it again, for example after another toolchain was chosen. */
class RestartServer : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT
    override fun update(e: AnActionEvent) { e.presentation.isEnabledAndVisible = e.project?.let(Toolchain::root) != null }
    override fun actionPerformed(e: AnActionEvent) {
        LspClientManager.getInstance(e.project ?: return).stopAndRestartClientsIfNeeded(BloodLspProvider::class.java)
    }
}
