package com.pd2launcher.app

import com.pd2launcher.app.input.GameKeyboard
import com.pd2launcher.app.input.GamepadFile
import com.pd2launcher.app.input.PadState
import com.pd2launcher.app.input.RelayDelivery
import com.pd2launcher.app.input.RelayEvent
import java.util.concurrent.atomic.AtomicBoolean

/** The game environment's input, shared by views that take turns showing it. */
class GameInput internal constructor(
    private val delivery: RelayDelivery,
    private val gamepad: GamepadFile,
) {
    private val active = AtomicBoolean(true)
    private var view: ViewOwner? = null

    private class ViewOwner(val owner: Any, val onDisplaced: () -> Unit)

    internal val keyboard = GameKeyboard()
    internal val isOpen: Boolean get() = active.get()
    internal val isRelayOpen: Boolean get() = isOpen && delivery.isOpen

    /** On the main thread. The outgoing view releases input before the new view can send it. */
    internal fun claimView(owner: Any, onDisplaced: () -> Unit) {
        if (view?.owner === owner || !isOpen) return
        val outgoing = view
        view = null
        outgoing?.onDisplaced?.invoke()
        if (isOpen) view = ViewOwner(owner, onDisplaced)
    }

    /** On the main thread, after this view has released input and enqueued any focus change. */
    internal fun releaseView(owner: Any) {
        if (view?.owner === owner) view = null
    }

    internal fun writePad(state: PadState) {
        if (isOpen) gamepad.write(state)
    }

    internal fun send(
        events: List<RelayEvent>,
        pointerArea: GameResolution.PictureRect? = null,
        onWritten: (() -> Unit)? = null,
    ): Boolean = isOpen && delivery.send(events, pointerArea, onWritten)

    internal fun afterWrites(action: () -> Unit) = delivery.afterWrites(action)

    /** The X input socket can fail while the XInput mapping still serves the game. */
    internal fun closeRelay() = delivery.close()

    /** On the environment's worker. The pad now disconnects and rejects any racing writes. */
    internal fun close() {
        if (!active.compareAndSet(true, false)) return
        try {
            closeRelay()
        } finally {
            gamepad.close()
        }
    }
}
