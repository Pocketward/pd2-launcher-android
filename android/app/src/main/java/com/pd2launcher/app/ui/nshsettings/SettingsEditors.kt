package com.pd2launcher.app.ui.nshsettings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.AppSettings
import com.pd2launcher.app.DeviceCheck
import com.pd2launcher.app.GameFilesProvider
import com.pd2launcher.app.LauncherSettings
import com.pd2launcher.app.PanelModes
import com.pd2launcher.app.R
import com.pd2launcher.app.SessionPaths
import com.pd2launcher.app.SessionService
import com.pd2launcher.app.control.Command
import com.pd2launcher.app.input.Controls
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshDialog
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.CustomSizeInput
import com.pd2launcher.app.ui.FrameRateInput
import com.pd2launcher.app.ui.PointerSpeedInput
import com.pd2launcher.app.ui.SettingsNav
import java.io.File

internal val SettingsNav.nativeEditor: Boolean
    get() = customSize || frameRates || pointerSpeed

/** The screen-mode picker measures actual panel timings. The numeric editors use
 * Android's number keyboard and controller stepping or paired-field navigation. */
@Composable
internal fun SettingsEditors(
    nav: SettingsNav,
    app: AppSettings,
    display: Pair<Int, Int>,
    panel: PanelModes,
    controls: Controls,
    saveControls: (Controls) -> Unit,
    onAppChange: ((AppSettings) -> AppSettings) -> Unit,
) {
    when {
        nav.customSize -> CustomSizeInput(app.customSize, display, { value -> onAppChange { it.copy(customSize = value) } }) {
            nav.customSize = false
        }
        nav.frameRates -> FrameRateInput(
            app.frameRate, panel, { value -> onAppChange { it.copy(frameRate = value) } },
            intro = stringResource(R.string.settings_frame_rate_body), measures = true,
        ) { nav.frameRates = false }
        nav.pointerSpeed -> PointerSpeedInput(controls.pointerSpeed, { saveControls(controls.copy(pointerSpeed = it)) }) {
            nav.pointerSpeed = false
        }
    }
}

@Composable
internal fun settingsTextEditor(
    actions: ScreenActions,
    nav: SettingsNav,
    launcher: LauncherSettings.View?,
    onCommand: (Command) -> Unit,
): NshDialog? {
    val setting = when {
        nav.customArguments -> SettingsTextSetting.GAME_ARGUMENTS
        nav.launcherCustomArguments -> SettingsTextSetting.LAUNCHER_ARGUMENTS
        nav.gameProgram -> SettingsTextSetting.GAME_PROGRAM
        nav.launcherProgram -> SettingsTextSetting.LAUNCHER_PROGRAM
        else -> null
    }
    val view = LocalView.current
    val editor = remember(setting) {
        setting?.let { SettingsTextEditor(it, deferKeyboard = !view.isInTouchMode) }
    } ?: return null
    val context = LocalContext.current
    return editor.dialog(
        actions, launcher,
        gameFolder = {
            GameFilesProvider.gameFolder(
                SessionPaths(DeviceCheck.dataDir(context)),
                SessionService.status.value.snapshot?.gameFolder?.path,
            )
        },
        onCommand = onCommand,
        dismiss = {
            when (setting) {
                SettingsTextSetting.GAME_ARGUMENTS -> nav.customArguments = false
                SettingsTextSetting.LAUNCHER_ARGUMENTS -> nav.launcherCustomArguments = false
                SettingsTextSetting.GAME_PROGRAM -> nav.gameProgram = false
                SettingsTextSetting.LAUNCHER_PROGRAM -> nav.launcherProgram = false
                null -> Unit
            }
        },
    )
}

internal enum class SettingsTextSetting(
    val id: String,
    val title: Int,
    val intro: Int,
    val current: (LauncherSettings.View) -> String,
    val command: (String) -> Command,
    val defaultProgram: String? = null,
    val programHelp: Int? = null,
) {
    GAME_ARGUMENTS(
        "game_arguments", R.string.settings_custom_arguments, R.string.settings_custom_arguments_intro,
        LauncherSettings.View::customArguments, LauncherSettings::customArguments,
    ),
    LAUNCHER_ARGUMENTS(
        "launcher_arguments", R.string.settings_custom_arguments, R.string.settings_launcher_custom_arguments_intro,
        LauncherSettings.View::launcherCustomArguments, LauncherSettings::launcherCustomArguments,
    ),
    GAME_PROGRAM(
        "game_program", R.string.settings_game_program, R.string.settings_game_program_intro,
        LauncherSettings.View::gameProgram, LauncherSettings::gameProgram,
        LauncherSettings.DEFAULT_GAME_PROGRAM, R.string.settings_game_program_help,
    ),
    LAUNCHER_PROGRAM(
        "launcher_program", R.string.settings_launcher_program, R.string.settings_launcher_program_intro,
        LauncherSettings.View::launcherProgram, LauncherSettings::launcherProgram,
        LauncherSettings.DEFAULT_LAUNCHER_PROGRAM, R.string.settings_launcher_program_help,
    ),
}

/** Owns resets and validation feedback. The embedded field retains its draft until
 * a reset or dismiss. Only a valid confirmation sends a settings command. */
internal class SettingsTextEditor(
    private val setting: SettingsTextSetting,
    private val deferKeyboard: Boolean,
) {
    private var draftRevision by mutableStateOf(0L)
    private var refusal by mutableStateOf<String?>(null)

    fun dialog(
        actions: ScreenActions,
        launcher: LauncherSettings.View?,
        gameFolder: () -> File?,
        onCommand: (Command) -> Unit,
        dismiss: () -> Unit,
    ): NshDialog {
        val editorId = "settings.editor.${setting.id}"
        val fieldId = "$editorId.text"
        val default = setting.defaultProgram
        val current = launcher?.let(setting.current) ?: default.orEmpty()
        val seed = if (draftRevision == 0L) current else default.orEmpty()
        val title = actions.words(setting.title)
        val cancel = actions.button("$editorId.cancel", actions.words(R.string.settings_frame_rate_cancel), run = dismiss)
        val reset = actions.button(
            "$editorId.reset",
            actions.words(if (default == null) R.string.settings_custom_arguments_clear else R.string.settings_program_default),
            kind = NshActionKind.LINK,
        ) {
            draftRevision++
            refusal = null
        }
        val save = actions.valueAction(
            "$editorId.save", actions.words(R.string.settings_frame_rate_ok),
            enabled = launcher?.editable == true, kind = NshActionKind.PRIMARY,
        ) { payload ->
            val typed = (payload as? Map<*, *>)?.get(fieldId) as? String ?: return@valueAction
            val accepted = validate(actions, typed, gameFolder) ?: return@valueAction
            if (accepted != current) onCommand(setting.command(accepted))
            dismiss()
        }.copy(fields = listOf(fieldId))

        val help = setting.programHelp?.let { actions.words(it) }
            ?: actions.words(R.string.settings_custom_arguments_help, LauncherSettings.CUSTOM_ARGUMENTS_MAX)
        return NshDialog(
            id = editorId,
            title = title,
            message = if (default == null) actions.words(setting.intro) else actions.words(setting.intro, default),
            rows = listOf(
                NshRow.Input(
                    id = fieldId,
                    label = if (default == null) actions.words(R.string.settings_start_options) else title,
                    value = seed,
                    placeholder = default ?: actions.words(R.string.settings_custom_arguments_none),
                    draftRevision = draftRevision,
                    deferKeyboard = deferKeyboard,
                    prefix = if (default != null) actions.words(R.string.program_folder) else null,
                    maxLength = if (default == null) LauncherSettings.CUSTOM_ARGUMENTS_MAX else LauncherSettings.PROGRAM_PATH_MAX,
                ),
                NshRow.Text(
                    id = "$editorId.help",
                    value = refusal ?: help,
                    tone = NshTone.WARNING.takeIf { refusal != null },
                ),
            ),
            actions = listOf(reset, cancel, save),
            dismiss = cancel,
        )
    }

    private fun validate(actions: ScreenActions, typed: String, gameFolder: () -> File?): String? {
        if (setting.defaultProgram == null) {
            return LauncherSettings.typedCustomArguments(typed) ?: reject(
                actions.words(R.string.settings_custom_arguments_wrong, LauncherSettings.CUSTOM_ARGUMENTS_MAX),
            )
        }
        val reason = when (val program = LauncherSettings.typedProgramPath(typed)) {
            is LauncherSettings.TypedProgram.Refused -> program.reason
            is LauncherSettings.TypedProgram.Path -> {
                if (!LauncherSettings.programMissing(gameFolder(), program.path)) return program.path
                LauncherSettings.PROGRAM_MISSING
            }
        }
        return reject(actions.words(LauncherSettings.programPathProblem(reason), LauncherSettings.PROGRAM_PATH_MAX))
    }

    private fun reject(message: String): Nothing? {
        refusal = message
        return null
    }
}
