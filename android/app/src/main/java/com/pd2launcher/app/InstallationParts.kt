package com.pd2launcher.app

import com.pd2launcher.app.control.GameFileCheckState
import com.pd2launcher.app.control.GamePart
import com.pd2launcher.app.control.PartCheck
import com.pd2launcher.app.control.PartFile
import com.pd2launcher.app.control.PartFileState
import com.pd2launcher.app.control.RuntimeCheck
import com.pd2launcher.app.control.Snapshot

/**
 * The installation check's four parts as rows, in check order: the system (this device and whether
 * it runs the game), the runtime (the game support files and the Windows environment), the game
 * (Diablo II and Lord of Destruction) and PD2. Only words and tones: the engine's projection
 * ([com.pd2launcher.app.control.InstallationCheck]) decides what each part needs.
 */
object InstallationParts {
    const val SYSTEM = "system"
    const val RUNTIME = "runtime"
    const val GAME = "game"
    const val PD2 = "pd2"

    /** This device: Android's version and GPU, and the engine's host check; the worst of the two. */
    fun system(device: CheckRow, host: CheckRow): CheckRow {
        val tone = worst(device.tone, host.tone)
        val lines = device.lines + host.lines.takeIf { host.tone != Tone.OK }.orEmpty()
        return CheckRow(R.string.part_system, tone, lines, id = SYSTEM)
    }

    /** The game support files while they are not ready; then the engine's runtime part. */
    fun runtime(userland: CheckRow, snapshot: Snapshot?): CheckRow {
        if (userland.tone != Tone.OK || snapshot == null) return userland.copy(label = R.string.part_runtime, id = RUNTIME)
        return when (snapshot.flow.installation.runtime) {
            RuntimeCheck.GOOD -> CheckRow(R.string.part_runtime, Tone.OK, listOf(Line(R.string.runtime_ready)), id = RUNTIME)
            RuntimeCheck.MISSING -> CheckRow(R.string.part_runtime, Tone.WAITING, listOf(Line(R.string.runtime_missing)), id = RUNTIME)
            RuntimeCheck.NEEDS_REPAIR -> CheckRow(R.string.part_runtime, Tone.ERROR, listOf(Line(R.string.runtime_needs_repair)), id = RUNTIME)
        }
    }

    /**
     * Diablo II and Lord of Destruction. [decides]: this part's prompt shows, so its files are listed.
     */
    fun game(snapshot: Snapshot, decides: Boolean = false): CheckRow =
        part(R.string.part_game, snapshot.flow.installation.game, snapshot, decides, asked = false).copy(id = GAME)

    /** Project Diablo 2. [decides]: its prompt shows. While the game's prompt shows, PD2 is "Asked next". */
    fun pd2(snapshot: Snapshot, decides: Boolean = false, askedNext: Boolean = false): CheckRow {
        val check = snapshot.flow.installation
        // Without the game there is no PD2 either: both come with Fast Install or Import.
        val game = check.game
        if (game is PartCheck.Missing && game.files.isEmpty()) {
            return CheckRow(R.string.part_pd2, Tone.WAITING, listOf(Line(R.string.part_not_installed)), id = PD2)
        }
        return part(R.string.part_pd2, check.pd2, snapshot, decides, askedNext).copy(id = PD2)
    }

    /** An available PD2 update, apart from damage; null when there is none. */
    fun pd2Update(snapshot: Snapshot): CheckRow? =
        CheckRow(R.string.pd2_update_row, Tone.WAITING, listOf(Line(R.string.pd2_update_available_row)), id = "pd2-update")
            .takeIf { snapshot.flow.installation.pd2UpdateAvailable }

    private fun part(label: Int, check: PartCheck, snapshot: Snapshot, decides: Boolean, asked: Boolean): CheckRow {
        if (asked) return CheckRow(label, Tone.WARNING, listOf(Line(R.string.part_asked_next)))
        return when (check) {
            PartCheck.NotChecked -> {
                val running = snapshot.gameFileCheck?.takeIf { it.state == GameFileCheckState.RUNNING }
                if (running != null) {
                    CheckRow(label, Tone.WORKING, listOf(Line(R.string.part_checking)), GameFileCheck.percent(running)?.let { it / 100f })
                } else CheckRow(label, Tone.PENDING, listOf(Line(R.string.part_waiting)))
            }
            PartCheck.Good -> CheckRow(label, Tone.OK, listOf(Line(R.string.part_files_match)))
            is PartCheck.Ignored -> CheckRow(
                label, Tone.OK, listOf(Line(R.string.part_files_match_ignored, check.files.size)), files = files(check.files, snapshot),
            )
            is PartCheck.Missing -> if (check.files.isEmpty()) {
                CheckRow(label, Tone.WAITING, listOf(Line(R.string.part_not_installed)))
            } else problem(label, Tone.ERROR, check.files, snapshot, decides)
            is PartCheck.Unreadable -> problem(label, Tone.ERROR, check.files, snapshot, decides)
            is PartCheck.Mismatch -> problem(label, Tone.WARNING, check.files, snapshot, decides)
        }
    }

    private fun problem(label: Int, tone: Tone, files: List<PartFile>, snapshot: Snapshot, decides: Boolean): CheckRow =
        CheckRow(label, tone, counts(files), files = if (decides) files(files, snapshot) else emptyList(), separator = ", ")

    /** "1 different", "1 ignored": each state with files, in a fixed order; a part's row joins them. */
    fun counts(files: List<PartFile>): List<Line> =
        PartFileState.entries.mapNotNull { state ->
            val count = files.count { it.state == state }.takeIf { it > 0 } ?: return@mapNotNull null
            Line(
                when (state) {
                    PartFileState.DIFFERENT -> R.string.game_file_check_count_different
                    PartFileState.MISSING -> R.string.game_file_check_count_missing
                    PartFileState.UNREADABLE -> R.string.game_file_check_count_unreadable
                    PartFileState.IGNORED -> R.string.part_count_ignored
                },
                count,
            )
        }

    /** The files, with Diablo II or Lord of Destruction named from the check's own list; PD2's files name no part. */
    private fun files(files: List<PartFile>, snapshot: Snapshot): List<CheckedFile> = files.map { file ->
        val part = snapshot.gameFileCheck?.problems?.firstOrNull { it.path == file.path }?.part
        CheckedFile(
            file.path, file.state,
            when (part) {
                GamePart.D2 -> R.string.part_d2
                GamePart.LOD -> R.string.part_lod
                GamePart.PD2, null -> null
            },
        )
    }

    private fun worst(a: Tone, b: Tone): Tone {
        val order = listOf(Tone.ERROR, Tone.WARNING, Tone.PENDING, Tone.WORKING, Tone.WAITING, Tone.OK)
        return order.first { it == a || it == b }
    }
}
