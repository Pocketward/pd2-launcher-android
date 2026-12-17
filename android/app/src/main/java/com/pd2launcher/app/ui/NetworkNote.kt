package com.pd2launcher.app.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
import com.pd2launcher.app.NetworkCheck
import com.pd2launcher.app.R

/** Where the network check stands: running (with the last report, if any), or done with its report. */
sealed interface NetworkState {
    /** The report to show: the last one while a check runs again. */
    val report: NetworkCheck.Report?

    data class Checking(val previous: NetworkCheck.Report? = null) : NetworkState {
        override val report: NetworkCheck.Report? get() = previous
    }

    data class Done(override val report: NetworkCheck.Report) : NetworkState
}

/** The reported network problem and where Android exposes the app’s network permissions. */
class NetworkCheckUi(val state: NetworkState?, val onOpenSettings: () -> Unit)

/** The network check for the screens that show it; null where the app provides none (previews). */
val LocalNetworkCheck = staticCompositionLocalOf<NetworkCheckUi?> { null }

/** The player's words for a check's [result]. */
@StringRes
fun networkText(result: NetworkCheck.Result): Int = when (result) {
    NetworkCheck.Result.OK -> R.string.network_ok
    NetworkCheck.Result.BLOCKED -> R.string.network_blocked
    NetworkCheck.Result.NO_NETWORK -> R.string.network_none
    NetworkCheck.Result.DNS -> R.string.network_dns
    NetworkCheck.Result.BLIZZARD_UNREACHABLE -> R.string.network_blizzard
    NetworkCheck.Result.PD2_UNREACHABLE -> R.string.network_pd2
    NetworkCheck.Result.UNREACHABLE -> R.string.network_unreachable
}
