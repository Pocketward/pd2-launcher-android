package com.pd2launcher.app.ui.nshrepair

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.GameFileCheck
import com.pd2launcher.app.ImportAnswer
import com.pd2launcher.app.ImportQuestion
import com.pd2launcher.app.R
import com.pd2launcher.app.control.GameFileCheck as Check
import com.pd2launcher.app.control.GameFileCheckState
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshDialog
import com.pd2launcher.app.nsh.NshDialogPresentation
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshRowStatus
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.ui.nshflow.label
import com.pd2launcher.app.ui.nshflow.FlowActions

internal const val OPEN_FILE_CHECK = "open-file-check"
internal const val DISMISS_FILE_CHECK = "dismiss-file-check"

@Composable
internal fun fileCheckSections(
    actions: FlowActions,
    check: Check?,
    onOpen: (() -> Unit)?,
    enabled: Boolean,
    onDismiss: (() -> Unit)?,
): List<NshSection> {
    if (check == null && onOpen == null) return emptyList()
    val title = stringResource(R.string.game_file_check_row)
    val rows = when (check?.state) {
        null -> listOf(NshRow.Action(
            id = "game-files-open", label = title,
            status = NshRowStatus.PENDING, statusLabel = NshRowStatus.PENDING.label(), dim = true,
            action = actions.action(
                OPEN_FILE_CHECK, stringResource(R.string.game_file_check_action),
                enabled = enabled, onClick = onOpen,
            ),
        ))
        GameFileCheckState.RUNNING -> {
            val percent = GameFileCheck.percent(check)
            listOf(
                repairStatusRow("game-files-running", title, stringResource(R.string.game_file_check_running), NshRowStatus.WORKING),
                NshRow.Progress(
                    "game-files-progress", value = percent?.div(100.0),
                    valueLabel = percent?.let { stringResource(R.string.percent, it) },
                ),
            )
        }
        GameFileCheckState.FAILED -> listOf(NshRow.Action(
            id = "game-files-failure", label = title,
            description = stringResource(R.string.game_file_check_failed),
            action = dismissAction(actions, onDismiss),
            status = NshRowStatus.ERROR, statusLabel = NshRowStatus.ERROR.label(),
        ))
        GameFileCheckState.DONE -> finishedCheckRows(actions, title, check, onDismiss)
    }
    return buildList {
        add(NshSection("game-files", rows = rows))
        if (check?.state == GameFileCheckState.DONE && check.problems.isNotEmpty()) {
            add(NshSection("file-problems", rows = check.problems.map { problem ->
                val part = stringResource(GameFileCheck.partText(problem.part))
                val state = stringResource(GameFileCheck.stateText(problem.state))
                repairStatusRow("${problem.part.name}/${problem.path}", problem.path, "$part · $state", NshRowStatus.WARNING)
            }))
        }
    }
}

@Composable
private fun finishedCheckRows(actions: FlowActions, title: String, check: Check, onDismiss: (() -> Unit)?): List<NshRow> = buildList {
    if (check.problems.isEmpty()) {
        add(NshRow.Action(
            id = "game-files-match", label = title,
            description = stringResource(R.string.game_file_check_all_good, check.checked.toInt()),
            status = NshRowStatus.DONE, statusLabel = NshRowStatus.DONE.label(),
            action = dismissAction(actions, onDismiss),
        ))
    } else {
        add(repairStatusRow("game-files-summary", title, "", NshRowStatus.WARNING))
        addAll(GameFileCheck.partResults(check).map { result ->
            NshRow.Text("game-files-${result.part.name}", value = partLine(result))
        })
    }
    if (GameFileCheck.pd2NotCheckedShown(check)) {
        add(NshRow.Text(id = "pd2-offline", value = stringResource(R.string.game_file_check_pd2_not_checked)))
    }
    if (check.problems.isNotEmpty()) {
        add(NshRow.Action(
            id = "game-files-advice",
            description = stringResource(R.string.game_file_check_advice),
            action = dismissAction(actions, onDismiss),
        ))
    }
}

@Composable
private fun dismissAction(actions: FlowActions, onDismiss: (() -> Unit)?) =
    actions.action(DISMISS_FILE_CHECK, stringResource(R.string.game_file_check_dismiss), onClick = onDismiss)

@Composable
private fun partLine(result: GameFileCheck.PartResult): String {
    val part = stringResource(GameFileCheck.partText(result.part))
    if (result.different == 0 && result.missing == 0 && result.unreadable == 0) return stringResource(R.string.game_file_check_part_good, part)
    val counts = buildList {
        if (result.different > 0) add(stringResource(R.string.game_file_check_count_different, result.different))
        if (result.missing > 0) add(stringResource(R.string.game_file_check_count_missing, result.missing))
        if (result.unreadable > 0) add(stringResource(R.string.game_file_check_count_unreadable, result.unreadable))
    }
    return stringResource(R.string.game_file_check_part_counts, part, counts.joinToString(", "))
}

@Composable
internal fun fileCheckDialog(actions: FlowActions, enabled: Boolean, onCancel: () -> Unit, onCheck: () -> Unit): NshDialog =
    repairQuestion(
        actions, "file-check", R.string.game_file_check_title, R.string.game_file_check_body,
        R.string.game_file_check_cancel, onCancel, R.string.game_file_check_start, onCheck,
        text = LocalResources.current::getString, enabled = enabled,
    )

@Composable
internal fun importCheckDialog(actions: FlowActions, question: ImportQuestion, onAnswer: (ImportAnswer) -> Unit): NshDialog =
    importCheckDialog(actions, question, onAnswer, LocalResources.current::getString)

internal fun importCheckDialog(
    actions: FlowActions,
    question: ImportQuestion,
    onAnswer: (ImportAnswer) -> Unit,
    text: (Int) -> String,
): NshDialog =
    when (question) {
        ImportQuestion.FILES -> repairQuestion(
            actions, "import-file-check", R.string.import_check_title, R.string.import_check_body,
            R.string.import_check_skip, { onAnswer(ImportAnswer.SKIP) }, R.string.import_check_start, { onAnswer(ImportAnswer.CHECK) },
            text = text,
        )
        ImportQuestion.OFFICIAL_OR_MODDED -> repairQuestion(
            actions, "import-official", R.string.import_official_title, R.string.import_official_body,
            R.string.import_official_modded, { onAnswer(ImportAnswer.MODDED) },
            R.string.import_official_check, { onAnswer(ImportAnswer.OFFICIAL) },
            text = text,
        )
    }

private fun repairQuestion(
    actions: FlowActions,
    id: String,
    title: Int,
    message: Int,
    cancel: Int,
    onCancel: () -> Unit,
    confirm: Int,
    onConfirm: () -> Unit,
    text: (Int) -> String,
    enabled: Boolean = true,
): NshDialog {
    val quiet = actions.action("$id-cancel", text(cancel), autofocus = !enabled, onClick = onCancel)
    val accept = actions.action(
        "$id-confirm", text(confirm),
        NshActionKind.PRIMARY,
        enabled = enabled, autofocus = enabled, onClick = onConfirm,
    )
    return NshDialog(
        id = id, title = text(title), message = text(message),
        actions = listOf(quiet, accept), dismiss = quiet, presentation = NshDialogPresentation.ALERT,
    )
}
