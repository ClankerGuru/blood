package blood.intellij

import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.ide.wizard.AbstractNewProjectWizardStep
import com.intellij.ide.wizard.GeneratorNewProjectWizard
import com.intellij.ide.wizard.GitNewProjectWizardStep
import com.intellij.ide.wizard.NewProjectWizardBaseData.Companion.baseData
import com.intellij.ide.wizard.NewProjectWizardChainStep.Companion.nextStep
import com.intellij.ide.wizard.NewProjectWizardStep
import com.intellij.ide.wizard.RootNewProjectWizardStep
import com.intellij.ide.wizard.newProjectWizardBaseStepWithoutGap
import com.intellij.ide.wizard.setupProjectFromBuilder
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.module.ModuleTypeManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.COLUMNS_MEDIUM
import com.intellij.openapi.observable.util.equalsTo
import com.intellij.openapi.observable.util.notEqualsTo
import java.nio.file.Path

/** Blood in the New Project dialog. */
class BloodNewProjectWizard : GeneratorNewProjectWizard {
    override val id = "blood"
    override val name = "Blood"
    override val icon = IconLoader.getIcon("/icons/blood.svg", BloodNewProjectWizard::class.java)

    override fun createStep(context: WizardContext): NewProjectWizardStep =
        RootNewProjectWizardStep(context)
            .nextStep(::newProjectWizardBaseStepWithoutGap)
            .nextStep(::GitNewProjectWizardStep)
            .nextStep(::BloodStep)
}

/** The Blood part of the dialog: what to make and what to call it. */
class BloodStep(parent: NewProjectWizardStep) : AbstractNewProjectWizardStep(parent) {
    private val kind = propertyGraph.property(Kind.APPLICATION)
    private val packageName = propertyGraph.property("")
    private val firstPackage = propertyGraph.property("app")

    override fun setupUI(builder: Panel) = with(builder) {
        row("Create:") { segmentedButton(Kind.entries) { text = it.label }.bind(kind) }
        row("Package name:") {
            textField().bindText(packageName).columns(COLUMNS_MEDIUM)
                .comment("Leave empty to name it after the folder")
                .validationOnInput { field -> field.text.takeIf(String::isNotEmpty)?.let(Scaffold::nameProblem)?.let(::error) }
                .validationOnApply { field ->
                    val name = field.text.ifEmpty { Scaffold.nameFor(baseData!!.name) }
                    Scaffold.nameProblem(name)?.let { error(if (field.text.isEmpty()) "“$name”, from the folder, is no package name. $it" else it) }
                }
        }.visibleIf(kind.notEqualsTo(Kind.WORKSPACE))
        row("First package:") {
            textField().bindText(firstPackage).columns(COLUMNS_MEDIUM)
                .comment("An application inside the workspace. Leave empty for none")
                .validationOnInput { field -> field.text.takeIf(String::isNotEmpty)?.let(Scaffold::nameProblem)?.let(::error) }
                .validationOnApply { field -> field.text.takeIf(String::isNotEmpty)?.let(Scaffold::nameProblem)?.let(::error) }
        }.visibleIf(kind.equalsTo(Kind.WORKSPACE))
        if (Toolchain.find() == null) row { comment("${Toolchain.MISSING}. Install Blood first.") }
    }

    override fun setupProject(project: Project) {
        val folder = Path.of(context.projectFileDirectory)
        val problem = ProgressManager.getInstance().runProcessWithProgressSynchronously(
            ThrowableComputable<String?, RuntimeException> { make(folder) }, "Creating the Blood Project", false, project,
        )
        setupProjectFromBuilder(project, ModuleTypeManager.getInstance().findByID("GENERAL_MODULE").createModuleBuilder())
        val first = if (kind.get() == Kind.WORKSPACE && firstPackage.get().isNotEmpty()) "${firstPackage.get()}/main.blood" else kind.get().opens
        StartupManager.getInstance(project).runAfterOpened {
            if (problem != null) Scaffold.report(project, problem)
            ApplicationManager.getApplication().invokeLater({
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder.resolve(first))?.let { OpenFileDescriptor(project, it).navigate(true) }
            }, project.disposed)
        }
    }

    private fun make(folder: Path): String? {
        val made = Scaffold.create(folder, kind.get(), packageName.get())
        if (made != null || kind.get() != Kind.WORKSPACE || firstPackage.get().isEmpty()) return made
        return Scaffold.create(folder.resolve(firstPackage.get()), Kind.APPLICATION)
    }
}
