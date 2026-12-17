package com.pd2launcher.app

import android.util.Size
import android.view.Surface
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The X screen's framebuffer as Xvfb lays it out ([Framebuffer]): an XWD header (25 32-bit
 * fields in Xvfb's byte order written as big-endian, then the window name), the colormap
 * ([ncolors] entries of 12 bytes), then the pixels.
 */
data class XwdHeader(val width: Int, val height: Int, val bitsPerPixel: Int, val bytesPerLine: Int, val pixelOffset: Long) {
    /**
     * A 32-bit screen of sizes the copy can take: each side 1 to [MAX_SIDE], lines at least as long
     * as the width's pixels (counted in 64 bits) and whole pixels long. The header is in memory a
     * guest can write; frame_copy.c checks the same.
     */
    val plausible: Boolean
        get() = bitsPerPixel == 32 && width in 1..MAX_SIDE && height in 1..MAX_SIDE &&
            bytesPerLine > 0 && bytesPerLine % 4 == 0 && bytesPerLine.toLong() >= width * 4L

    companion object {
        const val SIZE = 100
        /** The largest X screen side taken (frame_copy.c's MAX_SIDE). */
        const val MAX_SIDE = 16384
        private const val FILE_VERSION = 7
        private const val COLOR_SIZE = 12

        /** The header in [bytes] (at least [SIZE]), or null when it is not an XWD version 7 header. */
        fun parse(bytes: ByteArray): XwdHeader? {
            if (bytes.size < SIZE) return null
            val order = listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)
                .firstOrNull { ByteBuffer.wrap(bytes).order(it).getInt(4) == FILE_VERSION } ?: return null
            val b = ByteBuffer.wrap(bytes).order(order)
            fun field(index: Int) = b.getInt(index * 4).toLong() and 0xFFFFFFFFL
            val headerSize = field(0)
            val ncolors = field(19)
            return XwdHeader(
                width = field(4).toInt(),
                height = field(5).toInt(),
                bitsPerPixel = field(11).toInt(),
                bytesPerLine = field(12).toInt(),
                pixelOffset = headerSize + ncolors * COLOR_SIZE,
            )
        }
    }
}

/**
 * Copies the X screen into a Surface on each display frame it changed in (libframecopy.so):
 * into a child layer of the Surface set by transactions, not through the Surface's buffer
 * queue, which some devices pace to 30 frames a second. While it runs it paces the
 * game's presents to the frames it takes (Mesa patch 0003, [PresentCounter]). The copy
 * thread logs, under the logcat tag `pd2-gameview` every 5 s, the game's presents per second
 * (from the present counter), its own checks (one a display frame), the frames whose content
 * changed, the frames it posted, the presents no check saw, the hashes and the copy time.
 */
class FrameCopy private constructor(private var handle: Long) {
    private val counterValues = LongArray(6)

    /**
     * The copy's counts and the active display path's counts, for [GameFrameRate]. A worker reads
     * the compositor while the UI remains responsive. [stop] owns the same handle.
     */
    @Synchronized
    fun counts(): FrameCounts? {
        if (handle == 0L) return null
        nativeCounts(handle, counterValues)
        return FrameCounts(
            presents = counterValues[0].takeIf { it >= 0 },
            displayed = counterValues[1].takeIf { it >= 0 },
            xPosts = counterValues[2].takeIf { it >= 0 },
            displayPeriod = counterValues[3],
            confirmedThroughNanos = counterValues[4].takeIf { it > 0 },
            routePeriod = counterValues[5],
        )
    }

    /** Retire the HUD's outstanding X timestamps when polling ends. */
    @Synchronized
    fun stopCounting() {
        if (handle != 0L) nativeCounts(handle, null)
    }

    /** Its layer asks the display for [frameRate] from now on ([ScreenRequester]). Call on the thread that calls [stop]. */
    fun setFrameRate(frameRate: Float) {
        if (handle != 0L) nativeSetFrameRate(handle, frameRate)
    }

    /** The surface has a new size ([width] x [height]): the copy's layer shows the X screen scaled to it, with no new copy. */
    fun resize(width: Int, height: Int) {
        if (handle != 0L) nativeResize(handle, width, height)
    }

    @Synchronized
    fun stop(): Size? {
        if (handle == 0L) return null
        val size = IntArray(2)
        nativeStop(handle, size)
        handle = 0L
        return if (size[0] > 0 && size[1] > 0) Size(size[0], size[1]) else null
    }

    companion object {
        init {
            System.loadLibrary("framecopy")
        }

        /**
         * Starts copying [framebuffer] (32-bit pixels only, laid out as [header] says) into
         * [surface]; null if it cannot. On a display turned a quarter ([displayRotation],
         * `Surface.ROTATION_*`) the frames are stored turned back, so the panel takes them without
         * a rotation: on display hardware that cannot rotate, a rotation puts every frame through
         * GPU composition. [presentCounter] is the game's present counter
         * ([SessionPaths.presentCounter]); without it [counts] has no presents and the game is not
         * paced. [frameRate] is the rate asked of the display ([ScreenRequester]; 0: none).
         * [parentBuffer] comes from the previous copy's [stop] when reusing the same Surface.
         */
        fun start(
            surface: Surface, framebuffer: Framebuffer, header: XwdHeader, displayRotation: Int, presentCounter: File?,
            frameRate: Float, parentBuffer: Size? = null,
        ): FrameCopy? {
            if (header.bitsPerPixel != 32) return null
            val handle = nativeStart(
                surface, framebuffer.descriptor(), header.pixelOffset, header.width, header.height, header.bytesPerLine,
                bufferTransform(displayRotation), presentCounter?.path, frameRate, parentBuffer?.width ?: 0, parentBuffer?.height ?: 0,
            )
            return if (handle == 0L) null else FrameCopy(handle)
        }

        /** The window buffer's transform (`ANATIVEWINDOW_TRANSFORM_*`) that undoes [displayRotation]. */
        fun bufferTransform(displayRotation: Int): Int = when (displayRotation) {
            Surface.ROTATION_90 -> TRANSFORM_ROTATE_270
            Surface.ROTATION_270 -> TRANSFORM_ROTATE_90
            else -> 0
        }

        private const val TRANSFORM_ROTATE_90 = 0x04
        private const val TRANSFORM_ROTATE_270 = 0x07

        @JvmStatic
        private external fun nativeStart(
            surface: Surface, fd: Int, offset: Long, width: Int, height: Int, stride: Int, transform: Int,
            presents: String?, frameRate: Float, parentWidth: Int, parentHeight: Int,
        ): Long

        @JvmStatic
        private external fun nativeCounts(handle: Long, out: LongArray?)

        @JvmStatic
        private external fun nativeSetFrameRate(handle: Long, frameRate: Float)

        @JvmStatic
        private external fun nativeResize(handle: Long, width: Int, height: Int)

        @JvmStatic
        private external fun nativeStop(handle: Long, parentSize: IntArray)
    }
}

/**
 * Frames per second from a growing frame count sampled now and then: the frames counted over
 * the last full window of at least [windowNanos], so a rate is never from a shorter stretch.
 * A count that goes back (a new copy) starts over.
 */
class FrameRate(private val windowNanos: Long = 1_000_000_000L) {
    private var startNanos = 0L
    private var startFrames = 0L
    private var lastFrames = -1L
    private var period = 0L

    /** The rate of the last full window, or null before the first one. */
    var fps: Float? = null
        private set

    fun sample(nowNanos: Long, frames: Long?, sourcePeriod: Long = 0L): Float? {
        if (frames == null) {
            lastFrames = -1L
            fps = null
            return null
        }
        if (period != sourcePeriod || lastFrames < 0 || frames < lastFrames) {
            period = sourcePeriod
            startNanos = nowNanos
            startFrames = frames
            fps = null
        } else if (nowNanos - startNanos >= windowNanos) {
            fps = (frames - startFrames) * 1e9f / (nowNanos - startNanos)
            startNanos = nowNanos
            startFrames = frames
        }
        lastFrames = frames
        return fps
    }
}

/**
 * The game's present counter file (Mesa patch 0002, [SessionPaths.presentCounter]): Mesa adds one
 * to its first 32-bit word for each game present on the direct or X path, and only opens a file
 * that exists with at least 4 bytes, so the app makes it before the game starts. A page long, it
 * also carries the app's clock ([FrameClock], patch 0008: its ticks at byte 256, non-zero at byte
 * 320 while it ticks; the game waits for a tick before each frame, at most 100 ms) and
 * the copy's takes of the X screen's frames (patches 0003 and 0007: the last one taken at byte 64,
 * non-zero at byte 128 while a copy runs).
 */
object PresentCounter {
    const val SIZE = 4096L

    /** Makes [file] one page of zeros, or keeps it as it is when it is that long already (a running game's count goes on). */
    fun ensure(file: File) {
        RandomAccessFile(file, "rw").use { if (it.length() < SIZE) it.setLength(SIZE) }
    }

    /** The tick word of the app's clock (frame_pacing.h, TICK_WORD): byte 256 of the page. */
    private const val TICKS = 256

    /** The counts in [file] as they change, through a mapping of its words up to the clock's; null when it cannot be mapped. */
    fun reader(file: File): Reader? = try {
        RandomAccessFile(file, "r").use { Reader(it.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, TICKS + 4L).order(ByteOrder.LITTLE_ENDIAN)) }
    } catch (_: java.io.IOException) {
        null
    }

    /**
     * The game's presents so far ([presents]: the first word) and the app's clock's ticks so far
     * ([ticks]: the word at byte 256, frame_clock.c), both unsigned, so they wrap at 2^32.
     */
    class Reader(private val word: ByteBuffer) {
        fun presents(): Long = word.getInt(0).toLong() and 0xFFFFFFFFL

        fun ticks(): Long = word.getInt(TICKS).toLong() and 0xFFFFFFFFL
    }

    /** The frames counted so far (the first word, in the device's little-endian order); null without the file. */
    fun read(file: File): Long? = try {
        RandomAccessFile(file, "r").use { f ->
            if (f.length() < 4) {
                null
            } else {
                val b = ByteArray(4)
                f.readFully(b)
                ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            }
        }
    } catch (_: IOException) {
        null
    }

    /** Whether [PresentServer] grants a direct route to any pool (byte 192). A granted pool can still await its first frame. */
    fun toTheApp(file: File): Boolean? = try {
        RandomAccessFile(file, "r").use { f ->
            if (f.length() < TO_THE_APP + 4) {
                null
            } else {
                val b = ByteArray(4)
                f.seek(TO_THE_APP)
                f.readFully(b)
                ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int != 0
            }
        }
    } catch (_: IOException) {
        null
    }

    private const val TO_THE_APP = 192L
}

/**
 * [presents] counts producer submissions. [displayed] counts distinct compositor present
 * timestamps for the layer showing the game. [xPosts] counts successful posts while X shows it.
 * A missing observation or route change starts a new [displayPeriod]. [confirmedThroughNanos]
 * bounds the observable interval while a frame waits for its callback or present fence.
 */
data class FrameCounts(
    val presents: Long?,
    val displayed: Long?,
    val xPosts: Long?,
    val displayPeriod: Long = 0L,
    val confirmedThroughNanos: Long? = null,
    val routePeriod: Long = displayPeriod,
)

/** Independently measured game submissions, visible game layer refreshes, and X copy posts per second. */
data class FpsReading(val fps: Float?, val onScreen: Float?, val xPosts: Float? = null)

class GameFrameRate(private val windowNanos: Long = 1_000_000_000L) {
    private val presents = FrameRate(windowNanos)
    private val shown = FrameRate(windowNanos)
    private val copies = FrameRate(windowNanos)

    fun sample(nowNanos: Long, counts: FrameCounts?): FpsReading? {
        val game = presents.sample(nowNanos, counts?.presents)
        val through = counts?.confirmedThroughNanos?.coerceAtMost(nowNanos) ?: nowNanos
        val confirmed = counts?.displayed?.takeIf { nowNanos - through < windowNanos }
        val display = shown.sample(through, confirmed, counts?.displayPeriod ?: 0L)
        val xPosts = copies.sample(nowNanos, counts?.xPosts, counts?.routePeriod ?: 0L)
        if (game == null && display == null && xPosts == null) return null
        return FpsReading(game, display, xPosts)
    }
}
