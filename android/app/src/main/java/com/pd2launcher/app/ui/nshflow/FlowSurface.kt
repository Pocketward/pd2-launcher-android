package com.pd2launcher.app.ui.nshflow

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.NetworkCheck
import com.pd2launcher.app.Framebuffer
import com.pd2launcher.app.R
import com.pd2launcher.app.Refusals
import com.pd2launcher.app.Tone
import com.pd2launcher.app.nsh.NshAction
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshActionRegistry
import com.pd2launcher.app.nsh.NshActionRequest
import com.pd2launcher.app.nsh.NshFlowChrome
import com.pd2launcher.app.nsh.NshFlowFigure
import com.pd2launcher.app.nsh.NshFlowStepTone
import com.pd2launcher.app.nsh.NshLauncherScreen
import com.pd2launcher.app.nsh.NshLayout
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshRowStatus
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshStep
import com.pd2launcher.app.nsh.NshStepState
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.FlowStep
import com.pd2launcher.app.ui.LocalLogSave
import com.pd2launcher.app.ui.LocalNetworkCheck
import com.pd2launcher.app.ui.LocalRefusal
import com.pd2launcher.app.ui.LogSaveUi
import com.pd2launcher.app.ui.TaskState
import com.pd2launcher.app.ui.networkText

/** Keeps callbacks and wire IDs together, and dispatches only actions enabled in this projection. */
internal class FlowActions {
    private val registry = NshActionRegistry()

    fun action(
        id: String,
        label: String,
        kind: NshActionKind = NshActionKind.SECONDARY,
        enabled: Boolean = true,
        autofocus: Boolean = false,
        description: String? = null,
        tone: NshTone? = null,
        onClick: (() -> Unit)? = null,
    ): NshAction = registry.register(
        NshAction(id, label, enabled = enabled, kind = kind, autofocus = autofocus, description = description, tone = tone),
        onClick?.let { click -> { _ -> click() } },
    )

    fun choose(id: String, label: String, enabled: Boolean, onSelect: (String) -> Unit): NshAction {
        return registry.register(NshAction(id, label, enabled = enabled)) { value ->
            (value as? String)?.let(onSelect)
        }
    }

    fun dispatch(request: NshActionRequest) = registry.dispatch(request)
}

@Composable
internal fun FlowSurface(
    screen: NshScreen,
    actions: FlowActions,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    enabled: Boolean = true,
    nativeThumbnail: Framebuffer? = null,
) {
    NshLauncherScreen(
        screen = screen.copy(layout = screen.layout ?: NshLayout.TASK, brand = screen.brand ?: stringResource(R.string.brand_name)),
        onAction = actions::dispatch,
        modifier = modifier.fillMaxSize(),
        onBack = onBack,
        enabled = enabled,
        nativeThumbnail = nativeThumbnail,
    )
}

@Composable
internal fun flowChrome(
    step: FlowStep,
    busy: Boolean = false,
    failed: Boolean = false,
    progress: Int? = null,
    figure: NshFlowFigure? = null,
): NshFlowChrome {
    val label = progress?.let { stringResource(R.string.percent, it) }
    return NshFlowChrome(
        stepTone = when {
            failed -> NshFlowStepTone.FAILED
            busy -> NshFlowStepTone.WORKING
            else -> NshFlowStepTone.WAITING
        },
        stepLabel = listOfNotNull(
            stringResource(R.string.step_counter, step.ordinal + 1, FlowStep.entries.size),
            stringResource(step.label),
            stringResource(R.string.status_error).takeIf { failed },
            label,
        ).joinToString(", "),
        progress = progress?.div(100.0),
        progressLabel = label,
        figure = figure,
    )
}

@Composable
internal fun flowFigure(
    percent: Int?,
    caption: String?,
    moving: Boolean = false,
): NshFlowFigure = NshFlowFigure(
    value = percent?.div(100.0),
    valueLabel = percent?.let { stringResource(R.string.percent, it) },
    caption = caption,
    moving = moving,
)

internal fun Tone.rowStatus(): NshRowStatus = when (this) {
    Tone.OK -> NshRowStatus.DONE
    Tone.WARNING -> NshRowStatus.WARNING
    Tone.ERROR -> NshRowStatus.ERROR
    Tone.PENDING, Tone.WORKING -> NshRowStatus.WORKING
    Tone.WAITING -> NshRowStatus.WAITING
}

internal fun TaskState.rowStatus(): NshRowStatus = when (this) {
    TaskState.WAITING -> NshRowStatus.PENDING
    TaskState.RUNNING -> NshRowStatus.WORKING
    TaskState.DONE -> NshRowStatus.DONE
    TaskState.STOPPED -> NshRowStatus.PAUSED
    TaskState.FAILED -> NshRowStatus.FAILED
}

@Composable
internal fun NshRowStatus.label(): String = stringResource(
    when (this) {
        NshRowStatus.DONE -> R.string.status_ok
        NshRowStatus.WARNING, NshRowStatus.PAUSED -> R.string.status_warning
        NshRowStatus.ERROR, NshRowStatus.FAILED -> R.string.status_error
        NshRowStatus.PENDING, NshRowStatus.WORKING -> R.string.status_pending
        NshRowStatus.WAITING -> R.string.status_waiting
    },
)

@Composable
internal fun flowSteps(step: FlowStep): List<NshStep> = FlowStep.entries.map { item ->
    val state = when {
        item < step -> NshStepState.DONE
        item == step -> NshStepState.CURRENT
        else -> NshStepState.PENDING
    }
    NshStep(item.name.lowercase(), stringResource(item.label), state)
}

@Composable
internal fun FlowActions.backAction(onBack: (() -> Unit)?): NshAction? =
    onBack?.let { action("back", stringResource(R.string.action_back), onClick = it) }

internal fun Tone.nshTone(): NshTone = when (this) {
    Tone.OK -> NshTone.SUCCESS
    Tone.WARNING -> NshTone.WARNING
    Tone.ERROR -> NshTone.ERROR
    Tone.PENDING, Tone.WORKING, Tone.WAITING -> NshTone.INFO
}

internal fun TaskState.nshTone(): NshTone = when (this) {
    TaskState.DONE -> NshTone.SUCCESS
    TaskState.STOPPED -> NshTone.WARNING
    TaskState.FAILED -> NshTone.ERROR
    TaskState.WAITING, TaskState.RUNNING -> NshTone.INFO
}

@Composable
internal fun refusalRow(actions: FlowActions): NshRow.Action? {
    val notice = LocalRefusal.current ?: return null
    val reason = notice.refusal.reason
    val message = Refusals.text(reason)?.let { stringResource(it) } ?: stringResource(R.string.refusal_other, reason)
    return NshRow.Action(
        id = "refusal",
        label = message,
        tone = NshTone.ERROR,
        action = actions.action("dismiss-refusal", stringResource(R.string.refusal_dismiss), NshActionKind.LINK, onClick = notice.onDismiss),
    )
}

@Composable
internal fun saveLogsRow(actions: FlowActions): NshRow.Action? {
    val save = LocalLogSave.current ?: return null
    DisposableEffect(save) { onDispose { save.forgetEnd() } }
    val (note, tone) = when (save.state) {
        LogSaveUi.State.IDLE -> null to null
        LogSaveUi.State.WORKING -> R.string.save_logs_working to NshTone.INFO
        LogSaveUi.State.FAILED -> R.string.save_logs_failed to NshTone.ERROR
        LogSaveUi.State.SAVED -> R.string.save_logs_saved to NshTone.SUCCESS
    }
    return NshRow.Action(
        id = "logs",
        description = note?.let { stringResource(it) },
        tone = tone,
        action = actions.action(
            "save-logs", stringResource(R.string.save_logs), NshActionKind.LINK,
            enabled = save.state != LogSaveUi.State.WORKING, onClick = save.onSave,
        ),
    )
}

@Composable
internal fun networkRow(actions: FlowActions): NshRow? {
    val check = LocalNetworkCheck.current ?: return null
    val result = check.state?.report?.result ?: return null
    if (result == NetworkCheck.Result.OK) return null
    val message = stringResource(networkText(result))
    return if (result == NetworkCheck.Result.BLOCKED) {
        NshRow.Action(
            id = "network",
            label = message,
            tone = NshTone.WARNING,
            action = actions.action("network-settings", stringResource(R.string.check_grant_network), NshActionKind.LINK, onClick = check.onOpenSettings),
        )
    } else {
        NshRow.Text(id = "network", label = message, tone = NshTone.WARNING)
    }
}
