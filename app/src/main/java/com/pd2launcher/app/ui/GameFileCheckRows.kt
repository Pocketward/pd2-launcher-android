package com.pd2launcher.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pd2launcher.app.GameFileCheck
import com.pd2launcher.app.R
import com.pd2launcher.app.Tone
import com.pd2launcher.app.control.GameFileCheckState
import com.pd2launcher.app.control.GameFileCheck as Check

/**
 * Repair's Check game files, under its rows: the row with the action ([onCheck], which opens the
 * question first; [enabled] false while other work runs), the running check's percent and bar, or
 * its result. All good: one line. Without the PD2 files (no network), one more line says so. Failed: plain words (the session log has the engine's reason). Else each part's
 * result ([GameFileCheck.partResults]), the advice with OK ([onDismiss], which closes the result),
 * then each file that differs or is missing (its path, part and state). [checkFocus]: the
 * action, [dismissFocus]: OK, so the controller lands on what follows the question and the result.
 */
@Composable
fun ColumnScope.GameFileCheckRows(
    check: Check?,
    enabled: Boolean,
    onCheck: (() -> Unit)?,
    onDismiss: () -> Unit,
    checkFocus: FocusRequester,
    dismissFocus: FocusRequester,
) {
    val title = stringResource(R.string.game_file_check_row)
    val dismiss: @Composable () -> Unit = {
        LauncherButton(stringResource(R.string.game_file_check_dismiss), onDismiss, kind = Kind.QUIET, focusRequester = dismissFocus, height = 48.dp, padding = 18.dp)
    }
    when (check?.state) {
        null -> if (onCheck != null) {
            StatusLine(Tone.PENDING, title, emptyList(), dim = true) {
                LauncherButton(stringResource(R.string.game_file_check_action), onCheck, enabled = enabled, focusRequester = checkFocus, height = 48.dp, padding = 18.dp)
            }
        }
        GameFileCheckState.RUNNING -> {
            val percent = GameFileCheck.percent(check)
            StatusLine(
                Tone.WORKING, title, listOf(stringResource(R.string.game_file_check_running)),
                value = percent?.let { stringResource(R.string.percent, it) },
            )
            Bar(percent?.let { it / 100f }, Modifier.padding(start = 28.dp, end = 4.dp, bottom = 8.dp))
        }
        GameFileCheckState.FAILED ->
            StatusLine(Tone.ERROR, title, listOf(stringResource(R.string.game_file_check_failed)), action = dismiss)
        GameFileCheckState.DONE -> if (check.problems.isEmpty()) {
            StatusLine(Tone.OK, title, listOf(stringResource(R.string.game_file_check_all_good, check.checked.toInt())), action = dismiss)
            Pd2NotChecked(check)
        } else {
            // Each part's result first, then the advice and OK: on a low screen the file list
            // below can be long and its end fades, so nothing to read or press stays there.
            StatusLine(Tone.WARNING, title, GameFileCheck.partResults(check).map { partLine(it) })
            Pd2NotChecked(check)
            Banner(stringResource(R.string.game_file_check_advice), Palette.Amber, Modifier.padding(vertical = 8.dp), action = dismiss)
            check.problems.forEach { problem ->
                StatusLine(
                    Tone.WARNING, problem.path,
                    listOf(stringResource(GameFileCheck.partText(problem.part)) + " · " + stringResource(GameFileCheck.stateText(problem.state))),
                )
            }
        }
    }
}

/** A part's line in a finished result: all its files match, or how many differ and are missing. */
@Composable
private fun partLine(result: GameFileCheck.PartResult): String {
    val part = stringResource(GameFileCheck.partText(result.part))
    if (result.different == 0 && result.missing == 0) return stringResource(R.string.game_file_check_part_good, part)
    val counts = listOfNotNull(
        stringResource(R.string.game_file_check_count_different, result.different).takeIf { result.different > 0 },
        stringResource(R.string.game_file_check_count_missing, result.missing).takeIf { result.missing > 0 },
    )
    return stringResource(R.string.game_file_check_part_counts, part, counts.joinToString(", "))
}

/** Under a finished result: the PD2 files were not checked (no network for PD2's current manifest). */
@Composable
private fun Pd2NotChecked(check: Check) {
    if (GameFileCheck.pd2NotCheckedShown(check)) {
        Text(
            stringResource(R.string.game_file_check_pd2_not_checked), style = Type.Hint, color = Palette.Muted,
            modifier = Modifier.fillMaxWidth().readingStop().padding(start = 28.dp, end = 4.dp, top = 4.dp, bottom = 8.dp),
        )
    }
}

/** The question before Check game files: what it compares, and that a modded PD2 shows as different. */
@Composable
fun GameFileCheckQuestion(onCheck: () -> Unit, onCancel: () -> Unit) {
    Question(
        stringResource(R.string.game_file_check_title), stringResource(R.string.game_file_check_body),
        stringResource(R.string.game_file_check_cancel), onCancel, stringResource(R.string.game_file_check_start), onCheck,
    )
}

/** After an import made the game ready, once ([com.pd2launcher.app.ImportCheckOffer]): Check, or Skip. */
@Composable
fun ImportCheckQuestion(onCheck: () -> Unit, onSkip: () -> Unit) {
    Question(
        stringResource(R.string.import_check_title), stringResource(R.string.import_check_body),
        stringResource(R.string.import_check_skip), onSkip, stringResource(R.string.import_check_start), onCheck,
    )
}

/**
 * After an import that kept the folder's own PD2, once ([com.pd2launcher.app.ImportQuestion.OFFICIAL_OR_MODDED]):
 * Modded, or Update and check. The text says that the check updates PD2 first, as it compares with
 * PD2's newest files (owner, 2026-11-16: "warn and confirm").
 */
@Composable
fun ImportOfficialQuestion(onOfficial: () -> Unit, onModded: () -> Unit) {
    Question(
        stringResource(R.string.import_official_title), stringResource(R.string.import_official_body),
        stringResource(R.string.import_official_modded), onModded, stringResource(R.string.import_official_check), onOfficial,
    )
}

/**
 * The app's question panel, as [NewVersionQuestion]'s: a sheet from the bottom on phones, a panel
 * in the middle on handhelds, over a dimmed screen; the main answer has the focus and Back (a
 * controller's B) is the quiet answer; the d-pad cannot leave the panel. The text scrolls on a low screen.
 */
@Composable
private fun Question(title: String, body: String, quiet: String, onQuiet: () -> Unit, main: String, onMain: () -> Unit) {
    BackHandler(onBack = onQuiet)
    val phone = LocalFormFactor.current == FormFactor.PHONE
    val focus = remember { FocusRequester() }
    InitialFocus(focus)
    Box(Modifier.fillMaxSize()) {
        // The scrim takes touches, never the focus; the focus stays in the panel until an answer.
        Box(Modifier.matchParentSize().dim())
        Column(
            (if (phone) Modifier.align(Alignment.BottomCenter).fillMaxWidth() else Modifier.align(Alignment.Center).widthIn(max = 460.dp))
                .windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)
                .clip(RowShape).background(Palette.Surface).border(1.dp, Palette.Rule, RowShape)
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .semantics { paneTitle = title }
                .holdsFocus(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = Type.Title, color = Palette.Text)
                Text(body, style = Type.Body, color = Palette.Text)
            }
            Spacer(Modifier.heightIn(min = 4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                LauncherButton(quiet, onQuiet, kind = Kind.QUIET, height = 48.dp, padding = 18.dp)
                LauncherButton(main, onMain, kind = Kind.PRIMARY, focusRequester = focus, height = 48.dp, padding = 18.dp)
            }
        }
    }
}
