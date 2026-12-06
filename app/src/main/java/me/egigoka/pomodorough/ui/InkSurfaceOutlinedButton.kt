package me.egigoka.pomodorough.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

// R55-AV07: an outlined control on the landscape Ink surface. A ripple tints its
// button with about a tenth of the content colour, so a press barely changed the
// surface: the default Violet ripple measured 1.02:1 against the resting Ink and a
// Cloud ripple 1.30:1. A pressed control fills with its content colour instead and
// its label turns Ink: Cloud against the resting Ink is 15.30:1, and Ink on Cloud
// is the same ratio. `content` receives the pressed state for labels that paint
// their own colour.
@Composable
internal fun InkSurfaceOutlinedButton(
    onClick: () -> Unit,
    enabled: Boolean,
    border: BorderStroke,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.(pressed: Boolean) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        colors = inkSurfaceButtonColors(pressed),
        border = border,
        interactionSource = interactionSource,
    ) { content(pressed) }
}

// The Material disabled label is onSurface at 38%, Ink on the Ink surface in light
// theme (1.00:1). A disabled label keeps the surface's content colour instead.
@Composable
internal fun inkSurfaceButtonColors(pressed: Boolean): ButtonColors {
    val content = darkModeTextColor(Cloud)
    return ButtonDefaults.outlinedButtonColors(
        containerColor = if (pressed) content else Color.Transparent,
        contentColor = if (pressed) Ink else content,
        disabledContentColor = content.copy(alpha = DisabledControlAlpha),
    )
}
