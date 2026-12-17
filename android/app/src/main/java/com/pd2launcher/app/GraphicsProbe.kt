package com.pd2launcher.app

import android.content.Context

/**
 * The GPU, vendor reports and drivers the APK can install, independent of the last unpack.
 * Only [read] touches Android. The check, Settings and service use the same selection rules.
 */
data class GraphicsProbe(
    val gpu: HostGpu?,
    /** The APK carries the system-driver mode's server ([SystemDriver.serverInApk]). */
    val systemDriverServer: Boolean = true,
    /** The APK can supply the Venus guest. */
    val systemDriverFiles: Boolean = true,
    /**
     * The phone's own Vulkan driver ([HostGpu.phoneDriver]): [gpu] itself when only it can run the
     * game, else its report beside the built-in driver's GPU; null when none answers.
     */
    val phoneDriver: SystemDriverGpu? = null,
    /** A debug build's forced route ([SystemDriver.forced]); null in release builds and without the file. */
    val forcedRoute: GraphicsRoute? = null,
    /** The APK carries the VirGL route's server ([SystemDriver.glServerInApk]). */
    val glServer: Boolean = true,
    /** The phone's own OpenGL ES driver ([HostGpu.phoneGles]); null where it was not read or EGL did not answer. */
    val phoneGles: PhoneGlesDriver? = null,
    /** The APK carries libhybris in the system-driver part. */
    val hybris: Boolean = false,
    /** The RADV route is offered here ([Radv.allowed]) and the APK carries the part it is in. */
    val radv: Boolean = false,
    /** The mali-panvk route is offered here ([MaliPanvk.allowed]) and the APK carries the part it is in. */
    val maliPanvk: Boolean = false,
    /**
     * The phone's own drivers were read ([HostGpu.phoneDriver] and [HostGpu.phoneGles] probed them):
     * no route of the Phone driver then means it cannot run here (the GPU page greys it, decision 40).
     */
    val phoneRead: Boolean = false,
) {
    /** Which drivers can run the game here ([DriverChoice.options]). */
    val driverOptions: DriverOptions = DriverChoice.options(
        gpu, phoneDriver, systemDriverServer, systemDriverFiles, phoneGles, glServer,
        hybrisInApk = hybris, radvAllowed = radv, maliPanvkAllowed = maliPanvk,
    )

    fun select(settings: AppSettings, software: Boolean): GraphicsPlan =
        GraphicsPlan(this, settings, software)

    companion object {
        /** Loading the vendor driver is risky. Probe only when the pick or GPU calls for it. */
        fun read(
            context: Context,
            gpu: HostGpu?,
            phonePicked: Boolean,
            forced: GraphicsRoute? = SystemDriver.forced(context.filesDir),
            debug: Boolean = BuiltInDriver.debugRules(context.filesDir),
        ): GraphicsProbe {
            val reads = DriverChoice.readsPhoneDriver(forced != null, debug, phonePicked)
            val readsGl = DriverChoice.readsPhoneDriver(forced == GraphicsRoute.VIRGL, debug, phonePicked)
            val files = context.filesDir
            val native = context.applicationInfo.nativeLibraryDir
            val system = UserlandAssets.carries(context, UserlandAssets.SYSTEM_DRIVER)
            return GraphicsProbe(
                gpu = gpu,
                phoneDriver = HostGpu.phoneDriver(gpu, forced = reads),
                phoneGles = HostGpu.phoneGles(gpu, forced = readsGl),
                phoneRead = (reads && readsGl) || gpu == null || !DeviceCheck.bundledDriverKnows(gpu),
                forcedRoute = forced,
                systemDriverServer = SystemDriver.serverInApk(native) && system,
                systemDriverFiles = system,
                glServer = SystemDriver.glServerInApk(native),
                hybris = system,
                radv = Radv.allowed(files) && system,
                maliPanvk = MaliPanvk.allowed(files) && system,
            )
        }
    }
}

/** A selection stays fixed across installation, engine startup and game launch. */
class GraphicsPlan(val probe: GraphicsProbe, settings: AppSettings, software: Boolean) {
    val selection = DriverSelection(probe.driverOptions, settings.driverPick, settings.driverWay, software, probe.forcedRoute)
    val route get() = selection.route
    val backend = GraphicsBackend.forRoute(probe.gpu, route)

    fun skippedFiles(debug: Boolean): Set<String> = DriverChoice.skippedFiles(
        probe.gpu, probe.driverOptions, probe.phoneDriver, debug, selected = route,
    )
}
