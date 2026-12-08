package com.gabrielechi.nox.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

val NoxShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/** Bubbles: round, with a small corner on the side of the sender for the last bubble of a group. */
object BubbleShapes {
    private val Round = 22.dp
    private val Joined = 8.dp
    private val Tail = 6.dp

    fun outgoing(first: Boolean, last: Boolean) = RoundedCornerShape(
        topStart = Round, topEnd = if (first) Round else Joined,
        bottomEnd = if (last) Tail else Joined, bottomStart = Round,
    )

    fun incoming(first: Boolean, last: Boolean) = RoundedCornerShape(
        topStart = if (first) Round else Joined, topEnd = Round,
        bottomEnd = Round, bottomStart = if (last) Tail else Joined,
    )
}
