package blood.intellij

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.util.ExecUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.TimeUnit

enum class Phase { IDLE, RUNNING, PASSED, FAILED, STOPPED }

/** Runs `blood check`, `test` and `run` for the tool window, which draws the state kept here. */
@Service(Service.Level.PROJECT)
class Commands(private val project: Project) : Disposable {
    var version by mutableStateOf("")
        private set
    var phase by mutableStateOf(Phase.IDLE)
        private set
    var status by mutableStateOf("Ready")
        private set
    var output by mutableStateOf(Output())
        private set
    /** The first error of the last command, for the window to show and open. */
    var problem by mutableStateOf<Summary?>(null)
        private set

    @Volatile private var running: OSProcessHandler? = null
    @Volatile private var stopping = false
    @Volatile private var disposed = false

    /** Asks the toolchain for its version, off the UI thread. */
    fun refreshVersion() {
        AppExecutorUtil.getAppExecutorService().execute { version = readVersion() }
    }

    // "blood 0.0.19 (#54f5e63e, store vintage #c0ae8ad1)" without the hashes
    private fun readVersion(): String {
        val blood = Toolchain.find() ?: return "blood not found"
        return try {
            ExecUtil.execAndGetOutput(Toolchain.command(blood, Toolchain.root(project) ?: blood.parent, "--version"), 10_000)
                .stdout.substringBefore(" (").trim().ifEmpty { "blood --version failed" }
        } catch (_: ExecutionException) {
            "blood --version failed"
        }
    }

    /** Starts `blood [verb]` in the project folder. Call on the UI thread. */
    fun start(verb: String) {
        if (phase == Phase.RUNNING || disposed) return
        output = Output()
        problem = null
        val root = Toolchain.root(project) ?: return settle(Phase.FAILED, "No package.blood in the project folder")
        val blood = Toolchain.find() ?: return settle(Phase.FAILED, Toolchain.MISSING)
        // blood reads the files on disk.
        FileDocumentManager.getInstance().saveAllDocuments()
        stopping = false
        settle(Phase.RUNNING, "blood $verb")
        AppExecutorUtil.getAppExecutorService().execute { launch(verb, Toolchain.command(blood, root, verb)) }
    }

    // Starting a process can block, so it happens off the UI thread.
    private fun launch(verb: String, command: GeneralCommandLine) {
        val handler = try {
            OSProcessHandler(command)
        } catch (e: ExecutionException) {
            return ApplicationManager.getApplication().invokeLater { settle(Phase.FAILED, e.message ?: "blood did not start") }
        }
        running = handler
        handler.addProcessListener(Relay(verb))
        handler.startNotify()
        // The tool window has no input line, so a program that reads stdin sees its end.
        handler.processInput.close()
        // Stop or a closing project may have come before there was a process to end.
        if (stopping || disposed) handler.destroyProcess()
    }

    fun stop() {
        stopping = true
        running?.destroyProcess()
    }

    /** Opens the first error's file at its line. */
    fun openProblem() {
        val at = problem ?: return
        val file = Toolchain.root(project)?.resolve(at.file)?.let(LocalFileSystem.getInstance()::refreshAndFindFileByNioFile) ?: return
        OpenFileDescriptor(project, file, (at.line - 1).coerceAtLeast(0), (at.column - 1).coerceAtLeast(0)).navigate(true)
    }

    private fun settle(phase: Phase, status: String) {
        this.phase = phase
        this.status = status
    }

    /** Passes output on in batches: a program can print far faster than the window draws. */
    private inner class Relay(private val verb: String) : ProcessListener {
        private val began = System.nanoTime()
        private val pending = StringBuilder()
        private var scheduled = false

        override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
            // SYSTEM is the command line and exit code, which the status line words itself.
            if (outputType == ProcessOutputTypes.SYSTEM) return
            synchronized(pending) {
                pending.append(event.text)
                if (pending.length > MAX_PENDING) pending.delete(0, pending.length - MAX_PENDING)
                if (scheduled) return
                scheduled = true
            }
            AppExecutorUtil.getAppScheduledExecutorService().schedule(::flush, 50, TimeUnit.MILLISECONDS)
        }

        private fun flush() = synchronized(pending) {
            scheduled = false
            output += pending.toString()
            pending.setLength(0)
        }

        override fun processTerminated(event: ProcessEvent) {
            flush()
            val time = "%.1f s".format((System.nanoTime() - began) / 1e9)
            val summary = Core.shipped?.summarize(verb, event.exitCode, output.lines.joinToString("\n"))
            val headline = summary?.headline ?: "blood $verb exited with ${event.exitCode}"
            ApplicationManager.getApplication().invokeLater {
                running = null
                if (stopping) return@invokeLater settle(Phase.STOPPED, "blood $verb stopped after $time")
                problem = summary?.takeIf { it.message.isNotEmpty() }
                settle(if (event.exitCode == 0) Phase.PASSED else Phase.FAILED, "$headline ($time)")
            }
        }
    }

    override fun dispose() {
        disposed = true
        running?.destroyProcess()
    }

    private companion object {
        const val MAX_PENDING = 200_000
    }
}
