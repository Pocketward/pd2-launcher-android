package com.pd2launcher.app.ui

/** An IME show request is pending until Android confirms that the keyboard actually appeared. */
internal class GameEditorLifecycle<Editor : Any>(
    private val dismiss: (Editor) -> Unit,
    private val revoke: (Editor) -> Unit,
) {
    private enum class Keyboard { CLOSED, OPENING, VISIBLE }

    private var keyboard = Keyboard.CLOSED
    private var layer = GameLayer.NONE
    var current: Editor? = null
        private set

    val requested: Boolean get() = keyboard != Keyboard.CLOSED
    val opening: Boolean get() = keyboard == Keyboard.OPENING
    val permitsEditor: Boolean get() = requested && layer == GameLayer.NONE

    fun requestOpen() {
        if (layer == GameLayer.NONE && !requested) keyboard = Keyboard.OPENING
    }

    fun setLayer(next: GameLayer) {
        layer = next
        when {
            !next.keepsKeyboard -> cancel()
            next.suspends -> replace(null)
        }
    }

    /** Returns true when observed system dismissal ends the Android editor. */
    fun observeIme(visible: Boolean): Boolean {
        if (visible && opening) keyboard = Keyboard.VISIBLE
        if (visible || keyboard != Keyboard.VISIBLE) return false
        finish()
        return true
    }

    fun replace(editor: Editor?) {
        current?.let(revoke)
        current = editor
    }

    fun finish() {
        current?.let(dismiss)
        current = null
        keyboard = Keyboard.CLOSED
    }

    fun cancel() {
        replace(null)
        keyboard = Keyboard.CLOSED
    }
}
