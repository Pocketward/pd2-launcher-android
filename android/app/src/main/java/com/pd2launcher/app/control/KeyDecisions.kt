package com.pd2launcher.app.control

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The engine's installer-key choices for the current launcher state. */
@Serializable
data class KeyDecisions(
    @SerialName("downloads_first") val downloadsFirst: Boolean,
    val waiting: Boolean,
    val retry: Boolean,
    @SerialName("start_on_key_page") val startOnKeyPage: Boolean,
    @SerialName("install_follows") val installFollows: Boolean,
    @SerialName("no_install_follows") val noInstallFollows: Boolean,
)
