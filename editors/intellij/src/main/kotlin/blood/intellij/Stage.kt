package blood.intellij

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.io.path.writeBytes

/**
 * A copy of the view's package, and of the packages it reaches by path, with the preview's files
 * added. The project itself is only read. [ours] holds editors/intellij/preview; [folder] is the copy.
 */
class Stage(private val folder: Path, private val ours: Path, private val core: Core) {
    /** What to build, the folders it was copied from, and a remark when that was not the package. */
    data class Plan(val entry: String, val sources: List<Path>, val note: String = "", val relock: Boolean)

    /** Brings the copy up to date with the files on disk. */
    fun prepare(view: Path): Plan {
        val home = generateSequence(view.parent) { it.parent }.firstOrNull { it.resolve("package.blood").isRegularFile() }
            ?: return alone(view, "Built from this file alone: it is in no Blood package.")
        val packages = LinkedHashMap<Path, String>()
        val left = ArrayDeque(listOf(home))
        lateinit var entry: String
        while (left.isNotEmpty()) {
            val at = left.removeFirst()
            if (at in packages) continue
            val manifest = at.resolve("package.blood")
            if (!manifest.isRegularFile()) return alone(view, "Built from this file alone: its package depends on $at, which is missing.")
            val text = manifest.readText()
            val staged = core.stage(text) ?: throw IOException("$manifest has no Package { name: .. }")
            if (at == home) entry = staged.name
            // Only the view's own package takes the preview's files; the others are copied as they are.
            packages[at] = if (at == home) staged.manifest else text
            val named = if (at == home) staged.paths else staged.paths.filter { at.resolve(it).normalize().exists() }
            left += named.map { at.resolve(it).normalize() }
        }
        val root = packages.keys.reduce(::common)
        val files = LinkedHashMap<Path, ByteArray>()
        for ((at, manifest) in packages) {
            val into = at.relativeTo(root)
            for (file in sources(at)) files[into.resolve(file.relativeTo(at))] = file.readBytes()
            files[into.resolve("package.blood")] = manifest.toByteArray()
        }
        val beside = home.relativeTo(root)
        val namespace = NAMESPACE.find(view.readText())?.value ?: throw IOException("${view.name} names no namespace")
        files[beside.resolve("native_surface.blood")] = ours.resolve("native_surface.blood").readBytes()
        files[beside.resolve("native_frame.blood")] =
            ours.resolve("frame.blood").readText().replaceFirst(NAMESPACE, namespace).toByteArray()
        if (packages.size > 1 || home != root) {
            val members = packages.keys.joinToString { "\"${it.relativeTo(root)}\"" }
            files[Path.of("workspace.blood")] = "Workspace { members: [$members] }\n".toByteArray()
        }
        // The versions the project locked, from the nearest lock at or above the package.
        val lock = generateSequence(home) { it.parent }.map { it.resolve("package.lock") }.firstOrNull { it.isRegularFile() }
        return Plan(entry, packages.keys.toList(), relock = write(files, lock))
    }

    private fun alone(view: Path, note: String): Plan {
        val files = listOf("package.blood", "native_surface.blood", "frame.blood").associate { Path.of(it) to ours.resolve(it).readBytes() }
        val text = view.readText().replaceFirst(NAMESPACE, "namespace preview").toByteArray()
        return Plan("preview", listOf(view), note, write(files + (Path.of(view.name) to text), ours.resolve("package.lock")))
    }

    /** The files under [at], without hidden ones and locks, entering only folders that [enter] allows. */
    private fun files(at: Path, enter: (Path) -> Boolean = { true }): List<Path> =
        Files.newDirectoryStream(at).use { it.toList() }.filter { !it.name.startsWith(".") && it.name != "package.lock" }.flatMap {
            if (it.isDirectory()) { if (enter(it)) files(it, enter) else emptyList() } else listOf(it).filter(Path::isRegularFile)
        }

    /** A package inside a package is its own, and build output is no source. */
    private fun sources(at: Path) = files(at) { it.name !in SKIPPED && !it.resolve("package.blood").exists() }

    /** Writes what changed, removes what went, and says whether the dependencies need locking again. */
    private fun write(files: Map<Path, ByteArray>, lock: Path?): Boolean {
        folder.createDirectories()
        val kept = files.keys.mapTo(HashSet()) { folder.resolve(it).normalize() }
        files(folder).filter { it.normalize() !in kept }.forEach(Files::delete)
        var relock = !folder.resolve("package.lock").exists()
        for ((name, bytes) in files) {
            val to = folder.resolve(name).normalize()
            if (to.isRegularFile() && to.readBytes().contentEquals(bytes)) continue
            to.parent.createDirectories()
            to.writeBytes(bytes)
            if (to.name == "package.blood") relock = true
        }
        if (relock && lock != null) folder.resolve("package.lock").writeBytes(lock.readBytes())
        return relock
    }

    private companion object {
        val NAMESPACE = Regex("""(?m)^namespace\s+[\w.]+""")
        val SKIPPED = setOf("target", "node_modules")

        fun common(a: Path, b: Path): Path = generateSequence(a) { it.parent }.first { b.startsWith(it) }
    }
}
