package org.kryptopass.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

enum class KMessageType { Information, Positive, Warning, Error }

/** A button offered by a message or an empty page. */
class KAction(val text: String, val icon: KdeIcon? = null, val onClick: () -> Unit)

private val KMessageType.icon get() = when (this) {
    KMessageType.Information -> KdeIcons.EmblemInformation
    KMessageType.Positive -> KdeIcons.EmblemSuccess
    KMessageType.Warning -> KdeIcons.EmblemWarning
    KMessageType.Error -> KdeIcons.EmblemError
}

private val KMessageType.tone: Color @Composable get() = when (this) {
    KMessageType.Information -> Kirigami.Theme.activeTextColor
    KMessageType.Positive -> Kirigami.Theme.positiveTextColor
    KMessageType.Warning -> Kirigami.Theme.neutralTextColor
    KMessageType.Error -> Kirigami.Theme.negativeTextColor
}

/** One line across the page about something that needs the person. The whole row opens what solves it.
 * @param detail what it causes, when that is not plain. */
@Composable
fun KNoticeRow(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, type: KMessageType = KMessageType.Warning, detail: String? = null) =
    KSurface(modifier.fillMaxWidth(), ColorSet.Window, framed = false) {
        Column {
            KListItem(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, detail, onClick = onClick, leading = { KIcon(type.icon, null) }, trailing = { KIcon(KdeIcons.GoNext, null) })
            KSeparator()
        }
    }

/** `Kirigami.InlineMessage`: stays while its cause lasts. The text keeps the normal colour so it can be read. */
@Composable
fun KInlineMessage(
    text: String, modifier: Modifier = Modifier, type: KMessageType = KMessageType.Information,
    action: KAction? = null, closeLabel: String? = null, onClose: (() -> Unit)? = null,
) = KColorSet(ColorSet.Window) {
    val colors = Kirigami.Theme
    val tone = type.tone
    Column(
        modifier.fillMaxWidth().clip(Kirigami.Shapes.card).background(lerp(colors.backgroundColor, tone, 0.2f))
            .border(Kirigami.Units.border, tone, Kirigami.Shapes.card)
            .semantics { if (type != KMessageType.Information) liveRegion = LiveRegionMode.Polite },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).padding(Kirigami.Units.largeSpacing * 1.5f),
                Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterVertically,
            ) {
                KIcon(type.icon, null)
                KText(text, Modifier.weight(1f))
            }
            if (onClose != null && closeLabel != null) KIconButton(KdeIcons.WindowClose, closeLabel, onClose)
        }
        if (action != null) KButton(
            action.text, action.onClick, Modifier.align(Alignment.End).padding(end = Kirigami.Units.largeSpacing, bottom = Kirigami.Units.smallSpacing), action.icon,
        )
    }
}

/** `Kirigami.PlaceholderMessage`: an empty page, with the action that fills it when there is one. */
@Composable
fun KPlaceholderMessage(
    text: String, modifier: Modifier = Modifier, icon: KdeIcon? = null, explanation: String? = null, action: KAction? = null,
) = Column(
    modifier.fillMaxWidth().padding(Kirigami.Units.gridUnit * 2),
    Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
) {
    Column(
        Modifier.alpha(if (action == null) 0.75f else 1f),
        Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterHorizontally,
    ) {
        if (icon != null) KIcon(icon, null, size = Kirigami.Units.iconSizes.huge)
        KHeading(text, level = 1)
        if (explanation != null) KText(explanation, align = TextAlign.Center)
    }
    if (action != null) KButton(action.text, action.onClick, icon = action.icon)
}

@Composable
fun KSpinner(modifier: Modifier = Modifier, size: Dp = Kirigami.Units.iconSizes.medium) =
    CircularProgressIndicator(modifier.size(size), Kirigami.Theme.highlightColor, 2.dp, Kirigami.Theme.separatorColor)

/** @param progress from 0 to 1, or null while the total is unknown. */
@Composable
fun KProgressBar(progress: Float?, modifier: Modifier = Modifier) {
    val bar = modifier.fillMaxWidth().height(Kirigami.Units.mediumSpacing)
    val colors = Kirigami.Theme
    if (progress == null) LinearProgressIndicator(bar, colors.highlightColor, colors.separatorColor, StrokeCap.Round, 0.dp)
    else LinearProgressIndicator({ progress }, bar, colors.highlightColor, colors.separatorColor, StrokeCap.Round, 0.dp) {}
}

/** How strong a password is, or anything else that is better the fuller it is.
 * @param strength from 0 to 1. @param verdict the same, in words. @param type how good that is, for its colour. */
@Composable
fun KStrengthMeter(strength: Float, verdict: String, type: KMessageType, modifier: Modifier = Modifier) {
    val shown by animateFloatAsState(strength, Kirigami.Motion.medium(), label = "strength")
    val tone by animateColorAsState(type.tone, Kirigami.Motion.color(), label = "tone")
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(Kirigami.Units.smallSpacing)) {
        Box(
            Modifier.fillMaxWidth().height(Kirigami.Units.mediumSpacing).clip(CircleShape).background(Kirigami.Theme.separatorColor).drawBehind {
                val width = size.width * shown.coerceIn(0f, 1f)
                drawRect(tone, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f, 0f), Size(width, size.height))
            },
        )
        KText(verdict, style = Kirigami.Fonts.smallFont)
    }
}

/** Short notices that go away by themselves (Kirigami's passive notification). */
@Stable
class KNotifications internal constructor() {
    internal val host = SnackbarHostState()

    /** Returns true when the user tapped [action]. */
    suspend fun show(text: String, action: String? = null): Boolean =
        // By itself, one with an action would stay for ever and leave the next ones waiting behind it.
        host.showSnackbar(text, action, duration = if (action == null) SnackbarDuration.Short else SnackbarDuration.Long) == androidx.compose.material3.SnackbarResult.ActionPerformed
}

@Composable
fun rememberKNotifications(): KNotifications = remember { KNotifications() }

@Composable
internal fun NotificationHost(notifications: KNotifications) = SnackbarHost(notifications.host) { data ->
    KSurface(Modifier.padding(Kirigami.Touch.pageMargin), ColorSet.Complementary) {
        Row(
            Modifier.padding(horizontal = Kirigami.Touch.pageMargin, vertical = Kirigami.Units.smallSpacing).heightIn(min = Kirigami.Touch.target),
            Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterVertically,
        ) {
            KText(data.visuals.message, Modifier.weight(1f, fill = false), maxLines = 2)
            data.visuals.actionLabel?.let { KButton(it, data::performAction) }
        }
    }
}
