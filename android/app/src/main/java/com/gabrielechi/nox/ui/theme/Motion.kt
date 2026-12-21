package com.gabrielechi.nox.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/** Motion of NOX: springs for what the finger moves, emphasized curves for what the app moves. */
object NoxMotion {
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    const val SHORT = 160
    const val MEDIUM = 320
    const val LONG = 480

    fun <T> bouncy(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.72f, stiffness = 420f)
    fun <T> smooth(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.9f, stiffness = 380f)
    fun <T> gentle(): FiniteAnimationSpec<T> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 200f)
    fun <T> enter(duration: Int = MEDIUM): FiniteAnimationSpec<T> = tween(duration, easing = EmphasizedDecelerate)
    fun <T> exit(duration: Int = SHORT): FiniteAnimationSpec<T> = tween(duration, easing = EmphasizedAccelerate)

    /** The entrance of a page in place of another one, once that has gone in [exit]: the two are never seen together. */
    fun <T> enterAfter(exit: Int, duration: Int = MEDIUM): FiniteAnimationSpec<T> = tween(duration, exit, EmphasizedDecelerate)

    val offset: FiniteAnimationSpec<IntOffset> = spring(dampingRatio = 0.86f, stiffness = 380f, visibilityThreshold = IntOffset(1, 1))
    val size: FiniteAnimationSpec<IntSize> = spring(dampingRatio = 0.9f, stiffness = 420f, visibilityThreshold = IntSize(1, 1))

    /** What presses into the paper: a button or a card following the finger. */
    fun <T> press(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.62f, stiffness = 900f)

    /** Elements entering one after the other: the delay of the element at [index]. */
    fun stagger(index: Int, step: Int = 45, limit: Int = 8): Int = index.coerceAtMost(limit) * step
}
