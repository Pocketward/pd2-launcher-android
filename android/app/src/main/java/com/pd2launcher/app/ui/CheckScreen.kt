package com.pd2launcher.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.CheckRow
import com.pd2launcher.app.CheckedFile
import com.pd2launcher.app.Grant
import com.pd2launcher.app.Line
import com.pd2launcher.app.MainAction
import com.pd2launcher.app.R
import com.pd2launcher.app.Screen
import com.pd2launcher.app.Tone
import com.pd2launcher.app.control.PartFileState
import com.pd2launcher.app.nsh.NshCheckedFile
import com.pd2launcher.app.nsh.NshCheckedFileState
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
import com.pd2launcher.app.ui.nshflow.flowSteps
import com.pd2launcher.app.ui.nshflow.flowChrome
import com.pd2launcher.app.ui.nshflow.label
import com.pd2launcher.app.ui.nshflow.nshTone
import com.pd2launcher.app.ui.nshflow.refusalRow
import com.pd2launcher.app.ui.nshflow.rowStatus
import com.pd2launcher.app.ui.nshflow.saveLogsRow

/** The device check, permission actions and the expandable results for checks that passed. */
@Composable
fun CheckScreen(
    screen: Screen.Check,
    onCheckAgain: () -> Unit,
    onContinue: () -> Unit,
    onRepair: () -> Unit = {},
    onGrant: (Grant) -> Unit = {},
    onTryAgain: () -> Unit = {},
) {
    var showPassed by rememberSaveable { mutableStateOf(false) }
    val commands = FlowActions()
    val action = screen.action
    val (id, label, go) = when (action.kind) {
        MainAction.Kind.CHECK_AGAIN -> Triple("check-again", R.string.action_check_again, onCheckAgain)
        MainAction.Kind.CONTINUE -> Triple("continue", R.string.action_continue, onContinue)
        MainAction.Kind.REPAIR -> Triple("repair", R.string.play_repair, onRepair)
        MainAction.Kind.TRY_AGAIN -> Triple("retry", R.string.action_try_again, onTryAgain)
    }
    val rows = buildList {
        refusalRow(commands)?.let(::add)
        // The installation check's four parts, in order; then what the check asks of Android.
        screen.parts.forEach { add(checkRow(it, commands, onGrant)) }
        val passed = screen.asks.filter { it.tone == Tone.OK }
        if (passed.isNotEmpty()) {
            val count = if (passed.size == 1) stringResource(R.string.check_passed_one)
            else stringResource(R.string.check_passed, passed.size)
            val toggle = stringResource(if (showPassed) R.string.check_passed_hide else R.string.check_passed_show)
            add(
                NshRow.Action(
                    id = "passed",
                    label = count,
                    tone = NshTone.SUCCESS,
                    selected = showPassed,
                    status = NshRowStatus.DONE,
                    statusLabel = NshRowStatus.DONE.label(),
                    action = commands.action("toggle-passed", toggle, NshActionKind.LINK) { showPassed = !showPassed },
                ),
            )
            if (showPassed) passed.forEach { add(checkRow(it, commands, onGrant)) }
        }
        screen.asks.filter { it.tone != Tone.OK }.forEach { add(checkRow(it, commands, onGrant)) }
        checkWaits(action)?.let { add(NshRow.Text(id = "wait", label = text(it), tone = NshTone.INFO)) }
        if (screen.tone == Tone.ERROR) saveLogsRow(commands)?.let(::add)
    }
    FlowSurface(
        NshScreen(
            id = "check",
            title = text(screen.title),
            subtitle = stringResource(screen.intro),
            density = NshDensity.TOUCH,
            steps = flowSteps(FlowStep.CHECK),
            flow = flowChrome(FlowStep.CHECK, busy = screen.tone == Tone.PENDING, failed = screen.tone == Tone.ERROR),
            sections = listOf(NshSection("checks", rows = rows)),
            actions = listOf(commands.action(id, stringResource(label), NshActionKind.PRIMARY, enabled = action.enabled, autofocus = true, onClick = go)),
            focus = NshFocus(id, action.kind.ordinal * 2L + if (action.enabled) 1 else 0),
        ),
        commands,
    )
}

/** Only why Continue waits. A failed check already explains the problem in its own row. */
fun checkWaits(action: MainAction): Line? = action.hint.takeUnless { action.enabled }

@Composable
internal fun checkRow(row: CheckRow, commands: FlowActions, onGrant: (Grant) -> Unit = {}): NshRow {
    val id = row.id ?: "check-${row.label}"
    val label = stringResource(row.label)
    val details = row.lines.map { text(it) }.joinToString(row.separator).ifEmpty { null }
    val grant = row.grant
    val status = row.tone.rowStatus()
    val statusLabel = status.label()
    val progress = row.progress?.toDouble()?.coerceIn(0.0, 1.0)
    return if (grant == null) {
        NshRow.Text(
            id, label = label, description = details, tone = row.tone.nshTone(), status = status, statusLabel = statusLabel, progress = progress,
            files = row.files.map { checkedFile(it) }.ifEmpty { null },
        )
    } else {
        val grantLabel = stringResource(
            when (grant) {
                Grant.NOTIFICATIONS -> R.string.check_grant_notifications
                Grant.BATTERY -> R.string.check_grant_battery
                Grant.NETWORK -> R.string.check_grant_network
            },
        )
        NshRow.Action(
            id = id,
            label = label,
            description = details,
            tone = row.tone.nshTone(),
            status = status,
            statusLabel = statusLabel,
            progress = progress,
            action = commands.action("grant-${grant.name.lowercase()}", grantLabel) { onGrant(grant) },
        )
    }
}

@Composable
private fun checkedFile(file: CheckedFile): NshCheckedFile {
    val (state, label) = when (file.state) {
        PartFileState.DIFFERENT -> NshCheckedFileState.DIFFERENT to R.string.game_file_check_different
        PartFileState.MISSING -> NshCheckedFileState.MISSING to R.string.game_file_check_missing
        PartFileState.UNREADABLE -> NshCheckedFileState.UNREADABLE to R.string.game_file_check_unreadable
        PartFileState.IGNORED -> NshCheckedFileState.IGNORED to R.string.file_ignored
    }
    return NshCheckedFile(file.path, state, stringResource(label), file.part?.let { stringResource(it) })
}
