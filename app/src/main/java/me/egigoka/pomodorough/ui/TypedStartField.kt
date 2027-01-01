package me.egigoka.pomodorough.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.StartParseAction
import me.egigoka.pomodorough.data.StartParseReason
import me.egigoka.pomodorough.data.StartParseResult

internal const val TypedStartFieldTag = "typed_start_field"
internal const val TypedStartPreviewTag = "typed_start_preview"
internal const val TypedStartTriggerTag = "typed_start_trigger"
internal const val TypedStartDismissTag = "typed_start_dismiss"

private val TypedStartShape = RoundedCornerShape(24.dp)

@Composable
internal fun TypedStartTriggerButton(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = ControlOutlineAlpha))
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp).testTag(TypedStartTriggerTag),
        border = border,
    ) {
        Text(stringResource(R.string.typed_start_label), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** DESIGN §8: single typed-start bar backed strictly by Core `start.parse.v1`. */
@Composable
internal fun TypedStartField(
    tasks: List<FocusTask>,
    enabled: Boolean,
    parse: (String) -> StartParseResult?,
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = false,
    onDismiss: (() -> Unit)? = null,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var text by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(autoFocus) {
        if (autoFocus) focusRequester.requestFocus()
    }
    val parsed = remember(text, tasks, enabled) {
        if (!enabled || text.isBlank()) null else parse(text)
    }
    val preview = parsed?.let { startParsePreview(it) }.orEmpty()
    val fieldLabel = stringResource(R.string.typed_start_label)
    val closeField = {
        text = ""
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }
    val submitValue: (String) -> Unit = { value ->
        closeField()
        onSubmit(value)
        onDismiss?.invoke()
    }
    val submitText: (String) -> Unit = { raw ->
        if (enabled && isSubmittableStartText(raw, parse)) submitValue(raw)
    }
    val onValueChange: (String) -> Unit = { next ->
        handleTypedStartChange(next, { text = it }, submitText)
    }
    val dismiss = onDismiss?.let { close -> { closeField(); close() } }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TypedStartPill(text, fieldLabel, enabled, focusRequester, onValueChange, { submitText(text) }, dismiss)
        if (preview.isNotEmpty()) TypedStartPreviewLine(preview)
        val matched = parsed?.matches.orEmpty().mapNotNull { id -> tasks.firstOrNull { it.id == id } }
        if (matched.isNotEmpty() && text.isNotBlank()) {
            TypedStartMatches(matched) { task -> submitValue(task.title) }
        }
    }
}

private fun isSubmittableStartText(raw: String, parse: (String) -> StartParseResult?): Boolean {
    if (raw.isBlank()) return false
    val result = parse(raw)
    return result != null && result.action != StartParseAction.None
}

private fun handleTypedStartChange(
    next: String,
    setText: (String) -> Unit,
    submitText: (String) -> Unit,
) {
    if (!next.contains('\n') && !next.contains('\r')) {
        setText(next)
        return
    }
    val withoutTrailing = next.trimEnd('\r', '\n')
    val hasInternalBreak = withoutTrailing.contains('\n') || withoutTrailing.contains('\r')
    val cleaned = withoutTrailing.replace(Regex("[\\r\\n]+"), " ")
    setText(cleaned)
    if (!hasInternalBreak) submitText(cleaned)
}

@Composable
private fun TypedStartPreviewLine(preview: String) {
    Text(
        preview,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .testTag(TypedStartPreviewTag),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun TypedStartPill(
    text: String,
    fieldLabel: String,
    enabled: Boolean,
    focusRequester: FocusRequester,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit,
    onDismiss: (() -> Unit)?,
) {
    val textColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = textColor,
        shape = TypedStartShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 4.dp, end = if (onDismiss != null) 4.dp else 16.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TypedStartInput(
                text = text, fieldLabel = fieldLabel, enabled = enabled,
                textColor = textColor, mutedColor = mutedColor, focusRequester = focusRequester,
                onValueChange = onValueChange, onDone = onDone,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            if (onDismiss != null) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag(TypedStartDismissTag),
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.dismiss))
                }
            }
        }
    }
}

@Composable
private fun TypedStartInput(
    text: String,
    fieldLabel: String,
    enabled: Boolean,
    textColor: androidx.compose.ui.graphics.Color,
    mutedColor: androidx.compose.ui.graphics.Color,
    focusRequester: FocusRequester,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BasicTextField(
        value = text,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = textColor),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }, onGo = { onDone() }, onSend = { onDone() }),
        modifier = modifier
            .focusRequester(focusRequester)
            .onPreviewKeyEvent { isEnterKeyDown(it).also { enter -> if (enter) onDone() } }
            .testTag(TypedStartFieldTag)
            .semantics { contentDescription = fieldLabel },
        decorationBox = { inner ->
            if (text.isEmpty()) {
                Text(
                    stringResource(R.string.typed_start_placeholder),
                    color = mutedColor,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            inner()
        },
    )
}

private fun isEnterKeyDown(event: androidx.compose.ui.input.key.KeyEvent): Boolean =
    event.type == KeyEventType.KeyDown && (event.key == Key.Enter || event.key == Key.NumPadEnter)

@Composable
private fun TypedStartMatches(matches: List<FocusTask>, onPick: (FocusTask) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        matches.forEach { task ->
            AssistChip(
                onClick = { onPick(task) },
                label = { Text(task.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
internal fun startParsePreview(result: StartParseResult): String = when (result.action) {
    StartParseAction.StartFocus -> focusPreview(result)
    StartParseAction.StartBreak -> breakPreview(result)
    StartParseAction.Plan -> planPreview(result)
    StartParseAction.Pause -> stringResource(R.string.pause)
    StartParseAction.Resume -> stringResource(R.string.resume)
    StartParseAction.Finish -> stringResource(R.string.finish)
    StartParseAction.Cancel -> stringResource(R.string.cancel)
    StartParseAction.Skip -> stringResource(R.string.typed_start_skip)
    StartParseAction.None -> nonePreview(result.reason)
    else -> ""
}

@Composable
private fun focusPreview(result: StartParseResult): String {
    val label = stringResource(if (result.openEnded) R.string.phase_flow else R.string.focus)
    val duration = result.plannedDurationMs?.let { formatTaskDuration(it) }
    val title = result.task?.title
    return when {
        duration != null && title != null -> stringResource(R.string.typed_start_focus_duration_task, label, duration, title)
        duration != null -> stringResource(R.string.typed_start_focus_duration, label, duration)
        title != null -> stringResource(R.string.typed_start_focus_task, label, title)
        else -> label
    }
}

@Composable
private fun breakPreview(result: StartParseResult): String {
    val phase = phaseLabel(result.phase ?: "")
    val duration = result.plannedDurationMs?.let { formatTaskDuration(it) }
    return if (duration != null) stringResource(R.string.typed_start_focus_duration, phase, duration) else phase
}

@Composable
private fun planPreview(result: StartParseResult): String {
    val title = result.task?.title ?: return ""
    return if (result.position == "first") {
        stringResource(R.string.typed_start_next_task, title)
    } else {
        stringResource(R.string.typed_start_add_today, title)
    }
}

@Composable
private fun nonePreview(reason: String?): String = when (reason) {
    StartParseReason.TimerActive -> stringResource(R.string.typed_start_reason_timer_active)
    StartParseReason.NoActiveTimer -> stringResource(R.string.typed_start_reason_no_active_timer)
    StartParseReason.MissingTitle -> stringResource(R.string.typed_start_reason_missing_title)
    StartParseReason.InvalidTitle -> stringResource(R.string.typed_start_reason_invalid_title)
    else -> ""
}
