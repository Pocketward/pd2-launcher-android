package com.pd2launcher.app.nsh

/** End of the inserted slice that fits after replacing the selected destination range. */
internal fun literalInsertionEnd(
    source: CharSequence,
    start: Int,
    end: Int,
    destination: CharSequence,
    replaceStart: Int,
    replaceEnd: Int,
    limit: Int,
): Int {
    val occupied = Character.codePointCount(destination, 0, replaceStart) +
        Character.codePointCount(destination, replaceEnd, destination.length)
    val remaining = (limit - occupied).coerceAtLeast(0)
    if (Character.codePointCount(source, start, end) <= remaining) return end
    return Character.offsetByCodePoints(source, start, remaining)
}
