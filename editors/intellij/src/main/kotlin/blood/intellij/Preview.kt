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
    /** The file [surface] was built from. */
    private var shown: Path? = null

    init {
        scope.launch(Dispatchers.IO) { for (path in requests) refresh(path) }
        val bus = project.messageBus.connect(this)
        bus.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val file = view ?: return
                if (events.any { event -> matters(event.path) }) requests.trySend(file.toNioPath())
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

    /** Puts the view back in its first state. Call on the UI thread. */
    fun startOver() {
        val old = surface ?: return
        surface = old.fresh()
        old.close()
        note = ""
    }

    private suspend fun refresh(path: Path) {
        withContext(Dispatchers.EDT) { building = true }
        val result = runCatching { build(path) }
        withContext(Dispatchers.EDT) {
            building = false
            result.mapCatching { built ->
                val old = surface
                val stopped = old?.failure != null
                val state = old?.takeIf { path == shown }?.save()
                val new = NativeSurface(built.library, built.home, size.first, size.second, state)
                old?.retire()
                surface = new
                note = when {
                    built.note.isNotEmpty() -> built.note
                    old == null || path != shown || new.resumed -> ""
                    stopped -> "Started over: the view had stopped."
                    else -> "Started over: the Model changed."
                }
                shown = path
                // Only now: "Start over" opens the library of the view on screen again.
                deleteOthers(built.library)
            }.fold(onSuccess = { error = "" }, onFailure = { error = it.message ?: it.toString() })
        }
    }

    private class Built(val library: Path, val home: Path, val note: String)

    private fun build(path: Path): Built {
        val core = Core.shipped ?: throw IOException("The Blood core did not load; the preview needs an Apple silicon Mac")
        val folder = home.resolve(Integer.toHexString(path.parent.hashCode()))
        val stage = folder.resolve("source")
        val plan = Stage(stage, Toolchain.pluginFolder("preview"), core).prepare(path)
        sources = plan.sources
        if (plan.relock) lock(stage)
        // A new name each time: macOS would hand back the library it already has under an old one.
        val library = folder.resolve("view-${ProcessHandle.current().pid()}-${++builds}.dylib")
        fun make() = blood(stage, "--db", folder.resolve("store").toString(), "build", plan.entry, "--emit", "cdylib", "--dev", "-o", library.toString())
        var note = plan.note.ifEmpty { if (plan.state == null) STATELESS else "" }
        try {
            make()
        } catch (e: IOException) {
            // Not every Model can be written as text. Such a view still draws, from its first state.
            if (plan.state == null || STATE_REFUSED.none { it in e.message.orEmpty() }) throw e
            Files.delete(plan.state)
            make()
            note = STATELESS
        }
        return Built(library, plan.home, note)
    }

    private fun deleteOthers(library: Path) = Files.list(library.parent).use { files ->
        files.filter { it.toString().endsWith(".dylib") && it != library }.forEach(Files::deleteIfExists)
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
        surface?.retire()
    }

    private companion object {
        const val BUILD_TIMEOUT = 300_000
        const val STATELESS = "Starts over on each save: this Model cannot be written as JSON."
        /** Marks of a refusal that comes from keeping the state, not from the user's code. */
        val STATE_REFUSED = listOf("native_state.blood", "std.Json", "derive_attr")
        /** A view file draws a model into a `ui.View`. */
        val VIEW = Regex("""\bfn\s+draw\s*\([^)]*\bui\.View<Msg>""")
    }
}
