package blood.intellij

import com.intellij.execution.Executor
import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.execution.testframework.sm.SMCustomMessagesParsing
import com.intellij.execution.testframework.sm.ServiceMessageBuilder
import com.intellij.execution.testframework.sm.runner.OutputToGeneralTestEventsConverter
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.execution.ui.ConsoleView
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope

/** `blood test` in IntelliJ's test tree. */
class BloodTestProperties(private val run: BloodRun, executor: Executor) :
    SMTRunnerConsoleProperties(run, "Blood", executor), SMCustomMessagesParsing {

    override fun getTestLocator(): SMTestLocator = BloodTestLocator

    override fun createTestEventsConverter(testFrameworkName: String, consoleProperties: TestConsoleProperties): OutputToGeneralTestEventsConverter =
        ReportConverter(testFrameworkName, consoleProperties)

    /** `blood test --failed` runs the failures of the last run again. */
    override fun createRerunFailedTestsAction(consoleView: ConsoleView): AbstractRerunFailedTestsAction =
        object : AbstractRerunFailedTestsAction(consoleView) {
            init { init(this@BloodTestProperties); setModelProvider { (consoleView as? com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView)?.resultsViewer } }

            override fun getRunProfile(environment: ExecutionEnvironment): MyRunProfile {
                val again = run.clone() as BloodRun
                again.options.given = linkedMapOf("--failed" to "")
                again.options.operands = ""
                return object : MyRunProfile(again) {
                    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState = again.getState(executor, environment)
                }
            }
        }
}

/** Blood prints one JSON report when all tests are done; this turns it into the events the tree is built from. */
private class ReportConverter(name: String, properties: TestConsoleProperties) : OutputToGeneralTestEventsConverter(name, properties) {
    private val report = StringBuilder()

    override fun process(text: String, outputType: Key<*>) {
        if (ProcessOutputTypes.STDOUT == outputType) synchronized(report) { report.append(text) } else super.process(text, outputType)
    }

    override fun flushBufferOnProcessTermination(exitCode: Int) {
        val text = synchronized(report) { report.toString().also { report.setLength(0) } }
        val tests = Core.shipped?.tested(text).orEmpty()
        // Not a report: a refused command line, or a listing.
        if (tests.isEmpty() && !text.startsWith("{")) super.process(text, ProcessOutputTypes.STDOUT)
        if (tests.isEmpty() && text.startsWith("{")) super.process("No tests ran\n", ProcessOutputTypes.STDOUT)
        for ((suite, inside) in tests.groupBy { TestNames.suite(it.name) }) {
            if (suite.isNotEmpty()) send(ServiceMessageBuilder.testSuiteStarted(suite))
            for (test in inside) report(test)
            if (suite.isNotEmpty()) send(ServiceMessageBuilder.testSuiteFinished(suite))
        }
        super.flushBufferOnProcessTermination(exitCode)
    }

    private fun report(test: Tested) {
        val name = if (test.name == "request") "blood test" else test.name.removePrefix(TestNames.suite(test.name)).removePrefix(".")
        send(ServiceMessageBuilder.testStarted(name).addAttribute("locationHint", "${BloodTestLocator.PROTOCOL}://${test.name}"))
        if (test.printed.isNotEmpty()) send(ServiceMessageBuilder.testStdOut(name).addAttribute("out", test.printed))
        if (test.cached) send(ServiceMessageBuilder.testStdOut(name).addAttribute("out", "Passed before; nothing it reaches has changed since\n"))
        when (test.outcome) {
            "failed" -> send(ServiceMessageBuilder.testFailed(name).addAttribute("message", test.message).addAttribute("details", test.detail))
            "refused" -> send(ServiceMessageBuilder.testFailed(name).addAttribute("message", "Blood refused it: ${test.message}").addAttribute("details", test.detail).addAttribute("error", "true"))
            "not run" -> send(ServiceMessageBuilder.testIgnored(name).addAttribute("message", "Not run"))
        }
        send(ServiceMessageBuilder.testFinished(name))
    }

    private fun send(message: ServiceMessageBuilder) = super.process("$message\n", ProcessOutputTypes.STDOUT)
}

object TestNames {
    private val PREFIX = Regex("^(?:[A-Za-z_][A-Za-z0-9_]*\\.)+")

    /** The namespace of `app.parts.it works`: `app.parts`. */
    fun suite(name: String): String = PREFIX.find(name)?.value?.removeSuffix(".").orEmpty()
}

/** Opens a test's source from the tree. */
object BloodTestLocator : SMTestLocator, DumbAware {
    const val PROTOCOL = "blood"

    override fun getLocation(protocol: String, path: String, project: Project, scope: GlobalSearchScope): List<Location<*>> {
        if (protocol != PROTOCOL) return emptyList()
        val (file, offset) = Sources.test(project, path) ?: return emptyList()
        val psi = PsiManager.getInstance(project).findFile(file) ?: return emptyList()
        return listOf(object : PsiLocation<PsiElement>(project, psi) {
            override fun getOpenFileDescriptor() = com.intellij.openapi.fileEditor.OpenFileDescriptor(project, file, offset)
        })
    }
}
