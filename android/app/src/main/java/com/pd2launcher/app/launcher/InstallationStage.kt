package com.pd2launcher.app.launcher

import com.pd2launcher.app.control.Command
import com.pd2launcher.app.control.Decision
import com.pd2launcher.app.control.FilePart
import com.pd2launcher.app.control.FixNeeds
import com.pd2launcher.app.control.GameFileCheckState
import com.pd2launcher.app.control.Job
import com.pd2launcher.app.control.NextStep
import com.pd2launcher.app.control.OperationStatus
import com.pd2launcher.app.control.PartCheck
import com.pd2launcher.app.control.PartFileState
import com.pd2launcher.app.control.Snapshot

/**
 * The Fix the player pressed, with the files it repairs as the check listed them then, and whether
 * Blizzard's installers were saved and verified then (the game's Fix downloads them otherwise).
 * [update]: PD2's update, which a stopped Fix for PD2 needed, runs in its place.
 */
internal data class FixRequest(val part: FilePart, val files: List<String>, val installersSaved: Boolean, val update: Boolean = false)

/** What Fix (or the stopped Fix's main action) does, by what the engine says the part's Fix needs. */
internal sealed interface FixAction {
    /** The Fix itself. */
    data class Run(val command: Command) : FixAction

    /** The game's stored CD keys could not be read: the key screen, then the Fix with those keys. */
    data object EnterKeys : FixAction

    /** PD2's files belong to a newer PD2: its update, then the same check. */
    data object Update : FixAction {
        val command: Command = Command.ApplyUpdate
    }

    companion object {
        fun of(part: FilePart, decision: Decision): FixAction = when (decision.needs) {
            FixNeeds.KEYS -> EnterKeys
            FixNeeds.UPDATE -> Update
            null -> Run(fixCommand(part))
        }
    }
}

/**
 * Where an installed game stands in the engine's installation check ([com.pd2launcher.app.control.InstallationCheck]),
 * when that needs its own screen over Play: the check runs, a part waits for the player's Ignore or
 * Fix, a Fix runs or stopped. Null: nothing to show over Play. The engine decides every step; this
 * only follows its `next` and its jobs.
 */
internal sealed interface InstallationStage {
    /** The check runs, or was asked for ([pending]) and has not started yet. [again]: it follows a Fix. */
    data class Checking(val again: Boolean, val percent: Int?) : InstallationStage

    /** The check could not finish: Check again. */
    data object CheckFailed : InstallationStage

    /** The check's result while a part waits for the player, after Back from its prompt: Continue returns to it. */
    data object Checked : InstallationStage

    /** [part] waits for the player; the game is asked first. [asksNext]: PD2 is asked after it. */
    data class Decide(val part: FilePart, val decision: Decision, val asksNext: Boolean = false) : InstallationStage

    /** [part]'s Fix runs ([request]: as pressed in this activity, when it was). */
    data class Fixing(val part: FilePart, val request: FixRequest?) : InstallationStage

    /** [part]'s Fix did not finish ([failure]: the engine's code); the check ran again and offers it again. */
    data class FixStopped(val part: FilePart, val failure: String?, val decision: Decision) : InstallationStage

    companion object {
        private val STOPPED = setOf(OperationStatus.FAILED, OperationStatus.CANCELLED, OperationStatus.INDETERMINATE)

        /** [deciding]: false after Back from a prompt, which then shows the check's result ([Checked]). */
        fun of(snapshot: Snapshot, pending: Boolean, fix: FixRequest?, repairOpen: Boolean, showStop: Boolean = true, deciding: Boolean = true): InstallationStage? {
            val check = snapshot.flow.installation
            val fileCheck = snapshot.gameFileCheck
            // PD2's update in place of its Fix shows as that Fix.
            val updating = fix?.takeIf { it.update }
            (snapshot.activeJob?.let(::fixedPart) ?: FilePart.PD2.takeIf { updating != null && snapshot.activeJob == Job.UPDATE })?.let { part ->
                return Fixing(part, fix?.takeIf { it.part == part })
            }
            val lastFix = snapshot.operation?.takeIf { it.job?.let(::fixedPart) != null || (updating != null && it.job == Job.UPDATE) }
            val afterFix = lastFix != null
            // Repair's own Check game files shows on Repair; the opening check and a Fix's recheck here.
            val ours = pending || !repairOpen
            return when (val next = check.next) {
                is NextStep.Decide -> {
                    val (part, decision) = next.game?.let { FilePart.GAME to it } ?: (FilePart.PD2 to checkNotNull(next.pd2))
                    if (showStop && lastFix != null && (fixedPart(checkNotNull(lastFix.job)) ?: FilePart.PD2) == part && lastFix.status in STOPPED) {
                        FixStopped(part, lastFix.failure, decision)
                    } else if (!deciding) {
                        Checked
                    } else {
                        Decide(part, decision, asksNext = part == FilePart.GAME && next.pd2 != null)
                    }
                }
                else -> when {
                    !ours -> null
                    fileCheck?.state == GameFileCheckState.RUNNING ->
                        Checking(afterFix, com.pd2launcher.app.GameFileCheck.percent(fileCheck))
                    next != NextStep.Check -> null
                    fileCheck?.state == GameFileCheckState.FAILED -> CheckFailed
                    pending -> Checking(afterFix, null)
                    else -> null
                }
            }
        }

        fun fixedPart(job: Job): FilePart? = when (job) {
            Job.FIX_GAME -> FilePart.GAME
            Job.FIX_PD2 -> FilePart.PD2
            else -> null
        }

        /** The files of [part] a Fix repairs now: every listed one the player did not ignore. */
        fun openFiles(part: PartCheck): List<String> = when (part) {
            is PartCheck.Mismatch -> part.files
            is PartCheck.Missing -> part.files
            is PartCheck.Unreadable -> part.files
            else -> emptyList()
        }.filter { it.state != PartFileState.IGNORED }.map { it.path }
    }
}

/** Ignore, when the engine offers it for this part: a readable mismatch, never a missing or unreadable file. */
internal val InstallationStage.Decide.ignore: Command? get() = Command.IgnoreGameFiles(part).takeIf { decision.ignore }

/** Fix (or Try again after a stopped one): the engine repairs the part's open files, then checks everything again. */
internal fun fixCommand(part: FilePart): Command = Command.FixGameFiles(part)
