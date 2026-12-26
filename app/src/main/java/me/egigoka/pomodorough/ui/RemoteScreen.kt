package me.egigoka.pomodorough.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import me.egigoka.pomodorough.R

internal const val RemoteScreenTag = "remote_screen"

/** Share of the window height each big remote button takes at least. */
private const val RemoteButtonShare = 0.13f

/** DESIGN §6 "A remote": big controls without the dial, and a visible way back. */
@Composable
internal fun RemoteScreen(hero: TimerHeroState, actions: TimerHeroActions, onLeave: () -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding(),
    ) {
        val buttonHeight = max(48.dp, maxHeight * RemoteButtonShare)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag(RemoteScreenTag),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            TextButton(onClick = onLeave, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.device_role_full))
            }
            Text(
                phaseLabel(displayPhase(hero.timer, hero.settings)),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
            )
            TaskSelector(hero.taskSelectorState, actions.onSelectTask, actions.onAddTask)
            RemoteButtons(hero, actions, buttonHeight)
        }
    }
}

@Composable
private fun RemoteButtons(hero: TimerHeroState, actions: TimerHeroActions, buttonHeight: Dp) {
    val controls = timerControlState(hero)
    val enabled = hero.ready && hero.mutationsEnabled
    val wide = Modifier.fillMaxWidth().heightIn(min = buttonHeight)
    if (controls.hasActiveCompletionAlert && !controls.active) {
        Button(onClick = actions.onStopSound, enabled = hero.ready, modifier = wide) {
            RemoteLabel(stringResource(R.string.stop_sound))
        }
    }
    Button(
        onClick = actions.onToggleTimer,
        enabled = enabled,
        modifier = wide,
        colors = primaryTimerButtonColors(),
    ) {
        RemoteLabel(timerToggleLabel(controls.status, hero.settings.selectedPhase))
    }
    val next = remoteNext(hero, actions)
    OutlinedButton(onClick = { next?.invoke() }, enabled = enabled && next != null, modifier = wide) {
        RemoteLabel(stringResource(R.string.remote_next))
    }
    OutlinedButton(onClick = actions.onCancelTimer, enabled = enabled && controls.active, modifier = wide) {
        RemoteLabel(stringResource(R.string.remote_stop))
    }
}

@Composable
private fun RemoteLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
}

/**
 * "Next" ends the active session the way Finish does; with no active timer it
 * moves to the phase Shared Core says a skip lands on. Null when neither applies.
 */
internal fun remoteNext(hero: TimerHeroState, actions: TimerHeroActions): (() -> Unit)? {
    if (timerControlState(hero).active) return actions.onFinishTimer
    val destination = skipDestinationPhase(hero) ?: return null
    return { actions.onSelectPhase(destination) }
}
