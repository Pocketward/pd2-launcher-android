package com.pd2launcher.app.nsh

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class NshViewport(
    val phone: Boolean,
    val fontScale: Double,
    val hideFlowBars: Boolean = false,
    val insets: NshInsets? = null,
    /** Authored launcher sp values resolved to dp by the current Android text converter. */
    val sp: Map<String, Double>? = null,
    /** Natural Android ascent-to-descent height in pixels, keyed by authored sp and weight. */
    val textMetrics: Map<String, Int>? = null,
    val density: Double? = null,
    val touchMode: Boolean? = null,
    val literalEditor: Boolean? = null,
)

/** System safe area in dp when Android lets the surface draw behind it. */
@Serializable
data class NshInsets(val top: Double, val right: Double, val bottom: Double, val left: Double)

@Serializable
data class NshFlowChrome(
    val stepTone: NshFlowStepTone? = null,
    val stepLabel: String? = null,
    val progress: Double? = null,
    val progressLabel: String? = null,
    val figure: NshFlowFigure? = null,
    /** IDs of actions already present on this screen. */
    val startAction: String? = null,
    val endAction: String? = null,
    /** Several corner actions, from the outer edge inward; they replace [startAction] and [endAction]. */
    val startActions: List<String>? = null,
    val endActions: List<String>? = null,
)

@Serializable
enum class NshFlowStepTone {
    @SerialName("waiting") WAITING,
    @SerialName("working") WORKING,
    @SerialName("failed") FAILED,
}

@Serializable
data class NshFlowFigure(
    val value: Double? = null,
    val valueLabel: String? = null,
    val caption: String? = null,
    val tone: NshTone? = null,
    val dim: Boolean? = null,
    val moving: Boolean? = null,
    val preview: NshInstallPreview? = null,
)

/** Localized chrome for the installer preview. Android supplies the live pixels independently. */
@Serializable
data class NshInstallPreview(val title: String, val enlarge: String, val close: String)

@Serializable
data class NshPlay(
    val state: NshPlayState,
    val stats: NshPlayStats? = null,
    val versionBadge: String? = null,
)

@Serializable
enum class NshPlayState {
    @SerialName("idle") IDLE,
    @SerialName("working") WORKING,
    @SerialName("failed") FAILED,
}

@Serializable
data class NshPlayStats(
    val realm: NshPlayRealm,
    val label: String,
    val accessibilityLabel: String,
    val count: String? = null,
    val countLabel: String? = null,
)

@Serializable
enum class NshPlayRealm {
    @SerialName("online") ONLINE,
    @SerialName("slow") SLOW,
    @SerialName("down") DOWN,
    @SerialName("unknown") UNKNOWN,
}

/** Measured column geometry in dp for the selected Controller Bindings display. */
@Serializable
data class NshControls(val leftWidth: Double, val bindingWidth: Double, val leftHintHeight: Double)

@Serializable
data class NshUpdateChannel(
    val version: String? = null,
    val versionAction: String? = null,
    val versionLink: Boolean? = null,
    val newVersion: Boolean? = null,
    val newVersionLabel: String? = null,
    val closed: Boolean? = null,
    val installedLabel: String? = null,
    val workTone: NshTone? = null,
    val workHeld: Boolean? = null,
)

@Serializable
data class NshInlineConfirmation(val afterRow: String, val message: String, val actions: List<String>)
