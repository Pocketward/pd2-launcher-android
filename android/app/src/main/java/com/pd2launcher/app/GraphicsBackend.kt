package com.pd2launcher.app

import java.io.File
import java.io.IOException

/** One implementation per engine process. The two PanVK libraries have distinct ICDs. */
enum class GraphicsBackend(val section: String? = null) {
    TURNIP,
    PRIVATE_PANVK("MALI_"),
    MALI_PANVK("MALI_PANVK_"),
    RADV("RADV_"),
    VENUS("SYSDRV_"),
    VIRGL("VIRGL_"),
    LIBHYBRIS("HYBRIS_"),
    SOFTWARE;

    /**
     * The userland file of the Vulkan driver that the game's Zink loads on this backend
     * ([RouteIdentity] checks that the game mapped it); null where the game's GL uses no Vulkan
     * driver in the game (VirGL, Software).
     */
    val vulkanDriver: String?
        get() = when (this) {
            TURNIP -> DriverChoice.TURNIP
            PRIVATE_PANVK -> DriverChoice.PANVK
            MALI_PANVK -> MaliPanvk.LIBRARY
            RADV -> Radv.LIBRARY
            VENUS -> SystemDriver.VENUS_LIBRARY
            LIBHYBRIS -> SystemDriver.HYBRIS_ICD
            VIRGL, SOFTWARE -> null
        }

    /** Check after installation. A prior install can legitimately lack the new route's files. */
    fun requireInstalled(userland: File) {
        val present = when (this) {
            TURNIP -> File(userland, DriverChoice.TURNIP).isFile
            PRIVATE_PANVK -> File(userland, DriverChoice.PANVK).isFile
            MALI_PANVK -> MaliPanvk.filesPresent(userland)
            RADV -> Radv.filesPresent(userland)
            VENUS -> SystemDriver.filesPresent(userland)
            LIBHYBRIS -> SystemDriver.hybrisFilesPresent(userland)
            VIRGL, SOFTWARE -> true
        }
        if (!present) throw IOException("Missing $name driver files after installing the userland")
    }

    companion object {
        fun forRoute(gpu: HostGpu?, route: GraphicsRoute?): GraphicsBackend = when (route) {
            GraphicsRoute.BUILT_IN -> if (gpu is MaliGpu && !gpu.jobManager) PRIVATE_PANVK else TURNIP
            GraphicsRoute.MALI_PANVK -> MALI_PANVK
            GraphicsRoute.RADV -> RADV
            GraphicsRoute.VENUS -> VENUS
            GraphicsRoute.VIRGL -> VIRGL
            GraphicsRoute.LIBHYBRIS -> LIBHYBRIS
            GraphicsRoute.SOFTWARE, null -> SOFTWARE
        }

        // MALI_PANVK_ is nested inside MALI_. The longest matching section owns the value.
        private val sections = entries.mapNotNull { it.section }.sortedByDescending { it.length }
        fun sectionOf(key: String): String? = sections.firstOrNull { key.startsWith(it) }
    }
}
