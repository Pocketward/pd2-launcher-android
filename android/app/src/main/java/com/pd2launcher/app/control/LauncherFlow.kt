@file:OptIn(ExperimentalSerializationApi::class)

package com.pd2launcher.app.control

import com.pd2launcher.app.DownloadState
import com.pd2launcher.app.FlowPage
import com.pd2launcher.app.SourceChoice
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** Decisions from the engine, belonging to the same revision as their snapshot. */
@Serializable
data class LauncherFlow(
    val check: CheckRoute,
    /** The four parts of the installation check and the next legal step (protocol 10). */
    val installation: InstallationCheck,
    val screens: SetupScreens,
    val installed: InstalledRoute,
    val download: DownloadState,
    val install: InstallDecisions,
    val keys: KeyDecisions,
    val sources: Sources,
    val play: PlayDecisions,
)

@Serializable
data class SetupScreens(val install: FlowPage, val keys: FlowPage) {
    fun visible(visited: FlowPage) = when (visited) {
        FlowPage.INSTALL -> install
        FlowPage.KEYS -> keys
        else -> visited
    }
}

@Serializable
enum class CheckRoute {
    @SerialName("waiting") WAITING,
    @SerialName("continue") CONTINUE,
    @SerialName("check_again") CHECK_AGAIN,
    @SerialName("repair") REPAIR,
}

@Serializable
enum class InstalledRoute {
    @SerialName("waiting") WAITING,
    @SerialName("play") PLAY,
    @SerialName("check_files") CHECK_FILES,
    @SerialName("repair") REPAIR,
    @SerialName("restore_runtime") RESTORE_RUNTIME,
}

@Serializable
data class Sources(val fast: SourcePlan, val blizzard: SourcePlan, val existing: SourcePlan) {
    operator fun get(choice: SourceChoice) = when (choice) {
        SourceChoice.FAST -> fast
        SourceChoice.BLIZZARD -> blizzard
        SourceChoice.EXISTING -> existing
    }
}

@Serializable
enum class SourceStart {
    @SerialName("none") NONE,
    @SerialName("pick_folder") PICK_FOLDER,
    @SerialName("download") DOWNLOAD,
    @SerialName("join_download") JOIN_DOWNLOAD,
    @SerialName("download_for_import") DOWNLOAD_FOR_IMPORT,
    @SerialName("import") IMPORT,
}

@Serializable
data class SourcePlan(
    val pages: List<FlowPage>,
    val setting: InstallSource?,
    @SerialName("select_download") val selectDownload: Boolean,
    val start: SourceStart,
)

/**
 * The installation check: the system, the runtime, the game (Diablo II and Lord of Destruction) and
 * PD2, in that order, and the next legal step. An available PD2 update is apart from damage.
 */
@Serializable
data class InstallationCheck(
    val system: SystemCheck,
    val runtime: RuntimeCheck,
    val game: PartCheck,
    val pd2: PartCheck,
    @SerialName("pd2_update_available") val pd2UpdateAvailable: Boolean,
    val next: NextStep,
)

@Serializable
@JsonClassDiscriminator("state")
sealed class SystemCheck {
    @Serializable @SerialName("checking") data object Checking : SystemCheck()
    @Serializable @SerialName("supported") data object Supported : SystemCheck()

    /** [reason]: a stable code. */
    @Serializable @SerialName("unsupported") data class Unsupported(val reason: String) : SystemCheck()
}

@Serializable
enum class RuntimeCheck {
    @SerialName("good") GOOD,
    @SerialName("missing") MISSING,
    @SerialName("needs_repair") NEEDS_REPAIR,
}

/** The game's or PD2's files: the worst state of the files that need the player, and every file that is not good. */
@Serializable
@JsonClassDiscriminator("state")
sealed class PartCheck {
    @Serializable @SerialName("not_checked") data object NotChecked : PartCheck()
    @Serializable @SerialName("good") data object Good : PartCheck()
    @Serializable @SerialName("mismatch") data class Mismatch(val files: List<PartFile>) : PartCheck()
    @Serializable @SerialName("missing") data class Missing(val files: List<PartFile>) : PartCheck()
    @Serializable @SerialName("unreadable") data class Unreadable(val files: List<PartFile>) : PartCheck()

    /** Every file that is not good was ignored as it is now. */
    @Serializable @SerialName("ignored") data class Ignored(val files: List<PartFile>) : PartCheck()
}

@Serializable
data class PartFile(val path: String, val state: PartFileState)

@Serializable
enum class PartFileState {
    @SerialName("different") DIFFERENT,
    @SerialName("missing") MISSING,
    @SerialName("unreadable") UNREADABLE,
    @SerialName("ignored") IGNORED,
}

/**
 * What the player may do about one part: Fix always; Ignore only for readable mismatches. [needs]:
 * what the part's last Fix stopped for, which its next Fix needs first (protocol 11).
 */
@Serializable
data class Decision(val ignore: Boolean, val fix: Boolean, val needs: FixNeeds?)

/** What a part's Fix needs before it can run again. */
@Serializable
enum class FixNeeds {
    /** The game's CD keys could not be read (or were refused): the player enters both. */
    @SerialName("keys") KEYS,

    /** PD2's files belong to a newer PD2: its update, then the same check. */
    @SerialName("update") UPDATE,
}

/** The two parts the player decides on, each fixed from its own backend. */
@Serializable
enum class FilePart {
    @SerialName("game") GAME,
    @SerialName("pd2") PD2,
}

@Serializable
@JsonClassDiscriminator("step")
sealed class NextStep {
    @Serializable @SerialName("waiting") data object Waiting : NextStep()

    /** The system is unsupported: only Check again. */
    @Serializable @SerialName("blocked") data object Blocked : NextStep()
    @Serializable @SerialName("repair") data object Repair : NextStep()
    @Serializable @SerialName("fix_runtime") data object FixRuntime : NextStep()
    @Serializable @SerialName("choose_source") data object ChooseSource : NextStep()
    @Serializable @SerialName("check") data object Check : NextStep()

    /** Each part that needs the player, with its own prompt. */
    @Serializable @SerialName("decide") data class Decide(val game: Decision?, val pd2: Decision?) : NextStep()
    @Serializable @SerialName("play") data object Play : NextStep()
}
