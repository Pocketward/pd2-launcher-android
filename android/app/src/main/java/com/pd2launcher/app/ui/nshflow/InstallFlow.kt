package com.pd2launcher.app.ui.nshflow

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.Framebuffer
import com.pd2launcher.app.R
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshDensity
import com.pd2launcher.app.nsh.NshFocus
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.FlowStep
import com.pd2launcher.app.ui.InstallProgress
import com.pd2launcher.app.ui.InstallState
import com.pd2launcher.app.ui.InstallView
import com.pd2launcher.app.ui.Note
import com.pd2launcher.app.ui.TaskRow
import com.pd2launcher.app.ui.backShown
import com.pd2launcher.app.ui.installNote
import com.pd2launcher.app.ui.stepProgress
import com.pd2launcher.app.ui.text
import kotlinx.coroutines.delay

@Composable
internal fun InstallFlow(
    view: InstallView,
    tasks: List<TaskRow>,
    onStopSafely: () -> Unit,
    onInstall: (() -> Unit)?,
    onBack: (() -> Unit)?,
    window: Framebuffer?,
) {
    val commands = FlowActions()
    val working = view.working
    val canInstall = onInstall != null && view.state in setOf(InstallState.READY, InstallState.STOPPED, InstallState.FAILED)
    val back = onBack.takeIf { backShown(onBack != null, working) }
    val clock by produceState(SystemClock.elapsedRealtime(), view.since) {
        while (view.since != null) {
            value = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val rows = buildList {
        refusalRow(commands)?.let(::add)
        tasks.forEach { row ->
            val status = row.state.rowStatus()
            add(
                NshRow.Text(
                    id = "task-${row.task.name.lowercase()}",
                    label = stringResource(row.label),
                    description = row.detail?.let { text(it) },
                    tone = row.state.nshTone(),
                    status = status,
                    statusLabel = status.label(),
                ),
            )
        }
        if (view.state == InstallState.STOPPING) {
            add(NshRow.Text("stop-note", label = stringResource(R.string.install_stop_note), tone = NshTone.INFO))
        }
        val note = installNote(view)
        when (note) {
            Note.PROBLEM -> {
                view.problem?.let { add(NshRow.Text("install-problem", label = text(it), tone = NshTone.ERROR)) }
                networkRow(commands)?.let(::add)
            }
            Note.WAITS -> add(NshRow.Text("install-wait", label = stringResource(R.string.install_hint_waiting), tone = NshTone.INFO))
            Note.FOUND, null -> Unit
        }
        if (note == Note.PROBLEM || working || view.state == InstallState.STOPPED) saveLogsRow(commands)?.let(::add)
    }
    val action = when {
        working -> commands.action(
            "stop", stringResource(if (view.state == InstallState.STOPPING) R.string.action_stopping else R.string.action_stop),
            enabled = view.canStop, autofocus = true, onClick = onStopSafely,
        )
        canInstall -> {
            val label = when (view.state) {
                InstallState.STOPPED -> R.string.action_resume
                InstallState.FAILED -> R.string.action_try_again
                else -> R.string.install_action_install
            }
            commands.action("install", stringResource(label), NshActionKind.PRIMARY, autofocus = true, onClick = onInstall)
        }
        else -> null
    }
    val thumbnail = window.takeIf { working }
    val percent = (view.percent ?: 0).coerceIn(0, 100)
    val figure = if (working) {
        val caption = (view.summary ?: InstallProgress.caption(view, clock))?.let { text(it) }
        flowFigure(percent, caption)
    } else null
    val screen = NshScreen(
        id = "install",
        title = stringResource(InstallProgress.title(view, tasks)),
        subtitle = stringResource(if (working) R.string.install_intro_running else R.string.install_intro),
        density = NshDensity.TOUCH,
        steps = flowSteps(FlowStep.INSTALL),
        flow = flowChrome(
            FlowStep.INSTALL, busy = working, failed = view.state == InstallState.FAILED,
            progress = stepProgress(working, percent), figure = figure,
        ),
        sections = listOf(NshSection("install-tasks", rows = rows)),
        actions = listOfNotNull(action),
        focus = action?.let { NshFocus(it.id, (if (view.canStop) 1L else 0L) + (if (canInstall) 2L else 0L)) },
        back = commands.backAction(back),
    )
    FlowSurface(screen, commands, onBack = back, nativeThumbnail = thumbnail)
}
