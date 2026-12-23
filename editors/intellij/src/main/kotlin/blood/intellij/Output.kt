package blood.intellij

/** The last [MAX_LINES] lines a command printed. Immutable, so the UI can read it from any thread. */
data class Output(val lines: List<String> = emptyList(), val dropped: Int = 0, private val open: Boolean = false) {
    /** Adds a chunk of process output, which may start or stop in the middle of a line. */
    operator fun plus(chunk: String): Output {
        if (chunk.isEmpty()) return this
        val added = chunk.replace("\r\n", "\n").split("\n").toMutableList()
        val ends = added.last().isEmpty()
        if (ends) added.removeLast()
        val all = if (open && lines.isNotEmpty() && added.isNotEmpty()) {
            lines.dropLast(1) + (lines.last() + added.first()) + added.drop(1)
        } else {
            lines + added
        }
        val extra = (all.size - MAX_LINES).coerceAtLeast(0)
        return Output(all.drop(extra), dropped + extra, !ends)
    }

    companion object {
        const val MAX_LINES = 1000
    }
}
