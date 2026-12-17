package com.pd2launcher.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.DiabloSource
import com.pd2launcher.app.PhoneDriverAdvice
import com.pd2launcher.app.R
import com.pd2launcher.app.SourceChoice
import com.pd2launcher.app.Tone
import com.pd2launcher.app.nsh.NshAction
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshChoice
import com.pd2launcher.app.nsh.NshDensity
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
import com.pd2launcher.app.ui.nshflow.refusalRow

/** Choose a download source, or copy a Diablo II folder selected in Android's system picker. */
@Composable
fun SourceScreen(
    view: DiabloSource.View,
    onSelect: (SourceChoice) -> Unit,
    onPickFolder: () -> Unit,
    onContinue: () -> Unit,
    onBack: () -> Unit,
    advice: PhoneDriverAdvice? = null,
) {
    val commands = FlowActions()
    val copying = view.tone == Tone.WORKING
    val back = onBack.takeUnless { copying }
    val choices = listOf(
        NshChoice(SourceChoice.FAST.name, stringResource(R.string.source_fast), enabled = !copying, description = stringResource(R.string.source_fast_body)),
        NshChoice(
            SourceChoice.BLIZZARD.name, stringResource(R.string.source_blizzard), enabled = !copying,
            description = stringResource(R.string.source_blizzard_body),
            advice = if (advice != null) stringResource(R.string.source_blizzard_phone_driver) else null,
            adviceDetail = if (advice == PhoneDriverAdvice.FORCED) stringResource(R.string.source_phone_driver_forced) else null,
        ),
        NshChoice(
            SourceChoice.EXISTING.name, stringResource(R.string.source_existing), enabled = !copying,
            description = stringResource(R.string.source_existing_body),
        ),
    )
    val title = stringResource(R.string.source_title)
    val rows = buildList {
        refusalRow(commands)?.let(::add)
        add(
            NshRow.Choices(
                id = "source-options",
                value = view.selected.name,
                options = choices,
                action = commands.sourceChoiceAction(title, copying, onSelect),
            ),
        )
        if (view.selected == SourceChoice.EXISTING) {
            val pick = commands.action("pick-folder", stringResource(R.string.source_existing_pick_action), enabled = !copying, onClick = onPickFolder)
            add(NshRow.Action(id = "folder-picker", action = pick))
        }
        when (sourceNote(view)) {
            Note.PROBLEM -> add(NshRow.Text("source-status", label = text(view.status), tone = NshTone.ERROR))
            Note.FOUND -> add(NshRow.Text(
                "source-status", label = text(view.status), status = NshRowStatus.DONE, statusLabel = NshRowStatus.DONE.label(),
            ))
            Note.WAITS -> add(NshRow.Text("source-status", label = text(view.status), tone = NshTone.INFO))
            null -> Unit
        }
    }
    val continueLabel = if (view.continueInstalls) R.string.install_action_install else R.string.source_continue
    val figure = view.progress?.let { flowFigure((it * 100).toInt().coerceIn(0, 100), text(view.status)) }
    FlowSurface(
        NshScreen(
            id = "source",
            title = title,
            subtitle = stringResource(R.string.source_intro),
            density = NshDensity.TOUCH,
            steps = flowSteps(FlowStep.DOWNLOAD),
            flow = flowChrome(FlowStep.DOWNLOAD, busy = copying || view.status.id == R.string.source_waiting, figure = figure),
            sections = listOf(NshSection("source", rows = rows)),
            actions = listOf(
                commands.action(
                    "continue", stringResource(continueLabel), NshActionKind.PRIMARY,
                    enabled = view.canContinue, autofocus = true, onClick = onContinue,
                ),
            ),
            back = commands.backAction(back),
        ),
        commands,
        onBack = back,
    )
}

internal fun FlowActions.sourceChoiceAction(
    label: String,
    copying: Boolean,
    onSelect: (SourceChoice) -> Unit,
): NshAction = choose("select-source", label, enabled = !copying) { value ->
    SourceChoice.named(value)?.let(onSelect)
}

/** The result of examining a folder, or the reason Continue is waiting. */
fun sourceNote(view: DiabloSource.View): Note? = when {
    view.progress != null -> null
    view.tone == Tone.ERROR -> Note.PROBLEM
    !view.canContinue -> Note.WAITS
    view.continueInstalls -> Note.FOUND
    else -> null
}
