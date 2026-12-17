@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.pd2launcher.app.nsh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** The shared UI may send text, a toggle value, or a set of named nonsecret text fields. */
data class NshActionRequest(val id: String, val value: Any? = null)

/** The embedded UI can invoke only an enabled action from its current presentation. */
internal class LauncherBridge {
    private var screen: NshScreen? = null
    private var onAction: ((NshActionRequest) -> Unit)? = null
    private var revision = 0L
    private var scopeRevision = 0L
    var snapshot: Map<String, Any?>? = null
        private set

    /** Returns a new snapshot only when its presentation has changed. */
    fun update(
        screen: NshScreen,
        enabled: Boolean,
        onAction: (NshActionRequest) -> Unit,
    ): Map<String, Any?>? {
        this.onAction = onAction.takeIf { enabled }
        if (screen == this.screen) return null

        val nextRevision = maxOf(revision + 1, screen.revision ?: 0)
        val value = wire.encodeToJsonElement(NshScreen.serializer(), screen.copy(revision = nextRevision)) as JsonObject
        return value.mapValues { (_, item) -> item.hostValue() }.also {
            // Progress can publish new revisions while the same controls are on screen.
            if (this.screen?.id != screen.id || this.screen?.dialog?.id != screen.dialog?.id) {
                scopeRevision = nextRevision
            }
            revision = nextRevision
            this.screen = screen
            snapshot = it
        }
    }

    /** A null result is an acknowledgement. Compose publishes the resulting state separately. */
    fun dispatch(payload: Any?): String? {
        val handler = onAction ?: return "Launcher actions are unavailable."
        val data = payload as? Map<*, *> ?: return "Invalid launcher action."
        val id = data["id"] as? String ?: return "Invalid launcher action."
        val supplied = data["revision"] as? Number ?: return "Invalid launcher action."
        val seen = supplied.toLong()
        if (supplied.toDouble() != seen.toDouble() || seen !in scopeRevision..revision) {
            return "Launcher action is no longer available."
        }
        val value = data["value"]
        if (screen?.acceptsAction(id, value) != true) return "Launcher action is unavailable."
        handler(NshActionRequest(id, value))
        return null
    }

    fun release() {
        onAction = null
        screen = null
        snapshot = null
    }

    companion object {
        const val SNAPSHOT = "launcher.snapshot"
        const val ACTION = "launcher.action"
        const val SCREEN = "launcher.screen"

        private val wire = Json {
            classDiscriminator = "kind"
            explicitNulls = false
        }
    }
}

private fun NshScreen.acceptsAction(id: String, value: Any?): Boolean {
    val rows = dialog?.rows ?: (sections.flatMap { it.rows } + navigation?.rows.orEmpty())
    val surfaceActions = if (dialog != null) {
        dialog.actions + listOfNotNull(dialog.dismiss)
    } else {
        actions + headerActions + steps.mapNotNull(NshStep::action) + listOfNotNull(back)
    }
    val row = rows.firstOrNull { it.action?.id == id }
    val action = row?.action
        ?: rows.filterIsInstance<NshRow.Action>().firstNotNullOfOrNull { it.accessory?.takeIf { action -> action.id == id } }
        ?: surfaceActions.firstOrNull { it.id == id }
    if (action?.enabled != true) return false

    return when (row) {
        is NshRow.Choices -> value is String && row.options.any { it.id == value && it.enabled }
        is NshRow.Toggle -> value is Boolean
        is NshRow.Input -> value is String
        is NshRow.Secret -> value == null
        else -> if (action.fields.isEmpty()) {
            value == null
        } else {
            val fields = action.fields.toSet()
            value is Map<*, *> && value.keys == fields && value.values.all { it is String } &&
                rows.filterIsInstance<NshRow.Input>().map(NshRow.Input::id).containsAll(fields)
        }
    }
}

private fun JsonElement.hostValue(): Any? = when (this) {
    JsonNull -> null
    is JsonObject -> mapValues { (_, value) -> value.hostValue() }
    is JsonArray -> map { it.hostValue() }
    is JsonPrimitive -> if (isString) content else booleanOrNull ?: longOrNull ?: doubleOrNull
}
