package com.gabrielechi.nox.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import com.gabrielechi.nox.ui.theme.NoxTheme

/** One face of the owl, on a grid of 480 x 374. */
private class Facet(val color: Color, data: String) {
    val path: Path = PathParser().parsePathString(data).toPath()
}

/**
 * The owl of NOX as its faces, traced from the logo: sharp at every size, and each face can be lit by itself. In the
 * order of a turn around the head, starting from the left ear.
 */
private object OwlShape {
    const val WIDTH = 480f
    const val HEIGHT = 374f

    val facets = listOf(
        Facet(Color(0xFF43DFF1), "M4 1 L127 117 L41 103 C16 86 -4 50 4 1 Z"),
        Facet(Color(0xFF2B949D), "M4 1 C36 26 64 46 106 46 C150 44 188 45 235 71 L127 117 Z"),
        Facet(Color(0xFF44DFF2), "M127 117 L235 71 L214 172 L235 212 L235 308 L203 302 L148 225 Z"),
        Facet(Color(0xFF2788EF), "M235 71 L346 113 L390 180 L346 236 L248 291 L235 308 L235 212 L214 172 Z"),
        Facet(Color(0xFF1344F2), "M235 71 C284 38 330 46 372 45 C408 44 440 24 466 2 L346 113 Z"),
        Facet(Color(0xFF9837F0), "M466 2 C473 52 458 86 430 103 L346 113 Z"),
        Facet(Color(0xFF7E31EB), "M346 113 L430 103 C453 126 459 154 457 181 L346 236 L330 180 Z"),
        Facet(Color(0xFF5C28DA), "M346 236 L457 181 C456 217 441 250 417 272 Z"),
        Facet(Color(0xFF261CA3), "M346 236 L417 272 C386 306 334 318 289 333 Z"),
        Facet(Color(0xFF298590), "M346 236 L289 333 C266 341 250 350 235 363 L203 302 L235 308 L248 291 Z"),
        Facet(Color(0xFF2116BB), "M41 260 L203 302 L235 363 C205 340 172 334 143 324 C100 310 64 292 41 260 Z"),
        Facet(Color(0xFF1346F0), "M88 200 L148 225 L203 302 L41 260 C36 253 33 246 30 238 Z"),
        Facet(Color(0xFF1C6578), "M127 117 L140 160 L88 200 L30 238 L18 210 Z"),
        Facet(Color(0xFF2D8295), "M41 103 L127 117 L18 210 C8 172 14 134 41 103 Z"),
    )

    val features = listOf(
        "M131 122 C178 122 207 158 225 205 L183 167 C186 200 164 226 131 226 C102 226 80 203 80 174 C80 145 102 122 131 122 Z",
        "M338 122 C291 122 262 158 244 205 L287 168 C284 200 306 226 338 226 C367 226 389 203 389 174 C389 145 367 122 338 122 Z",
        "M235 214 L265 260 L235 308 L204 260 Z",
    ).map { PathParser().parsePathString(it).toPath() }

    val featureColor = Color(0xFF171149)
}

/** How many faces the owl has: [Owl]'s `light` is asked for each of them. */
val OWL_FACES = OwlShape.facets.size

/**
 * The owl. [light] is how lit each face is, from 0 (only its outline, as drawn on the graph paper) to 1 (full color);
 * it is read while drawing, so an animation does not recompose.
 */
@Composable
fun Owl(width: Dp, modifier: Modifier = Modifier, light: ((Int) -> Float)? = null) {
    val outline = NoxTheme.colors.onSurfaceVariant
    val seam = remember { Stroke(width = 1.2f, join = StrokeJoin.Round) }
    Canvas(modifier.width(width).aspectRatio(OwlShape.WIDTH / OwlShape.HEIGHT)) {
        val factor = size.width / OwlShape.WIDTH
        val line = Stroke(width = 1.25f * density / factor, join = StrokeJoin.Round)
        scale(factor, factor, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            OwlShape.facets.forEachIndexed { index, facet ->
                val lit = light?.invoke(index)?.coerceIn(0f, 1f) ?: 1f
                if (lit < 1f) drawPath(facet.path, outline.copy(alpha = 0.55f * (1f - lit)), style = line)
                if (lit > 0f) {
                    drawPath(facet.path, facet.color, alpha = lit)
                    // The seam covers the hairline that antialiasing leaves between two faces.
                    drawPath(facet.path, facet.color, alpha = lit, style = seam)
                }
            }
            for (feature in OwlShape.features) drawPath(feature, OwlShape.featureColor)
        }
    }
}
