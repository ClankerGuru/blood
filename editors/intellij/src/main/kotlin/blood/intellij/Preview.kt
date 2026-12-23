package blood.intellij

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Builds the view file being edited into a library and keeps it live for the Blood Preview window.
 * A [Stage] holds the files it is built from, so the project gains nothing.
 */
@Service(Service.Level.PROJECT)
class Preview(private val project: Project, scope: CoroutineScope) : Disposable {
    var surface by mutableStateOf<NativeSurface?>(null)
        private set
    var view by mutableStateOf<VirtualFile?>(null)
        private set
    var building by mutableStateOf(false)
        private set
    /** What `blood build` said when it refused the view. The last good view stays up. */
    var error by mutableStateOf("")
        private set
    /** Something to know about how the view was built. */
    var note by mutableStateOf("")
        private set
    /** The window's size in points, for the next surface to open at. */
    var size = 360f to 480f

    // Conflated: saves during a build come to one more build.
    private val requests = Channel<Path>(Channel.CONFLATED)
    private val home = Path.of(PathManager.getSystemPath(), "blood-preview", project.locationHash)
    /** The folders the shown view was built from. */
    @Volatile private var sources = emptyList<Path>()
    private var builds = 0

    init {
        scope.launch(Dispatchers.IO) { for (path in requests) refresh(path) }
        val bus = project.messageBus.connect(this)
        bus.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val shown = view ?: return
                if (events.any { event -> matters(event.path) }) requests.trySend(shown.toNioPath())
            }
        })
        bus.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) { event.newFile?.let(::show) }
        })
        FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.let(::show)
    }

    // Blood keeps its own store in a hidden folder and writes to it on every check.
    private fun matters(path: String): Boolean {
        val file = Path.of(path)
        return sources.any { file.startsWith(it) && it.relativize(file).none { part -> part.toString().startsWith(".") } }
    }

    private fun show(file: VirtualFile) {
        if (file == view || file.extension != "blood" || !file.isInLocalFileSystem) return
        if (!VIEW.containsMatchIn(String(file.contentsToByteArray(), Charsets.UTF_8))) return
        view = file
        sources = listOf(file.toNioPath())
        requests.trySend(file.toNioPath())
    }

    private suspend fun refresh(path: Path) {
        withContext(Dispatchers.EDT) { building = true }
        val result = runCatching { build(path) }
        withContext(Dispatchers.EDT) {
            building = false
            result.mapCatching { NativeSurface(it, size.first, size.second) }.fold(
                onSuccess = { surface?.close(); surface = it; error = "" },
                onFailure = { error = it.message ?: it.toString() },
            )
        }
    }

    private fun build(path: Path): Path {
        val core = Core.shipped ?: throw IOException("The Blood core did not load; the preview needs an Apple silicon Mac")
        val folder = home.resolve(Integer.toHexString(path.parent.hashCode()))
        val stage = folder.resolve("source")
        val plan = Stage(stage, Toolchain.pluginFolder("preview"), core).prepare(path)
        sources = plan.sources
        note = plan.note
        if (plan.relock) lock(stage)
        // A new name each time: macOS would hand back the library it already has under an old one.
        val library = folder.resolve("view-${ProcessHandle.current().pid()}-${++builds}.dylib")
        Files.list(folder).use { files -> files.filter { it.toString().endsWith(".dylib") }.forEach(Files::delete) }
        blood(stage, "--db", folder.resolve("store").toString(), "build", plan.entry, "--emit", "cdylib", "--dev", "-o", library.toString())
        return library
    }

    // Packages Blood already has need no network.
    private fun lock(stage: Path) {
        try {
            blood(stage, "pkg", "lock", "--offline")
        } catch (_: IOException) {
            try {
                blood(stage, "pkg", "lock")
            } catch (e: IOException) {
                // Otherwise the next save would build with a lock that does not fit.
                Files.deleteIfExists(stage.resolve("package.lock"))
                throw e
            }
        }
    }

    private fun blood(folder: Path, vararg args: String) {
        val blood = Toolchain.find() ?: throw IOException(Toolchain.MISSING)
        val command = GeneralCommandLine("/usr/bin/nice", blood.toString(), *args)
            .withWorkingDirectory(folder).withCharset(Charsets.UTF_8)
        val out = try {
            CapturingProcessHandler(command).runProcess(BUILD_TIMEOUT)
        } catch (e: ExecutionException) {
            throw IOException(e.message, e)
        }
        if (out.isTimeout) throw IOException("blood ${args.first()} took longer than ${BUILD_TIMEOUT / 1000} s")
        if (out.exitCode != 0) throw IOException((out.stdout + out.stderr).trim())
    }

    override fun dispose() {
        requests.close()
        surface?.close()
    }

    private companion object {
        const val BUILD_TIMEOUT = 300_000
        /** A view file draws a model into a `ui.View`. */
        val VIEW = Regex("""\bfn\s+draw\s*\([^)]*\bui\.View<Msg>""")
    }
}
