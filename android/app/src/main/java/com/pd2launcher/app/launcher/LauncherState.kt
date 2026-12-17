package com.pd2launcher.app.launcher

import com.pd2launcher.app.DeviceCheckState
import com.pd2launcher.app.DiabloSource
import com.pd2launcher.app.FlowNav
import com.pd2launcher.app.FlowPage
import com.pd2launcher.app.GameFileCheck
import com.pd2launcher.app.Installed
import com.pd2launcher.app.KeyProblem
import com.pd2launcher.app.KeyProblems
import com.pd2launcher.app.Line
import com.pd2launcher.app.NetworkCheck
import com.pd2launcher.app.Onboarding
import com.pd2launcher.app.SessionStatus
import com.pd2launcher.app.SetupRecord
import com.pd2launcher.app.SourceChoice
import com.pd2launcher.app.control.FilePart
import com.pd2launcher.app.control.FixNeeds
import com.pd2launcher.app.control.GameFileCheckState
import com.pd2launcher.app.control.NextStep
import com.pd2launcher.app.ui.InstallProgress
import com.pd2launcher.app.ui.InstallRun
import com.pd2launcher.app.ui.NetworkState
import com.pd2launcher.app.ui.Play

internal enum class LauncherOverlay { SETTINGS, BUTTONS, EDITOR, ABOUT }

internal data class SavedSetup(
    val pages: List<String>? = null,
    val source: SourceChoice? = null,
    val keyRefusalShown: Long = -1L,
)

internal data class LauncherState(
    val device: DeviceCheckState,
    val status: SessionStatus,
    val record: SetupRecord,
    val nav: FlowNav,
    val sourceChoice: SourceChoice?,
    val savedSource: SourceChoice?,
    val installRun: InstallRun? = null,
    val keyProblem: KeyProblem? = null,
    val keyDownloadLine: Line? = null,
    val imported: Boolean = false,
    val updatedInPlace: Boolean = false,
    val startOverPending: Boolean = false,
    val keyRefusalShown: Long = -1L,
    val launchPress: Play.LaunchPress? = null,
    val repairOpen: Boolean = false,
    val overlays: List<LauncherOverlay> = emptyList(),
    val preview: String? = null,
    val debugGame: Boolean = false,
    val debugKeys: Boolean = false,
    val foreground: Boolean = false,
    val notificationsOff: Boolean = false,
    val batteryRestricted: Boolean = false,
    val network: NetworkState? = null,
    /** The opening's check_opening_files went to this engine (once per connection); the engine runs none of its own on Android. */
    val checkSent: Boolean = false,
    /** A check (the opening's, or the one after a Fix) was asked for and its result has not come yet. */
    val awaitingCheck: Boolean = false,
    /** The Fix the player pressed last, with its files. */
    val fixRequest: FixRequest? = null,
    /** A stopped Fix shows with Try again until Back returns to its Ignore or Fix prompt. */
    val showFixStop: Boolean = true,
    /** The key screen for the game's Fix, whose stored CD keys could not be read. */
    val fixKeys: Boolean = false,
    /** A part's Ignore or Fix prompt shows; false after Back from it, which returns to the check's result. */
    val deciding: Boolean = true,
) {
    companion object {
        fun opening(
            device: DeviceCheckState,
            status: SessionStatus,
            record: SetupRecord,
            savedSource: SourceChoice?,
            restored: SavedSetup,
            updatedInPlace: Boolean,
        ) = LauncherState(
            device, status, record, FlowNav.start(restored.pages, record), restored.source, savedSource,
            updatedInPlace = updatedInPlace, keyRefusalShown = restored.keyRefusalShown,
        ).followRecord(previous = SetupRecord.NONE).followInstall(previous = null)
    }

    val play get() = Play.mode(status)
    val installed get() = if (record == SetupRecord.INSTALLED) Onboarding.installed(device, status, updatedInPlace) else null
    val showPlay get() = installed is Installed.Play || play == Play.Mode.PLAY
    val setupScreen get() = Onboarding.screen(device, status, notificationsOff, nav.page, batteryRestricted, network)
    val selectedSource get() = DiabloSource.pageChoice(sourceChoice, status.snapshot, savedSource)
    val installSource get() = status.snapshot?.let(DiabloSource::choiceOf) ?: sourceChoice ?: SourceChoice.DEFAULT
    val installPage get() = InstallProgress.page(status, imported)
    val launching get() = launchPress != null
    val activeOverlay get() = overlays.lastOrNull()
    val settingsOpen get() = LauncherOverlay.SETTINGS in overlays
    val settingsTakesInput get() = !debugKeys && activeOverlay == LauncherOverlay.SETTINGS
    val setupVisible get() = launcherVisible && !repairOpen && installed == null && !showPlay
    /**
     * The installation check of an installed game, over Play and Repair: it runs, a part waits for
     * Ignore or Fix, or a Fix runs. Null: Play (or Repair) shows.
     */
    val stage: InstallationStage? get() {
        if (record != SetupRecord.INSTALLED || device !is DeviceCheckState.Done || installed == Installed.Repair || installed is Installed.Refused ||
            play == Play.Mode.GAME
        ) return null
        val snapshot = Onboarding.evidence(status) ?: return null
        return InstallationStage.of(snapshot, awaitingCheck, fixRequest, repairOpen, showFixStop, deciding)
    }
    val stageVisible get() = launcherVisible && stage != null

    /** The key screen for the game's Fix: asked for, and the game's decision still needs the keys. */
    val fixKeysVisible: Boolean get() {
        if (!fixKeys || !launcherVisible) return false
        val decision = when (val shown = stage) {
            is InstallationStage.Decide -> shown.decision.takeIf { shown.part == FilePart.GAME }
            is InstallationStage.FixStopped -> shown.decision.takeIf { shown.part == FilePart.GAME }
            else -> null
        }
        return decision?.needs == FixNeeds.KEYS
    }

    /**
     * The opening's check, when it is due: an installed game the engine audited, whose next step is
     * Check, with nothing running and none sent to this engine yet. The state after sending it.
     */
    fun startupCheck(): LauncherState? {
        if (checkSent || record != SetupRecord.INSTALLED || installed == Installed.Repair) return null
        val snapshot = Onboarding.evidence(status) ?: return null
        if (snapshot.flow.installation.next != NextStep.Check || snapshot.gameFileCheck != null || !GameFileCheck.startable(snapshot)) return null
        return copy(checkSent = true, awaitingCheck = true)
    }

    /** Fix pressed on [part]: the engine repairs its open files, which the Fix screen lists. [update]: PD2's update in its place. */
    fun fixing(part: FilePart, update: Boolean = false): LauncherState {
        val snapshot = status.snapshot ?: return this
        val check = snapshot.flow.installation
        val files = InstallationStage.openFiles(if (part == FilePart.GAME) check.game else check.pd2)
        return copy(
            fixRequest = FixRequest(part, files, installersSaved = snapshot.downloads.installers, update = update),
            showFixStop = true, awaitingCheck = true, fixKeys = false, deciding = true,
        )
    }

    val launcherVisible get() = overlays.isEmpty() && preview == null && !debugGame && !debugKeys && play != Play.Mode.GAME
    val playVisible get() = launcherVisible && stage == null && !repairOpen && installed != Installed.Repair && installed !is Installed.Refused && showPlay
    val playStatsActive get() = playVisible && Play.statsActive(foreground, launching, status.playCheck, status.engine)
    val networkFailure get() = status.snapshot?.operation?.failure?.takeIf { it in NetworkCheck.NETWORK_FAILURES }

    fun saveSetup() = SavedSetup(nav.saved(), sourceChoice, keyRefusalShown)

    fun withOverlay(overlay: LauncherOverlay): LauncherState =
        if (overlay in overlays) this else copy(overlays = overlays + overlay)

    fun withoutOverlay(overlay: LauncherOverlay): LauncherState {
        val index = overlays.indexOf(overlay)
        return if (index >= 0) copy(overlays = overlays.take(index)) else this
    }

    fun withObservation(
        device: DeviceCheckState,
        status: SessionStatus,
        record: SetupRecord,
        savedSource: SourceChoice?,
        updatedInPlace: Boolean,
        nowMs: Long,
    ): LauncherState {
        val next = copy(
            device = device, status = status, record = record, savedSource = savedSource, updatedInPlace = updatedInPlace,
            launchPress = launchPress.takeIf { Play.launchPending(it, status, nowMs) },
            // A new engine (a restart, or Try again) opens with its own check.
            checkSent = checkSent && status.engine == SessionStatus.Engine.CONNECTED,
            awaitingCheck = awaitingCheck && status.engine == SessionStatus.Engine.CONNECTED &&
                !checkEnded(this.status, status) && (status.refusal == null || status.refusal == this.status.refusal),
        )
        return next.followRecord(previous = this.record).followInstall(previous = installPage).followKeyRefusal()
    }

    fun withImportRecord(imported: Boolean): LauncherState = copy(imported = imported).followInstall(previous = installPage)

    fun withoutMissingFolder(): LauncherState {
        val chosen = sourceChoice ?: savedSource
        return copy(nav = nav.folderGone(DiabloSource.needsFolder(chosen, status)))
    }

    /** A check's result arrived: the check is done or failed now, and was not before. */
    private fun checkEnded(before: SessionStatus, after: SessionStatus): Boolean {
        val ended = setOf(GameFileCheckState.DONE, GameFileCheckState.FAILED)
        val now = after.snapshot?.gameFileCheck?.state
        return now in ended && before.snapshot?.gameFileCheck?.state !in ended
    }

    private fun followRecord(previous: SetupRecord): LauncherState {
        if (record == previous) return this
        return when (record) {
            SetupRecord.NONE -> copy(repairOpen = false, checkSent = false, awaitingCheck = false, fixRequest = null, fixKeys = false)
            SetupRecord.STARTED -> if (nav.page == FlowPage.CHECK) copy(nav = FlowNav.opening(record)) else this
            SetupRecord.INSTALLED -> this
        }
    }

    private fun followInstall(previous: InstallProgress.Page?): LauncherState {
        val page = installPage
        val afterDownload = if (previous == null && page != null) nav.downloadDone() else nav
        val snapshot = status.snapshot
        return if (startOverPending && page == InstallProgress.Page.KEYS && snapshot != null) {
            copy(
                startOverPending = false,
                nav = afterDownload.afterStartOver(
                    needsKeys = !DiabloSource.importsExisting(snapshot),
                    choosesFolder = DiabloSource.folderGone(snapshot.installer),
                ),
            )
        } else copy(nav = afterDownload)
    }

    private fun followKeyRefusal(): LauncherState {
        val refusal = status.refusal?.takeUnless { it.seq == keyRefusalShown } ?: return this
        val problem = KeyProblems.of(refusal.reason) ?: return this
        // The Fix's keys were refused: under their field on the Fix's own key screen.
        if (fixKeys) return copy(keyRefusalShown = refusal.seq, keyProblem = problem)
        return copy(keyRefusalShown = refusal.seq, keyProblem = problem, installRun = null, nav = nav.open(FlowPage.KEYS))
    }
}
