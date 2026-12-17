package com.pd2launcher.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.R
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshDialog
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.nshflow.FlowActions

/** The device check's confirmation before trying an experimental graphics driver. */
@Composable
internal fun phoneDriverDialog(
    actions: FlowActions,
    onTryAnyway: () -> Unit,
    onClose: () -> Unit,
    forced: Boolean,
    newLauncherDriver: Boolean,
): NshDialog {
    val title = if (newLauncherDriver) R.string.phone_driver_title_launcher else R.string.phone_driver_title
    val body = if (newLauncherDriver) R.string.phone_driver_body_launcher else R.string.phone_driver_body
    val close = actions.action("close-driver-warning", stringResource(R.string.not_supported_close), onClick = onClose)
    val proceed = actions.action(
        "try-experimental-driver", stringResource(R.string.phone_driver_try),
        kind = NshActionKind.PRIMARY, autofocus = true, onClick = onTryAnyway,
    )
    val experimental = stringResource(R.string.phone_driver_experimental)
    val description = stringResource(body)
    val forcedNote = if (forced) stringResource(R.string.phone_driver_forced) else null
    return NshDialog(
        id = "experimental-driver",
        title = stringResource(title),
        rows = buildList {
            add(NshRow.Text("experimental", label = experimental, description = description, tone = NshTone.WARNING))
            if (forcedNote != null) add(NshRow.Text("forced", label = forcedNote, tone = NshTone.WARNING))
        },
        dismiss = close,
        actions = listOf(close, proceed),
    )
}
