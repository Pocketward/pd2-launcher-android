package com.pd2launcher.app.nsh

import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.ui.graphics.toArgb
import androidx.core.widget.doAfterTextChanged
import com.longbridge.nsh.NshComponent
import com.longbridge.nsh.NshComponentContext
import com.pd2launcher.app.ui.Palette

/** Android's literal keyboard gives paths and switches a number row and disables dictation. */
internal fun literalInputComponent(bridge: NshComponentContext): NshComponent = LiteralInput(bridge)

private class LiteralInput(private val bridge: NshComponentContext) : NshComponent {
    private var applyingValue = false
    private var closed = false
    private val field = EditText(bridge.context).apply {
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        typeface = Typeface.MONOSPACE
        background = null
        setPadding(0, 0, 0, 0)
        setTextColor(Palette.Text.toArgb())
        setHintTextColor(Palette.Faint.toArgb())
        highlightColor = Palette.Teal.copy(alpha = 0.35f).toArgb()
        textCursorDrawable?.setTint(0xff80cbc4.toInt())
        doAfterTextChanged { if (!applyingValue) bridge.emit("change", it.toString()) }
        onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            if (focused) bridge.emit("editorFocus", null)
        }
        setOnEditorActionListener { _, action, event ->
            val done = action == EditorInfo.IME_ACTION_DONE
            val enter = action == EditorInfo.IME_NULL && event?.keyCode == KeyEvent.KEYCODE_ENTER
            if (done || enter && event.action == KeyEvent.ACTION_UP) bridge.emit("submit", null)
            done || enter
        }
        setOnKeyListener { _, keyCode, event ->
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER -> {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) showKeyboard(this)
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) bridge.emit("down", null)
                    true
                }
                else -> false
            }
        }
    }

    override fun view(): View = field

    override fun setProp(name: String, value: Any?) {
        when (name) {
            "value" -> setValue(value as? String ?: "")
            "draftRevision" -> field.setSelection(field.text.length)
            "placeholder" -> field.hint = value as? String
            "label" -> field.contentDescription = value as? String
            "limit" -> field.filters = (value as? Number)?.toInt()?.let { arrayOf(editLimit(it)) } ?: emptyArray()
            "fontDp" -> field.setTextSize(TypedValue.COMPLEX_UNIT_DIP, (value as? Number)?.toFloat() ?: 18f)
            "disabled" -> field.isEnabled = value != true
        }
    }

    private fun editLimit(limit: Int) = InputFilter { source, start, end, destination, replaceStart, replaceEnd ->
        // Keep the saved draft intact. Only user edits go through the length limit.
        if (applyingValue) return@InputFilter null
        val acceptedEnd = literalInsertionEnd(source, start, end, destination, replaceStart, replaceEnd, limit)
        if (acceptedEnd == end) return@InputFilter null
        if (acceptedEnd == start) return@InputFilter ""
        val accepted = source.subSequence(start, acceptedEnd).toString()
        if (source is Spanned) SpannableString(accepted).also {
            TextUtils.copySpansFrom(source, start, acceptedEnd, Any::class.java, it, 0)
        } else accepted
    }

    private fun setValue(value: String) {
        if (field.text.toString() == value) return
        applyingValue = true
        try {
            field.setText(value)
            field.setSelection(field.text.length)
        } finally {
            applyingValue = false
        }
    }

    override fun command(name: String, args: Any?) {
        if (name != "activate") return
        field.post {
            if (closed || !field.requestFocus()) return@post
            if (args == true) showKeyboard(field)
        }
    }

    private fun showKeyboard(view: View) {
        view.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun destroy() {
        closed = true
        if (field.hasFocus()) field.context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(field.windowToken, 0)
    }
}
