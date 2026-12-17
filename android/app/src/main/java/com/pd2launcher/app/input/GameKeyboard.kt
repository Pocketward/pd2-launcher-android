package com.pd2launcher.app.input

/**
 * Guest key ownership for one game's input, used on the main thread. Submit the returned batches
 * in call order to that game's relay. Producers keep their own binding and gesture state.
 */
internal class GameKeyboard {
    enum class Source { PAD, CUSTOM, EDITOR }

    /** The down batch and identity of one timed shortcut. */
    class Chord internal constructor(val down: List<RelayEvent>)

    private sealed interface Press {
        data class Physical(val deviceId: Int, val keyCode: Int, val downTime: Long) : Press
        data class Bound(val source: Source, val keysym: Int) : Press
        data class Quick(val chord: Chord) : Press
    }

    private val held = linkedMapOf<Press, List<Int>>()
    private val owners = mutableMapOf<Int, Int>()

    fun physicalDown(deviceId: Int, keyCode: Int, downTime: Long, keysym: Int, repeatCount: Int): List<RelayEvent> {
        if (repeatCount != 0) return emptyList()
        val press = Press.Physical(deviceId, keyCode, downTime)
        val previous = physicalPress(deviceId, keyCode)
        if (previous != null && downTime <= previous.downTime) return emptyList()
        val down = acquire(press, keysym)
        // A fresh initial down can take over a press whose up was lost. Acquiring first keeps the
        // symbol held continuously when the mapping agrees, while the old up loses its identity.
        return if (previous == null) down else release(previous) + down
    }

    fun physicalUp(deviceId: Int, keyCode: Int, downTime: Long): List<RelayEvent> =
        release(Press.Physical(deviceId, keyCode, downTime))

    /** An outgoing editor may end only the exact press that its hardware event started. */
    fun capturePhysicalRelease(deviceId: Int, keyCode: Int, downTime: Long): (() -> List<RelayEvent>)? {
        val press = physicalPress(deviceId, keyCode)?.takeIf { it.downTime == downTime } ?: return null
        return { if (physicalPress(deviceId, keyCode) === press) release(press) else emptyList() }
    }

    private fun physicalPress(deviceId: Int, keyCode: Int): Press.Physical? {
        for (press in held.keys) {
            if (press is Press.Physical && press.deviceId == deviceId && press.keyCode == keyCode) return press
        }
        return null
    }

    fun releaseDevice(deviceId: Int): List<RelayEvent> =
        releaseWhere { it is Press.Physical && it.deviceId == deviceId }

    /** Brings one producer's key transitions through ownership, with pointer events in place. */
    fun route(source: Source, events: List<RelayEvent>): List<RelayEvent> {
        if (events.none { it is RelayEvent.Key }) return events
        return buildList {
            for (event in events) {
                when (event) {
                    is RelayEvent.Key -> {
                        val press = Press.Bound(source, event.keysym)
                        addAll(if (event.down) acquire(press, event.keysym) else release(press))
                    }
                    else -> add(event)
                }
            }
        }
    }

    fun tap(keysyms: Iterable<Int>): List<RelayEvent> =
        buildList {
            for (keysym in keysyms) {
                if (keysym !in owners) {
                    add(RelayEvent.Key(keysym, true))
                    add(RelayEvent.Key(keysym, false))
                }
            }
        }

    fun pressChord(keysyms: List<Int>): Chord {
        val symbols = keysyms.distinct()
        val chord = Chord(acquireSymbols(symbols))
        held[Press.Quick(chord)] = symbols
        return chord
    }

    fun releaseChord(chord: Chord): List<RelayEvent> = release(Press.Quick(chord))

    /** Suspend the keyboard while the view keeps its on-screen controls available. */
    fun releaseKeyboard(): List<RelayEvent> = releaseWhere { it is Press.Physical || it is Press.Quick }

    fun releaseSource(source: Source): List<RelayEvent> = releaseWhere { it is Press.Bound && it.source == source }

    fun releaseAll(): List<RelayEvent> = releaseWhere { true }

    private fun acquire(press: Press, keysym: Int): List<RelayEvent> {
        val symbols = listOf(keysym)
        if (held.putIfAbsent(press, symbols) != null) return emptyList()
        return acquireSymbols(symbols)
    }

    private fun acquireSymbols(symbols: List<Int>): List<RelayEvent> = buildList {
        for (keysym in symbols) {
            val count = owners.getOrDefault(keysym, 0)
            owners[keysym] = count + 1
            if (count == 0) add(RelayEvent.Key(keysym, true))
        }
    }

    private fun release(press: Press): List<RelayEvent> {
        val symbols = held.remove(press) ?: return emptyList()
        return buildList {
            for (keysym in symbols.asReversed()) {
                val count = owners.getValue(keysym)
                if (count == 1) {
                    owners.remove(keysym)
                    add(RelayEvent.Key(keysym, false))
                } else {
                    owners[keysym] = count - 1
                }
            }
        }
    }

    private fun releaseWhere(matches: (Press) -> Boolean): List<RelayEvent> =
        held.keys.filter(matches).asReversed().flatMap(::release)
}
