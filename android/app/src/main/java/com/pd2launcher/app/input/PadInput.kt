package com.pd2launcher.app.input

import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

/**
 * The controller's axes as its layout reads them from a motion event ([AxisTable]): sticks -1..1
 * with down positive, triggers 0..1, the hat -1..1 (`AXIS_HAT_X`/`AXIS_HAT_Y`). Which Android
 * axes give the right stick and the triggers depends on the table (Z/RZ and
 * LTRIGGER|BRAKE/RTRIGGER|GAS, or RX/RY and Z/RZ).
 */
data class PadAxes(
    val lx: Float = 0f,
    val ly: Float = 0f,
    val rx: Float = 0f,
    val ry: Float = 0f,
    val leftTrigger: Float = 0f,
    val rightTrigger: Float = 0f,
    val hatX: Float = 0f,
    val hatY: Float = 0f,
)

/**
 * The controller in the Game view. Normally it is the game's XInput pad: every change goes to
 * [pad] (the gamepad file). The chord ([Controls.chord],
 * Select + Start by default) pressed briefly switches to **mouse mode** and back: the game then
 * sees a neutral, still connected pad, and the controller drives X through [relay]: the sticks
 * move the pointer ([tick]) and the buttons do what [Controls.mouseMode] binds them to (by
 * default A or L2 the left button, B or R2 the right one, X Enter, Y Alt, the d-pad the arrow
 * keys, Start Escape, Select Tab, L1/R1 the wheel). The chord held for [MENU_HOLD] calls
 * [onMenu] instead (the overlay menu); the mode switches when the chord is let go. In pad mode
 * a button may be bound to an X key or mouse button too ([Controls.padMode]).
 *
 * The chord's buttons are buttons of their own too: bound to the pad, the game sees one only once
 * it has been held alone for [CHORD_WINDOW] (let go sooner, it shows as a press that long), so
 * the first button of a chord formed within that time never reaches the game; the game sees it
 * until the chord forms. Bound to a key or mouse button, they act once when released without
 * having been part of the chord.
 *
 * [pointerScale]: the X screen's width over the game's own 1068 columns, which the pointer's speed
 * follows, so the pointer crosses the picture in the same time on every X screen. [onMode] hears
 * each change of mode, from the chord or from [useMouseMode] (the in-game Controls screen).
 */
class PadInput(
    private val pad: (PadState) -> Unit,
    private val relay: (List<RelayEvent>) -> Unit,
    private val onMenu: () -> Unit = {},
    controls: Controls = Controls(),
    private val pointerScale: Float = 1f,
    private val onMode: (mouse: Boolean) -> Unit = {},
) {
    /** The bindings in use; a change applies at once (what the old ones held is released). */
    var controls: Controls = controls
        set(value) {
            if (value == field) return
            if (value.chord != field.chord) resetChord()
            field = value
            val out = ArrayList<RelayEvent>()
            update(out)
            flush(out)
        }

    var mouseMode = false
        private set

    /**
     * Mouse mode on ([on]) or off, as the chord pressed briefly switches it (the in-game Controls
     * screen's Use pad mode and Use mouse mode): what the old mode held is released at once, and a
     * chord in progress is forgotten (its release would switch back).
     */
    fun useMouseMode(on: Boolean) {
        if (on == mouseMode) return
        resetChord()
        toggle()
        val out = ArrayList<RelayEvent>()
        update(out)
        flush(out)
        onMode(mouseMode)
    }

    private class KeyPress(val downTime: Long?)

    private class PhysicalPad {
        val held = HashMap<PadButton, KeyPress>()
        var axes = PadAxes()
        var chordFormed = false
        var chordHeld = Duration.ZERO
        var chordMenu = false
        val inChord = HashSet<PadButton>()
        val heldBack = HashMap<PadButton, Duration>()
        val tapped = HashMap<PadButton, Duration>()

        fun resetChord() {
            chordFormed = false
            chordMenu = false
            inChord.clear()
            heldBack.clear()
            tapped.clear()
        }
    }

    private val physical = linkedMapOf<Int, PhysicalPad>()
    private var sent: PadState? = null
    private var virtual = PadState.NEUTRAL
    // The scripted controller's buttons and axes (debug builds' pad injector; [onScripted]).
    private var scriptedButtons = emptySet<PadButton>()
    private var scriptedAxes = PadAxes()

    // What is pressed in X, so a change of mode or binding releases it.
    private var active = emptySet<PadButton>()
    private val buttonsDown = HashSet<Int>()
    private val keysDown = HashSet<Int>()
    private var restX = 0.0
    private var restY = 0.0

    /**
     * A controller key; returns false for a key this class does not map (the caller still
     * consumes every key from a gamepad, so none reaches Android's Back).
     */
    fun onKey(deviceId: Int, keyCode: Int, down: Boolean, downTime: Long? = null): Boolean {
        val button = PadButton.of(keyCode) ?: return false
        val source = physical[deviceId] ?: if (down) PhysicalPad().also { physical[deviceId] = it } else return true
        val previous = source.held[button]
        val previousTime = previous?.downTime
        if (down) {
            if (previous == null || (downTime != null && (previousTime == null || downTime > previousTime))) {
                source.held[button] = KeyPress(downTime)
            }
        } else {
            if (downTime != null && previousTime != null && downTime != previousTime) return true
            source.held.remove(button)
        }
        val mode = mouseMode
        val out = ArrayList<RelayEvent>()
        val was = previous != null
        val chord = controls.chord
        if (button == chord.first || button == chord.second) {
            val other = if (button == chord.first) chord.second else chord.first
            if (down && !was && other in source.held) {
                source.chordFormed = true
                source.chordHeld = Duration.ZERO
                source.chordMenu = false
                source.inChord += button
                source.inChord += other
                source.heldBack.remove(other)
            } else if (down && !was && controls.action(button, mouseMode) == PadAction.Pad) {
                source.heldBack[button] = Duration.ZERO
            } else if (!down && was) {
                if (source.heldBack.remove(button) != null) source.tapped[button] = Duration.ZERO
                if (source.chordFormed) {
                    source.chordFormed = false
                    if (!source.chordMenu) toggle()
                } else if (button !in source.inChord) {
                    tapAction(controls.action(button, mouseMode), out)
                }
                source.inChord -= button
            }
        }
        update(out)
        flush(out)
        // Heard once the switch is done: X and the game's pad already follow the new mode.
        if (mouseMode != mode) onMode(mouseMode)
        return true
    }

    /** A canceled key resets its device only if the original press is still held. */
    internal fun cancelKey(deviceId: Int, mappedKeyCode: Int, downTime: Long) {
        captureKeyRelease(deviceId, mappedKeyCode, downTime)?.invoke(true)
    }

    /** A release forwarded by an editor can finish only the original physical button press. */
    internal fun captureKeyRelease(deviceId: Int, mappedKeyCode: Int, downTime: Long): ((canceled: Boolean) -> Boolean)? {
        val button = PadButton.of(mappedKeyCode) ?: return null
        val press = physical[deviceId]?.held?.get(button)?.takeIf { it.downTime == downTime } ?: return null
        return { canceled ->
            if (physical[deviceId]?.held?.get(button) !== press) {
                false
            } else if (canceled) {
                removeDevice(deviceId)
                true
            } else {
                onKey(deviceId, mappedKeyCode, down = false, downTime = downTime)
            }
        }
    }

    /**
     * The on-screen virtual controller's state, merged into what the game's pad shows (in either
     * mode): buttons and triggers add up, and its sticks count while the real ones rest.
     */
    fun onVirtual(state: PadState) {
        virtual = state
        flush(emptyList())
    }

    /**
     * The scripted controller's state (debug builds: the pad injector, [ScriptedPad]): a second
     * real controller beside this one, in both modes. Its [buttons] act as held, in pad mode on
     * the game's pad and in mouse mode as [Controls.mouseMode] binds them, with none of the
     * chord's timing (Select and Start act as plain buttons; the injector switches the mode
     * with [useMouseMode]). Its sticks count while the real ones rest, in mouse mode on the
     * pointer ([tick]); its triggers count as the larger of the two. [releaseAll] keeps it: it
     * lets go when it is sent with nothing held.
     */
    fun onScripted(buttons: Set<PadButton>, axes: PadAxes) {
        scriptedButtons = buttons
        scriptedAxes = axes
        val out = ArrayList<RelayEvent>()
        update(out)
        flush(out)
    }

    /** New axis values from a joystick motion event. */
    fun onAxes(deviceId: Int, next: PadAxes) {
        physical.getOrPut(deviceId) { PhysicalPad() }.axes = next
        val out = ArrayList<RelayEvent>()
        update(out)
        flush(out)
    }

    /**
     * Call once per display frame with the time since the last one: a chord button held back
     * long enough shows (and a tap of one ends); the chord held long enough opens the menu; in
     * mouse mode the sticks move the pointer for [elapsed] of deflection (the left stick fast,
     * the right one slow, for aiming at small targets), times [Controls.pointerSpeed].
     */
    fun tick(elapsed: Duration) {
        if (!elapsed.isPositive()) return
        var changed = false
        var openMenu = false
        for (source in physical.values) {
            changed = age(source.heldBack, elapsed) or age(source.tapped, elapsed) or changed
            if (source.chordFormed && !source.chordMenu) {
                source.chordHeld += elapsed
                if (source.chordHeld >= MENU_HOLD) {
                    source.chordMenu = true
                    openMenu = true
                }
            }
        }
        if (changed) {
            val out = ArrayList<RelayEvent>()
            update(out)
            flush(out)
        }
        if (openMenu) onMenu()
        if (!mouseMode) return
        val axes = axesNow()
        val seconds = elapsed.toDouble(DurationUnit.SECONDS)
        val factor = controls.pointerSpeed * pointerScale
        val (lx, ly) = speed(axes.lx, axes.ly, PointerSpeed.FAST_PIXELS_PER_SECOND * factor)
        val (rx, ry) = speed(axes.rx, axes.ry, PointerSpeed.SLOW_PIXELS_PER_SECOND * factor)
        restX += (lx + rx) * seconds
        restY += (ly + ry) * seconds
        // X moves in whole pixels. Carry the rounding error into the next tick.
        val dx = restX.roundToInt()
        val dy = restY.roundToInt()
        restX -= dx
        restY -= dy
        if (dx != 0 || dy != 0) relay(listOf(RelayEvent.Relative(dx, dy)))
    }

    /**
     * Whether [tick] has work to do: a chord button held back or the tap of one showing, the chord
     * held toward the menu, or in mouse mode a stick out of its dead zone. While it has none, the
     * Game view runs no display-frame clock for it (each display frame woke the main thread).
     */
    val ticking: Boolean
        get() = physical.values.any {
            it.heldBack.isNotEmpty() || it.tapped.isNotEmpty() || (it.chordFormed && !it.chordMenu)
        } ||
            (mouseMode && axesNow().let { deflected(it.lx, it.ly) || deflected(it.rx, it.ry) })

    /**
     * Lets go of the controller (an overlay layer opened): its buttons and sticks go neutral, X
     * keys and buttons are released, a chord in progress is forgotten. Buttons still held count
     * again once pressed anew. The on-screen controls' share ([onVirtual]) stays: they play on
     * beside the in-game menu, and let go themselves when they hide; so does the scripted
     * controller's ([onScripted]), which the Game view lets go itself.
     */
    fun releaseAll() {
        physical.clear()
        val out = ArrayList<RelayEvent>()
        update(out)
        flush(out)
    }

    /** A removed or cancelled device releases only its own physical input, without completing a chord. */
    fun removeDevice(deviceId: Int) {
        if (physical.remove(deviceId) == null) return
        val out = ArrayList<RelayEvent>()
        update(out)
        flush(out)
    }

    /**
     * A cancelled motion of [deviceId] (focus lost, the device reset): its sticks, triggers and
     * hat rest, as the game would keep their last values; its buttons stay as they are (their own
     * key events let go of them), and so does every other device's input.
     */
    fun resetAxes(deviceId: Int) {
        val source = physical[deviceId] ?: return
        if (source.axes == AT_REST) return
        source.axes = AT_REST
        val out = ArrayList<RelayEvent>()
        update(out)
        flush(out)
    }

    private fun resetChord() = physical.values.forEach { it.resetChord() }

    /** Adds [elapsed] to each of [waits]; removes those that reached [CHORD_WINDOW] and says whether any did. */
    private fun age(waits: MutableMap<PadButton, Duration>, elapsed: Duration): Boolean {
        val before = waits.size
        waits.replaceAll { _, waited -> waited + elapsed }
        waits.values.removeAll { it >= CHORD_WINDOW }
        return waits.size != before
    }

    private fun toggle() {
        mouseMode = !mouseMode
        restX = 0.0
        restY = 0.0
    }

    private fun axesNow(): PadAxes {
        val axes = physical.values.fold(AT_REST) { axes, source -> combine(axes, source.axes) }
        return if (scriptedAxes == AT_REST) axes else combine(axes, scriptedAxes)
    }

    private fun pressed(source: PhysicalPad): Set<PadButton> = buildSet {
        val axes = source.axes
        addAll(source.held.keys)
        if (axes.leftTrigger >= TRIGGER_PRESSED) add(PadButton.L2)
        if (axes.rightTrigger >= TRIGGER_PRESSED) add(PadButton.R2)
        if (axes.hatX <= -HAT_PRESSED) add(PadButton.LEFT)
        if (axes.hatX >= HAT_PRESSED) add(PadButton.RIGHT)
        if (axes.hatY <= -HAT_PRESSED) add(PadButton.UP)
        if (axes.hatY >= HAT_PRESSED) add(PadButton.DOWN)
    }

    /**
     * The pressed buttons that act while held: not chord buttons in a chord or still held back,
     * nor ones that act on release; and a held-back chord button's tap while it shows; and every
     * button of the scripted controller.
     */
    private fun holding(): Set<PadButton> {
        val chord = controls.chord
        return buildSet {
            for (source in physical.values) {
                (pressed(source) + source.tapped.keys).filterTo(this) { button ->
                    val chordButton = button == chord.first || button == chord.second
                    button !in source.inChord && button !in source.heldBack &&
                        (!chordButton || controls.action(button, mouseMode) == PadAction.Pad)
                }
            }
            addAll(scriptedButtons)
            if (scriptedAxes.leftTrigger >= TRIGGER_PRESSED) add(PadButton.L2)
            if (scriptedAxes.rightTrigger >= TRIGGER_PRESSED) add(PadButton.R2)
        }
    }

    /** Brings X's keys and buttons in line with what is held now; a new press of a wheel binding clicks. */
    private fun update(out: MutableList<RelayEvent>) {
        val now = holding()
        val keys = HashSet<Int>()
        val buttons = HashSet<Int>()
        for (button in now) {
            when (val action = controls.action(button, mouseMode)) {
                is PadAction.Key -> keys += action.keysym
                is PadAction.Mouse -> if (action.button == RelayEvent.WHEEL_UP || action.button == RelayEvent.WHEEL_DOWN) {
                    if (button !in active) wheel(action.button, out)
                } else {
                    buttons += action.button
                }
                PadAction.Pad, PadAction.None -> Unit
            }
        }
        active = now
        (keysDown - keys).forEach { out += RelayEvent.Key(it, false) }
        (buttonsDown - buttons).forEach { out += RelayEvent.Button(it, false) }
        (keys - keysDown).forEach { out += RelayEvent.Key(it, true) }
        (buttons - buttonsDown).forEach { out += RelayEvent.Button(it, true) }
        keysDown.retainAll(keys)
        keysDown.addAll(keys)
        buttonsDown.retainAll(buttons)
        buttonsDown.addAll(buttons)
    }

    /** A chord button released on its own: its key or mouse button once. */
    private fun tapAction(action: PadAction, out: MutableList<RelayEvent>) {
        when (action) {
            is PadAction.Key -> if (action.keysym !in keysDown) {
                out += RelayEvent.Key(action.keysym, true)
                out += RelayEvent.Key(action.keysym, false)
            }
            is PadAction.Mouse -> wheel(action.button, out)
            PadAction.Pad, PadAction.None -> Unit
        }
    }

    private fun wheel(button: Int, out: MutableList<RelayEvent>) {
        out += RelayEvent.Button(button, true)
        out += RelayEvent.Button(button, false)
    }

    /** The pad state the game should see now: the real controller's, merged with the virtual one. */
    fun padState(): PadState = merge(if (mouseMode) PadState.NEUTRAL else realState(), virtual)

    private fun realState(): PadState {
        var buttons = 0
        for (button in holding()) {
            if (controls.action(button, mouse = false) == PadAction.Pad) buttons = buttons or button.bit
        }
        val axes = axesNow()
        fun triggerOf(button: PadButton, value: Float): Int = when {
            controls.action(button, mouse = false) != PadAction.Pad -> 0
            physical.values.any { button in it.held } || button in scriptedButtons -> 255
            else -> trigger(value)
        }
        return PadState(
            buttons = buttons,
            leftTrigger = triggerOf(PadButton.L2, axes.leftTrigger),
            rightTrigger = triggerOf(PadButton.R2, axes.rightTrigger),
            lx = thumb(axes.lx),
            ly = thumb(-axes.ly),
            rx = thumb(axes.rx),
            ry = thumb(-axes.ry),
        )
    }

    private fun flush(out: List<RelayEvent>) {
        if (out.isNotEmpty()) relay(out)
        val state = padState()
        if (state != sent) {
            sent = state
            pad(state)
        }
    }

    companion object {
        const val DEAD_ZONE = 0.15f
        const val TRIGGER_PRESSED = 0.5f
        const val HAT_PRESSED = 0.5f

        /** How long the chord is held to open the overlay menu rather than switch mouse mode. */
        val MENU_HOLD = 600.milliseconds

        /**
         * How long a pad-bound chord button is held alone before the game sees it: time for its
         * partner to come, as a chord pressed by a person forms within a few dozen milliseconds.
         */
        val CHORD_WINDOW = 60.milliseconds

        private val AT_REST = PadAxes()

        /** A stick at rest, in XInput thumb units: inside the dead zone. */
        private val REST = (DEAD_ZONE * Short.MAX_VALUE).toInt()

        /** Buttons and triggers of both; each stick from the real pad unless it rests, then the virtual one's. */
        fun merge(real: PadState, virtual: PadState): PadState {
            val leftReal = hypot(real.lx.toFloat(), real.ly.toFloat()) > REST
            val rightReal = hypot(real.rx.toFloat(), real.ry.toFloat()) > REST
            return PadState(
                buttons = real.buttons or virtual.buttons,
                leftTrigger = maxOf(real.leftTrigger, virtual.leftTrigger),
                rightTrigger = maxOf(real.rightTrigger, virtual.rightTrigger),
                lx = if (leftReal) real.lx else virtual.lx,
                ly = if (leftReal) real.ly else virtual.ly,
                rx = if (rightReal) real.rx else virtual.rx,
                ry = if (rightReal) real.ry else virtual.ry,
            )
        }

        /**
         * The real controller's [real] axes with the scripted one's [scripted]: each stick the
         * scripted one's where it is out of the centre and the real one rests (inside
         * [DEAD_ZONE]), else the real one's; the larger of the triggers; the real hat.
         */
        fun combine(real: PadAxes, scripted: PadAxes): PadAxes {
            val left = !deflected(real.lx, real.ly) && (scripted.lx != 0f || scripted.ly != 0f)
            val right = !deflected(real.rx, real.ry) && (scripted.rx != 0f || scripted.ry != 0f)
            return real.copy(
                lx = if (left) scripted.lx else real.lx,
                ly = if (left) scripted.ly else real.ly,
                rx = if (right) scripted.rx else real.rx,
                ry = if (right) scripted.ry else real.ry,
                leftTrigger = maxOf(real.leftTrigger, scripted.leftTrigger),
                rightTrigger = maxOf(real.rightTrigger, scripted.rightTrigger),
            )
        }

        /** An Android stick axis (-1..1) as an XInput thumb value. */
        fun thumb(value: Float): Int = (value.coerceIn(-1f, 1f) * Short.MAX_VALUE).roundToInt()

        /** An Android trigger axis (0..1) as an XInput trigger value. */
        fun trigger(value: Float): Int = (value.coerceIn(0f, 1f) * 255).roundToInt()

        /** Whether a stick is out of its dead zone, where [speed] moves the pointer. */
        private fun deflected(x: Float, y: Float): Boolean = hypot(x, y).coerceAtMost(1f) > DEAD_ZONE

        /** Pointer speed for a stick: zero inside the dead zone, then growing with the square. */
        private fun speed(x: Float, y: Float, max: Float): Pair<Float, Float> {
            val magnitude = hypot(x, y).coerceAtMost(1f)
            if (magnitude <= DEAD_ZONE) return 0f to 0f
            val scaled = (magnitude - DEAD_ZONE) / (1f - DEAD_ZONE)
            val factor = max * scaled * scaled / magnitude
            return x * factor to y * factor
        }
    }
}
