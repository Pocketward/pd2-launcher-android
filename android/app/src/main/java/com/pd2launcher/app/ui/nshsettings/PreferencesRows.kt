package com.pd2launcher.app.ui.nshsettings

import com.pd2launcher.app.AppSettings
import com.pd2launcher.app.BuildConfig
import com.pd2launcher.app.FramePick
import com.pd2launcher.app.GameDisplay
import com.pd2launcher.app.GameResolution
import com.pd2launcher.app.GraphicsProfiles
import com.pd2launcher.app.HostGpu
import com.pd2launcher.app.LauncherSettings
import com.pd2launcher.app.PanelModes
import com.pd2launcher.app.R
import com.pd2launcher.app.control.Command
import com.pd2launcher.app.input.Chord
import com.pd2launcher.app.input.Controls
import com.pd2launcher.app.input.TouchMode
import com.pd2launcher.app.nsh.NshActionPresentation
import com.pd2launcher.app.nsh.NshChoice
import com.pd2launcher.app.nsh.NshChoicesPresentation
import com.pd2launcher.app.nsh.NshDialog
import com.pd2launcher.app.nsh.NshDialogPresentation
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.SettingsNav
import com.pd2launcher.app.ui.SettingsRow
import com.pd2launcher.app.ui.SystemState
import com.pd2launcher.app.ui.speedText
import com.pd2launcher.app.ui.startOptionsOn

/** Projects Android preferences and the engine's launcher settings without owning either store. */
internal class PreferencesRows(
    private val actions: ScreenActions,
    private val nav: SettingsNav,
    private val app: AppSettings,
    private val launcher: LauncherSettings.View?,
    private val controls: Controls,
    display: Pair<Int, Int>,
    private val panel: PanelModes,
    private val gpu: HostGpu?,
    private val displayGpu: String?,
    private val software: Boolean,
    private val running: Pair<Int, Int>?,
    private val lootFilter: String?,
    private val system: SystemState,
    private val changes: Changes,
) {
    internal class Changes(
        val app: ((AppSettings) -> AppSettings) -> Unit,
        val command: (Command) -> Unit,
        val chord: (Chord) -> Unit,
        val battery: () -> Unit,
        val notifications: () -> Unit,
        val editOnScreen: () -> Unit,
        val buttons: () -> Unit,
        val about: () -> Unit,
    )

    private val editable = launcher?.editable == true
    private val width = display.first
    private val height = display.second
    private val size = GameResolution.forPlay(width, height, app.customSize)

    fun row(row: SettingsRow): NshRow? = with(actions) {
        when (row) {
            SettingsRow.GPU -> open(row, R.string.settings_gpu, value = displayGpu) { nav.gpu = true }
            SettingsRow.RENDERER -> rendererInfoRow(software)
            SettingsRow.GAME_RESOLUTION -> open(
                row, R.string.settings_section_resolution,
                value = words(GameResolution.label(width, height, app.customSize)),
                notes = listOfNotNull(
                    words(R.string.settings_resolution_launcher_cut).takeIf { GameResolution.cutsLauncher(size) },
                    words(R.string.settings_resolution_running).takeIf { running != null && running != size },
                ),
            ) { nav.resolutions = true }
            SettingsRow.DISPLAY -> open(row, R.string.settings_section_display, value = words(app.gameDisplay.title)) { nav.displays = true }
            SettingsRow.GRAPHICS_PROFILE -> open(
                row, R.string.settings_graphics_profile, value = words(GraphicsProfiles.shown(app.graphicsProfile, gpu)),
            ) { nav.profiles = true }
            SettingsRow.FRAME_RATE -> open(
                row, R.string.settings_frame_rate, value = words(R.string.game_fps, FramePick.onPanel(app.frameRate, panel)),
            ) { nav.frameRates = true }
            SettingsRow.SLOWER_IN_BACKGROUND -> toggle(
                row, R.string.settings_background_frame_rate, words(R.string.settings_background_frame_rate_body), app.lowFrameRateInBackground,
            ) { value -> changes.app { it.copy(lowFrameRateInBackground = value) } }
            SettingsRow.FPS_COUNTER -> toggle(row, R.string.game_menu_fps_counter, words(R.string.settings_fps_counter_body), app.showFps) { value ->
                changes.app { it.copy(showFps = value) }
            }
            SettingsRow.KEEP_SCREEN_ON -> toggle(
                row, R.string.settings_keep_screen_on, words(R.string.settings_keep_screen_on_body), app.keepScreenOn,
            ) { value -> changes.app { it.copy(keepScreenOn = value) } }
            SettingsRow.GAME_UPDATE_CHECKS -> toggle(
                row, R.string.settings_game_update_checks, words(R.string.settings_game_update_checks_body), launcher?.gameUpdateChecks == true, editable,
            ) { changes.command(LauncherSettings.gameUpdateChecks(it)) }
            SettingsRow.GAME_PROGRAM -> program(
                row, R.string.settings_game_program, R.string.settings_game_program_other, launcher?.gameProgram, LauncherSettings.DEFAULT_GAME_PROGRAM,
            ) { nav.gameProgram = true }
            SettingsRow.LAUNCHER_PROGRAM -> program(
                row, R.string.settings_launcher_program, R.string.settings_launcher_program_other,
                launcher?.launcherProgram, LauncherSettings.DEFAULT_LAUNCHER_PROGRAM,
            ) { nav.launcherProgram = true }
            SettingsRow.START_OPTIONS -> {
                val options = launcher?.let { startOptionsOn(it.skipToBnet, it.soundInBackground) }
                val text = when {
                    options == null -> words(R.string.settings_start_options_default)
                    options.isEmpty() -> words(R.string.settings_custom_arguments_none)
                    else -> join(options)
                }
                val label = words(R.string.settings_start_options)
                NshRow.Action(
                    id = row.actionId, label = label, value = text, expanded = nav.startOptionsOpen,
                    action = button(row.actionId, label) { nav.startOptionsOpen = !nav.startOptionsOpen },
                    presentation = NshActionPresentation.EXPAND,
                    dim = true.takeUnless { editable },
                )
            }
            SettingsRow.SKIP_TO_BNET -> toggle(
                row, R.string.settings_skip_to_bnet,
                words(R.string.settings_start_flag, "-skiptobnet", words(R.string.settings_skip_to_bnet_body)),
                launcher?.skipToBnet == true, editable,
            ) { changes.command(LauncherSettings.skipToBnet(it)) }
            SettingsRow.SOUND_IN_BACKGROUND -> toggle(
                row, R.string.settings_sound_in_background,
                words(R.string.settings_start_flag, "-sndbkg", words(R.string.settings_sound_in_background_body)),
                launcher?.soundInBackground == true, editable,
            ) { changes.command(LauncherSettings.soundInBackground(it)) }
            SettingsRow.CUSTOM_ARGUMENTS -> arguments(row, launcher?.customArguments) { nav.customArguments = true }
            SettingsRow.LAUNCHER_CUSTOM_ARGUMENTS -> arguments(row, launcher?.launcherCustomArguments) { nav.launcherCustomArguments = true }
            SettingsRow.LOOT_FILTERS -> open(
                row, R.string.settings_loot_filters,
                value = lootFilter ?: words(R.string.settings_loot_filters_none), description = words(R.string.settings_loot_filters_body),
                minHeight = 56,
            ) { nav.lootFilters = true }
            SettingsRow.ON_SCREEN_CONTROLS -> open(
                row, R.string.controls_edit_on_screen, description = words(R.string.controls_edit_on_screen_body), minHeight = 56, run = changes.editOnScreen,
            )
            SettingsRow.BUTTONS -> open(row, R.string.controls_section_buttons, description = words(R.string.settings_buttons_body), minHeight = 56, run = changes.buttons)
            SettingsRow.TOUCH -> choices(
                row, R.string.controls_touch, app.touchMode,
                listOf(TouchMode.TRACKPAD to R.string.controls_touch_trackpad, TouchMode.DIRECT to R.string.controls_touch_direct),
            ) { mode -> changes.app { it.copy(touchMode = mode) } }
            SettingsRow.POINTER_SPEED -> open(
                row, R.string.controls_pointer_speed_title, value = words(R.string.controls_factor, speedText(controls.pointerSpeed)),
                presentation = NshActionPresentation.INLINE,
            ) { nav.pointerSpeed = true }
            SettingsRow.CHORD -> choices(
                row, R.string.controls_chord, controls.chord,
                listOf(Chord.SELECT_START to R.string.controls_chord_select_start, Chord.THUMBS to R.string.controls_chord_thumbs),
                description = words(R.string.controls_chord_body), choose = changes.chord,
            )
            SettingsRow.ABOUT -> open(
                row, R.string.settings_about, value = words(R.string.about_version, BuildConfig.SHOWN_VERSION), minHeight = 56, run = changes.about,
            )
            SettingsRow.DETAILED_LOGGING -> toggle(
                row, R.string.settings_detailed_logging, words(R.string.settings_detailed_logging_body), app.detailedLogging,
            ) { value -> changes.app { it.copy(detailedLogging = value) } }
            SettingsRow.NOTIFICATIONS -> systemRow(
                row, R.string.settings_notifications, system.notificationsOff,
                if (system.notificationsOff) R.string.settings_notifications_off else R.string.settings_notifications_on,
                R.string.settings_notifications_open, changes.notifications,
            )
            SettingsRow.BATTERY -> systemRow(
                row, R.string.settings_battery, system.batteryRestricted,
                if (system.batteryRestricted) R.string.settings_battery_restricted else R.string.settings_battery_unrestricted,
                R.string.settings_battery_open, changes.battery,
            )
            SettingsRow.GAME_FOLDER, SettingsRow.SAVE_SYNC, SettingsRow.STORAGE,
            SettingsRow.APP_STATUS, SettingsRow.UPDATE_CHANNEL, SettingsRow.SAVE_LOGS -> null
        }
    }

    fun dialog(): NshDialog? = with(actions) {
        when {
            nav.resolutions -> {
                val custom = GameResolution.allowedCustom(width, height, app.customSize)
                val ownHelp = if (GameResolution.holdsOwnSize(width, height)) {
                    R.string.settings_resolution_game_size_body
                } else R.string.settings_resolution_full_body
                val options = buildList {
                    add(option("own", words(GameResolution.label(width, height, null)), words(ownHelp), custom == null) {
                        changes.app { it.copy(customSize = null) }
                        nav.resolutions = false
                    })
                    if (GameResolution.customOffered(width, height)) {
                        val customLabel = custom?.let { words(GameResolution.label(width, height, it)) }
                            ?: words(R.string.settings_resolution_custom_choice)
                        add(option("custom", customLabel, words(R.string.settings_resolution_custom_body), custom != null) {
                            nav.resolutions = false
                            nav.customSize = true
                        })
                    }
                }
                choiceDialog(R.string.settings_section_resolution, R.string.settings_resolution_body, options) { nav.resolutions = false }
            }
            nav.displays -> choiceDialog(
                R.string.settings_section_display,
                R.string.settings_display_body,
                GameDisplay.entries.map { value ->
                    option(value.name, words(value.title), words(value.body), app.gameDisplay == value) {
                        changes.app { it.copy(gameDisplay = value) }
                        nav.displays = false
                    }
                },
            ) { nav.displays = false }
            nav.profiles -> choiceDialog(
                R.string.settings_graphics_profile,
                R.string.settings_graphics_profile_body,
                GraphicsProfiles.choices(gpu).map { choice ->
                    option(choice.profile?.name ?: "automatic", words(choice.title), words(choice.body), app.graphicsProfile == choice.profile) {
                        changes.app { it.copy(graphicsProfile = choice.profile) }
                        nav.profiles = false
                    }
                },
            ) { nav.profiles = false }
            else -> null
        }
    }

    private fun open(
        row: SettingsRow,
        title: Int,
        value: String? = null,
        description: String? = null,
        enabled: Boolean = true,
        tone: NshTone? = null,
        minHeight: Int? = null,
        presentation: NshActionPresentation = NshActionPresentation.OPEN,
        notes: List<String> = emptyList(),
        run: () -> Unit,
    ): NshRow.Action = with(actions) {
        val label = words(title)
        NshRow.Action(
            id = row.actionId,
            action = button(row.actionId, label, enabled) {
                nav.opener = row
                run()
            },
            label = label,
            value = value,
            description = description,
            tone = tone,
            presentation = presentation,
            minHeight = minHeight,
            notes = notes,
        )
    }

    private fun program(row: SettingsRow, title: Int, note: Int, program: String?, default: String, run: () -> Unit): NshRow =
        with(actions) {
            val actual = program ?: default
            val custom = actual != default
            open(
                row, title, value = words(R.string.program_path, actual), description = words(note).takeIf { custom },
                enabled = editable, tone = NshTone.WARNING.takeIf { custom }, run = run,
            )
        }

    private fun arguments(row: SettingsRow, value: String?, run: () -> Unit): NshRow = with(actions) {
        open(
            row, R.string.settings_custom_arguments, value = value?.ifEmpty { null } ?: words(R.string.settings_custom_arguments_none),
            enabled = editable, run = run,
        )
    }

    private fun toggle(
        row: SettingsRow, title: Int, description: String, value: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit,
    ): NshRow.Toggle = with(actions) {
        val label = words(title)
        NshRow.Toggle(
            id = row.actionId, label = label, value = value, description = description,
            action = valueAction(row.actionId, label, enabled) { selected ->
                if (selected is Boolean && selected != value) change(selected)
            },
            prominent = true.takeIf { row == SettingsRow.DETAILED_LOGGING },
            indented = true.takeIf { row.inStartOptions },
        )
    }

    private fun <T : Enum<T>> choices(
        row: SettingsRow, title: Int, selected: T, values: List<Pair<T, Int>>, description: String? = null, choose: (T) -> Unit,
    ): NshRow.Choices = with(actions) {
        val label = words(title)
        NshRow.Choices(
            id = row.actionId, label = label, value = selected.name, description = description,
            options = values.map { (value, labelId) -> NshChoice(value.name, words(labelId)) },
            presentation = NshChoicesPresentation.SLIM,
            action = valueAction(row.actionId, label) { next ->
                values.firstOrNull { (value) -> value.name == next }?.first?.let(choose)
            },
        )
    }

    private fun systemRow(row: SettingsRow, title: Int, restricted: Boolean, status: Int, action: Int, run: () -> Unit) = with(actions) {
        NshRow.Action(
            id = row.actionId, label = words(title), description = words(status),
            tone = if (restricted) NshTone.WARNING else NshTone.SUCCESS,
            statusLabel = words(if (restricted) R.string.status_warning else R.string.status_ok),
            presentation = NshActionPresentation.INLINE_ACTION,
            action = button(row.actionId, words(action), run = run),
        )
    }

    private fun choiceDialog(title: Int, body: Int, rows: List<NshRow.Action>, close: () -> Unit): NshDialog = with(actions) {
        val done = button("picker.done", words(R.string.controls_picker_done), run = close)
        NshDialog(
            "settings.picker", words(title), message = words(body), rows = rows,
            actions = listOf(done), dismiss = done, presentation = NshDialogPresentation.PICKER,
        )
    }

    private fun option(id: String, title: String, description: String, selected: Boolean, run: () -> Unit): NshRow.Action {
        val optionId = "picker.$id"
        return NshRow.Action(optionId, actions.button(optionId, title, autofocus = selected, run = run), description = description, selected = selected)
    }

    private fun join(items: List<String>): String = items.reduce { start, next -> actions.words(R.string.settings_list_join, start, next) }
}

internal fun ScreenActions.rendererInfoRow(software: Boolean): NshRow.Text {
    val renderer = if (software) R.string.settings_renderer_direct_draw else R.string.settings_renderer_glide
    return NshRow.Text(
        SettingsRow.RENDERER.actionId,
        label = words(R.string.settings_renderer_value, words(renderer)),
        description = words(R.string.settings_renderer_set_by_gpu),
    )
}
