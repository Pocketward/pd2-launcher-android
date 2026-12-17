package com.pd2launcher.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.pd2launcher.app.GameFilesProvider
import com.pd2launcher.app.R
import com.pd2launcher.app.nsh.NshActionPresentation
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.ui.nshsettings.ScreenActions

/** Opens the PD2 Launcher root in Files, or starts the document picker there when Files cannot open it. */
@Composable
internal fun gameFilesRow(actions: ScreenActions): NshRow.Action {
    val context = LocalContext.current
    val browse = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    return with(actions) {
        NshRow.Action(
            id = "game_folder",
            label = words(R.string.settings_open_files),
            description = words(R.string.settings_open_files_body),
            presentation = NshActionPresentation.INLINE_ACTION,
            action = button("game_folder", words(R.string.settings_open_files_action)) {
                if (!openFilesApp(context)) {
                    browse.launch(
                        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, GameFilesProvider.gameUri(context)),
                    )
                }
            },
        )
    }
}

private fun openFilesApp(context: Context): Boolean = try {
    context.startActivity(
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(GameFilesProvider.rootUri(context), DocumentsContract.Root.MIME_TYPE_ITEM)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
    )
    true
} catch (_: ActivityNotFoundException) {
    false
}
