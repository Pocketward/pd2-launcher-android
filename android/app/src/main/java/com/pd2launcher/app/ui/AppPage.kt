package com.pd2launcher.app.ui

import com.pd2launcher.app.AppUpdate
import com.pd2launcher.app.AppUpdater
import com.pd2launcher.app.BuildConfig
import com.pd2launcher.app.Line
import com.pd2launcher.app.R
import com.pd2launcher.app.RowPart
import com.pd2launcher.app.UpdateChannel
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshActionVariant
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.nsh.NshSectionPresentation
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.nsh.NshUpdateChannel
import com.pd2launcher.app.ui.nshsettings.ScreenActions
import com.pd2launcher.app.ui.nshsettings.toNshTone

/** Settings → App's updates and the update host callbacks behind it. */
class AppPageUi(
    val status: AppUpdate.Status,
    val rows: List<AppUpdate.ChannelRow>,
    val line: PageLine,
    val lock: Line?,
    val onCheck: () -> Unit,
    val onPick: (UpdateChannel) -> Unit,
    val onSign: (AppUpdate.ChannelRow) -> Unit,
    val onAction: (AppUpdate.Action) -> Unit,
    val onPage: (String) -> Unit,
)

internal fun ScreenActions.appUpdateSections(ui: AppPageUi): List<NshSection> = buildList {
    add(NshSection("app_status", rows = appStatusRows(ui), presentation = NshSectionPresentation.APP_STATUS))
    ui.rows.forEachIndexed { index, row -> add(appChannel(row, ui, index == 0)) }
}

private fun ScreenActions.appStatusRows(ui: AppPageUi): List<NshRow> = buildList {
    val check = words(R.string.app_update_check_now)
    add(NshRow.Action(
        id = "app_status",
        action = button("app_status", check, enabled = ui.status.canCheck, run = ui.onCheck).copy(variant = NshActionVariant.SLIM),
        label = words(R.string.app_update_you_have, AppUpdate.shown(BuildConfig.SHOWN_VERSION)),
        description = words(ui.status.line),
        tone = ui.status.tone.toNshTone(),
    ))
    if (AppUpdater.TEST_BUILD) add(NshRow.Text("app_test_build", description = words(R.string.app_update_test_build)))
}

private fun ScreenActions.appChannel(row: AppUpdate.ChannelRow, ui: AppPageUi, first: Boolean): NshSection {
    val stable = row.channel == UpdateChannel.STABLE
    val id = row.channel.actionId
    val label = words(if (stable) R.string.app_update_channel_stable else R.string.app_update_channel_beta)
    val offer = row.offer?.takeUnless { row.closed }
    val version = offer?.versionName?.let(AppUpdate::shown)
    val link = offer?.let(AppUpdate::releasePage) != null
    val news = words(R.string.app_update_dot).takeIf { row.fresh && version != null }
    val chip = if (version != null && RowPart.CHIP in AppUpdate.parts(row)) {
        val spoken = if (link) words(R.string.app_update_chip, version) else version
        val announced = if (news == null) spoken else words(R.string.settings_list_join, spoken, news)
        NshRow.Action(
            id = "$id.version",
            action = button("$id.version", version) { press(row, RowPart.CHIP, ui) }.copy(accessibilityLabel = announced),
        )
    } else null
    val rows = buildList {
        if (first) ui.lock?.let { add(NshRow.Text("update_lock", description = words(it), tone = NshTone.WARNING)) }
        add(NshRow.Action(
            id = id,
            action = button(id, label, enabled = !row.closed && !row.locked) { ui.onPick(row.channel) },
            label = label,
            description = row.info?.let(::words),
            value = when {
                row.closed -> words(R.string.app_update_channel_closed)
                version == null -> words(R.string.app_update_none_out)
                else -> null
            },
            selected = row.selected,
        ))
        if (!row.closed) {
            chip?.let { add(it) }
            row.sign?.takeUnless { it == AppUpdate.Sign.INSTALLED }?.let { add(appSign(id, row, it, version.orEmpty(), ui)) }
            row.ring?.let { add(NshRow.Progress("$id.ring", label = words(AppUpdate.ringLine(row)), value = it.fraction?.toDouble())) }
            row.work?.let { addAll(appWorkRows(id, it, ui.onAction)) }
        }
    }
    return NshSection(
        id = "app_channel.$id",
        title = words(R.string.app_update_channel_choice).takeIf { first },
        rows = rows,
        rowRules = true.takeUnless { first },
        presentation = NshSectionPresentation.APP_CHANNEL,
        updateChannel = NshUpdateChannel(
            version = version,
            versionAction = chip?.action?.id,
            versionLink = link.takeIf { it },
            newVersion = true.takeIf { news != null },
            newVersionLabel = news,
            closed = row.closed.takeIf { it },
            installedLabel = words(R.string.app_update_installed).takeIf { row.sign == AppUpdate.Sign.INSTALLED },
            workTone = row.work?.tone?.toNshTone(),
            workHeld = row.work?.held?.takeIf { it },
        ),
    )
}

private fun ScreenActions.appSign(id: String, row: AppUpdate.ChannelRow, sign: AppUpdate.Sign, version: String, ui: AppPageUi): NshRow.Action {
    val label = when (sign) {
        AppUpdate.Sign.DOWNLOAD -> R.string.app_update_sign_download
        AppUpdate.Sign.RETRY -> R.string.app_update_sign_retry
        AppUpdate.Sign.INSTALL -> R.string.app_update_sign_install
        AppUpdate.Sign.INSTALLED -> error("This build is installed")
    }
    return NshRow.Action(
        id = "$id.sign",
        action = button(sign.actionId(id), words(label, version), !row.locked, NshActionKind.PRIMARY) { press(row, RowPart.SIGN, ui) },
        icon = signIcon(sign),
    )
}

private fun ScreenActions.appWorkRows(id: String, work: AppUpdate.WorkView, onAction: (AppUpdate.Action) -> Unit): List<NshRow> = buildList {
    add(NshRow.Text("$id.work", description = words(work.line), tone = work.tone.toNshTone()))
    if (work.bar) add(NshRow.Progress("$id.progress", label = words(work.line), value = work.progress?.toDouble()))
    work.note?.let {
        add(NshRow.Text("$id.note", description = words(it), tone = NshTone.WARNING.takeIf { work.noteWarns }))
    }
    work.action?.let { action ->
        val label = words(when (action) {
            AppUpdate.Action.STOP -> if (work.enabled) R.string.action_stop else R.string.action_stopping
            AppUpdate.Action.ALLOW -> R.string.app_update_allow
        })
        val actionId = action.actionId(id)
        add(NshRow.Action("$id.action", button(actionId, label, enabled = work.enabled) { onAction(action) }.copy(variant = NshActionVariant.SLIM)))
    }
}

/** Replaces a disappearing update action. A self-target keeps focus parked during verification. */
internal fun AppPageUi.focusFallback(available: Set<String>): Map<String, String> = buildMap {
    val first = listOf(UpdateChannel.STABLE.actionId, UpdateChannel.BETA.actionId, SettingsRow.ABOUT.actionId, "app_status")
        .firstOrNull { it in available } ?: return@buildMap
    if (first != "app_status") put("app_status", first)
    rows.forEach { row ->
        val id = row.channel.actionId
        val next = when (AppUpdate.focusAfter(row)) {
            RowPart.ACTION -> row.work?.action?.actionId(id)
            RowPart.SIGN -> row.sign?.actionId(id)
            RowPart.CHIP -> "$id.version"
            RowPart.ROW -> id
        }
        val destination = next?.takeIf { it in available } ?: id.takeIf { it in available } ?: first
        if (destination != id || AppUpdate.focusWaits(row)) put(id, destination)
        put("$id.version", destination)
        AppUpdate.Sign.entries.forEach { put(it.actionId(id), destination) }
        AppUpdate.Action.entries.forEach { put(it.actionId(id), destination) }
    }
}

private val UpdateChannel.actionId: String
    get() = if (this == UpdateChannel.STABLE) SettingsRow.UPDATE_CHANNEL.actionId else "update_channel_beta"

private fun AppUpdate.Sign.actionId(channel: String): String = "$channel.sign.${name.lowercase()}"

private fun AppUpdate.Action.actionId(channel: String): String = "$channel.action.${name.lowercase()}"

internal fun signIcon(sign: AppUpdate.Sign): String = when (sign) {
    AppUpdate.Sign.DOWNLOAD -> "download"
    AppUpdate.Sign.RETRY -> "retry"
    AppUpdate.Sign.INSTALL -> "install"
    AppUpdate.Sign.INSTALLED -> "check"
}

private fun press(row: AppUpdate.ChannelRow, part: RowPart, ui: AppPageUi) {
    for (step in AppUpdate.presses(row, part)) {
        when (step) {
            AppUpdate.Press.SELECT -> ui.onPick(row.channel)
            AppUpdate.Press.SIGN -> ui.onSign(row)
            AppUpdate.Press.PAGE -> row.offer?.let(AppUpdate::releasePage)?.let(ui.onPage)
        }
    }
}
