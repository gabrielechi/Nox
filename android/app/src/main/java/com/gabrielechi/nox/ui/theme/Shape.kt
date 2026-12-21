package com.gabrielechi.nox.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/** Cards are square (see NoxCard); what the finger presses, buttons, fields and selectors, is rounded as on the desktop. */
val NoxShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(14.dp),
)

/** Corners of buttons, fields and selectors. */
val ControlShape = RoundedCornerShape(12.dp)

/** Bubbles, as on the desktop: a small corner on the side of the sender, at the end of a group. */
object BubbleShapes {
    private val Round = 16.dp
    private val Joined = 6.dp
    private val Tail = 4.dp

    fun outgoing(first: Boolean, last: Boolean) = RoundedCornerShape(
        topStart = Round, topEnd = if (first) Round else Joined,
        bottomEnd = if (last) Tail else Joined, bottomStart = Round,
    )

    fun incoming(first: Boolean, last: Boolean) = RoundedCornerShape(
        topStart = if (first) Round else Joined, topEnd = Round,
        bottomEnd = Round, bottomStart = if (last) Tail else Joined,
    )
}
