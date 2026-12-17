package com.pd2launcher.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pd2launcher.app.Framebuffer
import com.pd2launcher.app.ScreenPixels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** A part of the X screen, in its pixels: [right] and [bottom] exclusive. */
data class ScreenArea(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * Where the installer windows are on the X screen: the box around every pixel that is not the
 * black root, looked at every [STEP]th pixel, with a margin; null while nothing is drawn, or
 * nothing larger than [MIN_DRAWN_WIDTH] x [MIN_DRAWN_HEIGHT] (Xvfb draws the mouse cursor into
 * the screen, which alone would fill the thumbnail). The windows sit small on a large screen, so
 * the install screen shows only this part.
 */
fun drawnArea(width: Int, height: Int, pixel: (Int, Int) -> Int): ScreenArea? {
    var left = width
    var top = height
    var right = -1
    var bottom = -1
    for (y in 0 until height step STEP) {
        for (x in 0 until width step STEP) {
            if (pixel(x, y) and 0xFFFFFF == 0) continue
            if (x < left) left = x
            if (x > right) right = x
            if (y < top) top = y
            if (y > bottom) bottom = y
        }
    }
    if (right < 0 || right + STEP - left < MIN_DRAWN_WIDTH || bottom + STEP - top < MIN_DRAWN_HEIGHT) return null
    return ScreenArea(
        (left - MARGIN).coerceAtLeast(0), (top - MARGIN).coerceAtLeast(0),
        (right + STEP + MARGIN).coerceAtMost(width), (bottom + STEP + MARGIN).coerceAtMost(height),
    )
}

private const val STEP = 8
private const val MARGIN = 16

/** The least a window takes on the X screen, in its pixels: the cursor (16 to 32) is smaller. */
const val MIN_DRAWN_WIDTH = 64
const val MIN_DRAWN_HEIGHT = 48

/** The widest picture of the windows read from the screen; a larger area is sampled down to it. */
private const val PICTURE_WIDTH = 1200

/** How often the window's picture is read again. */
private const val WINDOW_MS = 500L

/** What [WindowReader.read] found on the X screen. */
sealed interface WindowFrame {
    /** Nothing drawn yet, or no framebuffer to read (not written yet, being replaced, short). */
    data object Blank : WindowFrame

    /** The same picture as the last read: the drawn area and its sampled pixels are unchanged. */
    data object Unchanged : WindowFrame

    /** A new picture of the drawn area: [width] x [height] opaque ARGB [colors]. */
    class Picture(val width: Int, val height: Int, val colors: IntArray) : WindowFrame
}

/**
 * Reads the installer windows' picture from the X screen's framebuffer ([map]: its pixels, or
 * null while Xvfb has not written them) for the install preview. The pixels are mapped once they are
 * there and then read in place (a game environment started again brings a new framebuffer, and
 * so a new reader); until then every read tries again. A read whose drawn area and pixel checksum
 * match the last one's builds nothing.
 */
class WindowReader(private val map: () -> ScreenPixels?) {
    constructor(framebuffer: Framebuffer) : this(framebuffer::map)

    private var screen: ScreenPixels? = null
    private var sample = IntArray(0)
    private var lastArea: ScreenArea? = null
    private var lastSum = 0L

    fun read(): WindowFrame {
        val screen = screen ?: map()?.also { screen = it } ?: return nothing()
        val header = screen.header
        // BGRX as a little-endian word: 0xXXRRGGBB.
        fun pixel(x: Int, y: Int) = screen.pixel(x, y)
        val area = drawnArea(header.width, header.height, ::pixel) ?: return nothing()
        val step = (area.width + PICTURE_WIDTH - 1) / PICTURE_WIDTH
        val w = area.width / step
        val h = area.height / step
        if (w <= 0 || h <= 0) return nothing()
        if (sample.size != w * h) sample = IntArray(w * h)
        var sum = 0L
        for (y in 0 until h) {
            for (x in 0 until w) {
                val color = pixel(area.left + x * step, area.top + y * step) or OPAQUE
                sample[y * w + x] = color
                sum = sum * 31 + color
            }
        }
        if (area == lastArea && sum == lastSum) return WindowFrame.Unchanged
        lastArea = area
        lastSum = sum
        return WindowFrame.Picture(w, h, sample.copyOf())
    }

    /** Nothing to show: the next picture is built whatever it holds. */
    private fun nothing(): WindowFrame {
        lastArea = null
        return WindowFrame.Blank
    }
}

/**
 * The installer windows, cropped from the framebuffer twice a second while the activity is
 * started. A null picture leaves no slot beside the install figure's percentage.
 */
@Composable
internal fun rememberInstallPicture(framebuffer: Framebuffer): Bitmap? {
    var picture by remember(framebuffer) { mutableStateOf<Bitmap?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(framebuffer, lifecycle) {
        val reader = WindowReader(framebuffer)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                when (val frame = withContext(Dispatchers.IO) { reader.read() }) {
                    WindowFrame.Unchanged -> Unit
                    WindowFrame.Blank -> picture = null
                    is WindowFrame.Picture -> picture = withContext(Dispatchers.Default) {
                        Bitmap.createBitmap(frame.colors, frame.width, frame.height, Bitmap.Config.ARGB_8888)
                    }
                }
                delay(WINDOW_MS)
            }
        }
    }
    return picture
}

/** Paints the live pixels inside the Native Shell preview, rotating a wide full-size frame on phones. */
internal class InstallerPictureView(context: Context) : View(context) {
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()

    var picture: Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            invalidate()
        }

    var enlarged: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val frame = picture ?: return
        val turn = enlarged && height > width && frame.width > frame.height
        val drawWidth = if (turn) height else width
        val drawHeight = if (turn) width else height
        val scale = minOf(drawWidth.toFloat() / frame.width, drawHeight.toFloat() / frame.height)
        val halfWidth = frame.width * scale / 2
        val halfHeight = frame.height * scale / 2
        destination.set(-halfWidth, -halfHeight, halfWidth, halfHeight)
        val saved = canvas.save()
        canvas.translate(width / 2f, height / 2f)
        if (turn) canvas.rotate(90f)
        canvas.drawBitmap(frame, null, destination, filter)
        canvas.restoreToCount(saved)
    }
}

private const val OPAQUE = 0xFF000000.toInt()
