@file:OptIn(ExperimentalSerializationApi::class)

package com.pd2launcher.app.control

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator

// The Control channel's messages, field for field and in the same order as the
// engine's serde types for the channel (the source of truth). Every Rust
// `Option` is a nullable field without a default, so it is always written (as
// null when absent), as serde writes it. Integers: u32 and u64 are Long, u8 Int.

/**
 * Protocol 9 requires the engine's launcher flow in every snapshot ([Snapshot.flow]). Protocol 10 adds
 * the installation check to the flow ([LauncherFlow.installation]), unreadable files, the Fix jobs, and
 * the commands [Command.IgnoreGameFiles] and [Command.FixGameFiles].
 */
const val PROTOCOL: Int = 12

/** The JSON settings both directions use: internally tagged by `type`, strict. */
val ControlJson: Json = Json { classDiscriminator = "type" }

/** What the app sends. */
@Serializable
sealed class AppMessage {
    /** The first message, and only the first. */
    @Serializable
    @SerialName("hello")
    data class Hello(
        val protocol: Int,
        @SerialName("app_version") val appVersion: String,
        @SerialName("host_facts") val hostFacts: HostFacts,
    ) : AppMessage()

    /** One player action; `seq` is the app's own counter. */
    @Serializable
    @SerialName("command")
    data class CommandMessage(val seq: Long, val intent: Command) : AppMessage()
}

/** What the engine sends. */
@Serializable
sealed class EngineMessage {
    @Serializable
    @SerialName("welcome")
    data class Welcome(
        val protocol: Int,
        @SerialName("launcher_version") val launcherVersion: String,
        /** What the engine can do beyond its protocol (`gdi_adjmouse`: the Software driver); an engine without the field has none. */
        val capabilities: List<String> = emptyList(),
    ) : EngineMessage()

    @Serializable
    @SerialName("refused")
    data class Refused(val supported: List<Long>) : EngineMessage()

    /** The whole state the app shows; `seq` counts the snapshots sent, from 1. */
    @Serializable
    @SerialName("snapshot")
    data class SnapshotMessage(val seq: Long, val snapshot: Snapshot) : EngineMessage()

    /** The command `seq` was not taken (0: not known, or the engine failed). */
    @Serializable
    @SerialName("command_error")
    data class CommandError(val seq: Long, val reason: String) : EngineMessage()
}

/** The Android host, as the app measured it before starting the engine. */
@Serializable
data class HostFacts(
    @SerialName("android_release") val androidRelease: String,
    val sdk: Long,
    @SerialName("device_model") val deviceModel: String,
    @SerialName("gpu_name") val gpuName: String,
    @SerialName("chip_id") val chipId: Long,
    @SerialName("kernel_release") val kernelRelease: String,
    @SerialName("page_size") val pageSize: Long,
    @SerialName("data_dir") val dataDir: String,
) {
    /** Holds [collect] (HostFactsCollect.kt), which needs an Android context. */
    companion object
}

/** A player action. */
@Serializable
sealed class Command {
    @Serializable @SerialName("navigate")
    data class Navigate(val destination: Destination) : Command()

    @Serializable @SerialName("select_installer_media")
    data class SelectInstallerMedia(val path: String) : Command()

    @Serializable @SerialName("use_blizzard_download")
    data object UseBlizzardDownload : Command()

    @Serializable @SerialName("edit_step")
    data class EditStep(val step: Step) : Command()

    @Serializable @SerialName("close_editor")
    data object CloseEditor : Command()

    @Serializable @SerialName("stop_and_change")
    data class StopAndChange(val step: Step) : Command()

    @Serializable @SerialName("dismiss_stop_result")
    data object DismissStopResult : Command()

    @Serializable @SerialName("dismiss_result")
    data object DismissResult : Command()

    @Serializable @SerialName("check_again")
    data object CheckAgain : Command()

    @Serializable @SerialName("save_download_source")
    data class SaveDownloadSource(val artifact: Artifact, val url: String) : Command()

    @Serializable @SerialName("reset_download_source")
    data class ResetDownloadSource(val artifact: Artifact) : Command()

    /**
     * Both CD keys, sent after the player confirmed Blizzard's terms in the app's dialog. This
     * class exists for the decoder tests and fixtures only: the app sends keys with
     * [ControlChannel.sendAuthorize], which never makes them a String. `toString` hides them.
     */
    @Serializable @SerialName("authorize")
    class Authorize(
        @SerialName("d2_key") val d2Key: String,
        @SerialName("lod_key") val lodKey: String,
    ) : Command() {
        override fun toString(): String = "Authorize([REDACTED], [REDACTED])"

        override fun equals(other: Any?): Boolean = other is Authorize && d2Key == other.d2Key && lodKey == other.lodKey

        override fun hashCode(): Int = 0
    }

    @Serializable @SerialName("continue_installation")
    data object ContinueInstallation : Command()

    @Serializable @SerialName("download_all")
    data object DownloadAll : Command()

    @Serializable @SerialName("import_existing_install")
    data class ImportExistingInstall(val mode: ImportMode) : Command()

    @Serializable @SerialName("install_project_diablo")
    data object InstallProjectDiablo : Command()

    @Serializable @SerialName("select_existing_install")
    data class SelectExistingInstall(val path: String) : Command()

    @Serializable @SerialName("use_default_installer_source")
    data object UseDefaultInstallerSource : Command()

    @Serializable @SerialName("request_safe_stop")
    data object RequestSafeStop : Command()

    @Serializable @SerialName("apply_update")
    data object ApplyUpdate : Command()

    /**
     * Play, with the X screen's size in pixels when known (the game resolution), the graphics
     * driver, the D2GL graphics profile (Automatic resolved; null: the game's graphics stay),
     * whether the game gets Box64's strict x86 memory order (the app always sends false: the game
     * runs with Box64's defaults) and Detailed logging ([com.pd2launcher.app.AppSettings.detailedLogging]).
     * The engine's type has no `display`: the engine accepts it and does not use it. Thus `display`
     * has a default and is not written when it is null, as in the engine's fixture.
     */
    @Serializable @SerialName("launch_game")
    data class LaunchGame(
        val display: DisplaySize? = null,
        @SerialName("graphics_driver") val graphicsDriver: GraphicsDriver,
        @SerialName("graphics_profile") val graphicsProfile: GraphicsProfile?,
        @SerialName("strict_memory_order") val strictMemoryOrder: Boolean,
        @SerialName("detailed_logging") val detailedLogging: Boolean,
    ) : Command()

    /**
     * The official PD2 launcher, in the game environment; the press of its button is the
     * confirmation. Whether a game that it starts gets Box64's strict x86 memory order is as for
     * [LaunchGame] (false), and Detailed logging ([com.pd2launcher.app.AppSettings.detailedLogging]).
     */
    @Serializable @SerialName("open_official_launcher")
    data class OpenOfficialLauncher(
        @SerialName("strict_memory_order") val strictMemoryOrder: Boolean,
        @SerialName("detailed_logging") val detailedLogging: Boolean,
    ) : Command()

    @Serializable @SerialName("start_over")
    data object StartOver : Command()

    @Serializable @SerialName("retry_location")
    data object RetryLocation : Command()

    @Serializable @SerialName("change_settings")
    data class ChangeSettings(val change: SettingChange) : Command()

    @Serializable @SerialName("export_diagnostics")
    data object ExportDiagnostics : Command()

    @Serializable @SerialName("reveal_report")
    data object RevealReport : Command()

    @Serializable @SerialName("dismiss_report")
    data object DismissReport : Command()

    @Serializable @SerialName("request_full_snapshot")
    data object RequestFullSnapshot : Command()

    /**
     * Stop a running Download, then remove what the Launcher's own downloads made (protocol 6):
     * sent when an import starts. It drops keys that wait for Download.
     */
    @Serializable @SerialName("discard_downloads")
    data object DiscardDownloads : Command()

    /**
     * Check game files (the capability [com.pd2launcher.app.GameFileCheck.CAPABILITY]): the engine
     * compares the game's files with the official ones and only reports ([Snapshot.gameFileCheck]).
     */
    @Serializable @SerialName("check_game_files")
    data object CheckGameFiles : Command()

    /**
     * The opening's check (protocol 12): the engine reads only the files that changed since a check
     * read them, and compares Project Diablo 2's with the version it accepted, with no network.
     */
    @Serializable @SerialName("check_opening_files")
    data object CheckOpeningFiles : Command()

    /** The player closed the result of Check game files: the snapshot has none from then on. */
    @Serializable @SerialName("dismiss_game_file_check")
    data object DismissGameFileCheck : Command()

    /**
     * Ignore [part]'s mismatched files as they are now (protocol 10): nothing is changed or downloaded.
     * Only when [LauncherFlow.installation]'s next step offers it for that part.
     */
    @Serializable @SerialName("ignore_game_files")
    data class IgnoreGameFiles(val part: FilePart) : Command()

    /** Fix [part]'s files from its own backend, then the engine checks again (protocol 10). */
    @Serializable @SerialName("fix_game_files")
    data class FixGameFiles(val part: FilePart) : Command()

    /**
     * Fix the game with both CD keys (protocol 11), when the flow's decision on the game needs
     * [FixNeeds.KEYS]. As for [Authorize], this class exists for the decoder tests and fixtures
     * only: the app sends keys with [ControlChannel.sendFixGameWithKeys], which never makes them a
     * String. `toString` hides them.
     */
    @Serializable @SerialName("fix_game_with_keys")
    class FixGameWithKeys(
        @SerialName("d2_key") val d2Key: String,
        @SerialName("lod_key") val lodKey: String,
    ) : Command() {
        override fun toString(): String = "FixGameWithKeys([REDACTED], [REDACTED])"

        override fun equals(other: Any?): Boolean = other is FixGameWithKeys && d2Key == other.d2Key && lodKey == other.lodKey

        override fun hashCode(): Int = 31 * d2Key.hashCode() + lodKey.hashCode()
    }
}

@Serializable
enum class Destination {
    @SerialName("operations") OPERATIONS,
    @SerialName("settings") SETTINGS,
    @SerialName("diagnostics") DIAGNOSTICS,
}

/** One of the Launcher's six setup steps. */
@Serializable
enum class Step {
    @SerialName("device") DEVICE,
    @SerialName("setup") SETUP,
    @SerialName("download") DOWNLOAD,
    @SerialName("install_d2") INSTALL_D2,
    @SerialName("install_pd2") INSTALL_PD2,
    @SerialName("play") PLAY,
}

@Serializable
enum class ImportMode {
    @SerialName("copy") COPY,
    @SerialName("in_place") IN_PLACE,
}

@Serializable
enum class Artifact {
    @SerialName("wine") WINE,
    @SerialName("gecko") GECKO,
    @SerialName("wine_mono") WINE_MONO,
    @SerialName("dotnet_desktop") DOTNET_DESKTOP,
    @SerialName("d2_installer") D2_INSTALLER,
    @SerialName("lod_installer") LOD_INSTALLER,
    @SerialName("pd2_installer") PD2_INSTALLER,
    @SerialName("pd2_client_base") PD2_CLIENT_BASE,
    @SerialName("fex") FEX,
    @SerialName("fex_root_fs") FEX_ROOT_FS,
}

@Serializable
data class DisplaySize(val width: Long, val height: Long)

/**
 * The graphics driver a Play uses: the App userland's Turnip as it is, or with its Compatibility
 * values (`PD2_APP_WINE_COMPATIBILITY_*` in userland.env).
 */
@Serializable
enum class GraphicsDriver {
    @SerialName("standard") STANDARD,
    @SerialName("compatibility") COMPATIBILITY,
}

/**
 * D2GL's graphics profile a Play sends ([com.pd2launcher.app.GraphicsProfiles]): the engine writes
 * its values into the game's `d2gl.json` when it is not the profile last applied there.
 */
@Serializable
enum class GraphicsProfile {
    /** Project Diablo 2's own D2GL settings. */
    @SerialName("default") DEFAULT,

    /** D2GL's advanced settings tuned down for older devices: a simpler shader, no sharpening, no bloom. */
    @SerialName("performance") PERFORMANCE,
}

@Serializable
@JsonClassDiscriminator("setting")
sealed class SettingChange {
    @Serializable @SerialName("renderer")
    data class Renderer(val renderer: com.pd2launcher.app.control.Renderer) : SettingChange()

    @Serializable @SerialName("direct_draw_renderer")
    data class DirectDrawRenderer(val renderer: com.pd2launcher.app.control.DirectDrawRenderer) : SettingChange()

    @Serializable @SerialName("skip_to_bnet")
    data class SkipToBnet(val enabled: Boolean) : SettingChange()

    @Serializable @SerialName("sound_in_background")
    data class SoundInBackground(val enabled: Boolean) : SettingChange()

    /**
     * Project Diablo 2's update checks (protocol 5): off, none runs and the client plays as
     * installed. Sent only to an engine whose snapshot names the setting ([Settings.updateChecks]).
     */
    @Serializable @SerialName("update_checks")
    data class UpdateChecks(val enabled: Boolean) : SettingChange()

    /**
     * Where Blizzard's installers come from, from the next Download or install step on
     * (protocol 6): the Diablo II source page sends it with its Continue.
     */
    @Serializable @SerialName("install_source")
    data class InstallSource(val source: com.pd2launcher.app.control.InstallSource) : SettingChange()

    /**
     * The player's own start options (protocol 8), which Play adds after the Launcher's own when
     * it starts the game; empty for none. The engine refuses more than 200 characters, a control
     * character or a double quote ([com.pd2launcher.app.LauncherSettings.typedCustomArguments]).
     */
    @Serializable @SerialName("custom_arguments")
    data class CustomArguments(val arguments: String) : SettingChange()

    /**
     * The program Play starts (protocol 8): a path in the game folder, `ProjectD2/Game.exe` by
     * default. The engine refuses the paths that
     * [com.pd2launcher.app.LauncherSettings.typedProgramPath] refuses, and a file that is not in
     * the game folder (`program-path-missing`).
     */
    @Serializable @SerialName("game_program")
    data class GameProgram(val path: String) : SettingChange()

    /**
     * The program the official PD2 launcher button opens (protocol 8): a path in the game folder,
     * `ProjectD2/PD2Launcher.exe` by default, with the rules of [GameProgram].
     */
    @Serializable @SerialName("launcher_program")
    data class LauncherProgram(val path: String) : SettingChange()

    /**
     * The player's own start options for the official PD2 launcher (protocol 8), with the rules of
     * [CustomArguments]; empty for none.
     */
    @Serializable @SerialName("launcher_custom_arguments")
    data class LauncherCustomArguments(val arguments: String) : SettingChange()
}

/**
 * Where Blizzard's Diablo II and Lord of Destruction installers come from: Blizzard's own
 * downloader and installers under Wine (the engine's default), or the direct download, which
 * fetches the same files and installs them without Wine.
 */
@Serializable
enum class InstallSource {
    @SerialName("official") OFFICIAL,
    @SerialName("direct_download") DIRECT_DOWNLOAD,
}

@Serializable
enum class Renderer {
    @SerialName("glide") GLIDE,
    @SerialName("direct_draw") DIRECT_DRAW,
}

@Serializable
enum class DirectDrawRenderer {
    @SerialName("pd2") PD2,
    @SerialName("open_gl") OPEN_GL,
    @SerialName("direct3d9") DIRECT3D9,
    @SerialName("software") SOFTWARE,
}

/** Everything the app's screens show, as one value. */
@Serializable
data class Snapshot(
    val flow: LauncherFlow,
    val host: Host,
    val missing: List<Finding>,
    val installation: Installation,
    @SerialName("interrupted_stage") val interruptedStage: Stage?,
    val update: Update,
    val step: Step,
    @SerialName("running_step") val runningStep: Step?,
    val editing: Step?,
    val authorized: Boolean,
    val installer: Installer,
    @SerialName("installer_rejection") val installerRejection: String?,
    val operation: Operation?,
    @SerialName("active_job") val activeJob: Job?,
    val result: ResultCard?,
    @SerialName("stop_result") val stopResult: StopResult?,
    val game: Game,
    @SerialName("game_notice") val gameNotice: GameNotice?,
    @SerialName("launch_preflight_passed") val launchPreflightPassed: Boolean,
    @SerialName("unresolved_journal") val unresolvedJournal: Boolean,
    @SerialName("game_software_rendering") val gameSoftwareRendering: Boolean,
    /**
     * The installed copy's language as Diablo II names it (`eng`, `chi`, `kor`, ...), when the engine
     * read it. PD2 needs `eng`; another one is a warning on Play, never a gate.
     */
    @SerialName("game_language") val gameLanguage: String?,
    /** The last audit found the game environment set up: Install's first task is done. */
    @SerialName("environment_ready") val environmentReady: Boolean,
    val downloads: Downloads,
    val location: Location?,
    @SerialName("location_error") val locationError: String?,
    @SerialName("game_folder") val gameFolder: GameFolder?,
    val settings: Settings,
    @SerialName("download_sources") val downloadSources: List<DownloadSource>,
    val report: Report?,
    /**
     * Check game files: it runs, or its result until the player dismisses it. Absent (not null)
     * when there is none, and always from an engine without the capability: the one snapshot
     * field with a default, so the app decodes both.
     */
    @SerialName("game_file_check") val gameFileCheck: GameFileCheck? = null,
)

@Serializable
enum class Host {
    @SerialName("checking") CHECKING,
    @SerialName("supported") SUPPORTED,
    @SerialName("unsupported") UNSUPPORTED,
}

/**
 * A host finding by its wire name. One this app does not know yet (a newer engine's) is
 * [UNKNOWN] ([FindingSerializer]), so the snapshot still decodes and the finding still shows.
 */
@Serializable(with = FindingSerializer::class)
enum class Finding(val wire: String) {
    DISPLAY_SESSION("display_session"),
    FEX("fex"),
    FEX_ROOT_FS("fex_root_fs"),
    PAGE_SIZE("page_size"),
    WINE_CANNOT_RUN("wine_cannot_run"),
    IA32_EXECUTION("ia32_execution"),
    NO_EXEC("no_exec"),
    I386_LOADER("i386_loader"),
    LIBRARIES("libraries"),
    WINE_LIBRARY_X11("wine_library_x11"),
    WINE_LIBRARY_XEXT("wine_library_xext"),
    WINE_LIBRARY_FREE_TYPE("wine_library_free_type"),
    WINE_LIBRARY_FONTCONFIG("wine_library_fontconfig"),
    WINE_LIBRARY_OPEN_GL("wine_library_open_gl"),
    LIBUNWIND("libunwind"),
    X_WAYLAND("xwayland"),
    VULKAN_LOADER("vulkan_loader"),
    VULKAN_DRIVER("vulkan_driver"),
    HARDWARE_GRAPHICS("hardware_graphics"),
    LAUNCHER_BUILD("launcher_build"),
    ARCHITECTURE("architecture"),
    HOST_INFORMATION("host_information"),
    UNCERTIFIED_BUILD("uncertified_build"),
    /** Not one of the above: never sent by this engine version. */
    UNKNOWN("unknown"),
}

object FindingSerializer : KSerializer<Finding> {
    override val descriptor = PrimitiveSerialDescriptor("com.pd2launcher.app.control.Finding", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Finding) = encoder.encodeString(value.wire)

    override fun deserialize(decoder: Decoder): Finding {
        val wire = decoder.decodeString()
        return Finding.entries.firstOrNull { it.wire == wire } ?: Finding.UNKNOWN
    }
}

@Serializable
enum class Installation {
    @SerialName("needs_base_game") NEEDS_BASE_GAME,
    @SerialName("needs_expansion") NEEDS_EXPANSION,
    @SerialName("needs_client") NEEDS_CLIENT,
    /**
     * The game is installed and a part of the game environment is missing. The desktop sets it up
     * in place; for an installed game the app offers only Repair's Start over ([com.pd2launcher.app.Onboarding.installed]).
     */
    @SerialName("needs_runtime") NEEDS_RUNTIME,
    @SerialName("repair_required") REPAIR_REQUIRED,
    @SerialName("indeterminate") INDETERMINATE,
    @SerialName("stage_interrupted") STAGE_INTERRUPTED,
    @SerialName("ready") READY,
}

@Serializable
enum class Stage {
    @SerialName("prefix") PREFIX,
    @SerialName("base_game") BASE_GAME,
    @SerialName("expansion") EXPANSION,
}

@Serializable
enum class Update {
    @SerialName("unknown") UNKNOWN,
    @SerialName("checking") CHECKING,
    @SerialName("up_to_date") UP_TO_DATE,
    @SerialName("available") AVAILABLE,
    @SerialName("check_failed") CHECK_FAILED,
}

/** How Diablo II is to be installed. */
@Serializable
@JsonClassDiscriminator("kind")
sealed class Installer {
    @Serializable @SerialName("not_selected")
    data object NotSelected : Installer()

    @Serializable @SerialName("folder")
    data class Folder(val path: String) : Installer()

    @Serializable @SerialName("blizzard_download")
    data object BlizzardDownload : Installer()

    @Serializable @SerialName("invalid")
    data class Invalid(val reason: String) : Installer()

    @Serializable @SerialName("existing")
    data class Existing(
        val path: String,
        val problem: ExistingProblem?,
        @SerialName("copy_bytes") val copyBytes: Long,
        @SerialName("in_place_possible") val inPlacePossible: Boolean,
    ) : Installer()
}

@Serializable
@JsonClassDiscriminator("code")
sealed class ExistingProblem {
    @Serializable @SerialName("not_found") data object NotFound : ExistingProblem()
    @Serializable @SerialName("unreadable") data object Unreadable : ExistingProblem()
    @Serializable @SerialName("not_diablo") data object NotDiablo : ExistingProblem()

    @Serializable @SerialName("unsupported_version")
    data class UnsupportedVersion(val version: String?) : ExistingProblem()

    @Serializable @SerialName("modified_game") data object ModifiedGame : ExistingProblem()
    @Serializable @SerialName("archive_mismatch") data object ArchiveMismatch : ExistingProblem()
    @Serializable @SerialName("no_expansion") data object NoExpansion : ExistingProblem()

    @Serializable @SerialName("missing_file")
    data class MissingFile(val file: String) : ExistingProblem()

    @Serializable @SerialName("links") data object Links : ExistingProblem()
    @Serializable @SerialName("inside_launcher") data object InsideLauncher : ExistingProblem()
    @Serializable @SerialName("unsupported_path") data object UnsupportedPath : ExistingProblem()
}

@Serializable
data class Operation(
    val phase: Phase,
    val status: OperationStatus,
    val title: String,
    val detail: String,
    val progress: Progress?,
    val mutating: Boolean,
    val failure: String?,
    val job: Job?,
    /** While the game environment is set up: the part running, once the first has started. */
    val environment: EnvironmentSetup?,
)

/** One setup of the game environment: the parts it runs, in order, and the one running. */
@Serializable
data class EnvironmentSetup(val part: EnvironmentPart, val parts: List<EnvironmentPart>)

@Serializable
enum class EnvironmentPart {
    /** Wine unpacked and Windows set up. */
    @SerialName("windows") WINDOWS,
    /** Wine Gecko. */
    @SerialName("web_components") WEB_COMPONENTS,
    /** Wine Mono. */
    @SerialName("dotnet") DOTNET,
    /** The .NET Desktop Runtime the official PD2 launcher needs. */
    @SerialName("launcher_support") LAUNCHER_SUPPORT,
}

@Serializable
enum class Phase {
    @SerialName("host_audit") HOST_AUDIT,
    @SerialName("runtime_acquisition") RUNTIME_ACQUISITION,
    @SerialName("prefix_initialization") PREFIX_INITIALIZATION,
    @SerialName("base_game_install") BASE_GAME_INSTALL,
    @SerialName("expansion_install") EXPANSION_INSTALL,
    @SerialName("base_game_download") BASE_GAME_DOWNLOAD,
    @SerialName("expansion_download") EXPANSION_DOWNLOAD,
    @SerialName("import_game") IMPORT_GAME,
    @SerialName("client_download") CLIENT_DOWNLOAD,
    @SerialName("verification") VERIFICATION,
    @SerialName("promotion") PROMOTION,
    @SerialName("repair") REPAIR,
    @SerialName("game_execution") GAME_EXECUTION,
    @SerialName("official_launcher") OFFICIAL_LAUNCHER,
    @SerialName("reset") RESET,
    @SerialName("relocation") RELOCATION,
}

@Serializable
enum class OperationStatus {
    @SerialName("queued") QUEUED,
    @SerialName("planning") PLANNING,
    @SerialName("running") RUNNING,
    @SerialName("safe_stopping") SAFE_STOPPING,
    @SerialName("verifying") VERIFYING,
    @SerialName("committing") COMMITTING,
    @SerialName("succeeded") SUCCEEDED,
    @SerialName("failed") FAILED,
    @SerialName("indeterminate") INDETERMINATE,
    @SerialName("cancelled") CANCELLED,
}

/** How far the operation is; each part only when known. */
@Serializable
data class Progress(
    val percent: Int?,
    val completed: Long?,
    val total: Long?,
    val unit: String?,
    val summary: String?,
)

@Serializable
enum class Job {
    @SerialName("download") DOWNLOAD,
    @SerialName("install_base_game") INSTALL_BASE_GAME,
    @SerialName("install_project_diablo") INSTALL_PROJECT_DIABLO,
    @SerialName("update") UPDATE,
    @SerialName("repair") REPAIR,
    @SerialName("official_launcher") OFFICIAL_LAUNCHER,
    @SerialName("reset") RESET,
    @SerialName("relocation") RELOCATION,
    /** Removing what the Launcher's own downloads made, for an import (protocol 6). */
    @SerialName("discard_downloads") DISCARD_DOWNLOADS,

    /** Fixing the game's files (protocol 10). */
    @SerialName("fix_game") FIX_GAME,

    /** Fixing PD2's files (protocol 10). */
    @SerialName("fix_pd2") FIX_PD2,
}

@Serializable
data class ResultCard(val title: String, val message: String, val next: ResultNext?)

@Serializable
enum class ResultNext {
    @SerialName("try_again") TRY_AGAIN,
    @SerialName("open_diagnostics") OPEN_DIAGNOSTICS,
    @SerialName("start_over") START_OVER,
}

@Serializable
data class StopResult(
    val installation: Installation,
    @SerialName("interrupted_stage") val interruptedStage: Stage?,
    @SerialName("needs_recovery") val needsRecovery: Boolean,
)

@Serializable
enum class Game {
    @SerialName("idle") IDLE,
    @SerialName("running") RUNNING,
}

@Serializable
enum class GameNotice {
    @SerialName("first_d2gl_launch") FIRST_D2GL_LAUNCH,
}

@Serializable
data class Downloads(
    val complete: Boolean,
    val installers: Boolean,
    @SerialName("total_bytes") val totalBytes: Long,
)

@Serializable
data class Location(val path: String, val default: Boolean, val available: Boolean)

@Serializable
data class GameFolder(val path: String, val available: Boolean)

/** The next launch's settings. */
@Serializable
data class Settings(
    val renderer: Renderer,
    @SerialName("direct_draw_renderer") val directDrawRenderer: DirectDrawRenderer,
    @SerialName("skip_to_bnet") val skipToBnet: Boolean,
    @SerialName("sound_in_background") val soundInBackground: Boolean,
    /**
     * Project Diablo 2's update checks run: off, the engine runs none, its update stays unknown
     * and it plays the client as installed. Null from an engine that has no such setting and
     * always checks: the one field with a default, so the app decodes both.
     */
    @SerialName("update_checks") val updateChecks: Boolean? = null,
    /** Where Blizzard's installers come from (protocol 6). */
    @SerialName("install_source") val installSource: InstallSource,
    /** The player's own start options for Play, after the Launcher's own; empty for none (protocol 8). */
    @SerialName("custom_arguments") val customArguments: String,
    /** The program Play starts, a path in the game folder (protocol 8). */
    @SerialName("game_program") val gameProgram: String,
    /** The program the official PD2 launcher button opens, a path in the game folder (protocol 8). */
    @SerialName("launcher_program") val launcherProgram: String,
    /** The player's own start options for the official PD2 launcher; empty for none (protocol 8). */
    @SerialName("launcher_custom_arguments") val launcherCustomArguments: String,
    val persistence: SettingsPersistence,
)

@Serializable
@JsonClassDiscriminator("state")
sealed class SettingsPersistence {
    @Serializable @SerialName("loading") data object Loading : SettingsPersistence()
    @Serializable @SerialName("saved") data object Saved : SettingsPersistence()

    @Serializable @SerialName("failed")
    data class Failed(val reason: String) : SettingsPersistence()
}

@Serializable
data class DownloadSource(
    val artifact: Artifact,
    @SerialName("effective_url") val effectiveUrl: String,
    val badge: SourceBadge,
    val error: String?,
    val installed: String?,
)

@Serializable
enum class SourceBadge {
    @SerialName("built_in_verified") BUILT_IN_VERIFIED,
    @SerialName("custom_from_environment") CUSTOM_FROM_ENVIRONMENT,
    @SerialName("custom") CUSTOM,
}

@Serializable
@JsonClassDiscriminator("state")
sealed class Report {
    @Serializable @SerialName("creating") data object Creating : Report()

    /** `opened`: whether its folder opened (null while that is tried). */
    @Serializable @SerialName("saved")
    data class Saved(val path: String, val opened: Boolean?) : Report()

    @Serializable @SerialName("failed")
    data class Failed(val reason: String) : Report()
}

/** Check game files, while it runs and after: each game file is Good, Different or Missing; only the problems are listed. */
@Serializable
data class GameFileCheck(
    val state: GameFileCheckState,
    @SerialName("done_bytes") val doneBytes: Long,
    @SerialName("total_bytes") val totalBytes: Long,
    /** How many files the check compared. */
    val checked: Long,
    val good: Long,
    val problems: List<GameFileProblem>,
    /** Why the check failed; null otherwise. */
    val reason: String?,
    /**
     * Whether the PD2 files were compared with PD2's current official manifest, which the engine
     * fetches at each check. Null from an engine before the field: there the PD2 part was checked
     * ([GameFileCheck.pd2Checked]); the one field of the check with a default, so the app decodes both.
     */
    val pd2: Pd2Check? = null,
)

@Serializable
enum class Pd2Check {
    @SerialName("current") CURRENT,

    /** No manifest (no network): only the Diablo II and Lord of Destruction files were checked. */
    @SerialName("not_checked") NOT_CHECKED,
}

@Serializable
enum class GameFileCheckState {
    @SerialName("running") RUNNING,
    @SerialName("done") DONE,
    @SerialName("failed") FAILED,
}

/** A game file that is not the official one: [path] in the game folder, with the part it belongs to. */
@Serializable
data class GameFileProblem(val part: GamePart, val path: String, val state: GameFileState)

@Serializable
enum class GamePart {
    @SerialName("d2") D2,
    @SerialName("lod") LOD,
    @SerialName("pd2") PD2,
}

@Serializable
enum class GameFileState {
    @SerialName("different") DIFFERENT,
    @SerialName("missing") MISSING,

    /** There, but it could not be read (protocol 10). */
    @SerialName("unreadable") UNREADABLE,
}

/** A character a CD key may hold: the Launcher accepts ASCII letters, digits and `-`. */
fun isProductKeyChar(char: Char): Boolean =
    char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '-'

/** What the Launcher accepts as a CD key: 1 to 64 [isProductKeyChar] characters. */
fun isProductKey(key: CharArray): Boolean = key.size in 1..64 && key.all(::isProductKeyChar)

/**
 * The `authorize` command message, written byte by byte from [d2Key] and [lodKey] so the keys
 * never become a String: the same bytes [ControlJson] writes for [Command.Authorize] (a CD key
 * needs no JSON escaping). The caller clears the result.
 */
internal fun authorizeCommandJson(seq: Long, d2Key: CharArray, lodKey: CharArray): ByteArray =
    keysCommandJson(seq, "authorize", d2Key, lodKey)

/** The `fix_game_with_keys` command message, written as [authorizeCommandJson] writes its own. */
internal fun fixGameWithKeysCommandJson(seq: Long, d2Key: CharArray, lodKey: CharArray): ByteArray =
    keysCommandJson(seq, "fix_game_with_keys", d2Key, lodKey)

private fun keysCommandJson(seq: Long, type: String, d2Key: CharArray, lodKey: CharArray): ByteArray {
    require(isProductKey(d2Key) && isProductKey(lodKey)) { "not a CD key" }
    val parts = listOf(
        "{\"type\":\"command\",\"seq\":$seq,\"intent\":{\"type\":\"$type\",\"d2_key\":\"".encodeToByteArray(),
        "\",\"lod_key\":\"".encodeToByteArray(),
        "\"}}".encodeToByteArray(),
    )
    val body = ByteArray(parts.sumOf { it.size } + d2Key.size + lodKey.size)
    var at = 0
    fun putBytes(bytes: ByteArray) {
        bytes.copyInto(body, at)
        at += bytes.size
    }
    fun putKey(key: CharArray) {
        for (char in key) body[at++] = char.code.toByte()
    }
    putBytes(parts[0])
    putKey(d2Key)
    putBytes(parts[1])
    putKey(lodKey)
    putBytes(parts[2])
    return body
}
