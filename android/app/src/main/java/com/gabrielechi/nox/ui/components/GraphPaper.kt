package com.gabrielechi.nox.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.theme.NoxTheme
import kotlin.math.floor
import kotlin.math.roundToInt

/** Measures of the graph paper of NOX, the same as on the desktop and on noxft.it. */
object Paper {
    val Minor = 10.dp
    val Major = 50.dp
    const val LINES_PER_MAJOR = 5
    val ShortTick = 4.dp
    val LongTick = 9.dp
}

/** The page of NOX: graph paper, a hairline every 10 dp and a stronger one every 50 dp. Never behind a conversation. */
@Composable
fun GraphPaper(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val colors = NoxTheme.colors
    Box(modifier.graphPaper(colors.background, colors.paperMinor, colors.paperMajor), content = content)
}

/** The lines fall on whole pixels, so they stay sharp at every density, and are computed once for each size. */
private fun Modifier.graphPaper(background: Color, minor: Color, major: Color): Modifier = drawWithCache {
    val step = Paper.Minor.toPx()
    val thin = ArrayList<Offset>()
    val strong = ArrayList<Offset>()
    fun lines(length: Float, add: (MutableList<Offset>, Float) -> Unit) {
        for (index in 0..floor(length / step).toInt()) {
            val position = (index * step).roundToInt() + 0.5f
            add(if (index % Paper.LINES_PER_MAJOR == 0) strong else thin, position)
        }
    }
    lines(size.width) { list, x -> list += Offset(x, 0f); list += Offset(x, size.height) }
    lines(size.height) { list, y -> list += Offset(0f, y); list += Offset(size.width, y) }
    onDrawBehind {
        drawRect(background)
        drawPoints(thin, PointMode.Lines, minor, strokeWidth = 1f)
        drawPoints(strong, PointMode.Lines, major, strokeWidth = 1f)
    }
}

enum class RulerEdge { Top, Bottom, Start, End }

/**
 * A millimetre ruler along one edge: its baseline is the edge and the ticks point inside, a long one every 50 dp.
 * [cursor] is the mint mark that slides on it: its centre and length along the edge, in pixels, read while drawing so
 * that moving it never recomposes.
 */
@Composable
fun Modifier.ruler(edge: RulerEdge, cursor: (() -> Pair<Float, Float>)? = null, cursorThickness: Dp = 3.dp): Modifier {
    val colors = NoxTheme.colors
    val ink = colors.paperRuler
    val accent = colors.primary
    return drawWithCache {
        val horizontal = edge == RulerEdge.Top || edge == RulerEdge.Bottom
        val length = if (horizontal) size.width else size.height
        val depth = if (horizontal) size.height else size.width
        val fromEnd = edge == RulerEdge.Bottom || edge == RulerEdge.End
        val base = if (fromEnd) depth - 0.5f else 0.5f
        val direction = if (fromEnd) -1 else 1
        fun point(along: Float, across: Float) = if (horizontal) Offset(along, across) else Offset(across, along)
        val points = ArrayList<Offset>()
        points += point(0f, base)
        points += point(length, base)
        val step = Paper.Minor.toPx()
        for (index in 0..floor(length / step).toInt()) {
            val along = (index * step).roundToInt() + 0.5f
            val tick = if (index % Paper.LINES_PER_MAJOR == 0) Paper.LongTick else Paper.ShortTick
            points += point(along, base)
            points += point(along, base + direction * tick.toPx())
        }
        onDrawBehind {
            drawPoints(points, PointMode.Lines, ink, strokeWidth = 1f)
            if (cursor != null) {
                val (center, size) = cursor()
                val thickness = cursorThickness.toPx()
                val across = base + direction * (thickness / 2f - 0.5f)
                if (size > 0f) drawLine(accent, point(center - size / 2f, across), point(center + size / 2f, across), strokeWidth = thickness)
            }
        }
    }
}
