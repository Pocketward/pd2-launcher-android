package com.pd2launcher.app.nsh

/** Callbacks for a single projection. LauncherBridge checks which controls are visible. */
internal class NshActionRegistry {
    private val handlers = mutableMapOf<String, (Any?) -> Unit>()

    fun register(action: NshAction, handler: ((Any?) -> Unit)?): NshAction {
        if (!action.enabled || handler == null) return action.copy(enabled = false)
        check(handlers.putIfAbsent(action.id, handler) == null) { "Duplicate enabled screen action: ${action.id}" }
        return action
    }

    fun dispatch(request: NshActionRequest) {
        handlers[request.id]?.invoke(request.value)
    }
}
