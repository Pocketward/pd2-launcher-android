package com.pd2launcher.app

import androidx.annotation.StringRes
import com.pd2launcher.app.control.Command
import com.pd2launcher.app.control.EngineMessage
import com.pd2launcher.app.control.Game
import com.pd2launcher.app.control.GameFileState
import com.pd2launcher.app.control.GamePart
import com.pd2launcher.app.control.Host
import com.pd2launcher.app.control.Installation
import com.pd2launcher.app.control.Job
import com.pd2launcher.app.control.Pd2Check
import com.pd2launcher.app.control.Snapshot
import com.pd2launcher.app.control.GameFileCheck as Check
import com.pd2launcher.app.control.GameFileCheckState

/**
 * Check game files: the engine compares the game's files with the official files of Diablo II,
 * Lord of Destruction and PD2. The check itself only reports: what it finds is the installation
 * check's Ignore or Fix decision ([com.pd2launcher.app.launcher.InstallationStage]), and a Fix is
 * its own job. Repair offers it ([shown]), and so does a question after an import made the game
 * ready ([ImportCheckOffer]).
 */
object GameFileCheck {
    /** The engine's capability in its welcome; an engine without it gets no Check game files. */
    const val CAPABILITY = "game_file_check"

    fun capable(welcome: EngineMessage.Welcome): Boolean = CAPABILITY in welcome.capabilities

    /**
     * The installations the engine checks (with a game folder recorded): an installed game, also
     * one without Project Diablo 2 (then only Diablo II and Lord of Destruction are checked).
     */
    private val INSTALLED = setOf(
        Installation.READY, Installation.NEEDS_RUNTIME, Installation.NEEDS_CLIENT, Installation.REPAIR_REQUIRED, Installation.INDETERMINATE,
    )

    /**
     * Whether Repair shows Check game files: the engine can do it ([capable]) and a game is
     * installed. The snapshot names a game folder only when it is used in place (`game_folder`);
     * the app's own folder has none, so only a named folder that is gone hides the action.
     */
    fun shown(snapshot: Snapshot?, capable: Boolean): Boolean =
        capable && snapshot != null && snapshot.installation in INSTALLED && snapshot.gameFolder?.available != false

    /** Whether a press of Check game files can start it now: no job, no game, no audit, no check of its own runs. */
    fun startable(snapshot: Snapshot?): Boolean =
        snapshot != null && snapshot.activeJob == null && snapshot.game == Game.IDLE && snapshot.host != Host.CHECKING &&
            snapshot.gameFileCheck?.state != GameFileCheckState.RUNNING

    /** The running check's percent, from its bytes; null while the engine knows no total yet. */
    fun percent(check: Check): Int? =
        if (check.totalBytes > 0) (check.doneBytes.coerceAtLeast(0) * 100 / check.totalBytes).toInt().coerceIn(0, 100) else null

    /** Whether the PD2 files were checked; an engine without the `pd2` field always checked them. */
    fun pd2Checked(check: Check): Boolean = check.pd2 != Pd2Check.NOT_CHECKED

    /** The line under a finished check's result that says the PD2 files were not checked (no network). */
    fun pd2NotCheckedShown(check: Check): Boolean = check.state == GameFileCheckState.DONE && !pd2Checked(check)

    /**
     * The service log's line for a finished check: what players cannot tell us when they send their
     * logs (the counts per part, each file that is not Good, whether PD2 was compared, how long it
     * took). [millis] is null when the app did not see the start. At most [LISTED] files by name.
     */
    fun doneLine(check: Check, millis: Long?): String {
        val took = millis?.let { " in %.1f s".format(java.util.Locale.ROOT, it / 1000.0) } ?: ""
        val pd2 = if (pd2Checked(check)) "PD2 compared with its current files" else "PD2 not checked (no network)"
        val counts = check.problems.groupingBy { it.part to it.state }.eachCount().entries
            .sortedWith(compareBy({ it.key.first.ordinal }, { it.key.second.ordinal }))
            .joinToString(", ") { (key, count) -> "${key.first.name} ${key.second.name.lowercase()} $count" }
        val named = check.problems.take(LISTED).joinToString(", ") { "${it.path} (${it.state.name.lowercase()})" }
        val more = if (check.problems.size > LISTED) ", and ${check.problems.size - LISTED} more" else ""
        val problems = if (check.problems.isEmpty()) "" else "; not good: $counts: $named$more"
        return "game file check done$took: ${check.good} of ${check.checked} files good; $pd2$problems"
    }

    /** How many files that are not Good [doneLine] names. */
    const val LISTED = 20

    /** One part's result in a finished check: how many of its files are Different, Missing and Unreadable (all 0: all match). */
    data class PartResult(val part: GamePart, val different: Int, val missing: Int, val unreadable: Int = 0)

    /**
     * Each part the check compared, in the order D2, LoD, PD2: PD2 only when its files were
     * compared ([pd2Checked]). A part with no problem says that all its files match.
     */
    fun partResults(check: Check): List<PartResult> =
        GamePart.entries.filter { it != GamePart.PD2 || pd2Checked(check) }.map { part ->
            val problems = check.problems.filter { it.part == part }
            PartResult(
                part,
                problems.count { it.state == GameFileState.DIFFERENT },
                problems.count { it.state == GameFileState.MISSING },
                problems.count { it.state == GameFileState.UNREADABLE },
            )
        }

    @StringRes
    fun partText(part: GamePart): Int = when (part) {
        GamePart.D2 -> R.string.game_file_check_part_d2
        GamePart.LOD -> R.string.game_file_check_part_lod
        GamePart.PD2 -> R.string.game_file_check_part_pd2
    }

    @StringRes
    fun stateText(state: GameFileState): Int = when (state) {
        GameFileState.DIFFERENT -> R.string.game_file_check_different
        GameFileState.MISSING -> R.string.game_file_check_missing
        GameFileState.UNREADABLE -> R.string.game_file_check_unreadable
    }
}

/**
 * The question after an import made the game ready, once (owner, 2026-11-16). [FILES]: the app
 * installed PD2 itself after an import of Diablo II alone, so only the copy of Diablo II and Lord of
 * Destruction is in doubt: "Check the imported files?". [OFFICIAL_OR_MODDED]: the import kept the
 * folder's own PD2, which can be modded or out of date: "Is this the official Project Diablo 2?"
 * Modded turns game updates off and checks nothing; Update and check turns them on, updates PD2,
 * then checks every file, as the check compares with PD2's newest files.
 */
enum class ImportQuestion { FILES, OFFICIAL_OR_MODDED }

/** The player's answer to the [ImportQuestion]. */
enum class ImportAnswer { CHECK, SKIP, MODDED, OFFICIAL }

/**
 * Whether an import made the game ready, so the app asks once about the imported files
 * ([ImportQuestion]). The session sent an import (`import_existing_install`, [sent])
 * that the engine did not refuse ([refused]), and the app's own record then turns Installed
 * ([recordChanged]), also through an Install Project Diablo 2 after an import of Diablo II alone.
 * A download, Install Diablo II's keys, another source and Start over forget the import: the Fast
 * installer and Blizzard's installers never ask. An engine that ends forgets it too: its import
 * did not finish. Worker thread only.
 */
internal class ImportCheckOffer {
    /** The `seq` of the import command sent last, until another install start or its end. */
    private var importSeq: Long? = null

    /** The app installed PD2 after the import ([Command.InstallProjectDiablo]): the folder's own PD2 is not in use. */
    private var installedPd2 = false

    fun sent(command: Command, seq: Long) {
        when (command) {
            is Command.ImportExistingInstall -> {
                importSeq = seq
                installedPd2 = false
            }
            is Command.InstallProjectDiablo -> installedPd2 = true
            is Command.DownloadAll, is Command.StartOver, is Command.UseBlizzardDownload, is Command.SelectInstallerMedia -> importSeq = null
            else -> {}
        }
    }

    /** Install Diablo II's keys went to the engine: an install with Blizzard's installers or the Fast installer. */
    fun authorized() {
        importSeq = null
    }

    /**
     * The engine refused command [seq]. The import goes when it is that command and [snapshot]
     * shows no import at work: a refusal can carry the newest seq of another command (the
     * [InstallWork.refused] rule).
     */
    fun refused(seq: Long, snapshot: Snapshot?) {
        if (seq != importSeq) return
        val working = snapshot?.activeJob == Job.INSTALL_BASE_GAME ||
            (snapshot?.operation?.job == Job.INSTALL_BASE_GAME && !OperationStart.terminal(snapshot))
        if (!working) importSeq = null
    }

    fun engineGone() {
        importSeq = null
    }

    /** The app's record changed to [record]; not null: the import made the game ready, ask this now (once). */
    fun recordChanged(record: SetupRecord): ImportQuestion? {
        val asks = when {
            record != SetupRecord.INSTALLED || importSeq == null -> null
            installedPd2 -> ImportQuestion.FILES
            else -> ImportQuestion.OFFICIAL_OR_MODDED
        }
        if (record != SetupRecord.STARTED) importSeq = null
        return asks
    }
}
