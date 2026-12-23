package blood.intellij

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BOOLEAN
import java.lang.foreign.ValueLayout.JAVA_FLOAT
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.nio.ByteBuffer
import java.nio.file.Path
import kotlin.math.roundToInt

/** What a host tells the view, by the numbers of `ui.engine.EV_*`. */
enum class Event(val code: Int) { TICK(1), RESIZE(2), MOVE(3), DOWN(4), UP(5), SCROLL(6), KEY(7), TEXT(8), BLUR(12) }

/**
 * A Blood view built into the library at [path] by editors/intellij/preview, called through java.lang.foreign.
 * With a [state] from an earlier build it goes on from there, if that still fits.
 * Blood keeps memory and its last trap per thread, so every call belongs on the UI thread.
 */
class NativeSurface(private val path: Path, private val width: Float, private val height: Float, state: String? = null) : AutoCloseable {
    var frame by mutableStateOf<Frame?>(null)
        private set
    /** Why the view stopped, once it has. */
    var failure by mutableStateOf<String?>(null)
        private set

    private val library = BloodLibrary(path)
    private val step = library.function("step_surface", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_LONG)
    private val close = library.function("close_surface", JAVA_BOOLEAN, JAVA_LONG)
    private val save = library.optional("save_surface", JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val load = library.optional("load_surface", JAVA_BOOLEAN, JAVA_LONG, ADDRESS, JAVA_LONG)
    private val quads = Plane("quads", Frame.QUAD)
    private val runs = Plane("runs", Frame.RUN)
    private val clips = Plane("clips", Frame.CLIP)
    private val text = Plane("text", 1)
    private val memory = Arena.ofConfined()
    private val header = memory.allocate(JAVA_INT, Frame.HEADER_WORDS.toLong())
    private val handle = library.function("open_surface", JAVA_LONG, JAVA_FLOAT, JAVA_FLOAT, JAVA_BOOLEAN)
        .invokeWithArguments(width, height, false) as Long

    /** Whether the state passed in was taken over. */
    val resumed: Boolean

    init {
        checkTrap()
        resumed = state != null && failure == null && load(state)
        send(Event.RESIZE, points(width), points(height))
    }

    /** Hands the view one event and reads the frame it draws. */
    fun send(event: Event, a: Int = 0, b: Int = 0, mods: Int = 0) {
        if (failure != null) return
        val ok = step.invokeWithArguments(handle, System.nanoTime(), event.code, mods, a, b, header, Frame.HEADER_WORDS.toLong()) as Int
        checkTrap()
        if (failure != null) return
        val head = Header(header.toArray(JAVA_INT))
        if (ok == 0 || head.abi != Frame.ABI) {
            failure = "The view speaks frame format ${head.abi}; this plugin reads ${Frame.ABI}"
            return
        }
        Arena.ofConfined().use { arena ->
            frame = Frame.read(
                head, quads.read(arena, head.quads), runs.read(arena, head.runs),
                clips.read(arena, head.clips), text.read(arena, head.textBytes),
            )
        }
    }

    /** The view's `Model` as text, or null when this build cannot write it or the view has stopped. */
    fun save(): String? {
        val save = save ?: return null
        if (failure != null) return null
        return Arena.ofConfined().use { arena -> library.record(arena) { out, size -> save.invokeWithArguments(handle, out, size) as Int } }
    }

    private fun load(state: String): Boolean {
        val load = load ?: return false
        return Arena.ofConfined().use { arena ->
            val text = arena.text(state)
            load.invokeWithArguments(handle, text, text.byteSize()) as Boolean
        }
    }

    /** The same build, from its first state. */
    fun fresh() = NativeSurface(path, width, height)

    override fun close() {
        close.invokeWithArguments(handle)
        memory.close()
        failure = "Closed"
    }

    private fun checkTrap() { library.trap()?.let { failure = it } }

    private inner class Plane(name: String, private val stride: Int) {
        private val copy = library.function("read_surface_$name", JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG)

        fun read(arena: Arena, count: Int): ByteBuffer {
            val into = arena.allocate(count.toLong() * stride, 16)
            val got = if (count == 0) 0 else copy.invokeWithArguments(handle, into, count.toLong()) as Int
            check(got == count) { "The view gave $got of $count records" }
            return into.asByteBuffer()
        }
    }

    companion object {
        /** Positions and sizes travel in sixteenths of a point. */
        fun points(value: Float) = (value * 16).roundToInt()
    }
}
