package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV19: on a half-open fold in book posture at font scale 2.0 the
 * landscape task selector cut its title to "No ta…": the label and the title
 * shared one line and the title got what the label left.
 *
 * Renders the production half-open Timer screen (book posture, the audit's
 * 1768 x 2208 px foldable at 420 dpi) and the flat phone landscape screen, in
 * English and Arabic at font scales 1.0, 1.5 and 2.0, with no task and with a
 * long task title. Neither the label nor the title may end in an ellipsis
 * while a whole word of the title is cut; both must sit inside the selector
 * without overlapping, the selector inside its pane, and the selector keeps a
 * 48 dp touch target.
 * At font 1.0 with "No task" the title stays beside the label, as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV19TaskSelectorLabelTest {
    @get:Rule val compose = createComposeRule()

    private var scene by mutableStateOf(Scene(FontScales.first(), task = null))
    private val failures = mutableListOf<String>()

    @Test @Config(qualifiers = "en-w673dp-h841dp-420dpi")
    fun englishBookFold() = assertSelectorReadable(Screen.BookFold)

    @Test @Config(qualifiers = "ar-w673dp-h841dp-420dpi")
    fun arabicBookFold() = assertSelectorReadable(Screen.BookFold)

    @Test @Config(qualifiers = "en-w923dp-h411dp-land-420dpi")
    fun englishPhoneLandscape() = assertSelectorReadable(Screen.PhoneLandscape)

    @Test @Config(qualifiers = "ar-w923dp-h411dp-land-420dpi")
    fun arabicPhoneLandscape() = assertSelectorReadable(Screen.PhoneLandscape)

    @Test @Config(qualifiers = "en-w569dp-h320dp-land-420dpi")
    fun englishSmallPhoneLandscape() = assertSelectorReadable(Screen.PhoneLandscape)

    private fun assertSelectorReadable(screen: Screen) {
        show(screen)
        FontScales.forEach { scale ->
            listOf(null, LongTask).forEach { task ->
                val label = "$screen font $scale ${task?.let { "long title" } ?: "no task"}"
                compose.runOnIdle { scene = Scene(scale, task) }
                compose.waitForIdle()
                checkSelector(label, screen, task)
            }
        }
        assertTrue(failures.joinToString("\n", "landscape task selector:\n"), failures.isEmpty())
    }

    private fun checkSelector(label: String, screen: Screen, task: FocusTask?) {
        val selectorLabel = string(R.string.focus_task)
        val title = task?.title ?: string(R.string.no_task)
        val selector = node(hasText(selectorLabel) and hasClickAction(), merged = true)
        val labelText = node(hasText(selectorLabel), merged = false)
        val titleText = node(hasText(title), merged = false)
        val box = selector.box()
        println("R55-AV19 $label selector=$box label=${labelText.box()} title=${titleText.box()}")
        check(label, !labelText.textLayout().ellipsized()) { "the label \"$selectorLabel\" ends in an ellipsis" }
        checkTitle(label, title, task, titleText.textLayout())
        listOf("label" to labelText.box(), "title" to titleText.box()).forEach { (part, bounds) ->
            check(label, box.contains(bounds)) { "the $part $bounds leaves the selector $box" }
        }
        check(label, !labelText.box().deflate(RoundingPx).overlaps(titleText.box().deflate(RoundingPx))) {
            "the label ${labelText.box()} and the title ${titleText.box()} overlap"
        }
        val minimum = with(compose.density) { TouchTargetDp.dp.toPx() } - RoundingPx
        check(label, box.height >= minimum) { "the selector is ${box.height} px high, under $minimum" }
        paneBox(screen)?.let { pane -> check(label, pane.contains(box)) { "the selector $box leaves its pane $pane" } }
        if (scene.fontScale == 1f && task == null) {
            check(label, titleText.box().top < labelText.box().bottom) { "\"$title\" left the label's row at font 1.0" }
        }
    }

    // "No task" must show whole on one line. A long title may wrap and end in an
    // ellipsis only after using its second line and showing its first words: the
    // selector never shows a word cut to letters on a single squeezed line.
    private fun checkTitle(label: String, title: String, task: FocusTask?, layout: TextLayoutResult) {
        if (task == null) {
            check(label, !layout.ellipsized()) { "the title \"$title\" ends in an ellipsis" }
            check(label, layout.lineCount == 1) { "the title \"$title\" split across ${layout.lineCount} lines" }
            return
        }
        val shown = (0 until layout.lineCount).sumOf { layout.getLineEnd(it, visibleEnd = true) - layout.getLineStart(it) }
        check(label, shown >= LongTaskVisibleCharacters) {
            "only $shown characters of the long title show, under $LongTaskVisibleCharacters"
        }
        if (layout.ellipsized()) {
            check(label, layout.lineCount >= 2) {
                "the long title ellipsized on line ${layout.lineCount} without wrapping"
            }
        }
    }

    private fun paneBox(screen: Screen): Rect? = when (screen) {
        Screen.BookFold -> compose.onNodeWithTag("timer_fold_controls").fetchSemanticsNode().box()
        Screen.PhoneLandscape -> null
    }

    private fun show(screen: Screen) {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                key(scene) {
                    val current = scene
                    AtFontScale(current.fontScale) {
                        when (screen) {
                            Screen.BookFold -> BookFoldTimerScreen(appState(current.task))
                            Screen.PhoneLandscape -> LandscapeTimerScreen(appState(current.task), mutationsEnabled = true, actions = NoActions)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun BookFoldTimerScreen(state: AppState) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = constraints.maxWidth
            val bounds = HingeBoundsPx(width / 2, 0, width / 2, constraints.maxHeight)
            val fold = FoldWindowState(FoldPosture.HalfOpen, FoldHingeOrientation.Vertical, bounds)
            HalfOpenTimerScreen(state, true, NoActions, fold)
        }
    }

    private fun appState(task: FocusTask?) = AppState(
        ready = true,
        authStatus = AuthStatus.SignedOut,
        timer = null,
        tasks = listOfNotNull(task),
        selectedTaskId = task?.id,
        settings = TimerSettings(selectedPhase = TimerPhase.Focus),
        skipDestinationPhase = TimerPhase.ShortBreak,
    )

    private fun check(label: String, passed: Boolean, message: () -> String) {
        if (!passed) failures += "$label: ${message()}"
    }

    private fun node(matcher: androidx.compose.ui.test.SemanticsMatcher, merged: Boolean): SemanticsNode =
        compose.onNode(matcher, useUnmergedTree = !merged).fetchSemanticsNode()

    private fun SemanticsNode.box(): Rect = Rect(positionInRoot, size.toSize())

    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    private fun TextLayoutResult.ellipsized() = (0 until lineCount).any { isLineEllipsized(it) }

    private fun Rect.contains(other: Rect) = other.left >= left - RoundingPx && other.right <= right + RoundingPx &&
        other.top >= top - RoundingPx && other.bottom <= bottom + RoundingPx

    private fun string(id: Int) = ApplicationProvider.getApplicationContext<Application>().getString(id)

    private enum class Screen { BookFold, PhoneLandscape }

    private data class Scene(val fontScale: Float, val task: FocusTask?)

    private companion object {
        val FontScales = listOf(1f, 1.5f, 2f)
        const val TouchTargetDp = 48
        const val RoundingPx = 1.5f

        val LongTask = FocusTask("r55-av19-task", "Prepare the quarterly planning review for the whole team")

        // About the first two words of the long title.
        const val LongTaskVisibleCharacters = 12

        val NoActions = TimerContentActions(
            AppHeaderActions({}, {}, {}),
            TimerHeroActions({}, {}, {}, {}, {}),
            {},
            {},
        )
    }
}
