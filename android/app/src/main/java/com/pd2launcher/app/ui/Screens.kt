package com.pd2launcher.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.DownloadAction
import com.pd2launcher.app.DownloadState
import com.pd2launcher.app.R
import com.pd2launcher.app.Screen
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshDensity
import com.pd2launcher.app.nsh.NshFocus
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshRowStatus
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.nshflow.FlowActions
import com.pd2launcher.app.ui.nshflow.FlowSurface
import com.pd2launcher.app.ui.nshflow.backAction
import com.pd2launcher.app.ui.nshflow.flowChrome
import com.pd2launcher.app.ui.nshflow.flowFigure
import com.pd2launcher.app.ui.nshflow.flowSteps
import com.pd2launcher.app.ui.nshflow.label
import com.pd2launcher.app.ui.nshflow.networkRow
import com.pd2launcher.app.ui.nshflow.nshTone
import com.pd2launcher.app.ui.nshflow.refusalRow
import com.pd2launcher.app.ui.nshflow.rowStatus
import com.pd2launcher.app.ui.nshflow.saveLogsRow

/** The device check runs, before anything is unpacked. */
@Composable
fun CheckingDeviceScreen() {
    val commands = FlowActions()
    FlowSurface(
        NshScreen(
            id = "checking-device",
            title = stringResource(R.string.device_checking_title),
            subtitle = stringResource(R.string.device_checking_body),
            density = NshDensity.TOUCH,
            steps = flowSteps(FlowStep.CHECK),
            flow = flowChrome(FlowStep.CHECK, busy = true),
            sections = listOf(
                NshSection(
                    id = "checking",
                    rows = listOf(
                        NshRow.Progress("device-progress"),
                        NshRow.Text("device-wait", label = stringResource(R.string.hint_wait_for_check)),
                    ),
                ),
            ),
            actions = listOf(commands.action("continue", stringResource(R.string.action_continue), NshActionKind.PRIMARY, enabled = false)),
        ),
        commands,
    )
}

/** An unsupported device may proceed only if the device check offers an experimental driver. */
@Composable
fun NotSupportedScreen(screen: Screen.NotSupported, onClose: () -> Unit, onTryAnyway: () -> Unit = {}) {
    val commands = FlowActions()
    val ask = screen.tryAnyway
    val dialog = if (ask) phoneDriverDialog(commands, onTryAnyway, onClose, screen.forced, screen.newLauncherDriver) else null
    val rows = buildList {
        refusalRow(commands)?.let(::add)
        screen.problems.forEachIndexed { index, line ->
            add(NshRow.Text(
                "problem-$index", label = text(line), tone = NshTone.ERROR,
                status = NshRowStatus.ERROR, statusLabel = NshRowStatus.ERROR.label(),
            ))
        }
        screen.warnings.forEachIndexed { index, line ->
            add(NshRow.Text(
                "warning-$index", label = text(line), tone = NshTone.WARNING,
                status = NshRowStatus.WARNING, statusLabel = NshRowStatus.WARNING.label(),
            ))
        }
    }
    FlowSurface(
        NshScreen(
            id = "not-supported",
            title = stringResource(if (ask) R.string.phone_driver_check_title else R.string.not_supported_title),
            subtitle = stringResource(if (ask) R.string.phone_driver_check_intro else R.string.not_supported_body),
            density = NshDensity.TOUCH,
            steps = flowSteps(FlowStep.CHECK),
            flow = flowChrome(FlowStep.CHECK, failed = !ask),
            sections = listOf(NshSection("device-findings", rows = rows)),
            actions = if (ask) emptyList() else listOf(
                commands.action("close", stringResource(R.string.not_supported_close), NshActionKind.PRIMARY, autofocus = true, onClick = onClose),
            ),
            dialog = dialog,
        ),
        commands,
        onBack = onClose.takeIf { ask },
    )
}

/** The download task list, its outstanding work, and the engine's progress and failure details. */
@Composable
fun DownloadScreen(
    screen: Screen.Download,
    onDownload: () -> Unit,
    onStopSafely: () -> Unit,
    onContinue: () -> Unit = {},
    onBack: (() -> Unit)? = null,
) {
    val commands = FlowActions()
    val action = screen.action
    val state = screen.state
    val working = downloadWorking(state)
    val back = onBack.takeIf { backShown(onBack != null, working) }
    val (title, intro) = when (state) {
        DownloadState.WAITING, DownloadState.READY -> R.string.download_title to R.string.download_intro
        DownloadState.RUNNING -> R.string.download_title_running to R.string.download_intro_running
        DownloadState.STOPPING -> R.string.download_title_stopping to R.string.download_intro_running
        DownloadState.STOPPED -> R.string.download_title_stopped to R.string.download_intro_stopped
        DownloadState.FAILED -> R.string.download_title_failed to R.string.download_intro_failed
        DownloadState.DONE -> R.string.download_title_done to R.string.download_intro_done
    }
    val rows = buildList {
        refusalRow(commands)?.let(::add)
        screen.items.forEach { row ->
            val detail = when (row.state) {
                TaskState.WAITING -> null
                TaskState.RUNNING -> stringResource(
                    if (state == DownloadState.STOPPING) R.string.download_title_stopping else R.string.download_row_downloading,
                )
                TaskState.DONE -> stringResource(R.string.download_row_done)
                TaskState.STOPPED -> stringResource(R.string.download_stopped_item)
                TaskState.FAILED -> stringResource(R.string.download_failed_item)
            }
            val status = row.state.rowStatus()
            add(NshRow.Text(
                "download-item-${row.item.label}", label = stringResource(row.item.label), description = detail,
                tone = row.state.nshTone(), status = status, statusLabel = status.label(),
            ))
        }
        when (downloadNote(state)) {
            Note.PROBLEM -> {
                add(NshRow.Text("download-problem", label = text(screen.hint), tone = NshTone.ERROR))
                networkRow(commands)?.let(::add)
                saveLogsRow(commands)?.let(::add)
            }
            Note.WAITS -> add(NshRow.Text("download-wait", label = text(screen.hint), tone = NshTone.INFO))
            Note.FOUND, null -> Unit
        }
    }
    val primary = when (action) {
        DownloadAction.DOWNLOAD -> commands.action(
            "download", stringResource(R.string.action_download), NshActionKind.PRIMARY, autofocus = true, onClick = onDownload,
        )
        DownloadAction.DOWNLOAD_AGAIN -> commands.action(
            "download-again",
            stringResource(if (state == DownloadState.FAILED) R.string.action_try_again else R.string.action_resume),
            NshActionKind.PRIMARY, autofocus = true, onClick = onDownload,
        )
        DownloadAction.STOP_SAFELY -> commands.action(
            "stop", stringResource(R.string.action_stop), autofocus = true, onClick = onStopSafely,
        )
        DownloadAction.CONTINUE -> commands.action(
            "continue", stringResource(R.string.action_continue), NshActionKind.PRIMARY, autofocus = true, onClick = onContinue,
        )
        DownloadAction.NONE -> commands.action(
            "download-wait",
            stringResource(if (state == DownloadState.STOPPING) R.string.action_stopping else R.string.action_download),
            if (state == DownloadState.STOPPING) NshActionKind.SECONDARY else NshActionKind.PRIMARY,
            enabled = false,
        )
    }
    val percent = if (state == DownloadState.DONE) 100 else screen.progress?.let { (it * 100).toInt().coerceIn(0, 100) }
    val figure = if (working || state == DownloadState.DONE) {
        val caption = screen.current?.takeIf { working }?.let { screen.summary ?: screen.amount?.let { text(it) } }
        flowFigure(percent, caption, moving = working)
    } else null
    FlowSurface(
        NshScreen(
            id = "download",
            title = stringResource(title),
            subtitle = stringResource(intro),
            density = NshDensity.TOUCH,
            steps = flowSteps(FlowStep.DOWNLOAD),
            flow = flowChrome(
                FlowStep.DOWNLOAD, busy = working || state == DownloadState.WAITING,
                failed = state == DownloadState.FAILED, progress = stepProgress(working, percent), figure = figure,
            ),
            sections = listOf(NshSection("download", rows = rows)),
            actions = listOf(primary),
            focus = NshFocus(primary.id, action.ordinal.toLong()),
            back = commands.backAction(back),
        ),
        commands,
        onBack = back,
    )
}

/** A download or its safe stop runs: the figure and Stop show, Back does not. */
fun downloadWorking(state: DownloadState): Boolean = state == DownloadState.RUNNING || state == DownloadState.STOPPING

/** A failure or the reason the download can't start yet. */
fun downloadNote(state: DownloadState): Note? = when (state) {
    DownloadState.FAILED -> Note.PROBLEM
    DownloadState.WAITING -> Note.WAITS
    else -> null
}
