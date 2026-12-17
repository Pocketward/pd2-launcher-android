package com.pd2launcher.app.ui.nshrepair

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pd2launcher.app.R
import com.pd2launcher.app.input.Chord
import com.pd2launcher.app.input.Controls
import com.pd2launcher.app.input.PadAction
import com.pd2launcher.app.input.PadButton
import com.pd2launcher.app.input.TouchMode
import com.pd2launcher.app.nsh.NshChoice
import com.pd2launcher.app.nsh.NshControls
import com.pd2launcher.app.nsh.NshDialog
import com.pd2launcher.app.nsh.NshDialogPresentation
import com.pd2launcher.app.nsh.NshFocus
import com.pd2launcher.app.nsh.NshLayout
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.Cluster
import com.pd2launcher.app.ui.ControlsScreenSize
import com.pd2launcher.app.ui.PointerSpeedInput
import com.pd2launcher.app.ui.Type
import com.pd2launcher.app.ui.actionLine
import com.pd2launcher.app.ui.actionName
import com.pd2launcher.app.ui.buttonCap
import com.pd2launcher.app.ui.choiceCap
import com.pd2launcher.app.ui.generalChoices
import com.pd2launcher.app.ui.keyChoices
import com.pd2launcher.app.ui.nshflow.FlowActions
import com.pd2launcher.app.ui.nshflow.FlowSurface
import com.pd2launcher.app.ui.speedText

private const val POINTER_SPEED = "pointer-speed"

private sealed interface ControlsDialog {
    data class Binding(val button: PadButton) : ControlsDialog
    data object PointerSpeed : ControlsDialog
}

/** Settings → Controls → Buttons. Bindings and touch settings share the game's existing stores. */
@Composable
internal fun LauncherControlsScreen(
    controls: Controls,
    save: (Controls) -> Unit,
    touch: TouchMode,
    onTouch: (TouchMode) -> Unit,
    onClose: () -> Unit,
    onEditOnScreen: () -> Unit,
) {
    var mouse by remember { mutableStateOf(false) }
    var popup by remember { mutableStateOf<ControlsDialog?>(null) }
    var focus by remember { mutableStateOf<NshFocus?>(null) }
    var focusRevision by remember { mutableLongStateOf(0L) }
    val closePopup = {
        when (val active = popup) {
            is ControlsDialog.Binding -> focus = NshFocus(bindingId(active.button), ++focusRevision)
            ControlsDialog.PointerSpeed -> focus = NshFocus(POINTER_SPEED, ++focusRevision)
            null -> Unit
        }
        popup = null
    }
    val back = { if (popup == null) onClose() else closePopup() }
    val actions = FlowActions()
    val nativeSpeedInput = popup == ControlsDialog.PointerSpeed
    val lines = PadButton.entries.associateWith { actionLine(controls.action(it, mouse)) }
    val options = controlsOptions(
        actions, controls, mouse, touch, { mouse = it }, onTouch,
        onPointerSpeed = { popup = ControlsDialog.PointerSpeed }, onEditOnScreen = onEditOnScreen,
    )
    val geometry = controlsGeometry(options, lines.values.toList())
    val close = actions.action("back", stringResource(R.string.game_menu_close), onClick = back)
    FlowSurface(
        NshScreen(
            id = "launcher-controls",
            layout = NshLayout.REPAIR,
            title = stringResource(R.string.controls_title),
            back = close,
            controls = geometry,
            sections = buildList {
                add(options)
                addAll(Cluster.entries.map { cluster ->
                    NshSection("bindings-${cluster.name.lowercase()}", title = stringResource(cluster.label), rows = cluster.buttons.map { button ->
                        val label = buttonLabel(button)
                        NshRow.Action(
                            id = bindingId(button), label = label,
                            value = lines.getValue(button), cap = buttonCap(button),
                            tone = if (controls.isDefault(button, mouse)) null else NshTone.INFO,
                            action = actions.action(bindingId(button), label, onClick = {
                                focus = null
                                popup = ControlsDialog.Binding(button)
                            }),
                        )
                    })
                })
            },
            dialog = (popup as? ControlsDialog.Binding)?.let { binding ->
                bindingDialog(actions, controls, binding.button, mouse, closePopup) { chosen ->
                    if (popup == binding) {
                        closePopup()
                        save(controls.bind(binding.button, mouse, chosen))
                    }
                }
            },
            focus = focus,
        ),
        actions = actions,
        onBack = back,
        enabled = !nativeSpeedInput,
    )
    if (nativeSpeedInput) {
        PointerSpeedInput(controls.pointerSpeed, { save(controls.copy(pointerSpeed = it)) }, closePopup)
    }
}

@Composable
private fun controlsOptions(
    actions: FlowActions,
    controls: Controls,
    mouse: Boolean,
    touch: TouchMode,
    onMode: (Boolean) -> Unit,
    onTouch: (TouchMode) -> Unit,
    onPointerSpeed: () -> Unit,
    onEditOnScreen: () -> Unit,
): NshSection {
    val modeTitle = stringResource(R.string.controls_section_buttons)
    val speedTitle = stringResource(R.string.controls_pointer_speed_title)
    val touchTitle = stringResource(R.string.controls_touch)
    val edit = stringResource(R.string.controls_edit_layout)
    val chord = stringResource(when (controls.chord) {
        Chord.SELECT_START -> R.string.controls_chord_select_start
        Chord.THUMBS -> R.string.controls_chord_thumbs
    })
    return NshSection("control-options", title = modeTitle, rows = listOf(
        NshRow.Action(
            id = "controller-mode-pad", selected = !mouse, description = modeDescription(false),
            action = actions.action("controller-mode-pad", modeLabel(false), autofocus = !mouse) { onMode(false) },
        ),
        NshRow.Action(
            id = "controller-mode-mouse", selected = mouse, description = modeDescription(true),
            action = actions.action("controller-mode-mouse", modeLabel(true)) { onMode(true) },
        ),
        NshRow.Text(id = "controller-chord", description = stringResource(R.string.controls_panel_chord, chord)),
        NshRow.Action(
            id = POINTER_SPEED,
            label = speedTitle,
            value = stringResource(R.string.controls_factor, speedText(controls.pointerSpeed)),
            action = actions.action(POINTER_SPEED, speedTitle, onClick = onPointerSpeed),
        ),
        NshRow.Choices(
            id = "controller-touch", label = touchTitle, value = touch.name,
            options = TouchMode.entries.map { mode -> NshChoice(mode.name, stringResource(when (mode) {
                TouchMode.TRACKPAD -> R.string.controls_touch_trackpad
                TouchMode.DIRECT -> R.string.controls_touch_direct
            })) },
            action = actions.choose("controller-touch", touchTitle, enabled = true) { id ->
                TouchMode.entries.firstOrNull { it.name == id }?.let(onTouch)
            },
        ),
        NshRow.Action(id = "edit-layout", action = actions.action("edit-layout", edit, onClick = onEditOnScreen)),
    ))
}

@Composable
private fun bindingDialog(
    actions: FlowActions,
    controls: Controls,
    button: PadButton,
    mouse: Boolean,
    onClose: () -> Unit,
    onPick: (PadAction) -> Unit,
): NshDialog {
    val current = controls.action(button, mouse)
    val general = generalChoices(mouse)
    val keys = keyChoices
    val first = current.takeIf { it in general || it in keys } ?: general.first()
    val done = actions.action("binding-done", stringResource(R.string.controls_picker_done), onClick = onClose)
    val rows = buildList {
        val groups = listOf("general" to general, "keys" to keys)
        for ((group, choices) in groups) {
            val title = if (group == "general") R.string.controls_picker_general else R.string.controls_picker_keys
            add(NshRow.Text("choice-group-$group", label = stringResource(title)))
            for (choice in choices) {
                val id = "bind-${button.name}-${choice.encode()}"
                val name = actionName(choice)
                val cap = choiceCap(choice)
                val label = if (cap == null) name else "$cap · $name"
                add(NshRow.Action(
                    id = id, label = name, cap = cap, selected = choice == current,
                    action = actions.action(id, label, autofocus = choice == first, onClick = { onPick(choice) }),
                ))
            }
        }
    }
    return NshDialog(
        id = "binding-picker-${button.name}", title = button.label, message = modeLabel(mouse),
        rows = rows, actions = listOf(done), dismiss = done,
        cap = buttonCap(button), presentation = NshDialogPresentation.PICKER,
    )
}

private fun bindingId(button: PadButton): String = "controller-binding-${button.name}"

@Composable
private fun modeLabel(mouse: Boolean): String = stringResource(if (mouse) R.string.controls_mouse_mode else R.string.controls_pad_mode)

@Composable
private fun buttonLabel(button: PadButton): String = when (button) {
    PadButton.UP -> stringResource(R.string.controls_key_arrow_up)
    PadButton.DOWN -> stringResource(R.string.controls_key_arrow_down)
    PadButton.LEFT -> stringResource(R.string.controls_key_arrow_left)
    PadButton.RIGHT -> stringResource(R.string.controls_key_arrow_right)
    else -> button.label
}

@Composable
private fun modeDescription(mouse: Boolean): String =
    stringResource(if (mouse) R.string.controls_mouse_mode_body else R.string.controls_pad_mode_body)

/** Measure the native fonts before NSH lays out the two panes, including the user's font scale. */
@Composable
private fun controlsGeometry(options: NshSection, lines: List<String>): NshControls {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(options, lines, measurer, density) {
        with(density) {
            fun textWidth(text: String, style: TextStyle): Dp =
                measurer.measure(text, style, maxLines = 1, softWrap = false).size.width.toDp()

            fun wordWidth(text: String, style: TextStyle): Dp =
                text.split(' ').filter(String::isNotEmpty).maxOfOrNull { textWidth(it, style) } ?: 0.dp

            val actions = options.rows.filterIsInstance<NshRow.Action>()
            val modes = actions.filter { it.id.startsWith("controller-mode-") }
            val chord = options.rows.filterIsInstance<NshRow.Text>().single().description.orEmpty()
            val touch = options.rows.filterIsInstance<NshRow.Choices>().single()
            val modeWidth = modes.maxOf { row ->
                val weight = if (row.selected) FontWeight.SemiBold else FontWeight.Medium
                textWidth(row.action.label, Type.Body.copy(fontWeight = weight))
            } + 24.dp
            val linkWidth = actions.filterNot(modes::contains).maxOf { row ->
                val name = wordWidth(row.action.label, Type.Body)
                val value = row.value?.let { textWidth(it, Type.Body) + 12.dp } ?: 0.dp
                name + value + 55.dp
            }
            val touchWidth = wordWidth(touch.label.orEmpty(), Type.Body) + touch.options.fold(37.dp) { width, option ->
                val weight = FontWeight.SemiBold.takeIf { option.id == touch.value }
                width + maxOf(48.dp, textWidth(option.label, Type.Hint.copy(fontWeight = weight)) + 16.dp)
            }
            val leftWidth = maxOf(ControlsScreenSize.NAV_WIDTH, modeWidth, linkWidth, touchWidth)
            val hintConstraints = Constraints(maxWidth = (leftWidth - ControlsScreenSize.TEXT_SIDE * 2).roundToPx())
            fun hintHeight(text: String): Dp = measurer.measure(text, Type.Hint, constraints = hintConstraints).size.height.toDp()
            val hintHeight = modes.maxOf { hintHeight(it.description.orEmpty()) } + hintHeight(chord) + ControlsScreenSize.TEXT_GAP

            val word = lines.maxOf { wordWidth(it, Type.Hint) }
            val cap = PadButton.entries.maxOf { textWidth(buttonCap(it), Type.Glyph) }
            val capWidth = maxOf(ControlsScreenSize.CAP_MIN, cap + ControlsScreenSize.CAP_PADDING)
            val bindingWidth = ControlsScreenSize.ROW_START + capWidth + ControlsScreenSize.ROW_GAP * 2 +
                word + ControlsScreenSize.CHEVRON + ControlsScreenSize.ROW_END
            NshControls(leftWidth.value.toDouble(), bindingWidth.value.toDouble(), hintHeight.value.toDouble())
        }
    }
}
