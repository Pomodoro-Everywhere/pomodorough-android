package me.egigoka.pomodorough.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter
import java.util.Locale
import me.egigoka.pomodorough.AppDestinationRoute
import me.egigoka.pomodorough.R

internal enum class AppRoute { Today, Mountains, Settings }

internal val AppRouteSaver: Saver<AppRoute, String> = Saver(
    save = { it.name },
    restore = ::restoreAppRoute,
)

/** Restores saved routes, including legacy 5-tab names from earlier versions. */
internal fun restoreAppRoute(saved: String?): AppRoute? = when (saved) {
    null -> null
    AppRoute.Today.name, "Timer", "Tasks" -> AppRoute.Today
    AppRoute.Mountains.name, "Arrivals" -> AppRoute.Mountains
    AppRoute.Settings.name, "Pattern", "Network" -> AppRoute.Settings
    else -> null
}

internal fun AppDestinationRoute.toAppRoute(): AppRoute = when (this) {
    AppDestinationRoute.Today -> AppRoute.Today
    AppDestinationRoute.Mountains -> AppRoute.Mountains
    AppDestinationRoute.Settings -> AppRoute.Settings
}

internal const val TodayMountainsStripTag = "todayMountainsStrip"
internal const val SettingsButtonTag = "settingsButton"
internal const val RouteBackButtonTag = "routeBackButton"

@Composable
internal fun TodayTopBar(
    dayKey: LocalDayKey,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dateLabel = formatTodayDate(dayKey)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.today),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                dateLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ShowAsClockAction()
        SettingsIconButton(onOpenSettings)
    }
}

@Composable
private fun ShowAsClockAction() {
    val show = LocalShowAsClock.current ?: return
    androidx.compose.material3.TextButton(
        onClick = show,
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.show_as_clock))
    }
}

@Composable
internal fun SettingsIconButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.settings)
    val needsAttention = LocalSyncNeedsAttention.current
    val attentionLabel = stringResource(R.string.sync_needs_attention)
    IconButton(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .testTag(SettingsButtonTag),
    ) {
        if (needsAttention) {
            BadgedBox(
                badge = { Badge(Modifier.semantics { contentDescription = attentionLabel }) },
                modifier = Modifier.testTag(SyncAttentionBadgeTag),
            ) {
                Icon(Icons.Outlined.Settings, contentDescription = label)
            }
        } else {
            Icon(Icons.Outlined.Settings, contentDescription = label)
        }
    }
}

@Composable
internal fun SubRouteTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .testTag(RouteBackButtonTag),
        ) {
            Icon(
                Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = stringResource(R.string.navigate_back),
            )
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f).semantics { heading() },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        trailing?.invoke()
    }
}

/**
 * DESIGN §10–11: thin clickable mountains strip across the top of Today.
 * Step 6 replaces the ridge points with Core `history.landscape.v1`.
 */
@Composable
internal fun TodayMountainsStrip(
    onOpenMountains: () -> Unit,
    modifier: Modifier = Modifier,
    showNowMark: Boolean = false,
) {
    val label = stringResource(R.string.open_mountains)
    val farColor = DialSpec.focus.peaks.copy(alpha = 0.35f)
    val nearColor = DialSpec.focus.valley.copy(alpha = 0.55f)
    val nowColor = DialSpec.focus.ring
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(TodayMountainsStripTag)
            .clickable(role = Role.Button, onClick = onOpenMountains)
            .semantics { contentDescription = label },
    ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Canvas(Modifier.matchParentSize()) {
                val h = size.height
                val w = size.width
                val horizon = h * 0.86f
                val path = Path().apply {
                    moveTo(0f, h)
                    lineTo(0f, horizon)
                    lineTo(w, horizon)
                    lineTo(w, h)
                    close()
                }
                drawPath(path, farColor)
                drawLine(nearColor, Offset(0f, horizon), Offset(w, horizon), strokeWidth = 2.dp.toPx())
                if (showNowMark) {
                    val x = w * 0.5f
                    drawLine(nowColor, Offset(x, h * 0.25f), Offset(x, h * 0.9f), strokeWidth = 2.dp.toPx())
                }
            }
        }
    }
}

internal fun formatTodayDate(dayKey: LocalDayKey): String =
    DateTimeFormatter.ofPattern("EEEE d", Locale.getDefault()).format(dayKey.day)
