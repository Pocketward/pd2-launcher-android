@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.pd2launcher.app.nsh

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Presentation data only. Credentials and platform handles stay in their Android owners. */
@Serializable
data class NshScreen(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val density: NshDensity? = null,
    val steps: List<NshStep> = emptyList(),
    @EncodeDefault val sections: List<NshSection> = emptyList(),
    @EncodeDefault val actions: List<NshAction> = emptyList(),
    val back: NshAction? = null,
    val feedback: NshFeedback? = null,
    val dialog: NshDialog? = null,
    val navigation: NshNavigation? = null,
    val revision: Long? = null,
    val focus: NshFocus? = null,
    val focusFallback: Map<String, String>? = null,
    val headerActions: List<NshAction> = emptyList(),
    val layout: NshLayout? = null,
    val brand: String? = null,
    val viewport: NshViewport? = null,
    val flow: NshFlowChrome? = null,
    val play: NshPlay? = null,
    val controls: NshControls? = null,
)

@Serializable
enum class NshDensity {
    @SerialName("compact") COMPACT,
    @SerialName("touch") TOUCH,
}

@Serializable
enum class NshLayout {
    @SerialName("task") TASK,
    @SerialName("play") PLAY,
    @SerialName("settings") SETTINGS,
    @SerialName("details") DETAILS,
    @SerialName("repair") REPAIR,
    @SerialName("about") ABOUT,
}

@Serializable
enum class NshTone {
    @SerialName("info") INFO,
    @SerialName("success") SUCCESS,
    @SerialName("warning") WARNING,
    @SerialName("error") ERROR,
}

@Serializable
enum class NshDescriptionTone {
    @SerialName("info") INFO,
    @SerialName("success") SUCCESS,
    @SerialName("warning") WARNING,
    @SerialName("error") ERROR,
    @SerialName("faint") FAINT,
}

@Serializable
enum class NshActionKind {
    @SerialName("primary") PRIMARY,
    @SerialName("secondary") SECONDARY,
    @SerialName("danger") DANGER,
    @SerialName("link") LINK,
    @SerialName("tonal") TONAL,
    @SerialName("quiet") QUIET,
}

@Serializable
enum class NshActionVariant {
    @SerialName("slim") SLIM,
    @SerialName("text") TEXT,
}

@Serializable
enum class NshActionPresentation {
    @SerialName("open") OPEN,
    @SerialName("expand") EXPAND,
    @SerialName("inline") INLINE,
    @SerialName("inline-action") INLINE_ACTION,
    @SerialName("note-action") NOTE_ACTION,
    @SerialName("select") SELECT,
}

@Serializable
enum class NshTextPresentation {
    @SerialName("status") STATUS,
    @SerialName("label") LABEL,
    @SerialName("note") NOTE,
    @SerialName("banner") BANNER,
}

@Serializable
enum class NshChoicesPresentation {
    @SerialName("options") OPTIONS,
    @SerialName("segmented") SEGMENTED,
    @SerialName("slim") SLIM,
}

@Serializable
enum class NshRowStatus {
    @SerialName("waiting") WAITING,
    @SerialName("working") WORKING,
    @SerialName("done") DONE,
    @SerialName("paused") PAUSED,
    @SerialName("failed") FAILED,
    @SerialName("pending") PENDING,
    @SerialName("error") ERROR,
    @SerialName("warning") WARNING,
}

@Serializable
enum class NshSectionPresentation {
    @SerialName("notice") NOTICE,
    @SerialName("app-status") APP_STATUS,
    @SerialName("app-channel") APP_CHANNEL,
}

@Serializable
enum class NshDialogPresentation {
    @SerialName("alert") ALERT,
    @SerialName("picker") PICKER,
}

@Serializable
enum class NshStepState {
    @SerialName("current") CURRENT,
    @SerialName("done") DONE,
    @SerialName("pending") PENDING,
}

@Serializable
data class NshAction(
    val id: String,
    val label: String,
    val enabled: Boolean = true,
    val kind: NshActionKind? = null,
    val fields: List<String> = emptyList(),
    val description: String? = null,
    val autofocus: Boolean = false,
    val tone: NshTone? = null,
    val accessibilityLabel: String? = null,
    val variant: NshActionVariant? = null,
)

@Serializable
data class NshStep(val id: String, val label: String, val state: NshStepState, val action: NshAction? = null)

@Serializable
data class NshSection(
    val id: String,
    val title: String? = null,
    val description: String? = null,
    @EncodeDefault val rows: List<NshRow> = emptyList(),
    val rowRules: Boolean? = null,
    val leadingRule: Boolean? = null,
    val rulesBefore: List<String> = emptyList(),
    val presentation: NshSectionPresentation? = null,
    val updateChannel: NshUpdateChannel? = null,
    val inlineConfirmation: NshInlineConfirmation? = null,
)

@Serializable
data class NshFeedback(val message: String, val tone: NshTone? = null)

@Serializable
data class NshFocus(val id: String, val revision: Long)

@Serializable
data class NshDialog(
    val id: String,
    val title: String,
    val message: String? = null,
    val rows: List<NshRow> = emptyList(),
    @EncodeDefault val actions: List<NshAction> = emptyList(),
    val dismiss: NshAction? = null,
    val presentation: NshDialogPresentation? = null,
    val cap: String? = null,
    val overline: String? = null,
)

@Serializable
data class NshNavigation(
    val rows: List<NshRow>,
    val label: String? = null,
    val selected: String? = null,
    val detailFocus: String? = null,
) {
    init {
        require(rows.all { it is NshRow.Action }) { "Launcher navigation requires action rows" }
    }
}

@Serializable
data class NshChoice(
    val id: String,
    val label: String,
    val enabled: Boolean = true,
    val description: String? = null,
    val advice: String? = null,
    val adviceDetail: String? = null,
)

@Serializable
sealed interface NshRow {
    val id: String
    val action: NshAction? get() = null

    @Serializable
    @SerialName("text")
    data class Text(
        override val id: String,
        val label: String? = null,
        val value: String? = null,
        val description: String? = null,
        val tone: NshTone? = null,
        val presentation: NshTextPresentation? = null,
        val status: NshRowStatus? = null,
        val statusLabel: String? = null,
        val progress: Double? = null,
        val dim: Boolean? = null,
        /** The checked files of this part that are not good, listed under it on a check screen. */
        val files: List<NshCheckedFile>? = null,
    ) : NshRow

    @Serializable
    @SerialName("action")
    data class Action(
        override val id: String,
        override val action: NshAction,
        val label: String? = null,
        val description: String? = null,
        val value: String? = null,
        val tone: NshTone? = null,
        val selected: Boolean = false,
        val icon: String? = null,
        val checked: Boolean? = null,
        val accessory: NshAction? = null,
        val presentation: NshActionPresentation? = null,
        val status: NshRowStatus? = null,
        val statusLabel: String? = null,
        val progress: Double? = null,
        val dim: Boolean? = null,
        val news: Boolean? = null,
        val notes: List<String> = emptyList(),
        val cap: String? = null,
        val minHeight: Int? = null,
        val focusable: Boolean? = null,
        val descriptionTone: NshDescriptionTone? = null,
        val expanded: Boolean? = null,
    ) : NshRow

    @Serializable
    @SerialName("input")
    data class Input(
        override val id: String,
        val label: String,
        val description: String? = null,
        val value: String? = null,
        val placeholder: String? = null,
        override val action: NshAction? = null,
        val draftRevision: Long = 0,
        val deferKeyboard: Boolean = false,
        val prefix: String? = null,
        val maxLength: Int? = null,
    ) : NshRow

    @Serializable
    @SerialName("toggle")
    data class Toggle(
        override val id: String,
        val label: String,
        val value: Boolean,
        override val action: NshAction,
        val description: String? = null,
        val prominent: Boolean? = null,
        val indented: Boolean? = null,
    ) : NshRow

    @Serializable
    @SerialName("choices")
    data class Choices(
        override val id: String,
        val options: List<NshChoice>,
        override val action: NshAction,
        val label: String? = null,
        val description: String? = null,
        val value: String? = null,
        val presentation: NshChoicesPresentation? = null,
    ) : NshRow

    @Serializable
    @SerialName("progress")
    data class Progress(
        override val id: String,
        val label: String? = null,
        val description: String? = null,
        val value: Double? = null,
        val valueLabel: String? = null,
    ) : NshRow

    @Serializable
    @SerialName("secret")
    data class Secret(
        override val id: String,
        val label: String,
        val description: String? = null,
        override val action: NshAction? = null,
    ) : NshRow
}

/** One checked file of a part: [partLabel] names Diablo II or Lord of Destruction, none for PD2. */
@Serializable
data class NshCheckedFile(
    val path: String,
    val state: NshCheckedFileState,
    val stateLabel: String,
    val partLabel: String? = null,
)

@Serializable
enum class NshCheckedFileState {
    @SerialName("different") DIFFERENT,
    @SerialName("missing") MISSING,
    @SerialName("unreadable") UNREADABLE,
    @SerialName("ignored") IGNORED,
}
