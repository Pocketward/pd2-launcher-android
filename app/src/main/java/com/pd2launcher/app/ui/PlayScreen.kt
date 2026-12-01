package com.pd2launcher.app.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pd2launcher.app.DriverChoice
import com.pd2launcher.app.DriverPage
import com.pd2launcher.app.PlayerDriver
import com.pd2launcher.app.DriverOptions
import com.pd2launcher.app.GraphicsRoute
import com.pd2launcher.app.HostGpu
import com.pd2launcher.app.LauncherSettings
import com.pd2launcher.app.Line
import com.pd2launcher.app.Onboarding
import com.pd2launcher.app.OperationStart
import com.pd2launcher.app.PlayCheck
import com.pd2launcher.app.PhoneDriverAdvice
import com.pd2launcher.app.PhoneDriverFailure
import com.pd2launcher.app.PlayStats
import com.pd2launcher.app.R
import com.pd2launcher.app.SessionStatus
import com.pd2launcher.app.Tone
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
     * Where Play's buttons start in a stage [height] tall, with [above] standing on them and
     * [below] hanging from them ([PlayStage]): centred, unless either would not fit; then they
     * give way only as far as needed. [extra]: the part of [middle] that comes and goes ("Play
     * without updating" under the main button), left out of the centring, so the main button stays
     * where it is and only what is under it moves down.
     */
    fun stageTop(height: Int, above: Int, middle: Int, below: Int, extra: Int = 0): Int =
        ((height - middle + extra) / 2).coerceAtMost(height - middle - below).coerceAtLeast(above)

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
        /** The player picked a driver on Settings → Display → GPU that is not the chip's default ([DriverPage.defaultPick]): the line says so. */
        val chosen: Boolean = false,
    )

    /**
     * What Play shows of the route that [options] give ([DriverChoice.route]: the one a debug build
     * [forced], or the pick's ([chosen]), or the first that can run): a [DriverView] for a route
     * other than Turnip or PanVK, for the Software driver, for a pick that is not the chip's
     * default, and after a failure ([failed]; not for a forced route); for no route, a view with
     * none where a pick is stored ([picked]) and the engine can run the Software driver (the player
     * can pick it on the GPU page; no automatic change); else null. [software]: the engine can run
     * the Software driver (for the chip's default).
     */
    fun driverView(
        options: DriverOptions?,
        forced: GraphicsRoute? = null,
        chosen: GraphicsRoute? = null,
        failed: GraphicsRoute? = null,
        software: Boolean = true,
        picked: PlayerDriver? = null,
    ): DriverView? {
        val route = options?.let { DriverChoice.route(it, forced, chosen) } ?: forced
            ?: return DriverView(null).takeIf { options != null && picked != null && software }
        val shownFailed = failed.takeIf { forced == null }
        val default = options?.let { o -> DriverPage.defaultPick(o).let { (pick, way) -> DriverPage.route(o, pick, way, software) } }
        val own = forced == null && chosen != null && chosen != default
        val advice = if (options != null) PhoneDriverAdvice.of(options, forced) else PhoneDriverAdvice.FORCED
        val view = DriverView(route, shownFailed, forced = advice == PhoneDriverAdvice.FORCED, chosen = own)
        return view.takeIf { shownFailed != null || own || view.forced || route.phoneDriver || route == GraphicsRoute.SOFTWARE }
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

    /**
     * Play's driver label in the top bar's corner, on every phone and in every build (the owner,
     * 2026-10-29: "list out which engine the user currently has it selected"): the label as on the
     * GPU page ([DriverPage.label]: no technology names) of the route that the next Play takes
     * ([DriverChoice.route]: a debug build's [forced] route, the pick's ([chosen]), or the first of
     * [options] that can run); null while the device check runs ([options] null). The amber line
     * ([driverLine]) says why.
     */
    fun driverLabel(options: DriverOptions?, forced: GraphicsRoute? = null, chosen: GraphicsRoute? = null): Line? =
        options?.let { DriverChoice.route(it, forced, chosen) }?.let { DriverPage.label(it) }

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
 * Play: alone in the middle of a quiet field, the official PD2 launcher as a tool button (a filled
 * pill, [Kind.TONAL]) at Play's width under it, one line of facts beneath, the destinations
 * (Settings, Controls, Repair, Version) along the foot. More tools go under the launcher, as the same
 * pill. [problem]: why the last Play or official launcher did not start.
 * [onOfficialLauncher] null: its button is disabled (an install, the game, a check or the update runs).
 * [waiting]: why Play cannot start yet ("Getting ready…"), shown where "Ready to play" goes; both
 * buttons are disabled while it shows.
 * [update]: Project Diablo 2's Available update ([Play.update]): the main button then reads Update
 * (Check files when only the client differs) and sends [onCommand]'s commands (Stop while it runs,
 * Resume, Try again); where "Ready to play" goes, its figure while it runs and a red banner once it
 * failed (with Save logs under the check's); "Play without updating" ([onPlay]), a
 * smaller button in the main button's teal, directly under it while the update does not run, never
 * beside Check files. It moves what is under it down (the tools, the facts line); the main button
 * stays where it is while everything fits.
 * [launching]: Play or the official PD2 launcher was pressed and the engine has not shown it yet
 * ([Play.launchPending]): both buttons and "Play without updating" wait.
 * [newVersion]: a newer version of this app is out ([com.pd2launcher.app.AppUpdate.newVersionDot]):
 * an amber dot on Version until it is installed.
 * [driver]: where the game's route is the phone's own driver or a pick, its amber line (and after
 * a failure the error line with a button to Settings → Display → GPU, [onOpenGpu]) between the
 * buttons and the facts line. [driverLabel]: the graphics driver that the next Play uses
 * ([Play.driverLabel]), small and muted at the top bar's end, opposite the wordmark; on a phone
 * (portrait, narrow) on its own line under the bar, at the end, so the wordmark keeps its room.
 * [stats]: the PD2 server's status and the players in game ([PlayStats]), one centred line above
 * the foot's rule; null: no line.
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
    /** A question over Play holds the focus ([ImportCheckQuestion]): Play does not take it; it takes it again as the question closes. */
    covered: Boolean = false,
) {
    val focus = remember { FocusRequester() }
    if (!covered) InitialFocus(focus, waiting == null)
    val phone = LocalFormFactor.current == FormFactor.PHONE
    val width = if (phone) 280.dp else 300.dp
    // The update's figure and banner: the buttons' width on a phone, which has height to spare;
    // up to 400 dp on a handheld, so the caption keeps to one line and the buttons keep their
    // place on a 480 dp screen with a 3-button bar.
    val wide = if (phone) Modifier.width(width) else Modifier.widthIn(max = 400.dp).fillMaxWidth()
    Box(Modifier.fillMaxSize()) {
        Lattice(Modifier.matchParentSize())
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Wordmark(Modifier.weight(1f))
                if (!phone && driverLabel != null) DriverLabel(driverLabel, Modifier.padding(start = 12.dp))
            }
            if (phone && driverLabel != null) DriverLabel(driverLabel, Modifier.align(Alignment.End))
            // The engine runs an out-of-date client too (online play may need the update).
            val playWithout = update.playWithout && waiting == null && !launching
            PlayStage(
                Modifier.weight(1f).fillMaxWidth(),
                extra = if (playWithout) PLAY_WITHOUT_HEIGHT + BUTTON_GAP else 0.dp,
                above = {
                    // Where "Ready to play" goes: what stands, or the update's figure or failure.
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        val failure = update.problem?.takeIf { update.state == Play.UpdateState.FAILED }
                        if (update.working && waiting == null) {
                            UpdateFigure(update, wide)
                        } else if (failure != null && waiting == null) {
                            Banner(stringResource(failure), Palette.Red, wide)
                            // The check's failure: its logs, for a report.
                            if (update.client) SaveLogsLink(Modifier.padding(top = 4.dp))
                        } else {
                            val headline = when (update.state) {
                                Play.UpdateState.OFFERED ->
                                    stringResource(if (update.client) R.string.play_update_client_headline else R.string.play_update_headline)
                                Play.UpdateState.STOPPED ->
                                    stringResource(if (update.client) R.string.play_check_stopped else R.string.play_update_stopped)
                                Play.UpdateState.RECHECKING -> stringResource(R.string.play_update_rechecking)
                                else -> stringResource(R.string.play_ready)
                            }
                            Text(waiting ?: headline, style = Type.Title.copy(fontSize = 15.sp), color = Palette.Muted, textAlign = TextAlign.Center)
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                },
                middle = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        val command = Play.primaryCommand(update)
                        // The program Play starts, inside it (owner, 2026-11-08): only while it reads Play, not Update.
                        LauncherButton(
                            stringResource(Play.primaryLabel(update)),
                            { if (update.state == Play.UpdateState.NONE) onPlay() else command?.let(onCommand) },
                            Modifier.width(width),
                            if (update.working) Kind.SECONDARY else Kind.PRIMARY,
                            enabled = waiting == null && !launching && Play.primaryEnabled(update), focusRequester = focus, height = 68.dp, style = Type.Play,
                            detail = Play.programShown(update, gameProgram)?.let { stringResource(R.string.program_path, it) },
                            detailWarning = Play.otherProgram(gameProgram),
                        )
                        Spacer(Modifier.height(BUTTON_GAP))
                        if (playWithout) {
                            // The engine runs an out-of-date client too (online play may need the update).
                            LauncherButton(stringResource(R.string.play_without_updating), onPlayWithoutUpdating, kind = Kind.PRIMARY, height = PLAY_WITHOUT_HEIGHT)
                            Spacer(Modifier.height(BUTTON_GAP))
                        }
                        LauncherButton(
                            stringResource(R.string.play_official_launcher), onOfficialLauncher ?: {}, Modifier.width(width),
                            Kind.TONAL, enabled = onOfficialLauncher != null && waiting == null && !launching, height = 56.dp,
                            detail = stringResource(R.string.program_path, launcherProgram),
                            detailWarning = launcherProgram != LauncherSettings.DEFAULT_LAUNCHER_PROGRAM,
                        )
                    }
                },
                below = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        // Another game program than PD2's: Play neither updates nor checks it.
                        if (Play.otherProgram(gameProgram)) {
                            Text(
                                stringResource(R.string.play_other_game), Modifier.padding(top = 10.dp).width(width + 40.dp),
                                style = Type.Hint, color = Palette.Amber, textAlign = TextAlign.Center,
                            )
                        } else if (launcherProgram != LauncherSettings.DEFAULT_LAUNCHER_PROGRAM) {
                            // Another launcher program: PD2's update would write over what it manages.
                            Text(
                                stringResource(R.string.play_other_launcher), Modifier.padding(top = 10.dp).width(width + 40.dp),
                                style = Type.Hint, color = Palette.Amber, textAlign = TextAlign.Center,
                            )
                        }
                        // The phone's own driver hangs from the buttons, so the main button keeps its place while it fits.
                        if (driver != null) DriverRouteView(driver, onOpenGpu, Modifier.padding(top = 12.dp).width(width))
                        Spacer(Modifier.height(10.dp))
                        if (problem != null) {
                            Text(problem, style = Type.Hint, color = Palette.Red, textAlign = TextAlign.Center)
                            if (onTryAgain != null) {
                                Spacer(Modifier.height(4.dp))
                                TextLink(stringResource(R.string.action_try_again), onTryAgain)
                            }
                        } else {
                            Play.languageName(language)?.let { name ->
                                Text(
                                    stringResource(R.string.play_game_language, stringResource(name)),
                                    Modifier.width(width + 40.dp).padding(bottom = 4.dp),
                                    style = Type.Hint, color = Palette.Amber, textAlign = TextAlign.Center,
                                )
                            }
                            if (facts.isNotEmpty()) {
                                Text(facts.map { text(it) }.joinToString("  ·  "), style = Type.Hint, color = Palette.Muted, textAlign = TextAlign.Center)
                            }
                        }
                        if (playAfterUpdate && update.state == Play.UpdateState.RUNNING) {
                            Spacer(Modifier.height(4.dp))
                            Text(stringResource(R.string.play_update_then_play), style = Type.Hint, color = Palette.Muted, textAlign = TextAlign.Center)
                        }
                    }
                },
            )
            // Hidden, the line keeps its height (drawn clear, with no semantics), so Play's buttons do
            // not move when it first shows.
            StatsLine(stats ?: PlayStats.Stats.UNKNOWN, shown = stats != null)
            Rule(Modifier.widthIn(max = 460.dp))
            val link = Type.Hint.copy(fontWeight = FontWeight.Medium)
            Row(Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val dot = stringResource(R.string.app_update_dot).takeIf { newVersion }
                listOf(
                    R.string.play_settings to destinations.onSettings,
                    R.string.play_controls to destinations.onControls,
                    R.string.play_repair to destinations.onRepair,
                    R.string.play_version to destinations.onVersion,
                ).forEach { (label, go) ->
                    LauncherButton(
                        stringResource(label), go, Modifier.weight(1f), Kind.QUIET, height = 48.dp, style = link, padding = 8.dp,
                        dot = dot.takeIf { label == R.string.play_version },
                    )
                }
            }
        }
    }
}

/**
 * "New version found" over Play ([PlayCheck.State.Found]): Update starts the update, and the game
 * starts when it is done; Cancel closes it, and Play offers Update and "Play without updating".
 * The server names no version, so none shows. A sheet from the bottom on phones, a panel in the
 * middle on handhelds, as the downloads notice; Back is Cancel. Update has the focus: the player
 * pressed Play.
 */
@Composable
fun NewVersionQuestion(onUpdate: () -> Unit, onCancel: () -> Unit) {
    BackHandler(onBack = onCancel)
    val phone = LocalFormFactor.current == FormFactor.PHONE
    val focus = remember { FocusRequester() }
    InitialFocus(focus)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().dim())
        Column(
            (if (phone) Modifier.align(Alignment.BottomCenter).fillMaxWidth() else Modifier.align(Alignment.Center).widthIn(max = 460.dp))
                .windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)
                .clip(RowShape).background(Palette.Surface).border(1.dp, Palette.Rule, RowShape)
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .holdsFocus(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.new_version_title), style = Type.Title, color = Palette.Text)
            Text(stringResource(R.string.new_version_body), style = Type.Body, color = Palette.Text)
            Text(stringResource(R.string.new_version_later), style = Type.Hint, color = Palette.Muted)
            Spacer(Modifier.heightIn(min = 4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                LauncherButton(stringResource(R.string.action_cancel), onCancel, kind = Kind.QUIET, height = 48.dp, padding = 18.dp)
                LauncherButton(stringResource(R.string.action_update), onUpdate, kind = Kind.PRIMARY, focusRequester = focus, height = 48.dp, padding = 18.dp)
            }
        }
    }
}

/**
 * The running update's figure, in Download's style: the percent of the file downloading now (when
 * the engine knows it) with what runs beside it, the bar (moving while no percent is known), and one
 * caption: the engine's amount, speed and time left, else what runs. The percent's line keeps its
 * height without a percent, so the figure does not jump.
 */
@Composable
private fun UpdateFigure(update: Play.UpdateView, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.Bottom) {
            Text(
                update.percent?.let { stringResource(R.string.percent, it) }.orEmpty(), style = Type.Figure, color = Palette.Text,
                modifier = Modifier.alignByBaseline(),
            )
            Spacer(Modifier.weight(1f).widthIn(min = 12.dp))
            Text(
                stringResource(
                    when {
                        update.state == Play.UpdateState.STOPPING -> R.string.play_update_stopping
                        update.client -> R.string.play_checking_files
                        else -> R.string.play_updating
                    },
                ),
                style = Type.Hint, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.alignByBaseline(),
            )
        }
        Spacer(Modifier.height(10.dp))
        Bar(update.percent?.let { it / 100f }, color = Palette.Teal)
        val caption = update.summary?.let { text(it) } ?: update.step?.let { stringResource(it) }
        if (caption != null) {
            Spacer(Modifier.height(8.dp))
            Text(caption, style = Type.Hint, color = Palette.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Play's stats line (owner, 2026-11-03, look c): the status dot (teal online, amber slow, red
 * down, a faint ring unknown) and its words; while the server is online or slow and the count is
 * known, a thin rule, the people icon in teal, the count with the locale's thousands separator, and
 * "in game". One node for TalkBack ([PlayStats.spoken]).
 */
@Composable
private fun StatsLine(stats: PlayStats.Stats, shown: Boolean = true) {
    val locale = LocalConfiguration.current.locales[0]
    val spoken = PlayStats.spoken(stats, locale)
    val said = spoken.plural?.let { pluralStringResource(it, spoken.quantity, spoken.count.orEmpty()) } ?: stringResource(spoken.words)
    Row(
        Modifier.padding(bottom = 12.dp).alpha(if (shown) 1f else 0f)
            .clearAndSetSemantics { if (shown) contentDescription = said },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (stats.realm) {
            PlayStats.Realm.ONLINE -> StatusMark(Tone.OK)
            PlayStats.Realm.SLOW -> StatusMark(Tone.WARNING)
            PlayStats.Realm.DOWN -> StatusMark(Tone.ERROR)
            PlayStats.Realm.UNKNOWN -> StatusMark(Tone.PENDING, dim = true)
        }
        Text(stringResource(PlayStats.words(stats.realm)), style = Type.Hint, color = Palette.Text, maxLines = 1)
        val players = stats.shownPlayers ?: return@Row
        Box(Modifier.padding(horizontal = 8.dp).width(1.dp).height(14.dp).background(Palette.Rule))
        // The icon follows the font scale, as the text beside it.
        Icon(painterResource(R.drawable.ic_people), null, Modifier.size(with(LocalDensity.current) { 16.sp.toDp() }), tint = Palette.Teal)
        Text(
            PlayStats.count(players, locale), maxLines = 1, color = Palette.Text,
            style = Type.Hint.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
        )
        Text(stringResource(R.string.play_stats_in_game), style = Type.Hint, color = Palette.Muted, maxLines = 1)
    }
}

/**
 * Play's middle: [middle] (the buttons) centred in the room without its [extra] ([Play.stageTop]),
 * [above] standing on it and [below] hanging from it, so what shows above or below (the update's
 * figure, a banner) never moves the buttons while it fits; where it does not, the buttons give way
 * only as far as needed.
 */
@Composable
private fun PlayStage(
    modifier: Modifier,
    extra: Dp,
    above: @Composable () -> Unit,
    middle: @Composable () -> Unit,
    below: @Composable () -> Unit,
) {
    Layout(
        content = {
            Box(Modifier.layoutId(StageSlot.ABOVE)) { above() }
            Box(Modifier.layoutId(StageSlot.MIDDLE)) { middle() }
            Box(Modifier.layoutId(StageSlot.BELOW)) { below() }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        fun slot(slot: StageSlot, maxHeight: Int) =
            measurables.first { it.layoutId == slot }.measure(loose.copy(maxHeight = maxHeight.coerceAtLeast(0)))
        val height = constraints.maxHeight
        val middlePlaced = slot(StageSlot.MIDDLE, height)
        val belowPlaced = slot(StageSlot.BELOW, height - middlePlaced.height)
        val abovePlaced = slot(StageSlot.ABOVE, height - middlePlaced.height - belowPlaced.height)
        val top = Play.stageTop(height, abovePlaced.height, middlePlaced.height, belowPlaced.height, extra.roundToPx())
        layout(constraints.maxWidth, height) {
            val centre = { width: Int -> (constraints.maxWidth - width) / 2 }
            abovePlaced.placeRelative(centre(abovePlaced.width), top - abovePlaced.height)
            middlePlaced.placeRelative(centre(middlePlaced.width), top)
            belowPlaced.placeRelative(centre(belowPlaced.width), top + middlePlaced.height)
        }
    }
}

private enum class StageSlot { ABOVE, MIDDLE, BELOW }

/** The gap between Play's buttons. */
private val BUTTON_GAP = 10.dp

/** "Play without updating": smaller than the main button's 68 dp, still a 48 dp target. */
private val PLAY_WITHOUT_HEIGHT = 48.dp

/** Play's driver label ([Play.driverLabel]): text, as the facts line, not a focus stop. */
@Composable
private fun DriverLabel(label: String, modifier: Modifier) {
    Text(label, modifier, style = Type.Hint, color = Palette.Muted, maxLines = 1, textAlign = TextAlign.End)
}

/**
 * Play's graphics driver ([Play.DriverView]): after a failure, the error line in amber that names
 * the driver ([Play.failureLine]) and a link to Settings → Display → GPU ([onOpenGpu]); then the
 * driver's own amber line ([Play.driverLine]), with the owner's names and no route names.
 */
@Composable
private fun DriverRouteView(driver: Play.DriverView, onOpenGpu: () -> Unit, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Play.failureLine(driver)?.let { line ->
            Text(
                stringResource(line, Play.failureLabel(driver)?.let { text(it) }.orEmpty()),
                style = Type.Hint, color = Palette.Amber, textAlign = TextAlign.Center,
            )
            TextLink(stringResource(R.string.driver_open_gpu), onOpenGpu)
            Spacer(Modifier.height(6.dp))
        }
        Play.driverLine(driver)?.let { line ->
            Text(stringResource(line), style = Type.Hint, color = Palette.Amber, textAlign = TextAlign.Center)
        }
        // No route for the pick: the same link under the line.
        if (driver.failed == null && Play.opensGpu(driver)) TextLink(stringResource(R.string.driver_open_gpu), onOpenGpu)
    }
}
