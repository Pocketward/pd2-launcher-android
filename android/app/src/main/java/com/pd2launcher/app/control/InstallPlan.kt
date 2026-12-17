package com.pd2launcher.app.control

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class InstallPage {
    @SerialName("keys") KEYS,
    @SerialName("progress") PROGRESS,
    @SerialName("repair") REPAIR,
}

@Serializable
enum class InstallStartAction {
    @SerialName("project_diablo") PROJECT_DIABLO,
    @SerialName("import") IMPORT,
    @SerialName("held_keys") HELD_KEYS,
    @SerialName("key_page") KEY_PAGE,
    @SerialName("download_again") DOWNLOAD_AGAIN,
}

@Serializable
data class InstallDecisions(
    val page: InstallPage?,
    @SerialName("page_for_import") val pageForImport: InstallPage?,
    val start: InstallStartAction,
    @SerialName("start_with_held_keys") val startWithHeldKeys: InstallStartAction,
    @SerialName("start_for_import") val startForImport: InstallStartAction,
    @SerialName("start_without_connection") val startWithoutConnection: InstallStartAction,
    @SerialName("import_can_start") val importCanStart: Boolean,
    @SerialName("active_install_job") val activeInstallJob: Job?,
    val settled: Boolean,
    @SerialName("continues_base_game_to_pd2") val continuesBaseGameToPd2: Boolean,
)
