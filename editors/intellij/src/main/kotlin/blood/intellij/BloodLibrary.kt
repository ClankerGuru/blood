package blood.intellij

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle
import java.nio.file.Path

/** A library built by `blood build --emit cdylib`, called through java.lang.foreign. */
class BloodLibrary(path: Path) {
    // Never unloaded. Blood leaves an exit hook on each thread that calls it, which runs its code, and
    // macOS keeps a library with Objective-C classes, as Blood's ui package has, mapped after dlclose.
    private val symbols = SymbolLookup.libraryLookup(path, Arena.global())
    private val trapped = function("blood_cdylib_last_trap", JAVA_INT)
    private val message = function("blood_last_trap_msg", ADDRESS)
    private val leave = Linker.nativeLinker().downcallHandle(symbols.findOrThrow("blood_thread_leave"), FunctionDescriptor.ofVoid())

    /** The function, or null in a library built without it. */
    fun optional(name: String, result: MemoryLayout, vararg args: MemoryLayout): MethodHandle? =
        if (symbols.find(name).isPresent) function(name, result, *args) else null

    fun function(name: String, result: MemoryLayout, vararg args: MemoryLayout): MethodHandle =
        Linker.nativeLinker().downcallHandle(symbols.findOrThrow(name), FunctionDescriptor.of(result, *args))

    /** Gives back what Blood keeps for this thread. For a library this thread is done with. */
    fun leave() { leave.invokeWithArguments() }

    /** Why this thread's last call trapped, or null. A trap ends that call, not the IDE. */
    fun trap(): String? =
        if (trapped.invokeWithArguments() as Int == 0) null
        else (message.invokeWithArguments() as MemorySegment).reinterpret(1024).getString(0)

    /**
     * The text [fill] writes into the memory it is given. It answers the size it needs, so it is
     * called again when that did not fit. Null when it answers 0 or traps.
     */
    fun record(arena: Arena, fill: (MemorySegment, Long) -> Int): String? {
        var out = arena.allocate(4096)
        var size = fill(out, out.byteSize())
        if (size > out.byteSize()) { out = arena.allocate(size.toLong()); size = fill(out, out.byteSize()) }
        if (size == 0 || trap() != null) return null
        return String(out.asSlice(0, size.toLong()).toArray(JAVA_BYTE), Charsets.UTF_8)
    }
}

/** [text] as UTF-8 for a Blood `[u8]`. */
fun Arena.text(text: String): MemorySegment = text.toByteArray().let { bytes ->
    allocate(bytes.size.toLong().coerceAtLeast(1)).asSlice(0, bytes.size.toLong()).also { it.copyFrom(MemorySegment.ofArray(bytes)) }
}
