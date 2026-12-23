package blood.intellij

import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.LocatableConfigurationBase
import com.intellij.execution.configurations.LocatableRunConfigurationOptions
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.configurations.SimpleConfigurationType
import com.intellij.execution.configurations.runConfigurationType
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.NotNullLazyValue
import com.intellij.util.execution.ParametersListUtil

/** Run > Edit Configurations > Blood: any of [Usage.RUNNABLE] with its options. */
class BloodRunType : SimpleConfigurationType(
    "BloodRun", "Blood", "Runs, tests, builds, checks or measures Blood code",
    NotNullLazyValue.createValue { IconLoader.getIcon("/icons/blood.svg", BloodRunType::class.java) },
) {
    override fun createTemplateConfiguration(project: Project): RunConfiguration = BloodRun(project, this)
    override fun getOptionsClass() = BloodRunOptions::class.java
}

class BloodRunOptions : LocatableRunConfigurationOptions() {
    var verb by string("run")
    /** What the verb works on, as typed: names, files, folders. */
    var operands by string("")
    /** Chosen options by [key]; a switch has an empty value. */
    var given by linkedMap<String, String>()
    /** More options, as typed. */
    var more by string("")
    /** Arguments of the program itself. */
    var program by string("")
}

/** What an option is stored under. One that belongs to another flag carries that flag's name too. */
val Argument.key: String get() = if (needs.isEmpty()) flag else "$needs $flag"

class BloodRun(project: Project, type: BloodRunType) : LocatableConfigurationBase<BloodRunOptions>(project, type, "Blood") {
    public override fun getOptions() = super.getOptions() as BloodRunOptions

    override fun getConfigurationEditor() = BloodRunEditor()

    override fun suggestedName(): String =
        listOf(options.verb!!, options.operands.orEmpty().trim().removeSurrounding("\"").removeSurrounding("'")).filter(String::isNotEmpty).joinToString(" ")

    override fun checkConfiguration() {
        if (Toolchain.find() == null) throw RuntimeConfigurationError(Toolchain.MISSING)
        if (Toolchain.root(project) == null) throw RuntimeConfigurationError("The project folder has no package.blood or workspace.blood")
        if (options.verb == "show" && options.operands.isNullOrBlank()) throw RuntimeConfigurationError("Name what to show")
    }

    /** The arguments after `blood`. */
    fun arguments(): List<String> = commandLine(options.verb!!, options.given, options.operands.orEmpty(), options.more.orEmpty(), options.program.orEmpty())

    /** Whether results go into a test tree: a plain test run, whose JSON says how each test ended. */
    private val inTree get() = options.verb == "test" && "--trace" !in options.given && "--json" !in options.more.orEmpty()

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState = object : CommandLineState(environment) {
        override fun startProcess(): ProcessHandler {
            val blood = Toolchain.find() ?: throw ExecutionException(Toolchain.MISSING)
            val root = Toolchain.root(project) ?: throw ExecutionException("No package.blood in the project folder")
            val all = if (inTree) listOf("test", "--json") + arguments().drop(1) else arguments()
            return KillableColoredProcessHandler(Toolchain.command(blood, root, *all.toTypedArray())).also(ProcessTerminatedListener::attach)
        }

        override fun execute(executor: Executor, runner: ProgramRunner<*>): ExecutionResult {
            if (!inTree) return super.execute(executor, runner)
            val process = startProcess()
            val properties = BloodTestProperties(this@BloodRun, executor)
            val console = SMTestRunnerConnectionUtil.createAndAttachConsole("Blood", process, properties)
            return DefaultExecutionResult(console, process).apply { setRestartActions(properties.createRerunFailedTestsAction(console)) }
        }
    }

    companion object {
        fun commandLine(verb: String, given: Map<String, String>, operands: String, more: String, program: String): List<String> = buildList {
            add(verb)
            for ((key, value) in given) {
                val flag = key.substringAfterLast(' ')
                when {
                    value.isEmpty() -> add(flag)
                    // The one option with an optional value takes it after `=` only.
                    value.startsWith("=") -> add(flag + value)
                    else -> for (one in ParametersListUtil.parse(value)) { add(flag); add(one) }
                }
            }
            addAll(ParametersListUtil.parse(more))
            addAll(ParametersListUtil.parse(operands))
            if (program.isNotBlank()) { add("--"); addAll(ParametersListUtil.parse(program)) }
        }

        /** Runs `blood [verb]` on [operand] in the Run window, as a temporary configuration that can be edited and saved. */
        fun launch(project: Project, verb: String, operand: String = "", given: Map<String, String> = emptyMap(), edit: Boolean = false) {
            val manager = RunManager.getInstance(project)
            val type = runConfigurationType<BloodRunType>()
            val made = manager.createConfiguration("", type)
            (made.configuration as BloodRun).fill(verb, operand, given)
            val settings = manager.findConfigurationByTypeAndName(type, made.name)?.takeIf { !edit && it.configuration.let { c -> c is BloodRun && c.arguments() == (made.configuration as BloodRun).arguments() } } ?: made
            if (edit && !com.intellij.execution.impl.RunDialog.editConfiguration(project, settings, "Blood Command")) return
            manager.setTemporaryConfiguration(settings)
            manager.selectedConfiguration = settings
            ProgramRunnerUtil.executeConfiguration(settings, DefaultRunExecutor.getRunExecutorInstance())
        }
    }

    fun fill(verb: String, operand: String, given: Map<String, String> = emptyMap()) {
        options.verb = verb
        options.operands = if (operand.isEmpty()) "" else ParametersListUtil.join(operand)
        options.given = LinkedHashMap(given)
        setGeneratedName()
    }
}
