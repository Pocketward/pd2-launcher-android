package com.pd2launcher.app

import androidx.annotation.StringRes

/**
 * The three drivers of Settings → Display → GPU (the owner's names): the App driver (the
 * launcher's own: Turnip, PanVK, RADV, mali-panvk), the Phone driver (the phone's own: VirGL,
 * Venus, libhybris) and the Software driver (the game drawn by the processor,
 * [GraphicsRoute.SOFTWARE]). [GraphicsRoute.player] gives a route's driver.
 */
enum class PlayerDriver { APP, PHONE, SOFTWARE }

/** The Phone driver's two ways, in the radio rows under it while it is in use. */
enum class PhoneWay(@param:StringRes val label: Int, val route: GraphicsRoute) {
    VIRGL(R.string.driver_way_virgl, GraphicsRoute.VIRGL),
    VENUS(R.string.driver_way_venus, GraphicsRoute.VENUS),
}

/**
 * The result of resolving one saved pick against the available routes. This is also
 * the input for Play's label and warning. Neither needs to choose a driver again.
 */
class DriverSelection(
    options: DriverOptions,
    val pick: PlayerDriver? = null,
    way: PhoneWay? = null,
    val software: Boolean = true,
    val forced: GraphicsRoute? = null,
) {
    val chosen = pickedRoute(options, pick, way, software)
    val route = DriverChoice.route(options, forced, chosen)
    val forcedOverride = forced != null && PhoneDriverAdvice.of(options, forced) == PhoneDriverAdvice.FORCED
    val playerOverride = forced == null && chosen != null && chosen != (options.route ?: GraphicsRoute.SOFTWARE)

    /** Report a user choice only when it matches the running route without a debug override. */
    fun isPick(running: GraphicsRoute?): Boolean =
        PhoneDriverFailure.chosen(running, chosen, forced = forced != null)

    companion object {
        /** A pick without an eligible route leaves the device's order in effect. */
        fun pickedRoute(
            options: DriverOptions,
            pick: PlayerDriver?,
            way: PhoneWay?,
            software: Boolean = true,
        ): GraphicsRoute? = when (pick) {
            PlayerDriver.SOFTWARE -> GraphicsRoute.SOFTWARE.takeIf { software }
            PlayerDriver.PHONE -> {
                val phone = options.routes.filter { it.player == PlayerDriver.PHONE }
                if (GraphicsRoute.LIBHYBRIS in phone) GraphicsRoute.LIBHYBRIS
                else way?.route?.takeIf { it in phone } ?: phone.firstOrNull()
            }
            PlayerDriver.APP -> options.routes.firstOrNull { it.player == PlayerDriver.APP }
            null -> null
        }

        fun hasApp(options: DriverOptions): Boolean = options.route?.player == PlayerDriver.APP

        /** The ordered routes already put App first and libhybris before the other Phone ways. */
        fun defaultPick(options: DriverOptions): Pair<PlayerDriver, PhoneWay?> {
            val first = options.route ?: return PlayerDriver.SOFTWARE to null
            return first.player to PhoneWay.entries.firstOrNull { it.route == first }
        }
    }
}
