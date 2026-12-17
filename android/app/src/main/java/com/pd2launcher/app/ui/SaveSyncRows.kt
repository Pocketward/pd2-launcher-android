package com.pd2launcher.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.pd2launcher.app.AppSettings
import com.pd2launcher.app.R
import com.pd2launcher.app.SaveSyncFolder
import com.pd2launcher.app.SessionService
import com.pd2launcher.app.nsh.NshActionPresentation
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.ui.nshflow.label
import com.pd2launcher.app.ui.nshflow.rowStatus
import com.pd2launcher.app.ui.nshsettings.ScreenActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Save sync uses the system's local-only tree picker and the existing sync service. */
@Composable
internal fun saveSyncRows(actions: ScreenActions, app: AppSettings): List<NshRow> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by SaveSyncFolder.state.collectAsState()
    var message by remember { mutableStateOf<String?>(null) }
    var how by rememberSaveable { mutableStateOf(false) }
    var pickWhy by rememberSaveable { mutableStateOf("turned on") }
    val pick = rememberLauncherForActivityResult(PickSyncFolder()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val why = pickWhy
        scope.launch {
            val refusal = withContext(Dispatchers.IO) { SaveSyncFolder.choose(context, uri) }
            message = refusal?.let {
                context.getString(when (it) {
                    SaveSyncFolder.Refusal.OWN_FOLDER -> R.string.sync_own_folder
                    SaveSyncFolder.Refusal.NO_ACCESS -> R.string.sync_no_access
                })
            }
            if (refusal == null) SessionService.send(context, SessionService.ACTION_SYNC_SAVES, syncWhy = why)
        }
    }
    val folder = app.syncFolder
    val label by produceState("", folder) {
        value = folder?.let { withContext(Dispatchers.IO) { SaveSyncFolder.label(context, Uri.parse(it)) } }.orEmpty()
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(folder, state) {
        while (folder != null) {
            now = System.currentTimeMillis()
            delay(30_000)
        }
    }
    return with(actions) {
        buildList {
            val switch = words(R.string.sync_switch)
            add(NshRow.Toggle(
                id = "save_sync",
                label = switch,
                value = folder != null,
                action = valueAction("save_sync", switch) { next ->
                    if (next !is Boolean || next == (folder != null)) return@valueAction
                    message = null
                    if (next) {
                        pickWhy = "turned on"
                        pick.launch(SaveSyncFolder.pickerStart(null))
                    } else {
                        scope.launch {
                            withContext(Dispatchers.IO) { SaveSyncFolder.turnOff(context) }
                            message = context.getString(R.string.sync_off)
                        }
                    }
                },
                description = words(R.string.sync_help),
            ))
            add(NshRow.Action(
                id = "save_sync.how",
                label = words(R.string.sync_how),
                expanded = how,
                presentation = NshActionPresentation.INLINE,
                action = button("save_sync.how", words(if (how) R.string.check_passed_hide else R.string.check_passed_show)) { how = !how },
            ))
            if (how) addAll(syncInstructions.mapIndexed { i, id -> NshRow.Text("save_sync.help.$i", description = "•  ${words(id)}") })
            if (folder != null) {
                val (line, tone) = state.line(now)
                val marker = tone.rowStatus()
                add(NshRow.Action(
                    id = "save_sync.folder",
                    label = words(R.string.sync_folder, label),
                    presentation = NshActionPresentation.INLINE_ACTION,
                    action = button("save_sync.folder", words(R.string.sync_folder_change)) {
                        message = null
                        pickWhy = "another folder"
                        pick.launch(SaveSyncFolder.pickerStart(folder))
                    },
                ))
                add(NshRow.Action(
                    id = "save_sync.now",
                    label = words(line),
                    status = marker,
                    statusLabel = marker.label(),
                    presentation = NshActionPresentation.INLINE_ACTION,
                    action = button("save_sync.now", words(R.string.sync_now), enabled = !state.running) {
                        message = null
                        SessionService.send(context, SessionService.ACTION_SYNC_SAVES, syncWhy = "Sync now")
                    },
                ))
            }
            message?.let { add(NshRow.Text("save_sync.message", description = it)) }
        }
    }
}

private val syncInstructions = listOf(
    R.string.sync_how_app, R.string.sync_how_in, R.string.sync_how_out, R.string.sync_how_never,
    R.string.sync_how_both, R.string.sync_how_backups, R.string.sync_how_delete, R.string.sync_how_off,
)

private class PickSyncFolder : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}
