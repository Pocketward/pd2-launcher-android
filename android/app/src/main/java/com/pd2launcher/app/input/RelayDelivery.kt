package com.pd2launcher.app.input

import com.pd2launcher.app.GameResolution.PictureRect
import java.io.IOException
import java.util.concurrent.Executors

/** One writer for a relay socket, independent of the views that take turns driving it. */
internal class RelayDelivery(
    private val write: (List<RelayEvent>) -> Unit,
    private val closeSocket: () -> Unit,
) : AutoCloseable {
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "pd2-input").apply { isDaemon = true }
    }
    private val pointer = PointerBounds()

    val isOpen: Boolean get() = !writer.isShutdown

    fun send(events: List<RelayEvent>, pointerArea: PictureRect?, onWritten: (() -> Unit)?): Boolean {
        if (events.isEmpty()) return false
        val batch = events.toList()
        return enqueue {
            try {
                write(if (pointerArea == null) batch else pointer.withArea(batch, pointerArea))
            } catch (_: IOException) {
                close()
                return@enqueue
            }
            onWritten?.invoke()
        }
    }

    fun afterWrites(action: () -> Unit) {
        enqueue(action)
    }

    @Synchronized
    private fun enqueue(action: () -> Unit): Boolean {
        if (!isOpen) return false
        writer.execute(action)
        return true
    }

    /** When the relay ends, discard pending input and wake any blocked socket operation. */
    override fun close() {
        synchronized(this) {
            if (!isOpen) return
            writer.shutdownNow()
        }
        closeSocket()
    }
}
