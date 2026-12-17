package com.pd2launcher.app

/**
 * What the game really runs, once for each game: one line in the service log with the graphics
 * libraries mapped in Game.exe ([read]: its `/proc/<pid>/maps`; [mapped]), whether the plan's
 * Vulkan driver ([GraphicsBackend.vulkanDriver]) is one of them, and how many of the
 * game's first frames went straight to the screen (the direct present, [PresentServer]) and how
 * many through the X screen. The environment line ([ProgramEnvironments]) tells what the game was
 * asked to load; this line tells what it loaded, which libglvnd and the Vulkan loader decide.
 * The line comes when the game has counted [FRAMES] presents: by then it has its GL context and
 * its swapchain. Without them, from [WAIT_MS] after its start, Game.exe's maps are read every
 * [RETRY_MS]; the line comes once they show a graphics driver (libgallium or a Vulkan driver),
 * so a slow start never gives a false "not mapped". A game that draws with no GPU (the Software
 * plan, or DirectDraw with GDI: [noGpu]) gets its line at the first such read. A game that ends
 * before gets no line. The app's own folders are written by their short names
 * ([ProcessStarter.shortened]). Not thread-safe: the session service's frame look uses it alone.
 */
class RouteIdentity(private val read: (Int) -> String, private val folders: List<Pair<String, String>>) {
    private var running = false
    private var written = false
    /** The earliest time of the next read of the maps without [FRAMES] presents. */
    private var nextRead = 0L
    /**
     * The present counter's and the direct present's counts at the game's first look: the presents
     * of earlier games, not this one's. 0 for one that was not there then: it counts from 0.
     */
    private var startPresents = 0L
    private var startDirect = 0L

    /**
     * The line for a look at [now] (elapsed real time, ms), if it is due: the game [running] or
     * not, the present counter's count [presents] (every frame, on both ways; null: no counter),
     * the direct present's count [direct] (null: no server), the running engine's [backend],
     * whether the game draws with no GPU ([noGpu]: GDI), and the [game] process (read only when
     * the line can be due; null: none runs).
     */
    fun next(
        now: Long, running: Boolean, presents: Long?, direct: Long?, backend: GraphicsBackend?, noGpu: Boolean, game: () -> UidProcess?,
    ): String? {
        if (running != this.running) {
            this.running = running
            written = false
            nextRead = now + WAIT_MS
            startPresents = presents ?: 0
            startDirect = direct ?: 0
        }
        if (!running || written) return null
        // A counter or a server that started again meanwhile counts from 0.
        if (presents != null && presents < startPresents) startPresents = 0
        if (direct != null && direct < startDirect) startDirect = 0
        val shown = presents?.let { it - startPresents }
        val framesCame = (shown ?: 0) >= FRAMES
        if (!framesCame && now < nextRead) return null
        val straight = direct?.let { it - startDirect }
        val process = game()
        val maps = process?.let {
            try {
                read(it.pid)
            } catch (error: Exception) {
                written = true
                return "graphics of ${it.name} (pid ${it.pid}): its libraries are not readable ($error)"
            }
        }
        val libraries = maps?.let(::mapped).orEmpty()
        val drawsWithGpu = !noGpu && backend != GraphicsBackend.SOFTWARE
        if (!framesCame && (process == null || (drawsWithGpu && !driversLoaded(libraries, backend)))) {
            nextRead = now + RETRY_MS
            return null
        }
        written = true
        if (process == null) return "graphics of the game: no ${LauncherGame.PROCESS} runs"
        return line(process, libraries, backend, shown, straight, folders, gpu = drawsWithGpu)
    }

    companion object {
        /** How many presents the game counts before the line. */
        const val FRAMES = 60L

        /** How long after the game's start the maps are read without [FRAMES] presents. */
        const val WAIT_MS = 30_000L

        /** Without [FRAMES] presents and with no graphics driver mapped yet: the time to the next read. */
        const val RETRY_MS = 10_000L

        /**
         * The graphics libraries in [maps] (the text of `/proc/<pid>/maps`), each path once, in the
         * order of their first mapping: Mesa's GL (libgallium), libglvnd's GLX and EGL vendors,
         * the Vulkan drivers (`libvulkan_*`), and an Android Vulkan driver that libhybris loads
         * (`vulkan.*.so`).
         */
        fun mapped(maps: String): List<String> = maps.lineSequence().mapNotNull { row ->
            PATH.find(row)?.groupValues?.get(1)?.removeSuffix(DELETED)
        }.filter { path -> graphics(path.substringAfterLast('/')) }.distinct().toList()

        /**
         * Whether [libraries] ([mapped]) show the game's drivers loaded: Mesa's GL (libgallium),
         * and a Vulkan driver too where the plan's GL runs on one ([GraphicsBackend.vulkanDriver]).
         * Zink loads its Vulkan driver after libgallium: a read between the two is not the answer.
         */
        private fun driversLoaded(libraries: List<String>, backend: GraphicsBackend?): Boolean {
            val names = libraries.map { it.substringAfterLast('/') }
            val vulkan = names.any { it.startsWith(VULKAN) || it.startsWith("vulkan.") }
            return if (backend?.vulkanDriver != null) vulkan else vulkan || names.any { it.startsWith(GALLIUM) }
        }

        /** Whether the file [name] is a graphics library of [mapped]. */
        fun graphics(name: String): Boolean =
            LIBRARIES.any { name.startsWith(it) && ".so" in name } || (name.startsWith("vulkan.") && name.endsWith(".so"))

        /**
         * The line for [process] with its [libraries] ([mapped]), the plan's [backend], and the
         * game's [presents] and [direct] presents since it started (null: not counted). A game
         * that draws without the GPU ([gpu] false) has no plan's driver to check.
         */
        fun line(
            process: UidProcess, libraries: List<String>, backend: GraphicsBackend?, presents: Long?, direct: Long?,
            folders: List<Pair<String, String>>, gpu: Boolean = true,
        ): String {
            val loaded = if (libraries.isEmpty()) {
                "no graphics library mapped"
            } else {
                "mapped " + libraries.joinToString(", ") { ProcessStarter.shortened(it, folders) }
            }
            val checks = if (!gpu) {
                "; the game draws without the GPU"
            } else {
                val gl = if (libraries.none { it.substringAfterLast('/').startsWith(GALLIUM) }) "; no Mesa GL (libgallium) mapped" else ""
                gl + backend?.vulkanDriver?.let { driver ->
                    if (libraries.any { it.endsWith("/$driver") }) "; the plan's Vulkan driver is in use" else "; the plan's Vulkan driver $driver is NOT mapped"
                }.orEmpty()
            }
            return "graphics of ${process.name} (pid ${process.pid}), plan ${backend ?: "none"}: $loaded$checks; ${frames(presents, direct)}"
        }

        /** The game's first [presents] by way: [direct] went straight to the screen, the rest through the X screen. */
        private fun frames(presents: Long?, direct: Long?): String {
            if (presents == null) return if ((direct ?: 0) > 0) "its first frames: $direct straight to the screen, the X screen's not counted" else "frames not counted"
            if (presents == 0L) return "no frames yet"
            val straight = (direct ?: 0).coerceIn(0, presents)
            return "its first $presents frames: $straight straight to the screen, ${presents - straight} through the X screen"
        }

        private const val GALLIUM = "libgallium"
        private const val VULKAN = "libvulkan_"
        private val LIBRARIES = listOf(GALLIUM, "libGLX_", "libEGL_", VULKAN)

        /** A maps row's path: the sixth field, after the address, permissions, offset, device and inode. */
        private val PATH = Regex("""^\S+\s+\S+\s+\S+\s+\S+\s+\d+\s+(/.*)$""")
        private const val DELETED = " (deleted)"
    }
}
