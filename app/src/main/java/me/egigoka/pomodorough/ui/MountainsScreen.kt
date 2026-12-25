package me.egigoka.pomodorough.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState

internal const val MountainsScreenTag = "mountainsScreen"

/**
 * DESIGN §11: Mountains destination shell for Step 5 navigation.
 * Step 6 replaces this body with Core `history.landscape.v1` ridges, ranges, and accessible list.
 */
@Composable
internal fun MountainsScreen(
    state: AppState,
    padding: PaddingValues,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize().padding(padding),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = SecondaryTabMaxWidth)
                .fillMaxSize()
                .testTag(MountainsScreenTag),
        ) {
            SubRouteTopBar(
                title = stringResource(R.string.mountains),
                onBack = onBack,
                trailing = { SettingsIconButton(onOpenSettings) },
            )
            Text(
                stringResource(R.string.mountains_empty_hint),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}
