package com.pd2launcher.app.ui.nshsettings.details

import com.pd2launcher.app.LootFilterStore
import com.pd2launcher.app.LootFilterStore.Load
import com.pd2launcher.app.LootFilterStore.NoteKind
import com.pd2launcher.app.LootFilters
import com.pd2launcher.app.R
import com.pd2launcher.app.nsh.NshAction
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshDescriptionTone
import com.pd2launcher.app.nsh.NshDensity
import com.pd2launcher.app.nsh.NshFeedback
import com.pd2launcher.app.nsh.NshFocus
import com.pd2launcher.app.nsh.NshLayout
import com.pd2launcher.app.nsh.NshNavigation
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.nshsettings.ScreenActions
import com.pd2launcher.app.ui.nshsettings.toNshTone
import com.pd2launcher.app.ui.withoutBackGlyph

internal sealed interface LootFilterAction {
    data class Open(val url: String) : LootFilterAction
    data class Show(val author: String) : LootFilterAction
    data class Pick(val author: String, val file: String) : LootFilterAction
    data class Use(val filter: LootFilters.Filter) : LootFilterAction
    data class Keep(val filter: LootFilters.Filter) : LootFilterAction
    data class Remove(val file: String) : LootFilterAction
    data object Undo : LootFilterAction
    data object Add : LootFilterAction
    data object Retry : LootFilterAction
}

/** Projects the store's snapshots into a phone's two steps or a handheld's author list and pane. */
internal class LootFilterPresentation(
    private val actions: ScreenActions,
    private val state: LootFilterStore.State,
    private val phone: Boolean,
    private val authorPage: Boolean,
    private val picked: LootFilterAction.Pick?,
    private val linkFailed: Boolean,
    private val focusRevision: Long,
    private val ownCount: String,
    private val onBack: () -> Unit,
    private val onAction: (LootFilterAction) -> Unit,
) {
    private val local = state.shown == LootFilters.LOCAL
    private val browse = phone && !authorPage
    private val activeTag = actions.words(R.string.loot_in_use_tag)

    fun screen(): NshScreen {
        val filters = if (browse) emptyList() else state.shownFilters
        val selected = picked?.takeIf { it.author == state.shown }?.let { pick -> filters.firstOrNull { it.file == pick.file } }
        val use = if (browse) null else useAction(selected)
        return NshScreen(
            id = if (authorPage) "settings-loot-filters-author" else "settings-loot-filters",
            layout = NshLayout.DETAILS,
            title = if (authorPage) authorTitle() else actions.words(R.string.loot_title),
            density = NshDensity.TOUCH,
            sections = if (browse) browseSections() else paneSections(filters),
            actions = listOfNotNull(use),
            headerActions = if (phone) emptyList() else links().asReversed().map { it.action },
            navigation = if (phone) null else NshNavigation(
                rows = authorRows(),
                label = actions.words(R.string.loot_section_authors),
                selected = state.shown?.let(::authorId),
            ),
            back = actions.button(
                "back", actions.words(if (authorPage) R.string.loot_back_list else R.string.back_to_game).withoutBackGlyph(),
                autofocus = true, run = onBack,
            ),
            feedback = if (linkFailed) NshFeedback(actions.words(R.string.loot_no_browser), NshTone.WARNING) else null,
            focus = use?.takeIf { selected != null && focusRevision > 0 }?.let { NshFocus(it.id, focusRevision) },
        )
    }

    private fun browseSections(): List<NshSection> = listOf(
        NshSection("in-use", actions.words(R.string.loot_section_in_use), rows = inUseRows()),
        NshSection("device", actions.words(R.string.loot_section_device), rows = listOf(ownFilesRow())),
        NshSection("authors", actions.words(R.string.loot_section_authors), rows = authorStatus() ?: onlineAuthorRows()),
        NshSection("help", actions.words(R.string.loot_section_help), rows = links()),
    )

    private fun inUseRows(): List<NshRow> {
        val choice = state.inUseChoice
        return when {
            state.managedOutside -> listOf(
                NshRow.Text(
                    "in-use-filter",
                    label = state.launcherPick?.file ?: actions.words(R.string.loot_set_outside),
                    value = actions.words(R.string.loot_by_launcher),
                ),
                NshRow.Text("managed-outside", label = managedOutsideText(), tone = NshTone.WARNING),
            )
            choice == null -> listOf(NshRow.Text(
                "in-use-filter", label = actions.words(R.string.loot_no_filter), description = actions.words(R.string.loot_choose_one),
            ))
            else -> {
                val label = if (choice.local) state.copies[choice.file]?.display ?: choice.file else choice.display
                listOf(actionRow(
                    "in-use-filter", label, LootFilterAction.Show(choice.author),
                    description = actions.words(if (choice.local) R.string.loot_rule_own_file else R.string.loot_rule_online),
                    value = if (choice.local) actions.words(R.string.loot_own) else choice.author,
                ))
            }
        }
    }

    private fun authorId(author: String) = "author:$author"

    private fun authorTitle() = when {
        local -> actions.words(R.string.loot_own)
        authorPage -> state.shown.orEmpty()
        else -> state.author(state.shown)?.name.orEmpty()
    }

    private fun authorRows(): List<NshRow.Action> = listOf(ownFilesRow()) + onlineAuthorRows()

    private fun ownFilesRow() = actionRow(
        authorId(LootFilters.LOCAL), actions.words(R.string.loot_own), LootFilterAction.Show(LootFilters.LOCAL),
        description = if (phone) ownCount else state.own.size.toString(),
        value = activeTag.takeIf { state.inUseChoice?.local == true },
    )

    private fun onlineAuthorRows(): List<NshRow.Action> = state.authors.map { author ->
        actionRow(
            authorId(author.author), author.author, LootFilterAction.Show(author.author),
            value = activeTag.takeIf { state.inUseChoice?.author == author.author },
        )
    }

    private fun authorStatus(): List<NshRow>? {
        if (state.authors.isNotEmpty()) return null
        return when (state.authorsLoad) {
            Load.FAILED -> listOf(
                authorsOffline(),
                actionRow("retry-authors", actions.words(R.string.loot_try_again), LootFilterAction.Retry),
            )
            Load.LOADING, Load.NONE -> listOf(NshRow.Progress("authors-loading"))
            Load.OK -> null
        }
    }

    private fun authorsOffline() = NshRow.Text(
        "authors-offline", label = actions.words(R.string.loot_authors_offline), tone = NshTone.WARNING,
    )

    private fun paneSections(filters: List<LootFilters.Filter>): List<NshSection> = buildList {
        if (!phone && state.authors.isEmpty() && state.authorsLoad == Load.FAILED) {
            add(NshSection("author-status", rows = listOf(authorsOffline())))
        }
        val author = state.shown
        add(NshSection(
            id = "author-overview:${author.orEmpty()}",
            title = if (authorPage) null else authorTitle(),
            description = actions.words(if (local) R.string.loot_rule_own else R.string.loot_rule_online),
            rows = buildList {
                authorLink()?.let(::add)
                paneNote()?.let(::add)
            },
        ))
        if (author != null) add(NshSection("filters:$author", rows = filterRows(author, filters)))
    }

    private fun authorLink(): NshRow.Action? {
        if (local) return actionRow("add-filter", actions.words(R.string.loot_add), LootFilterAction.Add)
        val page = state.author(state.shown)?.url?.let(LootFilters::authorPage) ?: return null
        return actionRow("author-page", actions.words(R.string.loot_author_page), LootFilterAction.Open(page), kind = NshActionKind.LINK)
    }

    private fun paneNote(): NshRow.Text? {
        val message = state.message
        if (message != null) return NshRow.Text("filter-note", label = actions.words(message), tone = state.messageTone.toNshTone())
        val words = when {
            !local && state.authorsLoad == Load.FAILED && state.authors.isNotEmpty() -> actions.words(R.string.loot_no_network_saved)
            state.managedOutside -> managedOutsideText()
            state.choice == null -> actions.words(R.string.loot_no_filter_note)
            else -> return null
        }
        return NshRow.Text("filter-note", label = words, tone = NshTone.WARNING)
    }

    private fun managedOutsideText(): String = state.launcherPick?.let {
        actions.words(R.string.loot_managed_outside_named, "${it.author} · ${it.file}")
    } ?: actions.words(R.string.loot_managed_outside)

    private fun filterRows(author: String, filters: List<LootFilters.Filter>): List<NshRow> = when {
        !local && state.listLoad == Load.FAILED -> listOf(
            NshRow.Text(
                "listing-error", label = actions.words(R.string.loot_error_title),
                description = actions.words(R.string.loot_error_body), tone = NshTone.ERROR,
            ),
            actionRow("retry-listing", actions.words(R.string.loot_try_again), LootFilterAction.Retry),
        )
        !local && filters.isEmpty() && state.listLoad != Load.OK -> listOf(NshRow.Progress(
            "listing-loading", label = actions.words(R.string.loot_loading_title), description = actions.words(R.string.loot_loading_body),
        ))
        local && filters.isEmpty() -> listOf(NshRow.Text(
            "no-local-filters", label = actions.words(R.string.loot_own_empty_title), description = actions.words(R.string.loot_own_empty_body),
        ))
        else -> filters.map { filterRow(author, it) }
    }

    private fun filterRow(author: String, filter: LootFilters.Filter): NshRow.Action {
        val pick = LootFilterAction.Pick(author, filter.file)
        val note = state.noteOn(filter.file)
        val description = when {
            note == NoteKind.USED -> actions.words(R.string.loot_works_next_start)
            local -> state.copies[filter.file]?.let { actions.words(R.string.loot_copy_of, it.author) }
                ?: actions.words(R.string.loot_added_here)
            filter.description.isNotEmpty() -> filter.description
            else -> actions.words(R.string.loot_no_description)
        }
        val (status, tone) = when {
            state.using == filter.file -> R.string.loot_slot_downloading to NshTone.INFO
            note == NoteKind.FAILED -> R.string.loot_slot_failed to NshTone.ERROR
            note == NoteKind.COPIED -> R.string.loot_slot_copied to NshTone.SUCCESS
            note == NoteKind.REMOVED -> R.string.loot_slot_removed to NshTone.INFO
            state.inUse(author, filter.file) -> R.string.loot_in_use_tag to NshTone.SUCCESS
            else -> null to null
        }
        val selected = picked == pick
        return actionRow(
            "filter:$author:${filter.file}", filter.display, pick,
            description = description, value = status?.let { actions.words(it) }, tone = tone,
        ).copy(
            selected = selected,
            checked = state.inUse(author, filter.file),
            descriptionTone = when {
                note == NoteKind.USED -> NshDescriptionTone.SUCCESS
                !local && filter.description.isEmpty() && !selected -> NshDescriptionTone.FAINT
                else -> null
            },
            accessory = if (selected) fileAction(filter) else null,
        )
    }

    private fun fileAction(filter: LootFilters.Filter): NshAction? {
        if (state.inUse(state.shown, filter.file) || state.using == filter.file) return null
        val target = "${state.shown}:${filter.file}"
        return when (state.noteOn(filter.file)) {
            NoteKind.REMOVED -> button("undo-filter:$target", actions.words(R.string.loot_undo), LootFilterAction.Undo, NshActionKind.LINK)
            NoteKind.FAILED, NoteKind.COPIED -> null
            else -> if (local) {
                button("remove-filter:$target", actions.words(R.string.loot_remove_short), LootFilterAction.Remove(filter.file), NshActionKind.DANGER)
            } else {
                button("keep-filter:$target", actions.words(R.string.loot_keep), LootFilterAction.Keep(filter), NshActionKind.LINK)
            }
        }
    }

    private fun useAction(filter: LootFilters.Filter?): NshAction {
        val inUse = filter != null && state.inUse(state.shown, filter.file)
        val target = filter?.let { "${state.shown}:${it.file}" } ?: "none"
        val title = actions.words(if (inUse) R.string.loot_in_use_button else R.string.loot_use)
        val canUse = filter != null && !inUse && state.using == null
        return actions.button("use-filter:$target", title, enabled = canUse, kind = NshActionKind.PRIMARY) {
            filter?.let { onAction(LootFilterAction.Use(it)) }
        }
    }

    private fun links() = listOf(
        actionRow(
            "help-filters", actions.words(R.string.loot_help), LootFilterAction.Open(LootFilters.HELP_URL),
            description = actions.words(R.string.loot_help_body), kind = NshActionKind.LINK,
        ),
        actionRow(
            "compare-filters", actions.words(R.string.loot_compare), LootFilterAction.Open(LootFilters.COMPARE_URL),
            description = actions.words(R.string.loot_compare_body), kind = NshActionKind.LINK,
        ),
    )

    private fun actionRow(
        id: String,
        label: String,
        command: LootFilterAction,
        description: String? = null,
        value: String? = null,
        tone: NshTone? = null,
        kind: NshActionKind? = null,
    ): NshRow.Action {
        val action = button(id, label, command, kind)
        return NshRow.Action(id, action, label = label, description = description, value = value, tone = tone)
    }

    private fun button(id: String, label: String, command: LootFilterAction, kind: NshActionKind? = null): NshAction {
        val action = actions.button(id, label, kind = kind) { onAction(command) }
        return if (command is LootFilterAction.Open) {
            action.copy(accessibilityLabel = actions.words(R.string.loot_opens_browser, label))
        } else action
    }
}
