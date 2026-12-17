package com.pd2launcher.app.control

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The engine's current decisions for the check or update before Play. */
@Serializable
data class PlayDecisions(
    @SerialName("check_before_play") val checkBeforePlay: Boolean,
    val auditing: Boolean,
    @SerialName("offer_still_available") val offerStillAvailable: Boolean,
    val check: Check,
    val update: Update,
) {
    @Serializable
    data class Check(
        val unobserved: Outcome,
        @SerialName("after_audit") val afterAudit: Outcome,
        @SerialName("after_answer") val afterAnswer: Outcome,
    ) {
        /** Choose the engine's answer using evidence observed since Check again was sent. */
        fun resolve(auditSeen: Boolean, answered: Boolean): Outcome = when {
            answered && afterAnswer != Outcome.WAIT -> afterAnswer
            auditSeen && afterAudit != Outcome.WAIT -> afterAudit
            else -> unobserved
        }
    }

    @Serializable
    enum class Outcome {
        @SerialName("wait") WAIT,
        @SerialName("offer_update") OFFER_UPDATE,
        @SerialName("play") PLAY,
        @SerialName("play_after_failed_check") PLAY_AFTER_FAILED_CHECK,
        @SerialName("drop") DROP,
    }

    @Serializable
    enum class Update {
        @SerialName("waiting") WAITING,
        @SerialName("running") RUNNING,
        @SerialName("succeeded") SUCCEEDED,
        @SerialName("stopped") STOPPED,
    }
}
