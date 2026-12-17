package com.pd2launcher.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.pd2launcher.app.DeviceCheck
import com.pd2launcher.app.GameFilesProvider
import com.pd2launcher.app.InstallerDownloads
import com.pd2launcher.app.InstallerDownloads.Outcome
import com.pd2launcher.app.InstallerDownloads.Refusal
import com.pd2launcher.app.R
import com.pd2launcher.app.SessionPaths
import com.pd2launcher.app.SessionService
import com.pd2launcher.app.SessionStatus
import com.pd2launcher.app.SourceImport
import com.pd2launcher.app.UpgradeImport
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshActionPresentation
import com.pd2launcher.app.nsh.NshInlineConfirmation
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshTextPresentation
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.nshsettings.ScreenActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the installer downloads hold now ([InstallerDownloads.downloads]), counted again when [key] changes; null while counting. */
@Composable
fun rememberInstallerDownloads(key: Any?): State<InstallerDownloads.Downloads?> {
    val context = LocalContext.current
    return produceState<InstallerDownloads.Downloads?>(null, key) {
        value = withContext(Dispatchers.IO) {
            runCatching { InstallerDownloads.downloads(SessionPaths(DeviceCheck.dataDir(context)).managedRoot) }.getOrNull()
        }
    }
}

/**
 * Whether the engine's import record is there ([InstallerDownloads.imported]), read again when
 * [key] changes; null while reading. One file, so it comes before a count of the downloads.
 */
@Composable
fun rememberImportRecord(key: Any?): State<Boolean?> {
    val context = LocalContext.current
    return produceState<Boolean?>(null, key) {
        value = withContext(Dispatchers.IO) {
            runCatching { InstallerDownloads.imported(SessionPaths(DeviceCheck.dataDir(context)).managedRoot) }.getOrNull()
        }
    }
}

/**
 * Whether the installation was imported from a folder the notice and Settings speak of
 * ([InstallerDownloads.imported], [UpgradeImport.playerCopied] with the engine's [gameFolder] and the
 * Launcher's record, and [InstallerDownloads.importedFolderShown]: not another app's folder), read
 * again when [key] or [gameFolder] changes; null while reading.
 */
@Composable
fun rememberImported(key: Any?, gameFolder: String?): State<Boolean?> {
    val context = LocalContext.current
    return produceState<Boolean?>(null, key, gameFolder) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val paths = SessionPaths(DeviceCheck.dataDir(context))
                InstallerDownloads.importedFolderShown(
                    InstallerDownloads.imported(paths.managedRoot) &&
                        UpgradeImport.playerCopied(
                            gameFolder, GameFilesProvider.recordedGameFolder(paths), paths.upgradeGame, SourceImport.pickedFolder(context),
                        ),
                    SourceImport.pickedFrom(context),
                )
            }.getOrNull()
        }
    }
}

/** Storage information and its inline confirmation for removing downloaded installers. */
@Composable
internal fun storageRows(actions: ScreenActions, nav: SettingsNav): Pair<List<NshRow>, NshInlineConfirmation?> {
    val status by SessionService.status.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var counted by remember { mutableIntStateOf(0) }
    val downloads by rememberInstallerDownloads(counted)
    val imported by rememberImported(status.snapshot?.installation, status.snapshot?.gameFolder?.path)
    val importRecord by rememberImportRecord(status.snapshot?.installation)
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val known = downloads?.bytes
    val downloadsWords = InstallerDownloads.words(downloads, importRecord == true)
    val canRemove = status.engine == SessionStatus.Engine.CONNECTED && status.snapshot != null
    val close = { nav.removeDownloads = false }
    val remove: () -> Unit = {
        close()
        // Service state can change between displaying the confirmation and pressing Remove.
        val refusal = InstallerDownloads.refusal(SessionService.status.value.snapshot)
        if (!working && refusal == null && known != null && known > 0) {
            working = true
            message = null
            val freed = InstallerDownloads.size(known)
            SessionService.removeInstallerDownloads { outcome ->
                scope.launch {
                    working = false
                    message = when (outcome) {
                        Outcome.Removed -> context.getString(R.string.settings_downloads_removed, freed)
                        is Outcome.Refused -> context.getString(refusalText(outcome.refusal))
                        is Outcome.Failed -> context.getString(R.string.downloads_failed, outcome.reason)
                    }
                    counted++
                }
            }
        } else if (refusal != null) {
            message = context.getString(refusalText(refusal))
        }
    }
    val folder = remember(context, imported) { if (imported == true) SourceImport.pickedFolder(context) else null }
    val from = remember(context, imported) { if (imported == true) SourceImport.pickedFrom(context) else null }
    return with(actions) {
        val title = words(downloadsWords.title)
        val body = when {
            working -> words(R.string.settings_downloads_removing)
            known == null -> words(R.string.settings_downloads_counting)
            known == 0L -> words(R.string.settings_downloads_none)
            else -> words(downloadsWords.body, InstallerDownloads.size(known))
        }
        val removeLabel = words(R.string.settings_downloads_remove)
        val confirm = nav.removeDownloads && known != null
        val storageId = SettingsRow.STORAGE.actionId
        val cancelId = "$storageId.cancel"
        val removeId = "$storageId.remove"
        val rows = buildList {
            if (known != null && known > 0 && !working && canRemove && !confirm) {
                add(NshRow.Action(
                    id = storageId,
                    label = title,
                    description = body,
                    presentation = NshActionPresentation.NOTE_ACTION,
                    action = button(storageId, removeLabel) {
                        message = null
                        nav.opener = SettingsRow.STORAGE
                        nav.removeDownloads = true
                    },
                ))
            } else {
                add(NshRow.Text(storageId, label = title, description = body, presentation = NshTextPresentation.LABEL))
            }
            if (confirm) {
                add(NshRow.Action(cancelId, button(cancelId, words(R.string.settings_downloads_cancel), run = close)))
                add(NshRow.Action(removeId, button(removeId, removeLabel, canRemove && !working, NshActionKind.DANGER, run = remove)))
            }
            message?.let {
                add(NshRow.Text("storage.message", description = it, tone = NshTone.INFO, presentation = NshTextPresentation.NOTE))
            }
            if (imported == true) InstallerDownloads.copiedFolder(folder, from)?.let {
                add(NshRow.Text("storage.imported", description = words(it), presentation = NshTextPresentation.NOTE))
            }
        }
        val confirmation = known?.takeIf { confirm }?.let { bytes ->
            NshInlineConfirmation(storageId, words(downloadsWords.confirm, InstallerDownloads.size(bytes)), listOf(cancelId, removeId))
        }
        rows to confirmation
    }
}

private fun refusalText(refusal: Refusal): Int = when (refusal) {
    Refusal.GAME_RUNNING -> R.string.downloads_refused_game_running
    Refusal.BUSY -> R.string.downloads_refused_busy
    Refusal.NOT_READY -> R.string.downloads_refused_not_ready
}
