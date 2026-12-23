package blood.intellij

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.configurations.runConfigurationType
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import java.nio.file.Path
import javax.swing.Icon
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.relativeTo

/** Run icons beside `fn main`, tests and benchmarks. */
class BloodGutter : LineMarkerProvider, DumbAware {
    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? = null

    // A TextMate file has no tree to look through, so its text is read once, for its first element.
    override fun collectSlowLineMarkers(elements: List<PsiElement>, result: MutableCollection<in LineMarkerInfo<*>>) {
        val first = elements.firstOrNull { it.firstChild == null && it.textRange.startOffset == 0 } ?: return
        val file = first.containingFile
        if (file?.virtualFile?.extension != "blood" || Toolchain.root(file.project) == null) return
        for (entry in Sources.entries(file.text)) result.add(Marker(first, entry))
    }

    private class Marker(element: PsiElement, private val entry: Entry) : LineMarkerInfo<PsiElement>(
        element, entry.mark, icon(entry), { "Run ${entry.label}" }, null, GutterIconRenderer.Alignment.CENTER, { "Run ${entry.label}" },
    ) {
        override fun createGutterRenderer(): GutterIconRenderer = object : LineMarkerGutterIconRenderer<PsiElement>(this) {
            override fun getClickAction() = null
            override fun isNavigateAction() = true
            override fun getPopupMenuActions() = DefaultActionGroup(actions(entry))
        }
    }

    companion object {
        private fun icon(entry: Entry): Icon = if (entry.verb == "test") AllIcons.RunConfigurations.TestState.Run else AllIcons.Actions.Execute

        fun actions(entry: Entry): List<DumbAwareAction> = buildList {
            val word = when (entry.verb) { "run" -> "Run"; "test" -> "Test"; else -> "Benchmark" }
            add(Launch("$word “${entry.label}”", AllIcons.Actions.Execute, entry.verb, entry.name))
            if (entry.verb == "run") {
                add(Launch("Run Optimized", AllIcons.Actions.Execute, "run", entry.name, mapOf("--release" to "")))
                add(Launch("Build", AllIcons.Actions.Compile, "build", entry.name))
                add(Launch("Profile", AllIcons.Actions.ProfileCPU, "profile", entry.name))
            }
            if (entry.verb == "test") {
                add(Launch("Trace", AllIcons.Actions.Show, "test", entry.name, mapOf("--trace" to "")))
                add(Launch("Test with Bounds and Overflow Guards", AllIcons.Actions.Execute, "test", entry.name, mapOf("--guard" to "")))
            }
            add(Launch("With Options…", AllIcons.Actions.EditSource, entry.verb, entry.name, edit = true))
        }
    }
}

/** Runs one Blood command in the Run window. */
class Launch(
    text: String, icon: Icon?, private val verb: String, private val operand: String,
    private val given: Map<String, String> = emptyMap(), private val edit: Boolean = false,
) : DumbAwareAction(text.replace("_", "__"), null, icon) {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT
    override fun actionPerformed(e: AnActionEvent) {
        BloodRun.launch(e.project ?: return, verb, operand, given, edit)
    }
}

/** Run in the menus of the editor and the Project view, and the Current File entry of the toolbar. */
class BloodRunProducer : LazyRunConfigurationProducer<BloodRun>() {
    override fun getConfigurationFactory() = runConfigurationType<BloodRunType>()

    override fun setupConfigurationFromContext(configuration: BloodRun, context: ConfigurationContext, source: Ref<PsiElement>): Boolean {
        val (verb, operand) = target(context) ?: return false
        configuration.fill(verb, operand)
        return true
    }

    override fun isConfigurationFromContext(configuration: BloodRun, context: ConfigurationContext): Boolean {
        val (verb, operand) = target(context) ?: return false
        val wanted = BloodRun(configuration.project, runConfigurationType<BloodRunType>()).apply { fill(verb, operand) }
        return configuration.arguments() == wanted.arguments()
    }

    // The entry around the caret, else the file's main, else its tests. A folder is tested whole.
    private fun target(context: ConfigurationContext): Pair<String, String>? {
        val project = context.project ?: return null
        val root = Toolchain.root(project) ?: return null
        val at = context.psiLocation ?: return null
        val file = (at as? com.intellij.psi.PsiDirectory)?.virtualFile ?: (at as? PsiFile ?: at.containingFile)?.virtualFile ?: return null
        val path = relative(root, file) ?: return null
        if (file.isDirectory) return "test" to path.ifEmpty { "." }
        if (file.extension != "blood") return null
        val entries = Sources.entries(Sources.text(file))
        val caret = CommonDataKeys.EDITOR.getData(context.dataContext)?.caretModel?.offset
        val entry = entries.firstOrNull { caret != null && caret in it.mark.startOffset..it.end } ?: entries.firstOrNull { it.verb == "run" }
        if (entry != null) return entry.verb to entry.name
        return if (entries.any { it.verb == "test" }) "test" to path else null
    }
}

/** [file] as Blood wants it named: from the project folder. */
fun relative(root: Path, file: VirtualFile): String? =
    file.toNioPathOrNull()?.takeIf { it.startsWith(root) }?.relativeTo(root)?.invariantSeparatorsPathString
