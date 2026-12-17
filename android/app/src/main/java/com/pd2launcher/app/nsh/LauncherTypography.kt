package com.pd2launcher.app.nsh

import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.sp
import com.pd2launcher.app.ui.Type

internal data class LauncherTypography(val textDp: Map<String, Double>?, val textMetrics: Map<String, Int>)

private val launcherType = with(Type) { listOf(Title, PageTitle, Intro, Body, Hint, Label, Button, Glyph, Brand, Figure, Play) }

private val textSizes = launcherType.flatMap { listOf(it.fontSize, it.lineHeight, it.letterSpacing) }
    .filter { it.type == TextUnitType.Sp }
    .plus(16.sp) // Play's realm glyph follows the same scale as the text.
    .distinct()

private val fontSamples = launcherType.map { it.fontSize to (it.fontWeight?.weight ?: 400) }
    .plus(listOf(12.sp to 400, 12.sp to 500, 13.sp to 600, 14.sp to 600))
    .distinct()

internal fun launcherTypography(density: Density): LauncherTypography = with(density) {
    val textDp = if (fontScale == 1f) null else textSizes.associate { it.key() to it.toDp().value.toDouble() }
    val paint = TextPaint()
    val textMetrics = fontSamples.associate { (size, weight) ->
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, weight, false)
        paint.textSize = size.toPx()
        val metrics = paint.fontMetricsInt
        "${size.key()}:$weight" to (metrics.descent - metrics.ascent)
    }
    LauncherTypography(textDp, textMetrics)
}

private fun TextUnit.key() = value.toString().removeSuffix(".0")
