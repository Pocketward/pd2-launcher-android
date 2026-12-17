package com.pd2launcher.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.pluralStringResource
import com.pd2launcher.app.LootFilterStore
import com.pd2launcher.app.R
import com.pd2launcher.app.nsh.NshLauncherScreen
import com.pd2launcher.app.ui.nshsettings.ScreenActions
import com.pd2launcher.app.ui.nshsettings.details.LootFilterAction
import com.pd2launcher.app.ui.nshsettings.details.LootFilterPresentation

/** Connects the shared settings screen to the Android picker, browser, and filter store. */
@Composable
fun LootFiltersPage(onBack: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(context) { LootFilterStore.open(context) }
    val state by LootFilterStore.state.collectAsState()
    val phone = LocalFormFactor.current == FormFactor.PHONE
    var filtersStep by rememberSaveable { mutableStateOf(false) }
    var picked by remember { mutableStateOf<LootFilterAction.Pick?>(null) }
    var linkFailed by remember { mutableStateOf(false) }
    var focusRevision by remember { mutableLongStateOf(0L) }
    var focusUse by remember { mutableStateOf(false) }
    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val authorPage = phone && filtersStep
    val back: () -> Unit = { if (authorPage) filtersStep = false else onBack() }
    val addFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { LootFilterStore.add(context, it) }
    }
    val actions = ScreenActions(context)
    val view = LootFilterPresentation(
        actions = actions,
        state = state,
        phone = phone,
        authorPage = authorPage,
        picked = picked,
        linkFailed = linkFailed,
        focusRevision = if (focusUse) focusRevision else 0L,
        ownCount = pluralStringResource(R.plurals.loot_own_count, state.own.size, state.own.size),
        onBack = back,
    ) { action ->
        when (action) {
            is LootFilterAction.Open -> {
                linkFailed = try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(action.url)))
                    false
                } catch (_: ActivityNotFoundException) {
                    true
                }
            }
            is LootFilterAction.Show -> {
                picked = null
                linkFailed = false
                LootFilterStore.show(context, action.author)
                filtersStep = true
            }
            is LootFilterAction.Pick -> {
                if (picked != action) LootFilterStore.picked(context)
                picked = action
                linkFailed = false
                focusUse = keyboard
                if (focusUse) focusRevision++
            }
            is LootFilterAction.Use -> LootFilterStore.use(context, action.filter)
            is LootFilterAction.Keep -> LootFilterStore.keep(context, action.filter)
            is LootFilterAction.Remove -> LootFilterStore.remove(context, action.file)
            LootFilterAction.Undo -> LootFilterStore.undo(context)
            LootFilterAction.Add -> addFile.launch(arrayOf("*/*"))
            LootFilterAction.Retry -> LootFilterStore.retry(context)
        }
    }
    NshLauncherScreen(
        screen = view.screen(),
        onAction = actions::dispatch,
        modifier = Modifier.fillMaxSize(),
        onBack = back,
    )
}
