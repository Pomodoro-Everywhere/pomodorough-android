package me.egigoka.pomodorough.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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

internal const val PrimaryBottomBarTag = "primaryBottomBar"
internal const val TodayTabTag = "todayTab"
internal const val MountainsTabTag = "mountainsTab"
internal const val SettingsButtonTag = "settingsButton"
internal const val RouteBackButtonTag = "routeBackButton"

@Composable
internal fun TodayTopBar(
    dayKey: LocalDayKey,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val dateLabel = formatTodayDate(dayKey)
    val largeText = androidx.compose.ui.platform.LocalConfiguration.current.fontScale >= 1.3f
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (compact) 0.dp else 16.dp, vertical = if (largeText) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (largeText) {
            Text(
                stringResource(R.string.today),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).semantics { heading() },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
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

@Composable
internal fun PrimaryBottomBar(
    activeRoute: AppRoute,
    onSelectRoute: (AppRoute) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationBar(
        modifier = modifier.testTag(PrimaryBottomBarTag),
        windowInsets = WindowInsets(0),
    ) {
        NavigationBarItem(
            selected = activeRoute == AppRoute.Today,
            onClick = { onSelectRoute(AppRoute.Today) },
            icon = { Icon(painterResource(R.drawable.ic_tile_timer), contentDescription = null) },
            label = { Text(stringResource(R.string.today), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            modifier = Modifier.testTag(TodayTabTag),
        )
        NavigationBarItem(
            selected = activeRoute == AppRoute.Mountains,
            onClick = { onSelectRoute(AppRoute.Mountains) },
            icon = { Icon(MountainsTabIcon, contentDescription = null) },
            label = { Text(stringResource(R.string.mountains), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            modifier = Modifier.testTag(MountainsTabTag),
        )
    }
}

private val MountainsTabIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "MountainsTab",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(2f, 19f)
            lineTo(8.5f, 7f)
            lineTo(13.5f, 15f)
            lineTo(16.5f, 10.5f)
            lineTo(22f, 19f)
            close()
        }
    }.build()
}

internal fun formatTodayDate(dayKey: LocalDayKey): String =
    DateTimeFormatter.ofPattern("EEEE d", Locale.getDefault()).format(dayKey.day)
