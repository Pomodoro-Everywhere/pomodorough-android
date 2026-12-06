package me.egigoka.pomodorough.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow

// R55-AV14: a notice without Retry goes away after its display time, but that
// time used to run from the moment the notice was set. A card scrolled below
// a fold pane, below a phone's first screen or out of a tab list could so
// come and go unseen. The display time now runs only while a notice card is
// fully on screen, and starts again when the card leaves the screen before
// the time is up. Each notice card on screen reports here.
internal class NoticeExposure {
    private val cards = mutableStateMapOf<Any, Boolean>()

    val fullyShown: Boolean get() = cards.values.any { it }

    fun report(card: Any, fullyShown: Boolean) {
        if (cards[card] != fullyShown) cards[card] = fullyShown
    }

    fun forget(card: Any) {
        cards.remove(card)
    }
}

internal val LocalNoticeExposure = compositionLocalOf<NoticeExposure?> { null }

// Runs the notice display time for every notice card in [content].
@Composable
internal fun AutoDismissSeenNotice(
    notice: String?,
    onDismiss: () -> Unit,
    offersRetry: Boolean,
    content: @Composable () -> Unit,
) {
    val exposure = remember { NoticeExposure() }
    AutoDismissNotice(notice, onDismiss, offersRetry, shown = exposure.fullyShown)
    CompositionLocalProvider(LocalNoticeExposure provides exposure, content = content)
}

// One notice card's link to the display time. Outside an AutoDismissSeenNotice
// there is no display time to gate, so a card gets no link.
internal class NoticeCardExposure(private val exposure: NoticeExposure) {
    // Whether the card is fully inside the window and every clipping parent,
    // such as a scrolling pane.
    fun report(coordinates: LayoutCoordinates) {
        exposure.report(this, coordinates.isFullyVisible())
    }
}

@Composable
internal fun rememberNoticeCardExposure(): NoticeCardExposure? {
    val exposure = LocalNoticeExposure.current ?: return null
    val card = remember(exposure) { NoticeCardExposure(exposure) }
    DisposableEffect(card) { onDispose { exposure.forget(card) } }
    return card
}

private fun LayoutCoordinates.isFullyVisible(): Boolean {
    if (!isAttached || size.height <= 0 || size.width <= 0) return false
    val visible = boundsInWindow()
    return visible.height >= size.height - VisibleRoundingPx && visible.width >= size.width - VisibleRoundingPx
}

// Layout positions are fractional; a card that fits keeps its whole size up
// to this rounding when the parent clips it.
private const val VisibleRoundingPx = 1f
