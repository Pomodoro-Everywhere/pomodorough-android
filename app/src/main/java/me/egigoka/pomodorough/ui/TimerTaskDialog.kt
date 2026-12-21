package me.egigoka.pomodorough.ui

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import me.egigoka.pomodorough.R

internal typealias AddTimerTask = (String, (Boolean) -> Unit) -> Unit

@Composable
internal fun TimerTaskDialog(state: TaskSelectorState, add: AddTimerTask, close: () -> Unit) {
    val draft = rememberSaveable(saver = TaskDraftSaver) { TaskDraftUiState() }
    val focus = remember { FocusRequester() }
    var saving by remember { mutableStateOf(false) }
    val failure = stringResource(R.string.task_could_not_be_saved_try_again)
    val invalid = TaskDraftPolicy.validate(draft.draft, state.tasks.map { it.title })
    val error = draft.submissionError ?: invalid?.takeIf { draft.draft.isNotEmpty() }?.let { stringResource(it.messageRes) }
    val enabled = state.mutationsEnabled && invalid == null && !saving
    fun submit() {
        if (!enabled || saving) return
        saving = true
        add(draft.draft) { accepted ->
            saving = false
            draft.onSubmissionResult(accepted, failure)
            if (accepted) close()
        }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = { Text(stringResource(R.string.new_task)) },
        text = {
            OutlinedTextField(
                value = draft.draft, onValueChange = draft::onDraftChange,
                label = { Text(stringResource(R.string.rename_task_field)) },
                enabled = state.mutationsEnabled && !saving, singleLine = true,
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.focusRequester(focus),
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(onClick = ::submit, enabled = enabled) { Text(stringResource(R.string.create_task)) }
        },
        dismissButton = {
            TextButton(onClick = close, enabled = !saving) { Text(stringResource(R.string.cancel)) }
        },
    )
}
