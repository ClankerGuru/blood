package blood.intellij

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle
import java.nio.file.Path

/** A library built by `blood build --emit cdylib`, called through java.lang.foreign. */
class BloodLibrary(path: Path) {
    // Never unloaded: Blood leaves an exit hook on each thread that calls it, which runs its code.
    private val symbols = SymbolLookup.libraryLookup(path, Arena.global())
    private val trapped = function("blood_cdylib_last_trap", JAVA_INT)
    private val message = function("blood_last_trap_msg", ADDRESS)

    fun function(name: String, result: MemoryLayout, vararg args: MemoryLayout): MethodHandle =
        Linker.nativeLinker().downcallHandle(symbols.findOrThrow(name), FunctionDescriptor.of(result, *args))

    /** Why this thread's last call trapped, or null. A trap ends that call, not the IDE. */
    fun trap(): String? =
        if (trapped.invokeWithArguments() as Int == 0) null
        else (message.invokeWithArguments() as MemorySegment).reinterpret(1024).getString(0)
}
