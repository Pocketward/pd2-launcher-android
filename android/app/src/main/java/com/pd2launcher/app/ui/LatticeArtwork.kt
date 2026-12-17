package com.pd2launcher.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import androidx.compose.ui.graphics.toArgb

/** The Android artwork behind Play and the in-game controls editor. */
internal class LatticeArtwork {
    // Match the native Paint flags of Android Compose's original drawing.
    private val flags = Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG
    private val background = Paint(flags).apply { color = Palette.Background.toArgb() }
    private val glow = Paint(flags)
    private val glowColors = intArrayOf(Palette.Teal.copy(alpha = 0.14f).toArgb(), Color.TRANSPARENT)
    private val dots = Paint(flags).apply {
        color = Color.WHITE
        alpha = 10 // 4% alpha rounded to 8-bit.
    }
    private var glowWidth = 0f
    private var glowHeight = 0f

    fun draw(canvas: Canvas, width: Float, height: Float, density: Float) {
        if (width <= 0f || height <= 0f) return
        if (width != glowWidth || height != glowHeight) {
            glow.shader = RadialGradient(
                width / 2, height / 2, maxOf(width, height) * 0.7f, glowColors, null, Shader.TileMode.CLAMP,
            )
            glowWidth = width
            glowHeight = height
        }
        canvas.drawRect(0f, 0f, width, height, background)
        canvas.drawRect(0f, 0f, width, height, glow)

        val step = 18f * density
        val radius = 0.9f * density
        var y = step / 2
        while (y < height) {
            var x = step / 2
            while (x < width) {
                canvas.drawCircle(x, y, radius, dots)
                x += step
            }
            y += step
        }
    }
}

/** Mounts the artwork in an NSH layout without adding an input or accessibility target. */
internal class LatticeView(context: Context) : View(context) {
    private val artwork = LatticeArtwork()

    init {
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onDraw(canvas: Canvas) {
        artwork.draw(canvas, width.toFloat(), height.toFloat(), resources.displayMetrics.density)
    }
}
