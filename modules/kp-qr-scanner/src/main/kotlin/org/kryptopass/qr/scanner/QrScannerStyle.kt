package org.kryptopass.qr.scanner

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The looks. By default, those of KryptoPass on Breeze. */
@Immutable
public data class QrScannerStyle(
    /** The corners while they look for a code. */
    val color: Color = Color(0xFF3DAEE9),
    /** And once it is read. */
    val readColor: Color = Color(0xFF27AE60),
    val shape: Shape = RoundedCornerShape(14.dp),
    /** Before the first picture arrives. */
    val background: Color = Color(0xFF101214),
    /** What surrounds the code once it is read. Transparent for nothing. */
    val shade: Color = Color.Black.copy(alpha = 0.6f),
    val arm: Dp = 30.dp,
    val stroke: Dp = 4.dp,
    /** Between the code and the corners. */
    val air: Dp = 9.dp,
    /** How much of the picture the corners take while there is no code. */
    val rest: Float = 0.76f,
    /** How far they wander meanwhile. Zero to keep them still. */
    val breath: Dp = 3.5.dp,
    val focusRing: Color = Color.White,
    /** The corners going after a code: it follows a hand without trembling with it. */
    val chase: FiniteAnimationSpec<Offset> = spring(dampingRatio = 0.8f, stiffness = 520f),
    /** The corners closing on it. */
    val catch: FiniteAnimationSpec<Offset> = spring(dampingRatio = 0.55f, stiffness = 420f),
)
