package com.pd2launcher.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.AppSettings
import com.pd2launcher.app.BuildConfig
import com.pd2launcher.app.DriverPage
import com.pd2launcher.app.FramePick
import com.pd2launcher.app.GameResolution
import com.pd2launcher.app.HostGpu
import com.pd2launcher.app.LauncherSettings
import com.pd2launcher.app.LootFilterStore
import com.pd2launcher.app.PanelModes
import com.pd2launcher.app.PlayerDriver
import com.pd2launcher.app.R
import com.pd2launcher.app.SaveSyncFolder
import com.pd2launcher.app.SaveSyncState
import com.pd2launcher.app.control.Command
import com.pd2launcher.app.input.Controls
import com.pd2launcher.app.input.ControlsStore
import com.pd2launcher.app.nsh.NshDensity
import com.pd2launcher.app.nsh.NshFeedback
import com.pd2launcher.app.nsh.NshFocus
import com.pd2launcher.app.nsh.NshInlineConfirmation
import com.pd2launcher.app.nsh.NshLauncherScreen
import com.pd2launcher.app.nsh.NshLayout
import com.pd2launcher.app.nsh.NshNavigation
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.nsh.NshSectionPresentation
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.nshsettings.PreferencesRows
import com.pd2launcher.app.ui.nshsettings.ScreenActions
import com.pd2launcher.app.ui.nshsettings.SettingsEditors
import com.pd2launcher.app.ui.nshsettings.nativeEditor
import com.pd2launcher.app.ui.nshsettings.settingsTextEditor
import com.pd2launcher.app.ui.nshsettings.toNshTone

/** Device permission state as presented in Settings → Help. */
data class SystemState(val batteryRestricted: Boolean, val notificationsOff: Boolean)

@Composable
fun SettingsScreen(
    launcher: LauncherSettings.View?,
    app: AppSettings,
    display: Pair<Int, Int>,
    panel: PanelModes,
    gpu: HostGpu?,
    system: SystemState,
    nav: SettingsNav,
    @StringRes back: Int,
    onCommand: (Command) -> Unit,
    onAppChange: ((AppSettings) -> AppSettings) -> Unit,
    onBatterySettings: () -> Unit,
    onNotificationSettings: () -> Unit,
    onEditOnScreen: () -> Unit,
    onButtons: () -> Unit,
    onAbout: () -> Unit,
    onBack: () -> Unit,
    appPage: AppPageUi? = null,
    running: Pair<Int, Int>? = null,
    gpuInUse: DriverPage.InUse? = null,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val phone = LocalFormFactor.current == FormFactor.PHONE
    val showPage = !phone || nav.pageShown
    val page = nav.page
    remember(context) { ControlsStore.load(context) }
    val controls by ControlsStore.current.collectAsState()
    remember(context) { SaveSyncFolder.load(context) }
    val sync by SaveSyncFolder.state.collectAsState()
    val save: (Controls) -> Unit = { new -> ControlsStore.save(context, new) }
    val actions = ScreenActions(context)

    LaunchedEffect(nav.popup, enabled) { if (enabled && !nav.popup) nav.restoreOpener() }
    LaunchedEffect(context) { LootFilterStore.preload(context) }
    val filter by LootFilterStore.state.collectAsState()
    val filterLabel = if (filter.managedOutside) {
        filter.launcherPick?.let { actions.words(R.string.settings_list_join, actions.words(R.string.loot_by_launcher), it.file) }
            ?: actions.words(R.string.loot_set_outside)
    } else {
        filter.inUseChoice?.let { if (it.local) it.file else actions.words(R.string.settings_list_join, it.author, it.display) }
    }
    val (width, height) = display
    val facts = SettingsFacts(
        size = GameResolution.forPlay(width, height, app.customSize),
        frameRate = FramePick.onPanel(app.frameRate, panel),
        launcher = launcher,
        touch = app.touchMode,
        pointerSpeed = controls.pointerSpeed,
        syncOn = app.syncFolder != null,
        syncBroken = sync.problem == SaveSyncState.Problem.FOLDER_GONE || sync.problem == SaveSyncState.Problem.FAILED,
        version = BuildConfig.SHOWN_VERSION,
        appLine = appPage?.line,
        system = system,
    )
    val close: () -> Unit = {
        if (nav.removeDownloads) nav.removeDownloads = false
        else if (!nav.back(phone)) onBack()
    }
    val listing = if (!phone || !showPage) actions.categoryRows(facts, nav::open) else emptyList()
    val onPage = { row: SettingsRow ->
        row.shown(launcher?.gameUpdateChecks != null, appPage != null, nav.startOptionsOpen)
    }
    val prefs = PreferencesRows(
        actions, nav, app, launcher, controls, display, panel, gpu, gpuValue(driverPage(app, gpu, gpuInUse).first),
        gpuInUse?.driver == PlayerDriver.SOFTWARE, running, filterLabel, system,
        PreferencesRows.Changes(onAppChange, onCommand, { save(controls.copy(chord = it)) }, onBatterySettings, onNotificationSettings,
            onEditOnScreen, onButtons, onAbout),
    )
    val files = showPage && page == SettingsPage.FILES
    val gameFolder = if (files) gameFilesRow(actions) else null
    val saveSync = if (files) saveSyncRows(actions, app) else emptyList()
    val storage = if (files) storageRows(actions, nav) else null
    val logs = if (showPage && page == SettingsPage.HELP) settingsLogsRow(actions) else null
    val sections = if (showPage) {
        actions.pageSections(page, launcher, appPage, onPage, storage?.second) { row ->
            when (row) {
                SettingsRow.GAME_FOLDER -> listOfNotNull(gameFolder)
                SettingsRow.SAVE_SYNC -> saveSync
                SettingsRow.STORAGE -> storage?.first.orEmpty()
                SettingsRow.APP_STATUS, SettingsRow.UPDATE_CHANNEL -> emptyList()
                SettingsRow.SAVE_LOGS -> listOfNotNull(logs)
                else -> listOfNotNull(prefs.row(row))
            }
        }
    } else listOf(NshSection("settings.categories", rows = listing))

    val candidates = sections.flatMap { it.rows }.mapNotNull { it.action?.takeIf { action -> action.enabled } }
    val pageEntry = if (showPage) {
        val wanted = page.firstRow(onPage, launcher?.editable == true).actionId
        candidates.firstOrNull { it.id == wanted }?.id ?: candidates.firstOrNull()?.id
    } else null
    val first = if (showPage && (phone || nav.focusContent || nav.focusReturn != null)) {
        candidates.firstOrNull { it.id == nav.focusReturn?.actionId }?.id ?: pageEntry
    } else page.actionId
    val launcherSave = LauncherSettings.saveState(launcher).takeIf { showPage && page == SettingsPage.GAME }
    val textEditor = settingsTextEditor(actions, nav, launcher, onCommand)
    val dialog = textEditor ?: prefs.dialog()
    val editorFocus = textEditor?.rows?.filterIsInstance<NshRow.Input>()?.firstOrNull()?.id
        ?.takeIf { launcher?.editable == true }
    val confirmationFocus = storage?.second?.actions?.firstOrNull()
    val screen = NshScreen(
        id = if (showPage) "settings.${page.name.lowercase()}" else "settings",
        title = actions.words(if (showPage) page.title else R.string.settings_title),
        layout = NshLayout.SETTINGS,
        density = NshDensity.TOUCH,
        sections = sections,
        navigation = if (phone) null else NshNavigation(listing, actions.words(R.string.settings_title), page.actionId, detailFocus = pageEntry),
        back = actions.button(
            "settings.back", actions.words(if (showPage && phone && !nav.fromPlay) R.string.back_to_settings else back),
            run = close,
        ),
        feedback = launcherSave?.let { actions.launcherSaveFeedback(it) },
        dialog = dialog,
        focus = (editorFocus ?: confirmationFocus ?: first?.takeIf { dialog == null })?.let { NshFocus(it, nav.focusRevision.toLong()) },
        focusFallback = if (showPage && page == SettingsPage.APP) appPage?.focusFallback(candidates.map { it.id }.toSet()) else null,
    )
    val nativeEditor = nav.nativeEditor
    Box(Modifier.fillMaxSize()) {
        NshLauncherScreen(
            screen, actions::dispatch, Modifier.fillMaxSize(), onBack = close,
            enabled = enabled && !nav.gpu && !nav.lootFilters && !nativeEditor,
        )
        if (enabled) {
            when {
                nav.gpu -> GpuPage(app, gpu, onAppChange, gpuInUse) { nav.gpu = false }
                nav.lootFilters -> LootFiltersPage { nav.lootFilters = false }
                nativeEditor -> SettingsEditors(nav, app, display, panel, controls, save, onAppChange)
            }
        }
    }
}

private fun ScreenActions.categoryRows(facts: SettingsFacts, open: (SettingsPage) -> Unit): List<NshRow.Action> =
    SettingsPage.entries.map { page ->
        val line = page.line(facts)
        val label = words(page.title)
        NshRow.Action(
            id = page.actionId,
            action = button(page.actionId, label) { open(page) },
            label = label,
            value = line.lines.map(::words).reduceOrNull { current, next -> words(R.string.settings_list_join, current, next) },
            tone = line.alert?.toNshTone(),
            news = true.takeIf { line.news },
            icon = page.name.lowercase(),
        )
    }

internal fun String.withoutBackGlyph(): String = removePrefix("‹").trimStart()

internal fun ScreenActions.pageSections(
    page: SettingsPage,
    launcher: LauncherSettings.View?,
    appPage: AppPageUi?,
    shown: (SettingsRow) -> Boolean,
    confirmation: NshInlineConfirmation? = null,
    rows: (SettingsRow) -> List<NshRow>,
): List<NshSection> = buildList {
    val intro = when {
        page == SettingsPage.GAME -> launcher?.failure?.let {
            NshRow.Text("settings.failed", value = words(R.string.settings_hint_failed, it), tone = NshTone.ERROR)
        } ?: if (launcher?.editable != true) {
            NshRow.Text("settings.waiting", value = words(R.string.settings_hint_waiting), tone = NshTone.WARNING)
        } else null
        page == SettingsPage.APP && appPage == null -> NshRow.Text("settings.no_updates", description = words(R.string.settings_updates_none))
        else -> null
    }
    if (intro != null) add(NshSection("settings.page_notice", rows = listOf(intro), presentation = NshSectionPresentation.NOTICE))
    if (page == SettingsPage.APP && appPage != null) addAll(appUpdateSections(appPage))
    page.groups.forEach { group ->
        val blocks = group.rows.filter(shown).map(rows).filter { it.isNotEmpty() }
        val groupRows = blocks.flatten()
        if (groupRows.isNotEmpty()) {
            val rulesBefore = buildList {
                if (group.ruled) addAll(blocks.drop(1).map { it.first().id })
                if (SettingsRow.SAVE_SYNC in group.rows) addAll(listOf("save_sync.folder", "save_sync.now"))
            }
            add(NshSection(
                id = "settings.section.${group.rows.first().name.lowercase()}",
                title = group.label?.let { words(it) },
                description = group.hint?.let { words(it) },
                rows = groupRows,
                rulesBefore = rulesBefore,
                leadingRule = true.takeIf { group.gap },
                inlineConfirmation = confirmation.takeIf { SettingsRow.STORAGE in group.rows },
            ))
        }
    }
}

private fun ScreenActions.launcherSaveFeedback(state: LauncherSettings.SaveState): NshFeedback = when (state) {
    LauncherSettings.SaveState.SAVED -> NshFeedback(words(R.string.settings_saved), NshTone.SUCCESS)
    LauncherSettings.SaveState.WAITING -> NshFeedback(words(R.string.settings_waiting), NshTone.WARNING)
    LauncherSettings.SaveState.FAILED -> NshFeedback(words(R.string.settings_not_saved), NshTone.ERROR)
}

@Composable
internal fun frameRateLabel(pick: Int, panel: PanelModes): String = stringResource(R.string.game_fps, FramePick.onPanel(pick, panel))
