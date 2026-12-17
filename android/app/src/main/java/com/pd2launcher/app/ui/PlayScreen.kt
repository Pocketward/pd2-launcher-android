package com.pd2launcher.app.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.DriverPage
import com.pd2launcher.app.PlayerDriver
import com.pd2launcher.app.DriverSelection
import com.pd2launcher.app.GraphicsRoute
import com.pd2launcher.app.HostGpu
import com.pd2launcher.app.ImportAnswer
import com.pd2launcher.app.ImportQuestion
import com.pd2launcher.app.InstallerDownloads
import com.pd2launcher.app.LauncherSettings
import com.pd2launcher.app.Line
import com.pd2launcher.app.Onboarding
import com.pd2launcher.app.OperationStart
import com.pd2launcher.app.PlayCheck
import com.pd2launcher.app.PhoneDriverFailure
import com.pd2launcher.app.PlayStats
import com.pd2launcher.app.R
import com.pd2launcher.app.SessionStatus
import com.pd2launcher.app.control.Command
import com.pd2launcher.app.control.Game
import com.pd2launcher.app.control.Host
import com.pd2launcher.app.control.Installation
import com.pd2launcher.app.control.Job
import com.pd2launcher.app.control.Operation
import com.pd2launcher.app.control.OperationStatus
import com.pd2launcher.app.control.Phase
import com.pd2launcher.app.control.Snapshot
import com.pd2launcher.app.control.Update
import com.pd2launcher.app.nsh.NshAction
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshDensity
import com.pd2launcher.app.nsh.NshDialog
import com.pd2launcher.app.nsh.NshLayout
import com.pd2launcher.app.nsh.NshPlay
import com.pd2launcher.app.nsh.NshPlayRealm
import com.pd2launcher.app.nsh.NshPlayState
import com.pd2launcher.app.nsh.NshPlayStats
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.nshflow.FlowActions
import com.pd2launcher.app.ui.nshflow.FlowSurface
import com.pd2launcher.app.ui.nshflow.saveLogsRow
import com.pd2launcher.app.ui.nshrepair.importCheckDialog

/** Play: what the app shows once installed. */
object Play {
    enum class Mode {
        /** The Play screen: the installation is Ready and no Game client runs. */
        PLAY,
        /** The Game view, full screen: the Game client or the official PD2 launcher runs. */
        GAME,
    }

    /** The Play screen or the Game view from the engine's snapshot; null before Ready. */
    fun mode(status: SessionStatus): Mode? {
        val snapshot = status.snapshot ?: return null
        return when {
            snapshot.game == Game.RUNNING || snapshot.activeJob == Job.OFFICIAL_LAUNCHER -> Mode.GAME
            snapshot.installation == Installation.READY -> Mode.PLAY
            else -> null
        }
    }

    /** The official PD2 launcher can open: the game is installed and nothing runs (no install, game or check). */
    fun officialLauncherEnabled(status: SessionStatus): Boolean {
        val snapshot = status.snapshot ?: return false
        return status.engine == SessionStatus.Engine.CONNECTED && snapshot.installation == Installation.READY &&
            snapshot.activeJob == null && snapshot.game != Game.RUNNING
    }

    /** The official PD2 launcher session was refused or ended without opening it; null: nothing to say. */
    fun officialLauncherProblem(status: SessionStatus): Int? {
        if (status.refusal?.reason == "official-launcher-not-permitted") return R.string.refusal_official_launcher
        val operation = status.snapshot?.operation?.takeIf { it.job == Job.OFFICIAL_LAUNCHER } ?: return null
        if (operation.status != OperationStatus.FAILED && operation.status != OperationStatus.INDETERMINATE) return null
        // The game folder has no ProjectD2\PD2Launcher.exe, such as an incomplete copy of a PC
        // folder: only the player can fix the folder, so the text says where to look.
        return if (operation.failure == OFFICIAL_LAUNCHER_MISSING) {
            R.string.play_official_launcher_missing
        } else {
            R.string.play_official_launcher_failed
        }
    }

    /** The official PD2 launcher's session runs: its window, or a game it started ([officialLauncherShown]). */
    fun officialLauncherRunning(status: SessionStatus): Boolean = status.snapshot?.activeJob == Job.OFFICIAL_LAUNCHER

    /**
     * The official PD2 launcher's own window shows: its session runs and has not started the game
     * ([SessionStatus.launcherGame]). While its game runs, the Game view is the game's.
     */
    fun officialLauncherShown(status: SessionStatus): Boolean = officialLauncherRunning(status) && !status.launcherGame

    /** The overlay's Stop button label. */
    fun overlayStopLabel(launcher: Boolean): Int = if (launcher) R.string.launcher_view_stop else R.string.game_view_stop

    /** The overlay's answer that keeps what runs. */
    fun overlayKeepLabel(launcher: Boolean): Int = if (launcher) R.string.launcher_menu_keep_open else R.string.game_menu_keep_playing

    /** The overlay's question before stopping: the game warns about unsaved progress, the launcher does not. */
    fun overlayStopBody(launcher: Boolean): Int = if (launcher) R.string.launcher_menu_stop_body else R.string.game_menu_stop_body

    /** The official PD2 launcher session was running and is not any more. */
    fun officialLauncherEnded(previous: Job?, next: Job?): Boolean =
        previous == Job.OFFICIAL_LAUNCHER && next != Job.OFFICIAL_LAUNCHER

    /**
     * The official PD2 launcher's session that the app sent after snapshot [sentAfter] has ended
     * with no snapshot of it running (it started and ended between two snapshots that the app
     * took): snapshot [next], number [sequence] (after the send), shows no job, no game, and the
     * launcher's operation at its end, other than the operation shown before the send ([before]).
     */
    fun officialLauncherSettled(sentAfter: Long, before: Operation?, sequence: Long, next: Snapshot): Boolean =
        sequence > sentAfter && next.activeJob == null && next.game != Game.RUNNING &&
            next.operation?.job == Job.OFFICIAL_LAUNCHER && OperationStart.terminal(next) && next.operation != before

    /** The Game client was running and is not any more (or the engine went away). */
    fun gameEnded(previous: Game?, next: Game?): Boolean = previous == Game.RUNNING && next != Game.RUNNING

    /** The Game client was not running and is now. */
    fun gameStarted(previous: Game?, next: Game?): Boolean = previous != Game.RUNNING && next == Game.RUNNING

    /**
     * How long a press of Play or the official PD2 launcher waits for the engine to show the game
     * or its session: the game environment starts, then the engine audits and launches.
     */
    const val LAUNCH_PENDING_MS = 15_000L

    /**
     * The session service takes no Play or official PD2 launcher now: the Game client runs, a job
     * runs (the official PD2 launcher's session is one), or a launch sent at [sentAt] has not
     * shown yet. The game environment is then never stopped or started again at another size
     * under what runs in it.
     */
    fun launchBusy(snapshot: Snapshot?, sentAt: Long?, now: Long): Boolean =
        snapshot?.game == Game.RUNNING || snapshot?.activeJob != null || (sentAt != null && now - sentAt < LAUNCH_PENDING_MS)

    /** A press of Play or the official PD2 launcher at [at], and the game environment's failure shown then. */
    data class LaunchPress(val at: Long, val environmentFailure: String?)

    /**
     * Play's two buttons stay disabled from [press] until the engine shows the game or a job
     * running, refuses the command, or the game environment fails to start (a failure other than
     * the one shown at the press); at most [LAUNCH_PENDING_MS].
     */
    fun launchPending(press: LaunchPress?, status: SessionStatus, now: Long): Boolean {
        if (press == null || now - press.at >= LAUNCH_PENDING_MS) return false
        val snapshot = status.snapshot ?: return false
        val failure = status.gameEnvironmentFailure
        return snapshot.game != Game.RUNNING && snapshot.activeJob == null && status.refusal == null &&
            (failure == null || failure == press.environmentFailure)
    }

    /** Where Project Diablo 2's Available update stands on Play. */
    enum class UpdateState {
        /** Nothing to offer: up to date, not checked yet, checking, or the check failed. Play stays Play. */
        NONE,
        /** An Available update: the main button reads Update (Check files when only the client differs, [UpdateView.client]). */
        OFFERED,
        /** The update runs: its figure above the main button, which reads Stop. */
        RUNNING,
        /** Stop was pressed: the update stops at its next safe point. */
        STOPPING,
        /** The update was stopped: the main button reads Resume. */
        STOPPED,
        /** The update failed or the Launcher refused it: a red banner, and the main button reads Try again. */
        FAILED,
        /**
         * The update finished and the engine checks again ([Recheck]): "Checking for updates…" where
         * "Ready to play" goes, and the main button (Play) disabled until the check says.
         */
        RECHECKING,
    }

    /** Where the engine's check after a finished update stands ([recheck]). */
    enum class Recheck {
        /** The update finished; the check after it has not shown yet (the update still says Available). */
        WAITING,
        /** The check after it runs. */
        CHECKING,
    }

    /**
     * The check after a finished update, from [current] (where it stood after [previous]) and the
     * engine's [next] snapshot: it begins when an update's (or Check files') success lands, runs while the check
     * says Checking, and ends once the check says anything else (Up to date, or Available again
     * after it ran: a newer update), or another operation replaces the update's. Until then the
     * snapshot's Available is the one from before the update, which Play must not offer again.
     */
    fun recheck(current: Recheck?, previous: Snapshot?, next: Snapshot): Recheck? {
        val succeeded = next.operation?.let {
            (it.job == Job.UPDATE || it.job == Job.INSTALL_PROJECT_DIABLO) && it.status == OperationStatus.SUCCEEDED
        } == true
        if (!succeeded) return null
        val stands = if (previous?.operation != next.operation) Recheck.WAITING else current
        return when {
            stands == null -> null
            next.update == Update.CHECKING -> Recheck.CHECKING
            stands == Recheck.WAITING && next.update == Update.AVAILABLE -> Recheck.WAITING
            else -> null
        }
    }

    /**
     * The update on Play. [canStart]: the engine takes Update (Resume, Try again) now: no other job
     * runs. While it runs, [percent] of the file downloading now and [summary] (its amount, speed
     * and time left, [ProgressCaption]) are the engine's, each when known; [step] says what runs
     * when there is no summary. [problem]: why it failed. [client]: only Project Diablo 2's files
     * differ from the Launcher's record ([clientDiffers]); the update is then Check files, the
     * engine's Install Project Diablo 2, and Play waits for it.
     */
    data class UpdateView(
        val state: UpdateState = UpdateState.NONE,
        val canStart: Boolean = false,
        val percent: Int? = null,
        val summary: Line? = null,
        @param:StringRes val step: Int? = null,
        @param:StringRes val problem: Int? = null,
        val client: Boolean = false,
    ) {
        /** The update's job runs (or stops): its figure shows and Play waits. */
        val working: Boolean get() = state == UpdateState.RUNNING || state == UpdateState.STOPPING

        /**
         * Play stays possible beside the update: [PlayScreen]'s "Play without updating". Not for
         * [client]: the engine plays only a Ready installation.
         */
        val playWithout: Boolean get() =
            !client && (state == UpdateState.OFFERED || state == UpdateState.STOPPED || state == UpdateState.FAILED)
    }

    private val UPDATE_RUNNING = setOf(
        OperationStatus.QUEUED, OperationStatus.PLANNING, OperationStatus.RUNNING,
        OperationStatus.VERIFYING, OperationStatus.COMMITTING, OperationStatus.SAFE_STOPPING,
    )

    /**
     * The installed game is complete but Project Diablo 2's files differ from the Launcher's
     * record (the audit's needs_client, with the game environment set up: the audit names the
     * client before the environment): the official PD2 launcher updated them, say, which writes
     * no record of the Launcher's. The engine's Install Project Diablo 2 brings them in line: it
     * checks each file against the current release, fetches only those that differ and writes the
     * record, so after the official launcher's update nothing downloads.
     */
    fun clientDiffers(snapshot: Snapshot): Boolean =
        snapshot.host == Host.SUPPORTED && snapshot.installation == Installation.NEEDS_CLIENT &&
            snapshot.environmentReady && snapshot.gameFolder?.available != false

    /**
     * Whether a press of the main button that sends [command] (Update, Check files, Resume, Try
     * again) holds both buttons as a press of Play does ([launchPending]): until the engine shows
     * the job, refuses it or the game environment fails, so a second press sends nothing. Stop
     * never waits.
     */
    fun holdsButtons(command: Command): Boolean = command !is Command.RequestSafeStop

    /**
     * The update on Play from the engine's audited snapshot, while neither the game nor the
     * official PD2 launcher runs. For a Ready installation offered only once the check said
     * Available: a failed check never stands in the way of Play. When only the client differs
     * ([clientDiffers]) always offered, as Check files, without Play beside it.
     * Running from its job's start until its operation ends; stopped or failed by that operation,
     * until another replaces it.
     */
    fun update(status: SessionStatus): UpdateView {
        val snapshot = status.snapshot?.takeIf(Onboarding::audited) ?: return UpdateView()
        val client = clientDiffers(snapshot)
        if (status.engine != SessionStatus.Engine.CONNECTED || snapshot.host != Host.SUPPORTED ||
            (snapshot.installation != Installation.READY && !client) || snapshot.game == Game.RUNNING ||
            snapshot.activeJob == Job.OFFICIAL_LAUNCHER
        ) {
            return UpdateView()
        }
        val job = if (client) Job.INSTALL_PROJECT_DIABLO else Job.UPDATE
        val operation = snapshot.operation?.takeIf { it.job == job }
        // The job's end lands a moment before its operation's outcome.
        if (snapshot.activeJob == job || operation?.status in UPDATE_RUNNING) {
            val progress = operation?.progress
            return UpdateView(
                state = if (operation?.status == OperationStatus.SAFE_STOPPING) UpdateState.STOPPING else UpdateState.RUNNING,
                percent = progress?.percent?.coerceIn(0, 100),
                summary = progress?.summary?.let { ProgressCaption.of(it, job) },
                step = when {
                    operation?.status == OperationStatus.SAFE_STOPPING -> null
                    operation?.phase == Phase.PROMOTION -> R.string.update_step_installing
                    operation?.phase == Phase.VERIFICATION -> R.string.update_step_checking
                    else -> R.string.update_step_looking
                },
                client = client,
            )
        }
        val canStart = snapshot.activeJob == null && !snapshot.unresolvedJournal
        if (client) {
            return when {
                status.refusal?.reason == INSTALL_REFUSED ->
                    UpdateView(UpdateState.FAILED, canStart, problem = R.string.update_client_refused, client = true)
                operation?.status == OperationStatus.FAILED || operation?.status == OperationStatus.INDETERMINATE ->
                    UpdateView(
                        UpdateState.FAILED, canStart,
                        // With Check for game updates off, the files could not be kept as they are.
                        problem = if (operation.failure == CLIENT_NOT_KEPT) R.string.update_client_not_kept else R.string.update_client_failed,
                        client = true,
                    )
                operation?.status == OperationStatus.CANCELLED -> UpdateView(UpdateState.STOPPED, canStart, client = true)
                else -> UpdateView(UpdateState.OFFERED, canStart, client = true)
            }
        }
        // The update finished: until the check after it says, neither the update (its Available is
        // from before) nor Play.
        if (status.updateRecheck != null) return UpdateView(UpdateState.RECHECKING)
        if (snapshot.update != Update.AVAILABLE) return UpdateView()
        return when {
            status.refusal?.reason == UPDATE_REFUSED ->
                UpdateView(UpdateState.FAILED, canStart, problem = R.string.update_refused)
            operation?.status == OperationStatus.FAILED || operation?.status == OperationStatus.INDETERMINATE ->
                UpdateView(UpdateState.FAILED, canStart, problem = R.string.update_failed)
            operation?.status == OperationStatus.CANCELLED -> UpdateView(UpdateState.STOPPED, canStart)
            else -> UpdateView(UpdateState.OFFERED, canStart)
        }
    }

    /** The engine's refusal of an update start (its guard: something runs, or nothing is Available). */
    const val UPDATE_REFUSED = "update-not-permitted"

    /** The engine's failure of Check files with the update checks off: the files cannot be kept as they are. */
    const val CLIENT_NOT_KEPT = "client-not-kept"

    /** The engine's failure of the official PD2 launcher's session: the game folder has no ProjectD2\PD2Launcher.exe. */
    const val OFFICIAL_LAUNCHER_MISSING = "official-launcher-missing"

    /** The engine's refusal of Install Project Diablo 2 ([UpdateView.client]): something runs, or the installation changed. */
    const val INSTALL_REFUSED = "install-not-permitted"

    /** The main button's label: Play, or the update's next step. */
    @StringRes
    fun primaryLabel(update: UpdateView): Int = when (update.state) {
        UpdateState.NONE, UpdateState.RECHECKING -> R.string.action_play
        UpdateState.OFFERED -> if (update.client) R.string.action_check_files else R.string.action_update
        UpdateState.RUNNING -> R.string.action_stop
        UpdateState.STOPPING -> R.string.action_stopping
        UpdateState.STOPPED -> R.string.action_resume
        UpdateState.FAILED -> R.string.action_try_again
    }

    /** The engine command the main button sends; null for Play (its own action) and while the update stops. */
    fun primaryCommand(update: UpdateView): Command? = when (update.state) {
        UpdateState.NONE, UpdateState.STOPPING, UpdateState.RECHECKING -> null
        UpdateState.OFFERED, UpdateState.STOPPED, UpdateState.FAILED ->
            if (update.client) Command.InstallProjectDiablo else Command.ApplyUpdate
        UpdateState.RUNNING -> Command.RequestSafeStop
    }

    /**
     * Play's stats line may ask ([PlayStats.run]): the activity is [started], no launch is pending
     * ([launching], or Play's check starts the game), and the [engine] is connected (after an
     * engine disconnect Play shows while the game can still run, until the cleanup ends it).
     */
    fun statsActive(started: Boolean, launching: Boolean, playCheck: PlayCheck.State?, engine: SessionStatus.Engine): Boolean =
        started && !launching && playCheck !is PlayCheck.State.Starting && engine == SessionStatus.Engine.CONNECTED

    /**
     * The program path inside the main button ("Diablo II/<it>"): the game [program] while the
     * button reads Play; null while it reads Update, Check files, Stop or Resume.
     */
    fun programShown(update: UpdateView, program: String): String? = program.takeIf { update.state == UpdateState.NONE }

    /** Play's buttons say in amber, and one line under them, that Play starts another program than PD2's. */
    fun otherProgram(program: String): Boolean = program != LauncherSettings.DEFAULT_GAME_PROGRAM

    /** The main button takes a press (as far as the update goes; "Getting ready…" disables it too). */
    fun primaryEnabled(update: UpdateView): Boolean = when (update.state) {
        UpdateState.NONE, UpdateState.RUNNING -> true
        UpdateState.STOPPING, UpdateState.RECHECKING -> false
        UpdateState.OFFERED, UpdateState.STOPPED, UpdateState.FAILED -> update.canStart
    }

    /**
     * Play's graphics driver, where the game's route is not Turnip or PanVK ([route],
     * [GraphicsRoute.phoneDriver]), the player picked another driver than the chip's default
     * ([chosen]), or the route is the Software driver: one line in amber that says which driver
     * ([GraphicsRoute.player]: the App, the Phone or the Software driver); and after a failure of
     * a driver ([failed]) the line that it had an error, with a button to Settings → Display → GPU.
     */
    data class DriverView(
        /**
         * Null: the stored pick has no route here and no other route runs; Play says so with the GPU
         * page's text and its button ([opensGpu]), and the pick stays (review open question 1).
         */
        val route: GraphicsRoute?,
        /** The route whose driver failed in the last game ([PhoneDriverFailure.tells]): the error line and its button. */
        val failed: GraphicsRoute? = null,
        /** A debug build forced the route where the built-in driver runs too: the line says so. */
        val forced: Boolean = false,
        /** The player picked a driver on Settings → Display → GPU that is not the chip's default ([DriverSelection.defaultPick]): the line says so. */
        val chosen: Boolean = false,
    )

    /** Show why the next Play uses this route, or offer Settings for an unavailable pick. */
    fun driverView(selection: DriverSelection?, failed: GraphicsRoute? = null): DriverView? {
        if (selection == null) return null
        val route = selection.route
            ?: return DriverView(null).takeIf { selection.pick != null && selection.software }
        val view = DriverView(
            route,
            failed = failed.takeIf { selection.forced == null },
            forced = selection.forcedOverride,
            chosen = selection.playerOverride,
        )
        return view.takeIf { it.failed != null || it.chosen || it.forced || route.phoneDriver || route == GraphicsRoute.SOFTWARE }
    }

    /**
     * The amber line of [driver]'s route, with the owner's names ([GraphicsRoute.player]): the forced
     * test's, the Software driver's (picked, or the default where no GPU driver runs), the Phone
     * driver picked in Settings, the App driver new for the chip (RADV, mali-panvk), or the Phone
     * driver's where the launcher has none (libhybris too); null for the built-in route and the
     * App driver.
     */
    fun driverLine(driver: DriverView): Int? = when {
        driver.route == null -> R.string.driver_no_gpu_driver
        driver.forced -> R.string.driver_phone_forced
        driver.route == GraphicsRoute.SOFTWARE -> if (driver.chosen) R.string.driver_software_chosen else R.string.driver_software_only
        driver.chosen && driver.route.player == PlayerDriver.PHONE -> R.string.driver_native_chosen
        driver.route == GraphicsRoute.BUILT_IN || driver.chosen -> null
        driver.route.player == PlayerDriver.APP -> R.string.driver_launcher_new
        else -> R.string.driver_phone_only
    }

    /**
     * The error line after a failure ([DriverView.failed]): "The <driver> had an error. Pick another
     * driver in Settings → Display → GPU." with the driver named as Play's label ([failureLabel]);
     * null without a failure.
     */
    fun failureLine(driver: DriverView): Int? = R.string.driver_had_error.takeIf { driver.failed != null }

    /** The link to Settings → Display → GPU shows: after a failure ([failureLine]), and where the pick has no route ([DriverView.route] null). */
    fun opensGpu(driver: DriverView): Boolean = driver.failed != null || driver.route == null

    /** The failed driver's name in [failureLine], as Play's label and the GPU page name it ([DriverPage.label]). */
    fun failureLabel(driver: DriverView): Line? = driver.failed?.let { DriverPage.label(it) }

    /** The top bar and the GPU page name the same route. No label during the device check. */
    fun driverLabel(selection: DriverSelection?): Line? = selection?.route?.let(DriverPage::label)

    /**
     * The name of the installed copy's language when it is not English ([Snapshot.gameLanguage]), for
     * the warning under Play: Project Diablo 2 needs an English Diablo II, and on another language the
     * game can stop with an error (issue 19). Null for English or a language not known yet.
     */
    @StringRes
    fun languageName(code: String?): Int? = when (code) {
        null, "eng" -> null
        "esp" -> R.string.language_spanish
        "deu" -> R.string.language_german
        "fra" -> R.string.language_french
        "por" -> R.string.language_portuguese
        "ita" -> R.string.language_italian
        "jpn" -> R.string.language_japanese
        "kor" -> R.string.language_korean
        "sin" -> R.string.language_simplified_chinese
        "chi" -> R.string.language_traditional_chinese
        "pol" -> R.string.language_polish
        "rus" -> R.string.language_russian
        else -> R.string.language_other
    }

    /**
     * The one line of facts under Play: the renderer the next launch uses (the driver's:
     * [com.pd2launcher.app.GlideFirst] sets it before each Play; Glide, or DirectDraw on the
     * Software driver, [software]), the GPU it runs on,
     * and Project Diablo 2's update state once the engine has checked, or that its update checks
     * are off. Only what is known; no update state while the game files wait for their check
     * ([clientDiffers]), which comes first.
     */
    fun facts(snapshot: Snapshot?, gpu: String?, software: Boolean = false): List<Line> = buildList {
        if (snapshot?.settings != null) add(Line(if (software) R.string.play_fact_direct_draw else R.string.play_fact_glide))
        if (!gpu.isNullOrBlank()) add(Line(R.string.play_fact_plain, gpu))
        if (snapshot != null && clientDiffers(snapshot)) return@buildList
        if (LauncherSettings.pd2UpdatesOff(snapshot?.settings)) {
            add(Line(R.string.update_checks_off))
            return@buildList
        }
        when (snapshot?.update) {
            Update.UP_TO_DATE -> add(Line(R.string.update_up_to_date))
            Update.AVAILABLE -> add(Line(R.string.update_available))
            Update.CHECKING -> add(Line(R.string.update_checking))
            Update.CHECK_FAILED -> add(Line(R.string.update_check_failed))
            Update.UNKNOWN, null -> Unit
        }
    }
}

/**
 * What Play's look for a new version ([PlayCheck]) says where "Ready to play" goes: the check
 * runs, or the game starts without its answer and why; null otherwise (the question and the update
 * show by themselves).
 */
@StringRes
fun playCheckWaiting(state: PlayCheck.State?): Int? = when (state) {
    is PlayCheck.State.Checking -> R.string.play_check_running
    // Play waits for the end of Check game files, then starts the game.
    is PlayCheck.State.FilesChecking -> R.string.game_file_check_running
    is PlayCheck.State.Starting -> when (state.note) {
        PlayCheck.Note.NO_NETWORK -> R.string.play_check_no_network
        PlayCheck.Note.FAILED -> R.string.play_check_failed
        PlayCheck.Note.NO_ANSWER -> R.string.play_check_no_answer
        PlayCheck.Note.LOOT_FILTER -> R.string.play_loot_filter
        null -> null
    }
    else -> null
}

/** Where Play leads, along the foot of the stage. */
class PlayDestinations(
    val onSettings: () -> Unit,
    val onControls: () -> Unit,
    val onRepair: () -> Unit,
    val onVersion: () -> Unit,
)

/**
 * Renders the next play, update or check-files action and its status. Android owns startup, native
 * destinations, and each prompt's answer. A pending launch or [waiting] disables both launch buttons.
 */
@Composable
fun PlayScreen(
    facts: List<Line>,
    problem: String?,
    onPlay: () -> Unit,
    destinations: PlayDestinations,
    onOfficialLauncher: (() -> Unit)? = null,
    waiting: String? = null,
    update: Play.UpdateView = Play.UpdateView(),
    onCommand: (Command) -> Unit = {},
    launching: Boolean = false,
    /** The engine or the game support files failed: under the [problem], a Try again that starts them again. */
    onTryAgain: (() -> Unit)? = null,
    /** "Play without updating": the game as installed, without Play's look for a new version. */
    onPlayWithoutUpdating: () -> Unit = onPlay,
    /** The running update was started by the question after a press of Play: the game starts when it is done. */
    playAfterUpdate: Boolean = false,
    newVersion: Boolean = false,
    /** The game's route where it is not Turnip or PanVK, or picked in Settings ([Play.driverView]), under the buttons above the facts line; null: nothing to say. */
    driver: Play.DriverView? = null,
    /** The next Play's graphics driver by name ([Play.driverLabel]); null: not known yet. */
    driverLabel: String? = null,
    /** The button under the error line after a failure ([Play.DriverView.failed]): opens Settings → Display → GPU. */
    onOpenGpu: () -> Unit = {},
    stats: PlayStats.Stats? = null,
    /** The installed copy's language ([Snapshot.gameLanguage]): a warning under the buttons when it is not English. */
    language: String? = null,
    /** The program Play starts, a path in the game folder ([LauncherSettings.gameProgram]): the small line inside Play. */
    gameProgram: String = LauncherSettings.DEFAULT_GAME_PROGRAM,
    /** The program the official PD2 launcher button opens ([LauncherSettings.launcherProgram]): the small line inside it. */
    launcherProgram: String = LauncherSettings.DEFAULT_LAUNCHER_PROGRAM,
    /** A native overlay takes input until it closes. */
    covered: Boolean = false,
    newVersionQuestion: PlayVersionQuestion? = null,
    importQuestion: ImportQuestion? = null,
    onImportAnswer: (ImportAnswer) -> Unit = {},
    downloadsNotice: PlayDownloadsNotice? = null,
) {
    val commands = FlowActions()
    val canLaunch = waiting == null && !launching
    val headline = when (update.state) {
        Play.UpdateState.OFFERED -> if (update.client) R.string.play_update_client_headline else R.string.play_update_headline
        Play.UpdateState.STOPPED -> if (update.client) R.string.play_check_stopped else R.string.play_update_stopped
        Play.UpdateState.RECHECKING -> R.string.play_update_rechecking
        Play.UpdateState.RUNNING -> if (update.client) R.string.play_checking_files else R.string.play_updating
        Play.UpdateState.STOPPING -> R.string.play_update_stopping
        else -> R.string.play_ready
    }
    val playActions = buildList {
        add(
            commands.playPrimaryAction(
                update = update,
                canLaunch = canLaunch,
                label = stringResource(Play.primaryLabel(update)),
                description = Play.programShown(update, gameProgram)?.let { stringResource(R.string.program_path, it) },
                programWarning = Play.otherProgram(gameProgram),
                onPlay = onPlay,
                onCommand = onCommand,
            ),
        )
        if (update.playWithout && canLaunch) {
            add(commands.action("play-without-updating", stringResource(R.string.play_without_updating), NshActionKind.PRIMARY, onClick = onPlayWithoutUpdating))
        }
        add(
            commands.action(
                "official-launcher", stringResource(R.string.play_official_launcher), enabled = canLaunch,
                description = stringResource(R.string.program_path, launcherProgram),
                tone = NshTone.WARNING.takeIf { launcherProgram != LauncherSettings.DEFAULT_LAUNCHER_PROGRAM },
                onClick = onOfficialLauncher,
            ),
        )
    }
    val failure = update.problem.takeIf { waiting == null && update.state == Play.UpdateState.FAILED }
    val playState = when {
        waiting == null && update.working -> NshPlayState.WORKING
        failure != null -> NshPlayState.FAILED
        else -> NshPlayState.IDLE
    }
    val updateRows = buildList {
        if (playState == NshPlayState.WORKING) {
            val percent = update.percent?.coerceIn(0, 100)
            add(
                NshRow.Progress(
                    id = "update-progress",
                    description = update.summary?.let { text(it) } ?: update.step?.let { stringResource(it) },
                    value = percent?.div(100.0),
                    valueLabel = percent?.let { stringResource(R.string.percent, it) },
                ),
            )
        } else if (failure != null) {
            add(NshRow.Text("update-failure", label = stringResource(failure), tone = NshTone.ERROR))
            if (update.client) saveLogsRow(commands)?.let(::add)
        }
    }
    val details = buildList {
        val programWarning = when {
            Play.otherProgram(gameProgram) -> R.string.play_other_game
            launcherProgram != LauncherSettings.DEFAULT_LAUNCHER_PROGRAM -> R.string.play_other_launcher
            else -> null
        }
        programWarning?.let { add(NshRow.Text("program-warning", label = stringResource(it), tone = NshTone.WARNING)) }
        if (driver != null) addAll(driverRows(driver, commands, onOpenGpu))
        if (problem != null) {
            if (onTryAgain != null) {
                val retry = commands.action("retry-startup", stringResource(R.string.action_try_again), NshActionKind.LINK, onClick = onTryAgain)
                add(NshRow.Action("play-problem", label = problem, tone = NshTone.ERROR, action = retry))
            } else {
                add(NshRow.Text("play-problem", label = problem, tone = NshTone.ERROR))
            }
        } else {
            Play.languageName(language)?.let { name ->
                add(NshRow.Text("game-language", label = stringResource(R.string.play_game_language, stringResource(name)), tone = NshTone.WARNING))
            }
            if (facts.isNotEmpty()) add(NshRow.Text("game-facts", label = facts.map { text(it) }.joinToString("  ·  ")))
        }
        if (playAfterUpdate && update.state == Play.UpdateState.RUNNING) {
            add(NshRow.Text("start-after-update", label = stringResource(R.string.play_update_then_play)))
        }
    }
    val versionBadge = if (newVersion) stringResource(R.string.app_update_dot) else null
    val destinationsRow = listOf(
        commands.action("settings", stringResource(R.string.play_settings), NshActionKind.LINK, onClick = destinations.onSettings),
        commands.action("controls", stringResource(R.string.play_controls), NshActionKind.LINK, onClick = destinations.onControls),
        commands.action("repair", stringResource(R.string.play_repair), NshActionKind.LINK, onClick = destinations.onRepair),
        commands.action(
            "version", stringResource(R.string.play_version), NshActionKind.LINK,
            onClick = destinations.onVersion,
        ),
    )
    val dialog = newVersionQuestion?.let { versionDialog(commands, it) }
        ?: importQuestion?.let { importCheckDialog(commands, it, onImportAnswer) }
        ?: downloadsNotice?.let { downloadsDialog(commands, it) }
    FlowSurface(
        NshScreen(
            id = "play",
            title = waiting ?: stringResource(headline),
            subtitle = driverLabel,
            brand = stringResource(R.string.brand_name),
            density = NshDensity.TOUCH,
            layout = NshLayout.PLAY,
            play = NshPlay(state = playState, stats = stats?.let { playStats(it) }, versionBadge = versionBadge),
            sections = listOfNotNull(
                NshSection("update", rows = updateRows).takeIf { updateRows.isNotEmpty() },
                NshSection("details", rows = details).takeIf { details.isNotEmpty() },
            ),
            actions = playActions,
            headerActions = destinationsRow,
            dialog = dialog,
        ),
        commands,
        enabled = !covered,
    )
}

internal fun FlowActions.playPrimaryAction(
    update: Play.UpdateView,
    canLaunch: Boolean,
    label: String,
    description: String? = null,
    programWarning: Boolean = false,
    onPlay: () -> Unit,
    onCommand: (Command) -> Unit,
): NshAction {
    val id = when (update.state) {
        Play.UpdateState.NONE, Play.UpdateState.RECHECKING -> "play"
        Play.UpdateState.OFFERED -> if (update.client) "check-files" else "update"
        Play.UpdateState.RUNNING, Play.UpdateState.STOPPING -> "stop-update"
        Play.UpdateState.STOPPED -> "resume-update"
        Play.UpdateState.FAILED -> "retry-update"
    }
    val click = if (update.state == Play.UpdateState.NONE) onPlay
    else Play.primaryCommand(update)?.let { command -> { onCommand(command) } }
    return action(
        id, label,
        if (update.working) NshActionKind.SECONDARY else NshActionKind.PRIMARY,
        enabled = canLaunch && Play.primaryEnabled(update), autofocus = true, description = description,
        tone = NshTone.WARNING.takeIf { programWarning }, onClick = click,
    )
}

/** The answers to an update offered after pressing Play. */
data class PlayVersionQuestion(val onUpdate: () -> Unit, val onCancel: () -> Unit)

@Composable
private fun versionDialog(commands: FlowActions, question: PlayVersionQuestion): NshDialog {
    val cancel = commands.action("cancel-new-version", stringResource(R.string.action_cancel), NshActionKind.QUIET, onClick = question.onCancel)
    return NshDialog(
        id = "new-version",
        title = stringResource(R.string.new_version_title),
        message = stringResource(R.string.new_version_body),
        rows = listOf(NshRow.Text("update-later", description = stringResource(R.string.new_version_later))),
        actions = listOf(
            cancel,
            commands.action("accept-new-version", stringResource(R.string.action_update), NshActionKind.PRIMARY, autofocus = true, onClick = question.onUpdate),
        ),
        dismiss = cancel,
    )
}

/** The one-time offer to free the installer downloads after the game has run. */
data class PlayDownloadsNotice(
    val notice: InstallerDownloads.Notice,
    val onRemove: () -> Unit,
    val onLater: () -> Unit,
)

@Composable
private fun downloadsDialog(commands: FlowActions, prompt: PlayDownloadsNotice): NshDialog {
    val notice = prompt.notice
    val remove = notice.remove
    val later = commands.action(
        "dismiss-downloads-notice",
        stringResource(if (remove != null) R.string.downloads_notice_later else R.string.downloads_notice_ok),
        if (remove != null) NshActionKind.QUIET else NshActionKind.PRIMARY,
        autofocus = true, onClick = prompt.onLater,
    )
    return NshDialog(
        id = "remove-installers",
        title = text(notice.title),
        overline = stringResource(R.string.settings_section_storage),
        rows = buildList {
            notice.body.forEachIndexed { index, line -> add(NshRow.Text("notice-$index", value = text(line))) }
            if (remove != null) add(NshRow.Text("installer-downloads-location", description = stringResource(R.string.downloads_notice_where)))
        },
        actions = buildList {
            add(later)
            if (remove != null) add(commands.action("remove-installers", text(remove), NshActionKind.PRIMARY, onClick = prompt.onRemove))
        },
        dismiss = later,
    )
}

@Composable
private fun playStats(stats: PlayStats.Stats): NshPlayStats {
    val locale = LocalConfiguration.current.locales[0]
    val spoken = PlayStats.spoken(stats, locale)
    val said = spoken.plural?.let { pluralStringResource(it, spoken.quantity, spoken.count.orEmpty()) } ?: stringResource(spoken.words)
    val label = stringResource(PlayStats.words(stats.realm))
    val realm = when (stats.realm) {
        PlayStats.Realm.ONLINE -> NshPlayRealm.ONLINE
        PlayStats.Realm.SLOW -> NshPlayRealm.SLOW
        PlayStats.Realm.DOWN -> NshPlayRealm.DOWN
        PlayStats.Realm.UNKNOWN -> NshPlayRealm.UNKNOWN
    }
    val count = stats.shownPlayers?.let { PlayStats.count(it, locale) }
    return NshPlayStats(
        realm = realm,
        label = label,
        accessibilityLabel = said,
        count = count,
        countLabel = if (count != null) stringResource(R.string.play_stats_in_game) else null,
    )
}

@Composable
private fun driverRows(driver: Play.DriverView, commands: FlowActions, onOpenGpu: () -> Unit): List<NshRow> = buildList {
    val failure = Play.failureLine(driver)?.let { stringResource(it, Play.failureLabel(driver)?.let { text(it) }.orEmpty()) }
    val route = Play.driverLine(driver)?.let { stringResource(it) }
    if (failure != null) {
        add(
            NshRow.Action(
                "driver-failure", label = failure, tone = NshTone.WARNING,
                action = commands.action("open-gpu", stringResource(R.string.driver_open_gpu), NshActionKind.LINK, onClick = onOpenGpu),
            ),
        )
    }
    if (route != null) add(NshRow.Text("driver", label = route, tone = NshTone.WARNING))
    if (failure == null && Play.opensGpu(driver)) {
        add(NshRow.Action("driver-settings", commands.action("open-gpu", stringResource(R.string.driver_open_gpu), NshActionKind.LINK, onClick = onOpenGpu)))
    }
}
