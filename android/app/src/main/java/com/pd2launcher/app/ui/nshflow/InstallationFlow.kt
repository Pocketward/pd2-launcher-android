package com.pd2launcher.app.ui.nshflow

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.CheckRow
import com.pd2launcher.app.R
import com.pd2launcher.app.control.Decision
import com.pd2launcher.app.control.FilePart
import com.pd2launcher.app.control.OperationStatus
import com.pd2launcher.app.control.Phase
import com.pd2launcher.app.control.Snapshot
import com.pd2launcher.app.launcher.FixAction
import com.pd2launcher.app.launcher.InstallationStage
import com.pd2launcher.app.nsh.NshAction
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshDensity
import com.pd2launcher.app.nsh.NshFlowStepTone
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshRowStatus
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.nsh.NshTextPresentation
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.FlowStep
import com.pd2launcher.app.ui.checkRow
import com.pd2launcher.app.ui.nshrepair.resetCornerActions

/** What the installation check's screens can ask of the presenter. */
internal class InstallationActions(
    val onIgnore: (InstallationStage.Decide) -> Unit,
    /** Fix, or what the part's Fix needs first ([com.pd2launcher.app.launcher.FixAction]). */
    val onFix: (FilePart, Decision) -> Unit,
    val onCheckAgain: () -> Unit,
    val onStopFix: () -> Unit,
    val onBackFromFix: () -> Unit,
    /** Back from a part's prompt: the check's result. */
    val onBackFromDecision: () -> Unit,
    /** Continue on the check's result: the waiting part's prompt. */
    val onDecide: () -> Unit,
    val onStartOver: () -> Unit,
    val onBack: () -> Unit,
)

/**
 * The installation check of an installed game: the four parts while it runs, the game's and then
 * PD2's own Ignore or Fix prompt, a Fix's progress and its stop. After a Fix the engine checks
 * everything again, and this screen follows it back to Checking. Start over asks first, with
 * Repair's confirmation.
 */
@Composable
internal fun InstallationFlow(
    stage: InstallationStage,
    parts: List<CheckRow>,
    snapshot: Snapshot,
    actions: InstallationActions,
) {
    val commands = FlowActions()
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    val working = stage is InstallationStage.Checking || stage is InstallationStage.Fixing
    LaunchedEffect(working) { if (working) confirmReset = false }
    val back: () -> Unit = when {
        confirmReset -> { { confirmReset = false } }
        // Back while fixing: the Fix stops safely, then its prompt shows again.
        stage is InstallationStage.Fixing -> actions.onStopFix
        stage is InstallationStage.FixStopped -> actions.onBackFromFix
        // Back from a decision returns to the check; on the check itself it leaves the app.
        stage is InstallationStage.Decide -> actions.onBackFromDecision
        else -> actions.onBack
    }
    val backAction = commands.backAction(back.takeUnless { stage is InstallationStage.Checking })
    val startOver = commands.action(
        "start-over", stringResource(R.string.repair_start_over), enabled = !working,
    ) { confirmReset = true }
    val waiting = commands.action("continue", stringResource(R.string.action_continue), NshActionKind.PRIMARY, enabled = false)

    val view = when (stage) {
        is InstallationStage.Checking -> StageView(
            "check", if (stage.again) R.string.installation_rechecking_title else R.string.installation_checking_title,
            if (stage.again) R.string.installation_rechecking_intro else R.string.installation_checking_intro,
            FlowStep.CHECK, partRows(parts, commands), listOf(waiting), NshFlowStepTone.WORKING,
            figure = flowFigure(stage.percent, stringResource(R.string.part_checking), moving = stage.percent == null),
        )
        InstallationStage.CheckFailed -> {
            val again = commands.action("check-again", stringResource(R.string.action_check_again), NshActionKind.PRIMARY, autofocus = true, onClick = actions.onCheckAgain)
            StageView(
                "check", R.string.installation_check_failed_title, R.string.installation_check_failed_intro,
                FlowStep.CHECK, partRows(parts, commands), listOf(again), NshFlowStepTone.FAILED,
            )
        }
        InstallationStage.Checked -> {
            val decide = commands.action("continue", stringResource(R.string.action_continue), NshActionKind.PRIMARY, autofocus = true, onClick = actions.onDecide)
            StageView(
                "check", R.string.installation_decide_title, R.string.installation_decide_intro,
                FlowStep.CHECK, partRows(parts, commands), listOf(decide), NshFlowStepTone.WAITING,
            )
        }
        is InstallationStage.Decide -> {
            val (id, title, intro) = decideText(stage.part, stage.decision.ignore)
            val ignore = stage.decision.ignore.takeIf { it }?.let {
                commands.action("ignore-${id}-files", stringResource(R.string.action_ignore)) { actions.onIgnore(stage) }
            }
            val fix = commands.action("fix-${id}-files", stringResource(R.string.action_fix), NshActionKind.PRIMARY, autofocus = true) {
                actions.onFix(stage.part, stage.decision)
            }
            StageView("check-$id", title, intro, FlowStep.CHECK, partRows(parts, commands), listOfNotNull(ignore, fix), NshFlowStepTone.WAITING)
        }
        is InstallationStage.Fixing -> fixingView(stage, snapshot, commands, waiting)
        is InstallationStage.FixStopped -> {
            val (retryId, retryLabel) = when (FixAction.of(stage.part, stage.decision)) {
                FixAction.EnterKeys -> "enter-keys" to R.string.action_enter_keys
                FixAction.Update -> "update" to R.string.action_update_pd2
                is FixAction.Run -> "retry-fix" to R.string.action_try_again
            }
            val retry = commands.action(retryId, stringResource(retryLabel), NshActionKind.PRIMARY, autofocus = true) {
                actions.onFix(stage.part, stage.decision)
            }
            val rows = buildList {
                if (stage.part == FilePart.PD2) {
                    parts.firstOrNull { it.id == com.pd2launcher.app.InstallationParts.PD2 }?.files.orEmpty()
                        .filter { it.state != com.pd2launcher.app.control.PartFileState.IGNORED }
                        .forEach { add(fileRow(it.path, NshRowStatus.FAILED, stringResource(R.string.fix_file_unfinished))) }
                } else {
                    addAll(partRows(parts, commands))
                }
                add(NshRow.Text("fix-failure", label = stringResource(fixFailure(stage.failure)), tone = NshTone.ERROR))
            }
            StageView(
                if (stage.part == FilePart.GAME) "fix-game" else "fix-pd2", R.string.fix_stopped_title, R.string.fix_stopped_intro,
                if (stage.part == FilePart.GAME) FlowStep.INSTALL else FlowStep.DOWNLOAD, rows, listOf(retry), NshFlowStepTone.FAILED,
            )
        }
    }
    val corners = if (confirmReset) {
        resetCornerActions(commands, enabled = !working, onKeep = { confirmReset = false }, onReset = {
            confirmReset = false
            actions.onStartOver()
        }, text = LocalResources.current::getString)
    } else listOf(startOver) + view.ends
    val notices = listOfNotNull(refusalRow(commands)) + listOfNotNull(
        resetConfirmBanner(stringResource(R.string.repair_confirm_body)).takeIf { confirmReset },
    )
    val shownBack = backAction.takeUnless { confirmReset }
    FlowSurface(
        NshScreen(
            id = view.id,
            title = stringResource(view.title),
            subtitle = stringResource(view.intro),
            density = NshDensity.TOUCH,
            steps = flowSteps(view.step),
            flow = flowChrome(view.step, busy = view.tone == NshFlowStepTone.WORKING, failed = view.tone == NshFlowStepTone.FAILED, figure = view.figure).copy(
                stepTone = view.tone,
                startActions = listOfNotNull(shownBack?.id, corners.first().id),
                endActions = corners.drop(1).map(NshAction::id),
            ),
            sections = listOfNotNull(
                NshSection("notices", rows = notices).takeIf { notices.isNotEmpty() },
                NshSection("checks", rows = view.rows),
            ),
            actions = corners,
            back = shownBack,
        ),
        commands,
        onBack = back,
    )
}

/** Start over's warning above Keep files and Start over. Its text is the label, as on this flow's other notices: on Android the task screen's banner (launcher-ui surfaces/setup.tsx, SetupNotice) shows only the label. */
internal fun resetConfirmBanner(body: String): NshRow.Text =
    NshRow.Text("repair-confirm", label = body, tone = NshTone.ERROR, presentation = NshTextPresentation.BANNER)

private data class StageView(
    val id: String,
    @param:StringRes val title: Int,
    @param:StringRes val intro: Int,
    val step: FlowStep,
    val rows: List<NshRow>,
    val ends: List<NshAction>,
    val tone: NshFlowStepTone,
    val figure: com.pd2launcher.app.nsh.NshFlowFigure? = null,
)

private data class DecideText(val id: String, @param:StringRes val title: Int, @param:StringRes val intro: Int)

private fun decideText(part: FilePart, ignorable: Boolean): DecideText = when (part) {
    FilePart.GAME -> if (ignorable) DecideText("game", R.string.decide_game_title, R.string.decide_game_intro)
    else DecideText("game", R.string.decide_game_fix_title, R.string.decide_game_fix_intro)
    FilePart.PD2 -> if (ignorable) DecideText("pd2", R.string.decide_pd2_title, R.string.decide_pd2_intro)
    else DecideText("pd2", R.string.decide_pd2_fix_title, R.string.decide_pd2_fix_intro)
}

@Composable
private fun partRows(parts: List<CheckRow>, commands: FlowActions): List<NshRow> = parts.map { checkRow(it, commands) }

@Composable
private fun fileRow(path: String, status: NshRowStatus, detail: String, progress: Double? = null): NshRow =
    NshRow.Text("pd2-file:$path", label = path, description = detail, status = status, statusLabel = status.label(), progress = progress)

@Composable
private fun stepRow(id: String, @StringRes label: Int, status: NshRowStatus, @StringRes detail: Int, progress: Double? = null): NshRow =
    NshRow.Text(id, label = stringResource(label), description = stringResource(detail), status = status, statusLabel = status.label(), progress = progress)

private val DOWNLOAD_PHASES = setOf(Phase.BASE_GAME_DOWNLOAD, Phase.EXPANSION_DOWNLOAD, Phase.CLIENT_DOWNLOAD)

/**
 * A Fix at work. The game's: Blizzard's installers (saved and verified, or downloaded first), the
 * reinstall, then the check. PD2's: each file it fetches, then the check.
 */
@Composable
private fun fixingView(stage: InstallationStage.Fixing, snapshot: Snapshot, commands: FlowActions, waiting: NshAction): StageView {
    val operation = snapshot.operation?.takeIf { it.job == snapshot.activeJob }
    val percent = operation?.progress?.percent?.coerceIn(0, 100)
    val progress = percent?.div(100.0)
    val verifying = operation?.phase == Phase.VERIFICATION || operation?.status == OperationStatus.VERIFYING
    val recheck = stepRow("recheck", R.string.fix_recheck, NshRowStatus.PENDING, R.string.fix_then)
    return when (stage.part) {
        FilePart.GAME -> {
            val downloading = operation?.phase in DOWNLOAD_PHASES
            val saved = stage.request?.installersSaved ?: snapshot.downloads.installers
            val installers = when {
                downloading -> stepRow("installers", R.string.fix_installers, NshRowStatus.WORKING, R.string.fix_installers_downloading, progress)
                saved -> stepRow("installers", R.string.fix_installers, NshRowStatus.DONE, R.string.fix_installers_saved)
                else -> stepRow("installers", R.string.fix_installers, NshRowStatus.DONE, R.string.fix_done)
            }
            val reinstall = when {
                downloading -> stepRow("reinstall", R.string.fix_reinstall, NshRowStatus.PENDING, R.string.fix_next)
                verifying -> stepRow("reinstall", R.string.fix_reinstall, NshRowStatus.DONE, R.string.fix_done)
                else -> stepRow("reinstall", R.string.fix_reinstall, NshRowStatus.WORKING, R.string.fix_reinstall_running, progress)
            }
            StageView(
                "fix-game", if (downloading) R.string.fix_game_download_title else R.string.fix_game_install_title, R.string.fix_game_intro,
                if (downloading) FlowStep.DOWNLOAD else FlowStep.INSTALL, listOf(installers, reinstall, recheck), listOf(waiting),
                NshFlowStepTone.WORKING, figure = flowFigure(percent, operation?.progress?.summary, moving = percent == null),
            )
        }
        FilePart.PD2 -> {
            val files = stage.request?.files.orEmpty()
            val rows = files.map { path ->
                if (verifying) fileRow(path, NshRowStatus.DONE, stringResource(R.string.fix_file_verified))
                else fileRow(path, NshRowStatus.WORKING, stringResource(R.string.fix_file_downloading))
            } + recheck
            StageView(
                "fix-pd2", R.string.fix_pd2_title, R.string.fix_pd2_intro, FlowStep.DOWNLOAD, rows, listOf(waiting),
                NshFlowStepTone.WORKING, figure = flowFigure(percent, operation?.progress?.summary, moving = percent == null),
            )
        }
    }
}

/** Why a Fix stopped, by the engine's failure code. */
@StringRes
internal fun fixFailure(code: String?): Int = when (code) {
    "game-keys-unreadable" -> R.string.fix_failure_keys
    "base-game-key-wrong-length", "base-game-key-16-characters", "base-game-key-invalid-character", "base-game-key-is-expansion-key",
    "base-game-key-not-valid", "expansion-key-wrong-length", "expansion-key-16-characters", "expansion-key-invalid-character",
    "expansion-key-is-base-game-key", "expansion-key-not-valid",
    -> R.string.fix_failure_keys_refused
    "game-folder-not-managed" -> R.string.fix_failure_not_managed
    "base-game-required" -> R.string.fix_failure_base_game
    "fix-file-not-in-manifest" -> R.string.fix_failure_not_in_manifest
    "pd2-update-required" -> R.string.fix_failure_update_required
    "pd2-file-digest-mismatch" -> R.string.fix_failure_digest
    "pd2-download-failed" -> R.string.fix_failure_download
    "pd2-write-failed" -> R.string.fix_failure_write
    else -> R.string.fix_failure_other
}
