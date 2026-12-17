package com.pd2launcher.app.ui.nshrepair

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.GameFileCheck
import com.pd2launcher.app.LauncherSettings
import com.pd2launcher.app.R
import com.pd2launcher.app.SessionStatus
import com.pd2launcher.app.control.GameFileCheckState
import com.pd2launcher.app.control.Host
import com.pd2launcher.app.control.Installation
import com.pd2launcher.app.control.Job
import com.pd2launcher.app.control.Snapshot
import com.pd2launcher.app.control.Update
import com.pd2launcher.app.nsh.NshAction
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshFlowChrome
import com.pd2launcher.app.nsh.NshFocus
import com.pd2launcher.app.nsh.NshLayout
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshRowStatus
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.nsh.NshTextPresentation
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.nshflow.FlowActions
import com.pd2launcher.app.ui.nshflow.FlowSurface
import com.pd2launcher.app.ui.nshflow.backAction
import com.pd2launcher.app.ui.nshflow.label
import com.pd2launcher.app.ui.nshflow.refusalRow
import com.pd2launcher.app.ui.nshflow.saveLogsRow

/** Projects the session's repair and file-check state. The session owns all game file operations. */
@Composable
internal fun RepairScreen(
    session: SessionStatus,
    onCheckAgain: () -> Unit,
    onStartOver: () -> Unit,
    onBack: () -> Unit,
    onImport: (() -> Unit)? = null,
    logs: Boolean = false,
    onCheckGameFiles: (() -> Unit)? = null,
    onDismissGameFileCheck: () -> Unit = {},
) {
    val snapshot = session.snapshot
    val fileCheck = snapshot?.gameFileCheck
    val resetJob = snapshot?.activeJob == Job.RESET
    var resetPressed by remember { mutableStateOf(false) }
    var sawReset by remember { mutableStateOf(false) }
    LaunchedEffect(resetJob) {
        if (resetJob) {
            sawReset = true
        } else if (sawReset) {
            sawReset = false
            resetPressed = false
        }
    }
    LaunchedEffect(session.refusal) {
        if (session.refusal != null && !sawReset) resetPressed = false
    }
    val resetting = resetPressed || resetJob
    val checking = snapshot == null || snapshot.host == Host.CHECKING || snapshot.activeJob != null ||
        fileCheck?.state == GameFileCheckState.RUNNING
    val hasCheck = onCheckGameFiles != null
    val checkEnabled = hasCheck && !resetting && GameFileCheck.startable(snapshot) && fileCheck == null
    val actionsEnabled = !checking && !resetting

    var askCheck by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var focus by remember { mutableStateOf<NshFocus?>(null) }
    var focusRevision by remember { mutableLongStateOf(0L) }
    fun focusOn(id: String) { focus = NshFocus(id, ++focusRevision) }

    val cornerId = if (onImport != null) "import" else "check-again"
    var lastCheckState by remember { mutableStateOf(fileCheck?.state) }
    LaunchedEffect(fileCheck?.state) {
        if (lastCheckState != fileCheck?.state) {
            when (fileCheck?.state) {
                GameFileCheckState.RUNNING -> if (!confirmReset) focusOn(cornerId)
                GameFileCheckState.DONE, GameFileCheckState.FAILED -> focusOn(DISMISS_FILE_CHECK)
                null -> if (hasCheck) focusOn(OPEN_FILE_CHECK)
            }
            lastCheckState = fileCheck?.state
        }
    }

    val cancelCheck = {
        askCheck = false
        if (checkEnabled) focusOn(OPEN_FILE_CHECK)
    }
    val keep = {
        confirmReset = false
        focusOn(cornerId)
    }
    val back = {
        when {
            askCheck -> cancelCheck()
            confirmReset -> keep()
            else -> onBack()
        }
    }
    val actions = FlowActions()
    val audit = actions.action(
        "check-again", stringResource(R.string.action_check_again),
        if (onImport == null) NshActionKind.PRIMARY else NshActionKind.SECONDARY,
        enabled = actionsEnabled,
        autofocus = onImport == null && !confirmReset,
        onClick = onCheckAgain,
    )
    val repair = if (onImport == null) audit else actions.action(
        "import", stringResource(R.string.repair_import), NshActionKind.PRIMARY,
        enabled = actionsEnabled, autofocus = !confirmReset, onClick = onImport,
    )
    val corners = if (confirmReset) {
        resetCornerActions(actions, !resetting, keep, onReset = {
            if (confirmReset && !resetPressed) {
                resetPressed = true
                onStartOver()
            }
        }, text = LocalResources.current::getString)
    } else listOf(
        actions.action("start-over", stringResource(R.string.repair_start_over), NshActionKind.DANGER, enabled = actionsEnabled) {
            confirmReset = true
            focusOn(KEEP_FILES)
        },
        repair,
    )

    val notices = listOfNotNull(refusalRow(actions)) + when {
        confirmReset -> listOf(
            NshRow.Text("repair-confirm", value = stringResource(R.string.repair_confirm_body),
                tone = NshTone.ERROR, presentation = NshTextPresentation.BANNER),
        )
        onImport != null -> listOf(
            NshRow.Text("repair-import-note", value = stringResource(R.string.repair_import_body),
                tone = NshTone.SUCCESS, presentation = NshTextPresentation.BANNER),
            NshRow.Action("repair-import", audit),
        )
        else -> emptyList()
    }
    val files = fileCheckSections(
        actions, fileCheck,
        onOpen = if (hasCheck) ({
            focus = null
            askCheck = true
        }) else null,
        enabled = checkEnabled, onDismiss = onDismissGameFileCheck,
    )
    val support = if (logs) saveLogsRow(actions)?.let { NshSection("support", rows = listOf(it)) } else null
    val dialog = if (askCheck && onCheckGameFiles != null) {
        fileCheckDialog(actions, checkEnabled, cancelCheck) {
            if (askCheck) {
                askCheck = false
                onCheckGameFiles()
            }
        }
    } else null
    FlowSurface(
        NshScreen(
            id = "repair",
            title = stringResource(R.string.repair_title),
            subtitle = stringResource(R.string.repair_intro),
            layout = NshLayout.REPAIR,
            flow = NshFlowChrome(startAction = corners.first().id, endAction = corners.last().id),
            back = actions.backAction(back),
            sections = buildList {
                if (notices.isNotEmpty()) add(NshSection("notices", rows = notices))
                add(installationSection(snapshot))
                addAll(files)
                repairWaits(resetting, checking)?.let {
                    add(NshSection("wait", rows = listOf(NshRow.Text("repair-wait", value = stringResource(it)))))
                }
                support?.let(::add)
            },
            actions = corners,
            dialog = dialog,
            focus = focus,
        ),
        actions = actions,
        onBack = back,
    )
}

internal const val KEEP_FILES = "keep-files"

internal fun resetCornerActions(
    actions: FlowActions,
    enabled: Boolean,
    onKeep: () -> Unit,
    onReset: () -> Unit,
    text: (Int) -> String,
): List<NshAction> = listOf(
    actions.action(KEEP_FILES, text(R.string.repair_keep), enabled = enabled, autofocus = true, onClick = onKeep),
    actions.action("confirm-reset", text(R.string.repair_confirm), NshActionKind.DANGER, enabled = enabled, onClick = onReset),
)

@Composable
private fun installationSection(snapshot: Snapshot?): NshSection {
    val installation = snapshot?.installation
    val folderGone = snapshot?.gameFolder?.available == false
    val update = snapshot?.update ?: Update.UNKNOWN
    val checksOff = LauncherSettings.pd2UpdatesOff(snapshot?.settings)
    val host = snapshot?.host
    return NshSection("installation-status", rows = listOf(
        repairStatusRow(
            "installation", stringResource(R.string.repair_row_installation),
            stringResource(if (folderGone) R.string.repair_installation_folder_gone else installationText(installation)),
            when (installation) {
                Installation.READY -> NshRowStatus.DONE
                null -> NshRowStatus.PENDING
                else -> NshRowStatus.WARNING
            },
        ),
        repairStatusRow(
            "update", stringResource(R.string.repair_row_update),
            stringResource(if (checksOff) R.string.update_checks_off else updateText(update)),
            if (checksOff) NshRowStatus.PENDING else when (update) {
                Update.UP_TO_DATE -> NshRowStatus.DONE
                Update.AVAILABLE, Update.CHECK_FAILED -> NshRowStatus.WARNING
                Update.CHECKING -> NshRowStatus.WORKING
                Update.UNKNOWN -> NshRowStatus.PENDING
            },
            dim = checksOff || update == Update.UNKNOWN,
        ),
        repairStatusRow(
            "host", stringResource(R.string.row_host),
            stringResource(when {
                folderGone -> R.string.host_folder_gone_short
                host == Host.UNSUPPORTED -> R.string.host_missing_short
                host == Host.SUPPORTED -> R.string.host_supported
                else -> R.string.host_checking
            }),
            when (host) {
                Host.SUPPORTED -> NshRowStatus.DONE
                Host.UNSUPPORTED -> NshRowStatus.ERROR
                else -> NshRowStatus.WORKING
            },
        ),
    ))
}

@Composable
internal fun repairStatusRow(id: String, title: String, detail: String, status: NshRowStatus, dim: Boolean = false) =
    NshRow.Text(
        id, label = title, value = detail, status = status, statusLabel = status.label(),
        dim = dim, presentation = NshTextPresentation.STATUS,
    )

/** Why Repair's actions wait. Its installation status is shown independently. */
@StringRes
internal fun repairWaits(resetting: Boolean, checking: Boolean): Int? = when {
    resetting -> R.string.repair_status_resetting
    checking -> R.string.repair_status_checking
    else -> null
}

@StringRes
private fun installationText(installation: Installation?): Int = when (installation) {
    Installation.READY -> R.string.repair_installation_ready
    Installation.REPAIR_REQUIRED, Installation.INDETERMINATE -> R.string.repair_installation_repair
    Installation.STAGE_INTERRUPTED -> R.string.repair_installation_interrupted
    null -> R.string.repair_status_checking
    else -> R.string.repair_installation_incomplete
}

@StringRes
private fun updateText(update: Update): Int = when (update) {
    Update.UP_TO_DATE -> R.string.update_up_to_date
    Update.AVAILABLE -> R.string.update_available
    Update.CHECKING -> R.string.update_checking
    Update.CHECK_FAILED -> R.string.update_check_failed
    Update.UNKNOWN -> R.string.update_unknown
}
