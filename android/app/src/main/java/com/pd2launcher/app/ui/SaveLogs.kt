package com.pd2launcher.app.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.pd2launcher.app.R
import com.pd2launcher.app.nsh.NshActionPresentation
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.nshsettings.ScreenActions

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

/** Settings keeps the last save result visible until its Help page closes. */
@Composable
internal fun settingsLogsRow(actions: ScreenActions): NshRow.Action? {
    val save = LocalLogSave.current ?: return null
    DisposableEffect(save) { onDispose { save.forgetEnd() } }
    val tone = when (save.state) {
        LogSaveUi.State.FAILED -> NshTone.ERROR
        LogSaveUi.State.SAVED -> NshTone.SUCCESS
        else -> null
    }
    return with(actions) {
        NshRow.Action(
            id = "save_logs",
            action = button("save_logs", words(R.string.save_logs), enabled = save.state != LogSaveUi.State.WORKING, run = save.onSave),
            description = words(save.note() ?: R.string.save_logs_body),
            tone = tone,
            presentation = NshActionPresentation.OPEN,
            minHeight = 52,
        )
    }
}
