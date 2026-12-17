package com.pd2launcher.app.nsh

import android.view.FocusFinder
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import com.longbridge.nsh.NshScrollHandle
import com.longbridge.nsh.NshView

/** Uses each setup pane's viewport for entry and its descendants for actual focus. */
internal class SetupHorizontalFocus(private val surface: ViewGroup, nsh: NshView) {
    private val panes = mutableMapOf<String, NshScrollHandle>()
    private var candidateScope: ((MutableList<View>) -> Unit)? = null

    init {
        for (id in listOf("pd2-flow-words", "pd2-flow-body")) {
            nsh.watchScroll(id, object : NshView.ScrollWatcher {
                override fun onAttached(handle: NshScrollHandle) {
                    panes[id] = handle
                }

                override fun onDetached() {
                    panes.remove(id)
                }
            })
        }
    }

    fun adjustCandidates(views: MutableList<View>) {
        candidateScope?.invoke(views)
    }

    fun next(focused: View, direction: Int): View? {
        val finder = FocusFinder.getInstance()
        val groups = panes.values.mapNotNull { handle ->
            (handle.contentView?.parent as? ScrollView)?.takeIf(View::isShown)
        }
        if (groups.isEmpty()) return finder.findNextFocus(surface, focused, direction)
        val sourceGroup = groups.firstOrNull { focused.isInside(it) }

        fun search(changeCandidates: (MutableList<View>) -> Unit): View? {
            candidateScope = changeCandidates
            try {
                return finder.findNextFocus(surface, focused, direction)
            } finally {
                candidateScope = null
            }
        }

        fun inside(group: ScrollView): View? = search { views ->
            views.removeAll { !it.isInside(group) }
        }

        if (sourceGroup != null) inside(sourceGroup)?.let { return it }
        val remaining = groups.filter { it !== sourceGroup }.toMutableSet()
        while (true) {
            val candidate = search { views ->
                views.removeAll { control -> groups.any { control.isInside(it) } }
                views.addAll(remaining)
            }
            if (candidate !is ScrollView || !remaining.remove(candidate)) return candidate
            inside(candidate)?.let { return it }
        }
    }

    private fun View.isInside(group: ScrollView): Boolean {
        var ancestor = parent
        while (ancestor is View) {
            if (ancestor === group) return true
            ancestor = ancestor.parent
        }
        return false
    }
}
