package me.egigoka.pomodorough.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import me.egigoka.pomodorough.R

// R55-AV14: on a fold the message cards follow the timer in its scrolling
// pane, so at large text or with two cards a card can sit below the visible
// part of the pane. Its node then leaves the accessibility tree too. This
// tracks how much of the message cards the pane's scroll still hides.
internal class FoldMessagesBelow(private val scroll: ScrollState) {
    var messagesHeight by mutableIntStateOf(0)
    var cueHeight by mutableIntStateOf(0)

    // The cards are the last part of the pane's scroll, followed only by the
    // pane's bottom padding. More scroll left below than that padding means
    // part of a card is below the visible part of the pane.
    fun hidden(bottomPaddingPx: Float): Boolean {
        if (messagesHeight <= 0 || scroll.maxValue == Int.MAX_VALUE) return false
        return scroll.maxValue - scroll.value > bottomPaddingPx + ScrollRoundingPx
    }

    // Shows every card when they fit the pane once the cue clears. Otherwise
    // the first tap brings the first card's top to the top of the visible part,
    // and each later tap moves on by one visible part, so the user reads every
    // card in order and the cue goes away at the end.
    suspend fun reveal(paddingPx: Float) {
        val visible = scroll.viewportSize - paddingPx * 2
        val paneVisible = scroll.viewportSize + cueHeight - paddingPx * 2
        val firstCardTop = (scroll.maxValue + visible - messagesHeight).coerceAtLeast(0f)
        val target = when {
            messagesHeight <= paneVisible -> scroll.maxValue.toFloat()
            scroll.value < firstCardTop - ScrollRoundingPx -> firstCardTop
            else -> scroll.value + visible
        }
        scroll.animateScrollTo(minOf(scroll.maxValue.toFloat(), target).roundToInt())
    }
}

// The cue sits below the pane's scroll, on the page, while part of a card is
// hidden below. It is announced when it appears and scrolls the cards into
// view. It takes no room from the readout's viewport, so the countdown keeps
// its size and place; it only shortens the visible part of the scroll.
@Composable
internal fun FoldMessagesBelowCue(below: FoldMessagesBelow, panePadding: Dp) {
    val paddingPx = with(LocalDensity.current) { panePadding.toPx() }
    if (!below.hidden(paddingPx)) return
    val scope = rememberCoroutineScope()
    TextButton(
        onClick = { scope.launch { below.reveal(paddingPx) } },
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { below.cueHeight = it.height }
            .padding(horizontal = panePadding)
            .heightIn(min = TouchTargetMinimum)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(FoldMessagesBelowCueTag),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
    ) {
        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null)
        Text(stringResource(R.string.notice_below), style = MaterialTheme.typography.titleMedium)
    }
}

internal const val FoldMessagesBelowCueTag = "timer_fold_messages_below"

private val TouchTargetMinimum = 48.dp

// Scroll positions are whole pixels and the padding is not.
private const val ScrollRoundingPx = 1f
