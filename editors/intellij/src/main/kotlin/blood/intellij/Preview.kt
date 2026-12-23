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
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Builds the view file being edited into a library and keeps it live for the Blood Preview window.
 * The view is copied beside editors/intellij/preview's own files, so the project gains nothing.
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
    /** The window's size in points, for the next surface to open at. */
    var size = 360f to 480f

    // Conflated: saves during a build come to one more build.
    private val requests = Channel<Path>(Channel.CONFLATED)
    private val stage = Path.of(PathManager.getSystemPath(), "blood-preview", project.locationHash)
    private var builds = 0

    init {
        scope.launch(Dispatchers.IO) { for (path in requests) refresh(path) }
        val bus = project.messageBus.connect(this)
        bus.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val shown = view ?: return
                if (events.any { it.file == shown }) requests.trySend(shown.toNioPath())
            }
        })
        bus.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) { event.newFile?.let(::show) }
        })
        FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.let(::show)
    }

    private fun show(file: VirtualFile) {
        if (file == view || file.extension != "blood" || !file.isInLocalFileSystem) return
        if (!VIEW.containsMatchIn(String(file.contentsToByteArray(), Charsets.UTF_8))) return
        view = file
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
        stage.createDirectories()
        val ours = Toolchain.pluginFolder("preview")
        for (name in listOf("package.blood", "package.lock", "native_surface.blood", "frame.blood")) {
            ours.resolve(name).copyTo(stage.resolve(name), REPLACE_EXISTING)
        }
        // The view joins the frame's namespace, whatever its own package calls it.
        stage.resolve("view.blood").writeText(path.readText().replaceFirst(NAMESPACE, "namespace preview"))
        if (!stage.resolve("store").exists()) blood("pkg", "fetch")
        // A new name each time: macOS would hand back the library it already has under an old one.
        val library = stage.resolve("view-${ProcessHandle.current().pid()}-${++builds}.dylib")
        Files.list(stage).use { files -> files.filter { it.toString().endsWith(".dylib") }.forEach(Files::delete) }
        blood("--db", "store", "build", "preview", "--emit", "cdylib", "--dev", "-o", library.toString())
        return library
    }

    private fun blood(vararg args: String) {
        val blood = Toolchain.find() ?: throw IOException(Toolchain.MISSING)
        val command = GeneralCommandLine("/usr/bin/nice", blood.toString(), *args)
            .withWorkingDirectory(stage).withCharset(Charsets.UTF_8)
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
        val NAMESPACE = Regex("""(?m)^namespace\s+[\w.]+""")
    }
}
