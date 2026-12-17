package com.pd2launcher.app.launcher

import com.pd2launcher.app.OperationStart
import com.pd2launcher.app.Refusal
import com.pd2launcher.app.SessionStatus
import com.pd2launcher.app.control.Installer
import com.pd2launcher.app.control.Job
import com.pd2launcher.app.control.SourceStart

/** Bind one tap on Install or Retry to its folder and engine. Never restore it from saved pages. */
internal class ImportRequest private constructor(
    private val path: String,
    private val connection: Long,
    private val sequence: Long,
    private val previousRefusal: Refusal?,
    private val downloading: Boolean,
) {
    enum class State { WAITING, READY, CANCELLED }

    fun observe(status: SessionStatus): State {
        val snapshot = status.snapshot ?: return State.CANCELLED
        val seq = status.snapshotSeq ?: return State.CANCELLED
        val folder = snapshot.installer as? Installer.Existing ?: return State.CANCELLED
        if (status.engine != SessionStatus.Engine.CONNECTED || status.connectionId != connection ||
            seq < sequence || folder.path != path || folder.problem != null ||
            (status.refusal != null && status.refusal != previousRefusal)
        ) return State.CANCELLED
        if (!downloading) return if (seq == sequence) State.READY else State.CANCELLED
        // Retry can still show the result of the earlier download as the command is sent.
        if (seq == sequence || snapshot.activeJob != null || !OperationStart.terminal(snapshot)) return State.WAITING
        return if (snapshot.operation?.job == Job.DOWNLOAD && snapshot.flow.install.importCanStart) State.READY else State.CANCELLED
    }

    companion object {
        fun begin(status: SessionStatus, start: SourceStart): ImportRequest? {
            if (start != SourceStart.IMPORT && start != SourceStart.DOWNLOAD_FOR_IMPORT) return null
            val folder = status.snapshot?.installer as? Installer.Existing ?: return null
            val seq = status.snapshotSeq ?: return null
            return ImportRequest(folder.path, status.connectionId, seq, status.refusal, start == SourceStart.DOWNLOAD_FOR_IMPORT)
        }
    }
}
