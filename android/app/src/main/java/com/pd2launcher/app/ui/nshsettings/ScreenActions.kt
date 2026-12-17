package com.pd2launcher.app.ui.nshsettings

import android.content.Context
import androidx.annotation.StringRes
import com.pd2launcher.app.Line
import com.pd2launcher.app.Tone
import com.pd2launcher.app.nsh.NshAction
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshActionRegistry
import com.pd2launcher.app.nsh.NshActionRequest
import com.pd2launcher.app.nsh.NshTone

/** Binds actions to the state that produced their screen. Disabled and unknown actions have no handler. */
internal class ScreenActions(private val localize: (Int, Array<out Any>) -> String) {
    constructor(context: Context) : this({ id, args ->
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
    })

    private val registry = NshActionRegistry()

    fun words(@StringRes id: Int, vararg args: Any): String = localize(id, args)

    fun words(line: Line): String = words(line.id, *line.args.toTypedArray())

    fun button(
        id: String,
        label: String,
        enabled: Boolean = true,
        kind: NshActionKind? = null,
        autofocus: Boolean = false,
        run: () -> Unit,
    ): NshAction = valueAction(id, label, enabled, kind) { run() }.copy(autofocus = autofocus)

    fun valueAction(
        id: String,
        label: String,
        enabled: Boolean = true,
        kind: NshActionKind? = null,
        run: (Any?) -> Unit,
    ): NshAction = registry.register(NshAction(id, label, enabled, kind), run)

    fun dispatch(request: NshActionRequest) = registry.dispatch(request)
}

internal fun Tone.toNshTone(): NshTone? = when (this) {
    Tone.OK -> NshTone.SUCCESS
    Tone.WAITING, Tone.WARNING -> NshTone.WARNING
    Tone.ERROR -> NshTone.ERROR
    Tone.PENDING, Tone.WORKING -> null
}
