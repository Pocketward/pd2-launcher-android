package com.pd2launcher.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pd2launcher.app.R

/**
 * Save logs as the screens show it: how the last save went ([state]), and [onSave], which starts
 * one. The player shares the saved file (owner, 2026-10-31: "make it Save Log only, user can then
 * go to the file and share it").
 */
class LogSaveUi(val onSave: () -> Unit) {
    enum class State { IDLE, WORKING, FAILED, SAVED }

    var state by mutableStateOf(State.IDLE)

    /** How the last one ended is said only where it ran: leaving that screen forgets it, a running one goes on. */
    fun forgetEnd() {
        if (state == State.FAILED || state == State.SAVED) state = State.IDLE
    }
}

/** Save logs for the screens that offer it; null where the app provides none (previews). */
val LocalLogSave = staticCompositionLocalOf<LogSaveUi?> { null }

/** What the screens say about the last save; null when there is nothing to say. */
@StringRes
private fun LogSaveUi.note(): Int? = when (state) {
    LogSaveUi.State.IDLE -> null
    LogSaveUi.State.WORKING -> R.string.save_logs_working
    LogSaveUi.State.FAILED -> R.string.save_logs_failed
    LogSaveUi.State.SAVED -> R.string.save_logs_saved
}

/** The colour of [note]: a failure red, a save teal, else muted. */
private fun LogSaveUi.noteColor() = when (state) {
    LogSaveUi.State.FAILED -> Palette.Red
    LogSaveUi.State.SAVED -> Palette.Teal
    else -> Palette.Muted
}

/** Forgets how the last save ended when the screen that shows it goes ([LogSaveUi.forgetEnd]). */
@Composable
private fun ForgetEndOnLeave(save: LogSaveUi) {
    DisposableEffect(save) { onDispose { save.forgetEnd() } }
}

/**
 * Save logs under a failure on Check, Download and Install, under Install's tasks while it runs or
 * is paused, and on Repair: a quiet link, and how the last save went.
 */
@Composable
fun SaveLogsLink(modifier: Modifier = Modifier) {
    val save = LocalLogSave.current ?: return
    ForgetEndOnLeave(save)
    val note = save.note()
    Column(modifier) {
        TextLink(stringResource(R.string.save_logs), save.onSave)
        if (note != null) Text(stringResource(note), style = Type.Hint, color = save.noteColor(), modifier = Modifier.padding(horizontal = 10.dp))
    }
}

/**
 * Save logs in Settings → Help: a row that says what it does, or how the last save went; while
 * one is prepared, it says so, as no other starts meanwhile.
 */
@Composable
fun SaveLogsRow() {
    val save = LocalLogSave.current ?: return
    ForgetEndOnLeave(save)
    val note = save.note()
    FocusRow(save.onSave, minHeight = 52.dp) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.save_logs), style = Type.Body, color = Palette.Text)
            Text(stringResource(note ?: R.string.save_logs_body), style = Type.Hint, color = if (note != null) save.noteColor() else Palette.Muted)
        }
        Text("›", style = Type.Title, color = Palette.Teal)
    }
}
