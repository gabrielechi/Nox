package com.gabrielechi.nox.core.chat

import kotlin.math.ceil

/**
 * The graph paper behind the pages of NOX, as on noxft.it and in the desktop clients (GraphPaper.cs): a hairline every
 * 10 units and a stronger one every 50. The measures and the ink live here; the app draws them.
 */
object GraphPaper {
    const val MINOR_STEP = 10f
    const val MAJOR_STEP = 50f

    /** Opacity (0-255) of the minor and of the major lines. */
    data class Ink(val minor: Int, val major: Int)

    data class Line(val position: Float, val major: Boolean)

    /** Black ink on the light paper, white ink on the dark one. */
    fun ink(light: Boolean): Ink = if (light) Ink(minor = 12, major = 33) else Ink(minor = 9, major = 26)

    /**
     * The lines that cross a strip of the given [length] whose start lies [origin] units after the paper's zero: their
     * position inside the strip and whether they are major lines.
     */
    fun lines(origin: Float, length: Float): List<Line> = buildList {
        val perMajor = (MAJOR_STEP / MINOR_STEP).toLong()
        var index = ceil(origin / MINOR_STEP - TOLERANCE).toLong()
        while (index * MINOR_STEP - origin <= length + TOLERANCE) {
            add(Line(index * MINOR_STEP - origin, major = index.mod(perMajor) == 0L))
            index++
        }
    }

    private const val TOLERANCE = 1e-4f
}
