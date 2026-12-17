package com.pd2launcher.app.launcher

import android.content.Context
import android.os.SystemClock
import com.pd2launcher.app.AppSettingsStore
import com.pd2launcher.app.DeviceCheckRun
import com.pd2launcher.app.DeviceCheckState
import com.pd2launcher.app.DiabloSource
import com.pd2launcher.app.DownloadState
import com.pd2launcher.app.FlowNav
import com.pd2launcher.app.FlowPage
import com.pd2launcher.app.ImportAnswer
import com.pd2launcher.app.InstallerDownloads
import com.pd2launcher.app.KeysWhileDownloading
import com.pd2launcher.app.LegacyPrefix
import com.pd2launcher.app.NetworkCheck
import com.pd2launcher.app.Onboarding
import com.pd2launcher.app.PlayCheck
import com.pd2launcher.app.PlayStats
import com.pd2launcher.app.Screen
import com.pd2launcher.app.SessionPaths
import com.pd2launcher.app.SessionService
import com.pd2launcher.app.SessionStatus
import com.pd2launcher.app.SetupRecord
import com.pd2launcher.app.SetupRecordStore
import com.pd2launcher.app.SourceChoice
import com.pd2launcher.app.SourceImport
import com.pd2launcher.app.control.Command
import com.pd2launcher.app.control.Decision
import com.pd2launcher.app.control.FilePart
import com.pd2launcher.app.control.Game
import com.pd2launcher.app.control.Installation
import com.pd2launcher.app.control.InstallStartAction
import com.pd2launcher.app.control.Installer
import com.pd2launcher.app.control.Job
import com.pd2launcher.app.control.SettingChange
import com.pd2launcher.app.control.SourceStart
import com.pd2launcher.app.ui.InstallProgress
import com.pd2launcher.app.ui.InstallRun
import com.pd2launcher.app.ui.InstallState
import com.pd2launcher.app.ui.NetworkState
import com.pd2launcher.app.ui.Play
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job as CoroutineJob

/** Owns launcher screen state and session actions for the lifetime of the activity. */
internal class LauncherPresenter(
    private val context: Context,
    private val paths: SessionPaths,
    private val scope: CoroutineScope,
    record: SetupRecord,
    restored: SavedSetup,
    private val startSession: () -> Unit,
    private val checkNetwork: suspend () -> NetworkCheck.Report?,
    private val logPlayStats: suspend (PlayStats.Stats?, PlayStats.Result) -> Unit,
) {
    private val mutableState = MutableStateFlow(
        LauncherState.opening(
            DeviceCheckRun.state.value, SessionService.status.value, record, AppSettingsStore.current.value.sourceChoice,
            restored, updatedInPlace(),
        ),
    )
    val state = mutableState.asStateFlow()
    private val current get() = mutableState.value

    private var sessionStarted = false
    private var importPending: ImportRequest? = null
    private var importRecordJob: CoroutineJob? = null
    private var launchTimeout: CoroutineJob? = null
    private var playStatsJob: CoroutineJob? = null
    private var keyDownloadJob: CoroutineJob? = null
    private var keyDownloadEligible = false
    private var checkWasVisible = false
    private var observedNetworkFailure: String? = null
    private var fileCheckOpensSeen: Int? = null

    fun observe() {
        readImportRecord()
        scope.launch {
            combine(DeviceCheckRun.state, SessionService.status, SetupRecordStore.current, AppSettingsStore.current) { device, status, setupRecord, app ->
                Observation(device, status, setupRecord, app.sourceChoice)
            }.collect(::observe)
        }
        scope.launch {
            while (true) {
                delay(1_000)
                trackInstall()
            }
        }
    }

    private data class Observation(
        val device: DeviceCheckState,
        val status: SessionStatus,
        val record: SetupRecord,
        val savedSource: SourceChoice?,
    )

    private fun observe(observation: Observation) {
        val before = current
        val updated = if (before.status.snapshot != observation.status.snapshot || before.record != observation.record) {
            updatedInPlace()
        } else before.updatedInPlace
        val next = before.withObservation(
            observation.device, observation.status, observation.record, observation.savedSource, updated, SystemClock.elapsedRealtime(),
        )
        if (before.launching && !next.launching) launchTimeout?.cancel()
        set(next)
        trackInstall()
        val oldSnapshot = before.status.snapshot
        val snapshot = next.status.snapshot
        if (oldSnapshot?.step != snapshot?.step || oldSnapshot?.installation != snapshot?.installation) readImportRecord()
    }

    private fun readImportRecord() {
        importRecordJob?.cancel()
        importRecordJob = scope.launch {
            val imported = withContext(Dispatchers.IO) { InstallerDownloads.imported(paths.managedRoot) }
            set(current.withImportRecord(imported))
        }
    }

    private fun updatedInPlace(): Boolean =
        File(paths.managedRoot, LegacyPrefix.UPDATED).exists() && paths.managedGame.isDirectory

    private fun set(next: LauncherState) {
        var adjusted = next.withoutMissingFolder()
        // Every opening starts at Check: the engine runs no file check of its own on Android.
        adjusted.startupCheck()?.let { sent ->
            SessionService.command(Command.CheckOpeningFiles)
            adjusted = sent
        }
        val setup = if (adjusted.setupVisible) adjusted.setupScreen else null
        val keysVisible = setup == Screen.Keys && adjusted.installPage != InstallProgress.Page.REPAIR
        adjusted = adjusted.copy(
            keyDownloadLine = if (keysVisible) KeysWhileDownloading.hold(adjusted.keyDownloadLine, KeysWhileDownloading.line(adjusted.status)) else null,
        )
        if (adjusted.playVisible) {
            val opens = adjusted.status.fileCheckOpens
            if (fileCheckOpensSeen?.let { opens > it } == true) adjusted = adjusted.copy(repairOpen = true)
            fileCheckOpensSeen = opens
        } else fileCheckOpensSeen = null
        val wasFetchingStats = current.playStatsActive
        mutableState.value = adjusted
        if (!sessionStarted && adjusted.foreground && Onboarding.sessionAllowed(adjusted.device)) {
            sessionStarted = true
            startSession()
        }
        if (wasFetchingStats != adjusted.playStatsActive) fetchPlayStats(adjusted.playStatsActive)

        val checkVisible = setup is Screen.Check
        val failure = adjusted.networkFailure?.takeIf {
            when (setup) {
                is Screen.Download -> setup.state == DownloadState.FAILED
                Screen.Install -> adjusted.installPage != InstallProgress.Page.REPAIR &&
                    InstallProgress.view(adjusted.status, adjusted.installRun).state == InstallState.FAILED
                else -> false
            }
        }
        val check = (checkVisible && !checkWasVisible && adjusted.network == null) || (failure != null && failure != observedNetworkFailure)
        checkWasVisible = checkVisible
        observedNetworkFailure = failure
        scheduleKeyDownload(keysVisible && KeysWhileDownloading.startsOnKeyPage(adjusted.status))
        val request = importPending?.takeIf {
            adjusted.nav.page == FlowPage.INSTALL && adjusted.selectedSource == SourceChoice.EXISTING
        }?.observe(adjusted.status)
        if (request != ImportRequest.State.WAITING) importPending = null
        if (request == ImportRequest.State.READY && setup == Screen.Install && adjusted.installPage != InstallProgress.Page.REPAIR &&
            InstallProgress.importStartsNow(
                adjusted.status.snapshot, InstallProgress.view(adjusted.status, adjusted.installRun).state,
                adjusted.status.snapshot?.let(DiabloSource::importsExisting) == true,
            )
        ) {
            install()
        }
        if (check) requestNetworkCheck()
    }

    private fun fetchPlayStats(active: Boolean) {
        playStatsJob?.cancel()
        playStatsJob = if (active) scope.launch {
            PlayStats.run(PlayStats.schedule, SystemClock::elapsedRealtime, PlayStats::get, { result ->
                val before = PlayStats.current.value
                PlayStats.current.value = result.stats
                logPlayStats(before, result)
            })
        } else null
    }

    private fun scheduleKeyDownload(eligible: Boolean) {
        if (eligible == keyDownloadEligible) return
        keyDownloadEligible = eligible
        keyDownloadJob?.cancel()
        keyDownloadJob = if (eligible) scope.launch {
            delay(KeysWhileDownloading.START_WAIT_MS)
            if (keyDownloadEligible && KeysWhileDownloading.startsOnKeyPage(current.status)) retryKeyDownload()
        } else null
    }

    fun saveSetup() = current.saveSetup()

    fun onResumed(notificationsOff: Boolean, batteryRestricted: Boolean) {
        set(current.copy(notificationsOff = notificationsOff, batteryRestricted = batteryRestricted))
        val snapshot = SessionService.status.value.snapshot
        val setup = snapshot != null && snapshot.installation != Installation.READY && snapshot.game != Game.RUNNING
        if (setup || current.preview != null) requestNetworkCheck()
    }

    private fun requestNetworkCheck() {
        val last = current.network
        if (last is NetworkState.Checking) return
        set(current.copy(network = NetworkState.Checking(last?.report)))
        scope.launch {
            val report = checkNetwork()
            set(current.copy(network = report?.let { NetworkState.Done(it) } ?: last))
        }
    }

    fun onStarted() {
        SessionService.appForeground(true)
        if (sessionStarted) SessionService.resume(context)
        set(current.copy(foreground = true))
    }

    fun onStopped(closed: Boolean) {
        set(current.copy(foreground = false))
        SessionService.appForeground(false, closed)
    }
    fun onClosed() = SessionService.appClosed()

    fun newIntent() {
        if (sessionStarted) startSession()
    }

    fun show(overlay: LauncherOverlay) = set(current.withOverlay(overlay))
    fun close(overlay: LauncherOverlay) = set(current.withoutOverlay(overlay))

    fun showSettingsOnly() = set(current.copy(overlays = listOf(LauncherOverlay.SETTINGS)))
    fun preview(name: String?) = set(current.copy(preview = name))
    fun debugGame(show: Boolean) = set(current.copy(debugGame = show))
    fun debugKeys(show: Boolean) = set(current.copy(debugKeys = show))

    fun openSource() = set(current.copy(nav = current.nav.open(FlowPage.SOURCE)))
    fun openInstall() = set(current.copy(nav = current.nav.open(FlowPage.INSTALL)))
    fun back() = set(current.copy(nav = current.nav.back()))

    fun selectSource(choice: SourceChoice, preview: Boolean) {
        set(current.copy(sourceChoice = choice))
        if (!preview) AppSettingsStore.sourceChosen(context, choice)
    }

    fun continueSource(pickFolder: () -> Unit, previewContinue: (() -> Unit)?) {
        val status = current.status
        val choice = current.selectedSource
        val view = DiabloSource.view(choice, status, SourceImport.copy.value)
        if (view.continuePicks) {
            pickFolder()
            return
        }
        if (previewContinue != null) {
            previewContinue()
            return
        }

        if (!view.canContinue || status.engine != SessionStatus.Engine.CONNECTED) return
        val plan = status.snapshot?.flow?.sources?.get(choice) ?: return
        if (plan.start == SourceStart.PICK_FOLDER) {
            pickFolder()
            return
        }
        plan.setting?.let { SessionService.command(Command.ChangeSettings(SettingChange.InstallSource(it))) }
        if (plan.selectDownload) SessionService.command(Command.UseBlizzardDownload)
        val joins = plan.start == SourceStart.JOIN_DOWNLOAD
        val run = if (joins) installRun(status, joinsDownload = true) else null
        when (plan.start) {
            SourceStart.JOIN_DOWNLOAD -> SessionService.command(Command.DownloadAll, withGameEnvironment = true)
            SourceStart.DOWNLOAD, SourceStart.DOWNLOAD_FOR_IMPORT -> SessionService.command(Command.DownloadAll)
            else -> Unit
        }
        importPending = ImportRequest.begin(status, plan.start)
        set(current.copy(installRun = run, nav = current.nav.follow(plan.pages)))
    }

    fun download() {
        val status = current.status
        importPending = status.snapshot?.flow?.sources?.existing?.start
            ?.takeIf { it == SourceStart.DOWNLOAD_FOR_IMPORT && current.nav.page == FlowPage.INSTALL && current.selectedSource == SourceChoice.EXISTING }
            ?.let { ImportRequest.begin(status, it) }
        if (KeysWhileDownloading.keysWait(status.snapshot)) {
            val run = installRun(status, joinsDownload = true)
            SessionService.command(Command.DownloadAll, withGameEnvironment = true)
            set(current.copy(installRun = run, nav = current.nav.open(FlowPage.INSTALL)))
        } else {
            if (status.snapshot?.installer == Installer.NotSelected) send(SessionService.ACTION_USE_BLIZZARD_DOWNLOAD)
            send(SessionService.ACTION_DOWNLOAD)
        }
    }

    fun install() {
        importPending = null
        val status = current.status
        val snapshot = status.snapshot ?: return
        if (snapshot.flow.install.startForImport == InstallStartAction.PROJECT_DIABLO && InstallerDownloads.imported(paths.managedRoot)) return
        if (DiabloSource.folderGone(snapshot.installer)) {
            set(current.copy(nav = current.nav.chooseFolder()))
            return
        }
        val existing = snapshot.installer as? Installer.Existing
        val imports = existing != null && DiabloSource.importsExisting(snapshot)
        val nav = current.nav
        var next = current
        when (InstallProgress.startAction(snapshot, imports, SessionService.keysHeld(), connected = status.engine == SessionStatus.Engine.CONNECTED)) {
            InstallProgress.StartAction.PROJECT_DIABLO -> {
                next = next.copy(installRun = installRun(status))
                send(SessionService.ACTION_INSTALL_PD2)
            }
            InstallProgress.StartAction.IMPORT -> {
                next = next.copy(installRun = installRun(status))
                SessionService.command(Command.ImportExistingInstall(DiabloSource.importMode(checkNotNull(existing))), withGameEnvironment = true)
            }
            InstallProgress.StartAction.HELD_KEYS -> {
                next = next.copy(installRun = installRun(status))
                if (!SessionService.resumeInstall()) next = next.copy(nav = nav.open(FlowPage.KEYS))
            }
            InstallProgress.StartAction.KEY_PAGE -> next = next.copy(nav = nav.open(FlowPage.KEYS))
            InstallProgress.StartAction.DOWNLOAD_AGAIN -> {
                next = next.copy(installRun = installRun(status, joinsDownload = true))
                SessionService.command(Command.DownloadAll, withGameEnvironment = true)
            }
        }
        set(next)
    }

    fun backFromInstall() = back()

    fun authorize(d2Key: CharArray, lodKey: CharArray) {
        val status = current.status
        val retry = KeysWhileDownloading.retries(status)
        val run = installRun(status, joinsDownload = retry || status.snapshot?.activeJob == Job.DOWNLOAD)
        if (retry) SessionService.authorizeWithDownload(d2Key, lodKey) else SessionService.authorize(d2Key, lodKey)
        set(current.copy(installRun = run, keyProblem = null, nav = current.nav.installStarted()))
    }

    fun backFromKeys() = set(current.copy(keyProblem = null, nav = current.nav.back()))

    fun retryKeyDownload() {
        val status = current.status
        val joins = KeysWhileDownloading.keysWait(status.snapshot)
        SessionService.command(Command.DownloadAll, withGameEnvironment = joins)
        if (joins) set(current.copy(installRun = installRun(status, joinsDownload = true), nav = current.nav.installStarted()))
    }

    private fun installRun(status: SessionStatus, joinsDownload: Boolean = status.snapshot?.activeJob == Job.DOWNLOAD): InstallRun =
        InstallProgress.start(current.installSource, status, SystemClock.elapsedRealtime(), joinsDownload)

    private fun trackInstall() {
        val status = current.status
        val next = InstallProgress.track(current.installRun, status, current.installSource, SystemClock.elapsedRealtime())
        if (next != current.installRun) set(current.copy(installRun = next))
    }

    fun openRepair() = set(current.copy(repairOpen = true))
    fun closeRepair() = set(current.copy(repairOpen = false))

    fun checkAgain(keepRepairOpen: Boolean = false) {
        if (keepRepairOpen) openRepair()
        send(SessionService.ACTION_CHECK_AGAIN)
    }

    /** Ignore on the installation check's prompt: the engine keeps those files as they are and downloads nothing. */
    fun ignoreFiles(stage: InstallationStage.Decide) {
        stage.ignore?.let { SessionService.command(it) }
    }

    /**
     * Fix on the prompt (or the stopped Fix's main action): the engine repairs the part, then checks
     * everything again. When the part's last Fix stopped for the game's CD keys, the key screen
     * first; for PD2's update, the update, then the same check.
     */
    fun fixFiles(part: FilePart, decision: Decision) {
        when (val action = FixAction.of(part, decision)) {
            is FixAction.Run -> {
                set(current.fixing(part))
                SessionService.command(action.command)
            }
            FixAction.EnterKeys -> set(current.copy(fixKeys = true, keyProblem = null))
            FixAction.Update -> {
                set(current.fixing(part, update = true))
                SessionService.command(FixAction.Update.command)
            }
        }
    }

    /** Agree and fix on the key screen: the game's Fix runs with these keys (cleared once sent). */
    fun fixGameWithKeys(d2Key: CharArray, lodKey: CharArray) {
        set(current.fixing(FilePart.GAME))
        SessionService.fixGameWithKeys(d2Key, lodKey)
    }

    fun backFromFixKeys() = set(current.copy(fixKeys = false, keyProblem = null))

    /** Check again after a check that did not finish: the same full check. */
    fun checkFiles() {
        set(current.copy(awaitingCheck = true))
        SessionService.command(Command.CheckGameFiles)
    }

    /** Back from a part's Ignore or Fix prompt: the check's result, whose Continue returns to it (AC-6). */
    fun backFromDecision() = set(current.copy(deciding = false))

    /** Continue on the check's result: the prompt of the part that waits. */
    fun decide() = set(current.copy(deciding = true))

    /** Back from a stopped Fix: its part's Ignore or Fix prompt again. */
    fun backFromFix() = set(current.copy(showFixStop = false))

    fun retry() = send(SessionService.ACTION_RETRY)
    fun stopSafely() {
        importPending = null
        send(SessionService.ACTION_STOP_SAFELY)
    }

    fun startOver(duringSetup: Boolean = false) {
        importPending = null
        if (duringSetup) set(current.copy(startOverPending = true))
        else set(current.copy(repairOpen = current.repairOpen && current.record == SetupRecord.INSTALLED, nav = FlowNav()))
        SessionService.command(Command.StartOver)
    }

    fun importUpdatedGame() {
        closeRepair()
        send(SessionService.ACTION_IMPORT_UPDATED_GAME)
    }

    fun answerImport(answer: ImportAnswer) {
        if (answer == ImportAnswer.CHECK) openRepair()
        SessionService.answerImportQuestion(answer)
    }

    fun play() {
        if (PlayCheck.checks(current.status.snapshot)) SessionService.dismissRefusal() else markLaunch()
        send(SessionService.ACTION_PLAY)
    }

    fun playWithoutUpdating() {
        markLaunch()
        send(SessionService.ACTION_PLAY_WITHOUT_CHECK)
    }

    fun officialLauncher() {
        markLaunch()
        send(SessionService.ACTION_OFFICIAL_LAUNCHER)
    }

    fun playCommand(command: Command) {
        if (Play.holdsButtons(command)) markLaunch()
        SessionService.command(command, withGameEnvironment = command is Command.InstallProjectDiablo)
    }

    fun answerNewVersion(update: Boolean) {
        if (update) markLaunch()
        SessionService.answerNewVersion(update)
    }

    private fun markLaunch() {
        launchTimeout?.cancel()
        SessionService.dismissRefusal()
        val press = Play.LaunchPress(SystemClock.elapsedRealtime(), current.status.gameEnvironmentFailure)
        if (!Play.launchPending(press, SessionService.status.value, press.at)) {
            set(current.copy(launchPress = null))
            return
        }
        set(current.copy(launchPress = press))
        launchTimeout = scope.launch {
            delay(Play.LAUNCH_PENDING_MS)
            set(current.copy(launchPress = null))
        }
    }

    private fun send(action: String) = SessionService.send(context, action)
}
