package com.pd2launcher.app.ui

import android.os.Bundle
import android.os.Handler
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.TextAttribute
import com.pd2launcher.app.input.Keys

/**
 * One Android editor for one game. Only provisional text lives here; the guest owns its committed
 * text and selection. All callbacks and changes of game editor ownership run on the view thread.
 */
internal class GameInputConnection(
    private val tapKeys: (List<Int>) -> Unit,
    private val forwardHardwareEvent: (KeyEvent) -> Boolean,
    private val setModifier: (keysym: Int, down: Boolean) -> Unit,
    private val captureForwardedRelease: (KeyEvent) -> ((canceled: Boolean) -> Unit)? = { null },
) : InputConnection {
    private enum class Lifetime { ACTIVE, FRAMEWORK_CLOSED, RETIRED }
    private enum class RightAlt { PENDING, HELD, TYPED }

    internal data class RawKey(
        val deviceId: Int,
        val keyCode: Int,
        val action: Int,
        val downTime: Long,
        val flags: Int = 0,
        val metaState: Int = 0,
        val repeatCount: Int = 0,
        val canceled: Boolean = false,
        val characters: String? = null,
        val unicodeChar: () -> Int = { 0 },
        val unicodeWithoutAlt: () -> Int = unicodeChar,
    ) {
        val identity get() = deviceId to keyCode
    }

    private class ForwardedPress(val downTime: Long, val release: (canceled: Boolean) -> Unit)

    private var lifetime = Lifetime.ACTIVE
    val windowInputOwner = Any()
    private val active get() = lifetime == Lifetime.ACTIVE
    private var composing = ""
    private var cursor = 0
    private val softDownTimes = mutableMapOf<Pair<Int, Int>, Long>()
    private val virtualCommandDownTimes = mutableMapOf<Int, Long>()
    private val forwardedPresses = mutableMapOf<Pair<Int, Int>, ForwardedPress>()
    private var rightAlt = RightAlt.PENDING

    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
        if (!active) return false
        clearComposition()
        emit(Keys.textKeysyms(text))
        return true
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
        commitText(text, newCursorPosition)

    override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
        if (!active) return false
        composing = text.toString()
        // Android measures a positive position from the end and a nonpositive one from the start.
        // The nearest position inside the composition is all the guest-independent state we have.
        cursor = if (newCursorPosition > 0) composing.length else 0
        return true
    }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
        setComposingText(text, newCursorPosition)

    override fun finishComposingText(): Boolean {
        if (!active) return false
        emit(takeComposition())
        return true
    }

    /** Called by the view while this game editor still owns the text on ordinary dismissal. */
    fun dismiss() {
        if (lifetime == Lifetime.RETIRED) return
        val pending = takeComposition()
        revoke()
        emit(pending)
    }

    /** Called by the view before the editor loses ownership to another view, editor or relay. */
    fun revoke() {
        val wasActive = active
        lifetime = Lifetime.RETIRED
        clearComposition()
        if (wasActive) releaseSoftModifiers()
    }

    override fun closeConnection() {
        // Framework close can arrive ahead of insets or a replacement connection. Stop callbacks
        // here and let the view's ownership change decide whether to finalize or discard the text.
        if (active) {
            lifetime = Lifetime.FRAMEWORK_CLOSED
            releaseSoftModifiers()
        }
    }

    override fun performEditorAction(editorAction: Int): Boolean {
        if (!active) return false
        return when (editorAction) {
            EditorInfo.IME_ACTION_UNSPECIFIED, EditorInfo.IME_ACTION_NONE,
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_DONE -> {
                emit(takeComposition() + Keys.XK_RETURN)
                true
            }
            else -> false
        }
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
        deleteSurroundingText(beforeLength, afterLength, codePoints = false)

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        deleteSurroundingText(beforeLength, afterLength, codePoints = true)

    private fun deleteSurroundingText(beforeLength: Int, afterLength: Int, codePoints: Boolean): Boolean {
        if (!active) return false
        val before = beforeLength.coerceIn(0, MAX_DELETE)
        val after = afterLength.coerceIn(0, MAX_DELETE)
        val localBefore = minOf(before, if (codePoints) composing.codePointCount(0, cursor) else cursor)
        val localAfter = minOf(after, if (codePoints) composing.codePointCount(cursor, composing.length) else composing.length - cursor)
        val start = if (codePoints) composing.offsetByCodePoints(cursor, -localBefore) else cursor - localBefore
        val end = if (codePoints) composing.offsetByCodePoints(cursor, localAfter) else cursor + localAfter
        if (codePoints && hasUnpairedSurrogate(start, end)) return true
        composing = composing.removeRange(start, end)
        cursor = start
        // Once a request crosses out of the composition, the guest can only delete by key taps.
        emit(List(before - localBefore) { Keys.XK_BACKSPACE } + List(after - localAfter) { Keys.XK_DELETE })
        return true
    }

    private fun hasUnpairedSurrogate(start: Int, end: Int): Boolean {
        var index = start
        while (index < end) {
            val codePoint = composing.codePointAt(index)
            if (codePoint in Char.MIN_SURROGATE.code..Char.MAX_SURROGATE.code) return true
            index += Character.charCount(codePoint)
        }
        return false
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean =
        dispatchImeKey(event.rawKey(), captureRelease = { captureForwardedRelease(event) }) { forwardHardwareEvent(event) }

    @Suppress("DEPRECATION")
    internal fun dispatchImeKey(
        event: RawKey,
        captureRelease: () -> ((canceled: Boolean) -> Unit)? = { null },
        forward: () -> Boolean,
    ): Boolean {
        val virtual = event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD
        val markedSoft = Keys.isSoftKeyboardEvent(event.flags, event.deviceId, event.action, event.keyCode) {
            event.characters
        }
        val trackedSoft = (virtual || markedSoft) && softDownTimes[event.identity] == event.downTime
        val released = event.action == KeyEvent.ACTION_UP || event.canceled
        val forwardedRelease = if (released && !markedSoft) takeForwardedRelease(event) else null
        if (forwardedRelease != null) {
            if (virtual) virtualCommandDownTimes.remove(event.keyCode, event.downTime)
            forwardedRelease(event.canceled)
            return true
        }
        if (!active) return trackedSoft && consumeLateSoftEvent(event)
        // Some IMEs construct virtual text keys without setting FLAG_SOFT_KEYBOARD. Limit the
        // fallback to this connection and leave virtual command chords and keypad keys physical.
        val legacyText = !markedSoft && !trackedSoft && virtual &&
            (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_MULTIPLE) &&
            virtualCommandDownTimes.isEmpty() && !Keys.hasCommandModifier(event.metaState) &&
            Keys.isVirtualImeTextKey(event.keyCode, event.unicodeChar)
        if (markedSoft || trackedSoft || legacyText) return dispatchSoftKey(event)

        val handled = forward()
        if (handled && event.action == KeyEvent.ACTION_DOWN && !event.canceled && event.repeatCount == 0) {
            val previous = forwardedPresses[event.identity]
            if (previous == null || event.downTime > previous.downTime) {
                captureRelease()?.let { forwardedPresses[event.identity] = ForwardedPress(event.downTime, it) }
            }
        }
        if (virtual && Keys.softCommandModifier(event.keyCode) != null) {
            if (released) {
                virtualCommandDownTimes.remove(event.keyCode, event.downTime)
            } else if (handled && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val previous = virtualCommandDownTimes[event.keyCode]
                if (previous == null || event.downTime > previous) {
                    virtualCommandDownTimes[event.keyCode] = event.downTime
                }
            }
        }
        return handled
    }

    private fun takeForwardedRelease(event: RawKey): ((canceled: Boolean) -> Unit)? {
        val press = forwardedPresses[event.identity] ?: return null
        if (press.downTime != event.downTime) return null
        forwardedPresses.remove(event.identity)
        return press.release
    }

    /** Shared with the window's raw soft-event path. Neither path redispatches a handled event. */
    fun dispatchSoftKeyEvent(event: KeyEvent): Boolean = dispatchSoftKey(event.rawKey())

    @Suppress("DEPRECATION") // Legacy ACTION_MULTIPLE is still accepted from IMEs.
    private fun KeyEvent.rawKey() = RawKey(
        deviceId, keyCode, action, downTime, flags, metaState, repeatCount, isCanceled,
        if (action == KeyEvent.ACTION_MULTIPLE) characters else null,
        unicodeChar = this::getUnicodeChar,
        unicodeWithoutAlt = { getUnicodeChar(metaState and KeyEvent.META_ALT_MASK.inv()) },
    )

    @Suppress("DEPRECATION")
    internal fun dispatchSoftKey(event: RawKey): Boolean {
        if (!active) return consumeLateSoftEvent(event)
        val keyCode = event.keyCode
        val downTime = event.downTime
        val knownKey = Keys.consumesSoftKeyboardKey(keyCode)
        val key = event.identity
        if (event.canceled) return releaseSoftPress(key, downTime, canceled = true) || knownKey
        val modifier = Keys.softCommandModifier(keyCode)
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                val previous = softDownTimes[key]
                if (event.repeatCount != 0 || (previous != null && downTime <= previous)) return knownKey || previous != null
                if (modifier != null) {
                    val first = softDownTimes.keys.none { it.second == keyCode }
                    softDownTimes[key] = downTime
                    if (first) {
                        if (modifier == Keys.XK_ALT_R) {
                            rightAlt = RightAlt.PENDING
                        } else {
                            emit(takeComposition())
                            setModifier(modifier, true)
                        }
                    }
                    return true
                }
                if (Keys.isSoftModifier(keyCode)) return true
                val sym = softKeysym(event) ?: return knownKey
                softDownTimes[key] = downTime
                tapSoftKey(sym, 1)
                true
            }
            KeyEvent.ACTION_UP -> releaseSoftPress(key, downTime) || knownKey
            KeyEvent.ACTION_MULTIPLE -> {
                val characters = event.characters
                if (!characters.isNullOrEmpty()) {
                    emit(takeComposition() + Keys.textKeysyms(characters))
                    return true
                }
                if (Keys.isSoftModifier(keyCode)) return true
                val sym = softKeysym(event) ?: return knownKey
                // Identifiable Return repeats belong to the press already handled on down.
                if (sym != Keys.XK_RETURN && sym != Keys.XK_KP_ENTER && event.repeatCount > 0) {
                    tapSoftKey(sym, event.repeatCount.coerceAtMost(MAX_SOFT_REPEATS))
                }
                true
            }
            else -> false
        }
    }

    private fun consumeLateSoftEvent(event: RawKey): Boolean = when {
        event.action == KeyEvent.ACTION_UP || event.canceled -> softDownTimes.remove(event.identity, event.downTime)
        event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0 -> softDownTimes[event.identity] == event.downTime
        else -> false
    }

    private fun softKeysym(event: RawKey): Int? {
        val altRight = softDownTimes.keys.any { it.second == KeyEvent.KEYCODE_ALT_RIGHT }
        val otherCommand = softDownTimes.keys.any {
            it.second != KeyEvent.KEYCODE_ALT_RIGHT && Keys.softCommandModifier(it.second) != null
        }
        if (altRight && !otherCommand && !Keys.hasCommandModifier(event.metaState and KeyEvent.META_ALT_MASK.inv())) {
            // A different printable result with right Alt is AltGr. Keep Alt out of the guest
            // chord so the character reaches the game as text, including on the first press.
            val glyph = event.unicodeChar()
            if (glyph >= 0x20 && glyph != event.unicodeWithoutAlt()) {
                Keys.keysymOf(glyph)?.let {
                    if (rightAlt == RightAlt.HELD) setModifier(Keys.XK_ALT_R, false)
                    rightAlt = RightAlt.TYPED
                    return it
                }
            }
        }
        val physical = if (altRight || otherCommand) Keys.keysym(event.keyCode) else null
        val keysym = physical ?: Keys.softKeysym(event.keyCode, event.unicodeChar)
        if (keysym != null && altRight && rightAlt != RightAlt.HELD) {
            emit(takeComposition())
            rightAlt = RightAlt.HELD
            setModifier(Keys.XK_ALT_R, true)
        }
        return keysym
    }

    private fun releaseSoftPress(key: Pair<Int, Int>, downTime: Long, canceled: Boolean = false): Boolean {
        if (!softDownTimes.remove(key, downTime)) return false
        val modifier = Keys.softCommandModifier(key.second)
        if (modifier != null && softDownTimes.keys.none { it.second == key.second }) {
            if (modifier != Keys.XK_ALT_R || rightAlt == RightAlt.HELD) {
                setModifier(modifier, false)
            } else if (rightAlt == RightAlt.PENDING && !canceled) {
                emit(listOf(Keys.XK_ALT_R))
            }
        }
        return true
    }

    private fun releaseSoftModifiers() {
        val modifiers = softDownTimes.keys.mapNotNull { Keys.softCommandModifier(it.second) }.distinct()
        virtualCommandDownTimes.clear()
        // Retain only the press identities so late releases can be consumed without dispatch.
        for (modifier in modifiers.asReversed()) {
            if (modifier != Keys.XK_ALT_R || rightAlt == RightAlt.HELD) setModifier(modifier, false)
        }
    }

    private fun tapSoftKey(keysym: Int, count: Int) {
        when (keysym) {
            Keys.XK_BACKSPACE -> deleteSurroundingTextInCodePoints(count, 0)
            Keys.XK_DELETE -> deleteSurroundingTextInCodePoints(0, count)
            else -> emit(takeComposition() + List(count) { keysym })
        }
    }

    private fun takeComposition(): List<Int> {
        val text = composing
        clearComposition()
        return Keys.textKeysyms(text)
    }

    private fun clearComposition() {
        composing = ""
        cursor = 0
    }

    private fun emit(keysyms: List<Int>) {
        if (keysyms.isNotEmpty()) tapKeys(keysyms)
    }

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? =
        if (active) composing.substring(cursor - n.coerceIn(0, cursor), cursor) else null

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? =
        if (active) composing.substring(cursor, cursor + n.coerceIn(0, composing.length - cursor)) else null

    override fun getSelectedText(flags: Int): CharSequence? = null
    override fun getCursorCapsMode(reqModes: Int): Int = 0
    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? = null
    override fun setSelection(start: Int, end: Int): Boolean = false
    override fun setComposingRegion(start: Int, end: Int): Boolean = false
    override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
        false

    override fun beginBatchEdit(): Boolean = false
    override fun endBatchEdit(): Boolean = false
    override fun commitCompletion(text: CompletionInfo?): Boolean = false
    override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean = false
    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean = false
    override fun clearMetaKeyStates(states: Int): Boolean = false
    override fun performContextMenuAction(id: Int): Boolean = false
    override fun performPrivateCommand(action: String?, data: Bundle?): Boolean = false
    override fun reportFullscreenMode(enabled: Boolean): Boolean = false
    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean = false
    override fun getHandler(): Handler? = null

    private companion object {
        const val MAX_DELETE = 64
        const val MAX_SOFT_REPEATS = 64
    }
}
