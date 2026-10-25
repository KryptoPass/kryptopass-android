package org.kryptopass.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.kryptopass.core.protocol.SasEmoji

private val SasContentSpacing = 12.dp

/** Shared presentation; animated reels repeat only the authenticated emoji. */
@Composable
fun SasVerificationDialog(
    choices: List<SasEmoji>,
    animateReveal: Boolean = true,
    onDecision: (DeviceSasDecision) -> Unit,
) {
    val colors = LocalKryptoColors.current
    val rejectionColor = lerp(MaterialTheme.colorScheme.error, colors.textPrimary, 0.2f)
    var selectedIndex by remember(choices) { mutableIntStateOf(-1) }
    val reveal = remember(choices) { Animatable(if (animateReveal) 0f else 1f) }
    val settled by remember(reveal, animateReveal) {
        derivedStateOf { !animateReveal || reveal.value >= 1f }
    }
    // LaunchedEffect inherits Compose's system MotionDurationScale, including 0.
    LaunchedEffect(reveal, animateReveal) {
        if (animateReveal) {
            reveal.snapTo(0f)
            reveal.animateTo(1f, tween(1_050, easing = LinearEasing))
        } else {
            reveal.snapTo(1f)
        }
    }

    Dialog(
        onDismissRequest = { onDecision(DeviceSasDecision.CANCEL) },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 24.dp)
                .widthIn(max = 560.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = colors.cardBackground,
            contentColor = colors.textPrimary,
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(SasContentSpacing),
                verticalArrangement = Arrangement.spacedBy(SasContentSpacing),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Compara los siete",
                            modifier = Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        IconButton(onClick = { onDecision(DeviceSasDecision.CANCEL) }) {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = "Cancelar verificación",
                                modifier = Modifier.size(18.dp),
                                tint = colors.textSecondary,
                            )
                        }
                    }
                    Text(
                        "Mismos emojis y orden que en tu PC.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                    )
                }
                SasReelRibbon(choices, selectedIndex, { reveal.value }) { selectedIndex = it }
                Column(
                    verticalArrangement = Arrangement.spacedBy(SasContentSpacing),
                ) {
                    choices.getOrNull(selectedIndex)?.let { selected ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "${selectedIndex + 1} / ${choices.size}",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary,
                            )
                            Text(
                                selected.name,
                                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    Button(
                        onClick = { onDecision(DeviceSasDecision.ACCEPT) },
                        enabled = settled && choices.size == 7,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = lerp(colors.accent, Color.Black, 0.1f),
                            contentColor = Color.White,
                            disabledContainerColor = colors.cardBackgroundPressed,
                            disabledContentColor = colors.textSecondary,
                        ),
                    ) {
                        Text("Coinciden", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                    OutlinedButton(
                        onClick = { onDecision(DeviceSasDecision.REJECT) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        border = BorderStroke(1.dp, rejectionColor.copy(alpha = 0.25f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = rejectionColor),
                    ) {
                        Text("No coinciden", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

/** A left-to-right ribbon; large text can scroll instead of shrinking the glyphs or touch targets. */
@Composable
private fun SasReelRibbon(
    choices: List<SasEmoji>,
    selectedIndex: Int,
    progress: () -> Float,
    onSelect: (Int) -> Unit,
) {
    val colors = LocalKryptoColors.current
    val density = LocalDensity.current
    val cellWidth = with(density) { 44.sp.toDp() }.coerceAtLeast(48.dp)
    val reelHeight = with(density) { 44.sp.toDp() }.coerceAtLeast(52.dp)
    val numberHeight = with(density) { 24.sp.toDp() }
    val wave = listOf(38.dp, 10.dp, 0.dp, 28.dp, 64.dp, 72.dp, 44.dp)
    val ribbonHeight = wave.max() + reelHeight + numberHeight
    val scroll = rememberScrollState()

    // Keep the SAS order identical to Desktop, even with an RTL system locale.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val ribbonWidth = maxOf(maxWidth, cellWidth * choices.size)
            val step = (ribbonWidth - cellWidth) / (choices.size - 1).coerceAtLeast(1)
            Column(verticalArrangement = Arrangement.spacedBy(SasContentSpacing)) {
                Box(Modifier.horizontalScroll(scroll)) {
                    Box(
                        Modifier.width(ribbonWidth).height(ribbonHeight)
                            .selectableGroup().semantics { isTraversalGroup = true },
                    ) {
                        Canvas(Modifier.matchParentSize().clearAndSetSemantics {}) {
                            val path = Path()
                            choices.indices.forEach { index ->
                                val x = (cellWidth / 2 + step * index).toPx()
                                val y = (wave[index % wave.size] + reelHeight + numberHeight / 2).toPx()
                                if (index == 0) {
                                    path.moveTo(x, y)
                                } else {
                                    val previousX = (cellWidth / 2 + step * (index - 1)).toPx()
                                    val previousY = (wave[(index - 1) % wave.size] + reelHeight + numberHeight / 2).toPx()
                                    val middle = (previousX + x) / 2
                                    path.cubicTo(middle, previousY, middle, y, x, y)
                                }
                            }
                            drawPath(path, colors.accent.copy(alpha = 0.25f), style = Stroke(1.5.dp.toPx()))
                        }
                        choices.forEachIndexed { index, item ->
                            val interactionSource = remember { MutableInteractionSource() }
                            var keyboardFocused by remember { mutableStateOf(false) }
                            Column(
                                modifier = Modifier.offset(x = step * index, y = wave[index % wave.size])
                                    .width(cellWidth),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    Modifier.size(cellWidth, reelHeight).background(
                                        if (selectedIndex == index) Color.White.copy(alpha = 0.12f) else Color.Transparent,
                                        RoundedCornerShape(10.dp),
                                    ).then(
                                        if (keyboardFocused) Modifier.border(2.dp, colors.accent, RoundedCornerShape(10.dp))
                                        else Modifier,
                                    ).onFocusChanged { keyboardFocused = it.isFocused }
                                        .selectable(
                                            selected = selectedIndex == index,
                                            interactionSource = interactionSource,
                                            indication = null,
                                            role = Role.RadioButton,
                                            onClick = { onSelect(index) },
                                        ).semantics {
                                            contentDescription = "Emoji ${index + 1} de ${choices.size}: ${item.name}"
                                            traversalIndex = index.toFloat()
                                        }.clipToBounds(),
                                ) {
                                    Column(
                                        Modifier.fillMaxWidth().clearAndSetSemantics {}.graphicsLayer {
                                            val phase = (progress() * 1.75f - index * 0.11f).coerceIn(0f, 1f)
                                            val turns = (1f - FastOutSlowInEasing.transform(phase)) * 3f
                                            translationY = -(turns % 1f) * reelHeight.toPx()
                                        },
                                    ) {
                                        // Identical copies create the reel effect without ever displaying a false SAS.
                                        repeat(2) {
                                            Box(Modifier.fillMaxWidth().height(reelHeight), contentAlignment = Alignment.Center) {
                                                Text(item.emoji, fontSize = 36.sp, lineHeight = 44.sp)
                                            }
                                        }
                                    }
                                }
                                Box(
                                    Modifier.height(numberHeight).clearAndSetSemantics {},
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "${index + 1}",
                                        modifier = Modifier.background(colors.cardBackground)
                                            .padding(horizontal = 5.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (selectedIndex == index) FontWeight.Bold else FontWeight.Normal,
                                        color = if (selectedIndex == index) colors.textPrimary else colors.textSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
                if (scroll.maxValue > 0) {
                    Text(
                        "Desliza para ver los siete →",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }
}
