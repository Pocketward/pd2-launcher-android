package com.pd2launcher.app.ui

import android.view.KeyEvent

/** Keeps a raw game Return's trailing edges out of whichever native editor gets focus next. */
internal class GameWindowImeInput {
    private data class Press(val deviceId: Int, val keyCode: Int, val downTime: Long)

    private val returns = linkedMapOf<Press, Any>()

    fun dispatch(
        deviceId: Int,
        keyCode: Int,
        action: Int,
        downTime: Long,
        repeatCount: Int,
        canceled: Boolean,
        editorOwner: Any?,
        dispatchToGame: () -> Boolean,
    ): Boolean {
        if (keyCode != KeyEvent.KEYCODE_ENTER && keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) return dispatchToGame()
        val press = Press(deviceId, keyCode, downTime)
        val previousOwner = when {
            action == KeyEvent.ACTION_UP || canceled -> returns.remove(press)
            repeatCount > 0 -> returns[press]
            else -> null
        }
        if (previousOwner != null) {
            if (previousOwner === editorOwner) dispatchToGame()
            return true
        }
        val newDown = action == KeyEvent.ACTION_DOWN && repeatCount == 0 && !canceled
        // Some IMEs reuse downTime. A fresh down in another editor starts its own press.
        if (newDown && returns[press] !== editorOwner) returns.remove(press)
        val handled = dispatchToGame()
        if (handled && editorOwner != null && newDown) {
            // Bound the retained presses in case an IME never sends their ups.
            returns[press] = editorOwner
            if (returns.size > MAX_PENDING_RETURNS) returns.remove(returns.keys.first())
        }
        return handled
    }

    private companion object {
        const val MAX_PENDING_RETURNS = 16
    }
}
