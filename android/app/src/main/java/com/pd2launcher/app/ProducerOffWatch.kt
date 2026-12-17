package com.pd2launcher.app

/**
 * A swapchain whose producer of the direct present (the game's side: [producer]) turned it off or
 * did not turn it on, with its [cause] (null: the line gives none). Its frames then go through the
 * X screen. The app's present server does not see this: some causes come before the producer
 * connects to it, or with no server at all.
 */
data class ProducerOff(val producer: String, val cause: String?)

/**
 * Reads the engine's output (the game's own lines among it, line by line, [feed]) for the lines
 * where a producer of the direct present turned it off for a swapchain: Mesa's WSI (userland
 * patches mesa/0004, radv-xclipse/0004 and mesa-sysdrv/0007) and the libhybris ICD write
 * "direct present off (<cause>): the X screen", the VirGL guest (mesa/0012) "virgl direct present
 * off: the X screen". Each cause once until the frame look [take]s it; [PresentWatch] writes the
 * service log's line. Thread-safe: the engine's output reader feeds it, the frame look takes.
 */
class ProducerOffWatch {
    private val seen = LinkedHashSet<ProducerOff>()

    /** Whether [line] is a producer's off line (kept for [take]). */
    @Synchronized
    fun feed(line: String): Boolean {
        val off = parse(line) ?: return false
        seen += off
        return true
    }

    /** The off lines since the last take, each once, in their order. */
    @Synchronized
    fun take(): List<ProducerOff> = seen.toList().also { seen.clear() }

    /** A new game: lines of an earlier game do not count. */
    @Synchronized
    fun reset() {
        seen.clear()
    }

    companion object {
        /** [line]'s producer off line, or null. */
        fun parse(line: String): ProducerOff? {
            val match = LINE.find(line.trimEnd()) ?: return null
            val (source, virgl, cause) = match.destructured
            val producer = when {
                virgl.isNotEmpty() -> "VirGL"
                source == "pd2hybris" -> "libhybris"
                else -> "Mesa"
            }
            return ProducerOff(producer, cause.ifEmpty { null })
        }

        private val LINE = Regex("""(?:^|\| )(MESA|pd2hybris): (virgl )?direct present off(?: \((.+)\))?: the X screen$""")
    }
}
