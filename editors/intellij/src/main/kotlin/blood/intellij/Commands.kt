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
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.EditorNotifications
import com.intellij.util.concurrency.AppExecutorUtil
import java.nio.file.Path
import java.util.concurrent.TimeUnit

enum class Phase { IDLE, RUNNING, PASSED, FAILED, STOPPED }

/** Something to do after a command, offered beside its result: apply what a dry run showed, for one. */
class Next(val label: String, val run: () -> Unit)

/** A runner for each tab of the tool window that runs commands. */
@Service(Service.Level.PROJECT)
class Commands(private val project: Project) : Disposable {
    val code = Runner(project)
    val packages = Runner(project)
    val toolchain = Runner(project)
    var version by mutableStateOf("")
        private set

    /** The folder commands run in; null while the project has no manifest. */
    var root by mutableStateOf(Toolchain.root(project))
        private set

    /** Looks for the project's manifest again, after one was made. */
    fun refreshRoot() {
        root = Toolchain.root(project)
        EditorNotifications.getInstance(project).updateAllNotifications()
    }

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

    /** Runs a command in the Code tab, after the one that runs there now, and shows the tab. */
    fun show(vararg args: String, done: (Int, String) -> Unit = { _, _ -> }) {
        val window = ToolWindowManager.getInstance(project).getToolWindow("Blood") ?: return
        window.activate {
            window.contentManager.contents.firstOrNull { it.displayName == "Code" }?.let(window.contentManager::setSelectedContent)
            code.follow { code.start(*args, done = done) }
        }
    }

    override fun dispose() = listOf(code, packages, toolchain).forEach(Runner::dispose)
}

/** Runs one `blood` command at a time for a tab, which draws the state kept here. */
class Runner(private val project: Project) {
    var phase by mutableStateOf(Phase.IDLE)
        private set
    var status by mutableStateOf("")
        private set
    var output by mutableStateOf(Output())
        private set
    /** The first error of the last command, for the window to show and open. */
    var problem by mutableStateOf<Summary?>(null)
        private set
    /** What the last command leads to. */
    var next by mutableStateOf<Next?>(null)

    /** Counts the times that the files on disk were read again after a command. */
    var refreshed by mutableStateOf(0)
        private set

    private var following: (() -> Unit)? = null
    private var at: Path? = null
    @Volatile private var running: OSProcessHandler? = null
    @Volatile private var stopping = false
    @Volatile private var disposed = false

    /**
     * Starts `blood` with [args] in [folder], or in the project folder. [done] gets the exit code and the
     * output, the end of it if it is very long, on the UI thread; it is not called after Stop. [undo] is
     * called whenever the command did not succeed, also when it was stopped or never started. Call on the
     * UI thread.
     */
    fun start(vararg args: String, folder: Path? = null, undo: () -> Unit = {}, done: (Int, String) -> Unit = { _, _ -> }) {
        if (phase == Phase.RUNNING || disposed) return
        output = Output()
        problem = null
        next = null
        val root = folder ?: Toolchain.root(project) ?: return settle(Phase.FAILED, "No package.blood in the project folder").also { undo() }
        at = root
        val blood = Toolchain.find() ?: return settle(Phase.FAILED, Toolchain.MISSING).also { undo() }
        // blood reads the files on disk.
        FileDocumentManager.getInstance().saveAllDocuments()
        stopping = false
        val name = args.joinToString(" ")
        settle(Phase.RUNNING, "blood $name")
        AppExecutorUtil.getAppExecutorService().execute { launch(args[0], name, undo, done, Toolchain.command(blood, root, *args)) }
    }

    // Starting a process can block, so it happens off the UI thread.
    private fun launch(verb: String, name: String, undo: () -> Unit, done: (Int, String) -> Unit, command: GeneralCommandLine) {
        val handler = try {
            OSProcessHandler(command)
        } catch (e: ExecutionException) {
            return ApplicationManager.getApplication().invokeLater { settle(Phase.FAILED, e.message ?: "blood did not start"); undo(); ended() }
        }
        running = handler
        handler.addProcessListener(Relay(verb, name, undo, done))
        handler.startNotify()
        // The tool window has no input line, so a program that reads stdin sees its end.
        handler.processInput.close()
        // Stop or a closing project may have come before there was a process to end.
        if (stopping || disposed) handler.destroyProcess()
    }

    fun stop() {
        following = null
        stopping = true
        running?.destroyProcess()
    }

    /** Runs [command] now, or when the running one has ended. Only the latest one waits. */
    fun follow(command: () -> Unit) { if (phase == Phase.RUNNING) following = command else command() }

    private fun ended() {
        if (phase == Phase.RUNNING) return
        following?.also { following = null }?.invoke()
    }

    /** The file that Blood calls [path]: named from the folder it ran in, or from the project's. */
    fun file(path: String): VirtualFile? = at?.resolve(path)?.let(LocalFileSystem.getInstance()::refreshAndFindFileByNioFile) ?: Links.file(project, path)

    /** Puts a wording of ours in place of the summary, for an exit code that means something else than success or failure. */
    fun say(phase: Phase, text: String) = settle(phase, text)

    /** Opens the first error's file at its line. */
    fun openProblem() {
        val at = problem ?: return
        val file = file(at.file) ?: return
        OpenFileDescriptor(project, file, (at.line - 1).coerceAtLeast(0), (at.column - 1).coerceAtLeast(0)).navigate(true)
    }

    private fun settle(phase: Phase, status: String) {
        this.phase = phase
        this.status = status
    }

    /** Passes output on in batches: a program can print far faster than the window draws. */
    private inner class Relay(private val verb: String, private val name: String, private val undo: () -> Unit, private val done: (Int, String) -> Unit) : ProcessListener {
        private val all = StringBuilder()
        private val began = System.nanoTime()
        private val pending = StringBuilder()
        private var scheduled = false

        override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
            // SYSTEM is the command line and exit code, which the status line words itself.
            if (outputType == ProcessOutputTypes.SYSTEM) return
            synchronized(pending) {
                pending.append(event.text)
                all.append(event.text)
                if (all.length > MAX_KEPT) all.delete(0, all.length - MAX_KEPT / 2)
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
            val headline = summary?.headline ?: "blood $name exited with ${event.exitCode}"
            ApplicationManager.getApplication().invokeLater {
                running = null
                // Commands write manifests, locks and fixed sources behind the IDE's back.
                Toolchain.root(project)?.let(LocalFileSystem.getInstance()::findFileByNioFile)?.let { root ->
                    VfsUtil.markDirty(true, true, root)
                    LocalFileSystem.getInstance().refreshFiles(listOf(root), true, true) { refreshed++ }
                }
                if (stopping) {
                    settle(Phase.STOPPED, "blood $name stopped after $time")
                    if (event.exitCode != 0) undo()
                    return@invokeLater
                }
                problem = summary?.takeIf { it.message.isNotEmpty() }
                settle(if (event.exitCode == 0) Phase.PASSED else Phase.FAILED, "$headline ($time)")
                if (event.exitCode != 0) undo()
                done(event.exitCode, synchronized(pending) { all.toString() })
                ended()
            }
        }
    }

    fun dispose() {
        disposed = true
        running?.destroyProcess()
    }

    private companion object {
        const val MAX_PENDING = 200_000
        const val MAX_KEPT = 8_000_000
    }
}
