package com.pd2launcher.app

/** When the game's sound is silent: always muted, never paused, so the ring keeps draining. */
object GameAudioMute {
    fun muted(focusLost: Boolean, inBackground: Boolean, soundInBackground: Boolean): Boolean =
        focusLost || (inBackground && !soundInBackground)
}

/**
 * Owns audio-focus requests and recovery for one game sound player. Visibility controls background
 * muting; returning interaction to an already visible game can recover a permanent loss too.
 * The player serializes these operations with its native output lifetime.
 */
class GameAudioFocus(
    private val acquire: () -> Boolean,
    private val release: () -> Unit,
) {
    enum class Change { GAINED, TRANSIENT_LOSS, LOST }

    private var started = false
    private var gameRunning = false
    private var inBackground = false
    private var soundInBackground = true
    private var held = false
    private var lost = false
    private var retryBlocked = false

    val muted: Boolean
        get() = GameAudioMute.muted(lost, inBackground, soundInBackground)

    fun start() {
        started = true
        update()
    }

    fun stop() {
        started = false
        abandon()
        lost = false
        retryBlocked = false
    }

    fun setBackground(inBackground: Boolean, soundInBackground: Boolean, gameRunning: Boolean) {
        if (this.inBackground && !inBackground) retryBlocked = false
        this.inBackground = inBackground
        this.soundInBackground = soundInBackground
        this.gameRunning = gameRunning
        update()
    }

    /** The player returned to the game's window; ordinary status updates must not steal focus. */
    fun recover(): Boolean {
        if (!started || !gameRunning || inBackground || held) return false
        retryBlocked = false
        update()
        return true
    }

    fun changed(change: Change) {
        if (!started || !gameRunning || !held) return
        lost = change != Change.GAINED
        if (change == Change.LOST) {
            abandon()
            retryBlocked = true
        }
    }

    private fun update() {
        if (!started) return
        if (!gameRunning) {
            abandon()
            lost = false
            retryBlocked = false
        } else if (!inBackground && !held && !retryBlocked) {
            held = acquire()
            lost = !held
            retryBlocked = !held
        }
    }

    private fun abandon() {
        if (held) release()
        held = false
    }
}
