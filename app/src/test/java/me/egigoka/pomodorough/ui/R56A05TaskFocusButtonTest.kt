package me.egigoka.pomodorough.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntRect
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TaskDailySummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R56-A05: TaskFocusButton selected container visibility in both themes,
 * TalkBack enabled+selected+radio semantics on the active focus task, and
 * dimmed disabled colours matching the inner RadioButton.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w420dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R56A05TaskFocusButtonTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun selectedPillColorsStandOutFromCardInBothThemes() {
        val themes = captureBothThemes {
            Triple(MaterialTheme.colorScheme, taskFocusButtonColors(isFocusTask = true), taskFocusRadioColors())
        }
        listOf("light" to themes.first, "dark" to themes.second).forEach { (theme, captured) ->
            val (scheme, button, radio) = captured
            assertNotEquals("$theme selected pill matches card", scheme.surfaceVariant, button.containerColor)
            val edge = contrastRatio(button.containerColor, scheme.surfaceVariant)
            assertTrue("$theme pill vs card is $edge:1", edge >= 3.0)
            val text = contrastRatio(button.contentColor, button.containerColor)
            assertTrue("$theme text vs pill is $text:1", text >= 4.5)
            assertEquals("$theme radio matches label", button.contentColor, radio.selectedColor)
        }
    }

    @Test
    fun renderedSelectedPillStandsOutFromCardInLightTheme() = assertRenderedSelectedPill(darkTheme = false)

    @Test
    fun renderedSelectedPillStandsOutFromCardInDarkTheme() = assertRenderedSelectedPill(darkTheme = true)

    @Test
    fun activeFocusTaskStaysEnabledSelectedRadioAndIgnoresRepeatClicks() {
        var focused by mutableStateOf(false)
        var clicks = 0
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                TaskSummaryRow(
                    sampleSummary(),
                    mutationsEnabled = true,
                    actions = TaskRowActions(onDelete = {}, onSelectFocus = { clicks++; focused = true }),
                    isFocusTask = focused,
                )
            }
        }
        val focus = compose.onNodeWithContentDescription("Focus task, Alpha")
        val hasRadioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

        focus.assertIsEnabled().assertIsNotSelected().assert(hasRadioRole)
        focus.performClick()
        assertEquals(1, clicks)
        focus.assertIsEnabled().assertIsSelected().assert(hasRadioRole)

        focus.performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun disabledFocusButtonDimsContentConsistentlyInBothThemes() {
        val themes = captureBothThemes {
            Triple(
                taskFocusButtonColors(isFocusTask = true),
                taskFocusButtonColors(isFocusTask = false),
                taskFocusRadioColors(),
            )
        }
        listOf("light" to themes.first, "dark" to themes.second).forEach { (theme, captured) ->
            val (selectedBtn, unselectedBtn, radio) = captured
            assertEquals("$theme selected disabled alpha", 0.38f, selectedBtn.disabledContentColor.alpha, 0.001f)
            assertEquals("$theme selected disabled radio", selectedBtn.disabledContentColor, radio.disabledSelectedColor)
            assertEquals("$theme selected disabled pill", selectedBtn.containerColor, selectedBtn.disabledContainerColor)

            assertEquals("$theme unselected disabled alpha", 0.38f, unselectedBtn.disabledContentColor.alpha, 0.001f)
            assertEquals("$theme unselected disabled radio", unselectedBtn.disabledContentColor, radio.disabledUnselectedColor)
            assertEquals("$theme unselected disabled pill", Color.Transparent, unselectedBtn.disabledContainerColor)
        }
    }

    @Test
    fun disabledMutationsDisableFocusButtonAndBlockClicks() {
        var clicks = 0
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                TaskSummaryRow(
                    sampleSummary(),
                    mutationsEnabled = false,
                    actions = TaskRowActions(onDelete = {}, onSelectFocus = { clicks++ }),
                    isFocusTask = true,
                )
            }
        }
        val focus = compose.onNodeWithContentDescription("Focus task, Alpha")
        focus.assertIsNotEnabled().assertIsSelected()
        focus.performClick()
        assertEquals(0, clicks)
    }

    private fun assertRenderedSelectedPill(darkTheme: Boolean) {
        lateinit var scheme: ColorScheme
        compose.setContent {
            PomodoroughTheme(darkTheme = darkTheme) {
                scheme = MaterialTheme.colorScheme
                TaskSummaryRow(
                    sampleSummary(),
                    mutationsEnabled = true,
                    actions = TaskRowActions(onDelete = {}),
                    isFocusTask = true,
                )
            }
        }
        compose.waitForIdle()
        val node = compose.onNodeWithContentDescription("Focus task, Alpha").fetchSemanticsNode()
        val frame = renderedFrame(node.root as ViewRootForTest)
        val bounds = node.boundsInRoot
        val box = IntRect(
            bounds.left.toInt().coerceIn(0, frame.width),
            bounds.top.toInt().coerceIn(0, frame.height),
            bounds.right.toInt().coerceIn(0, frame.width),
            bounds.bottom.toInt().coerceIn(0, frame.height),
        )
        val pill = dominantColorInBox(frame, box)
        val label = strongestPixelInBox(frame, box, pill)
        val pillContrast = contrastRatio(pill, scheme.surfaceVariant)
        val labelContrast = contrastRatio(label, pill)
        assertTrue("dark=$darkTheme pill vs card is $pillContrast:1", pillContrast >= 3.0)
        assertTrue("dark=$darkTheme label vs pill is $labelContrast:1", labelContrast >= 4.5)
    }

    private fun renderedFrame(root: ViewRootForTest): Bitmap {
        val view = root.view
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
            view.draw(Canvas(it))
        }
    }

    private fun <T> captureBothThemes(read: @Composable () -> T): Pair<T, T> {
        val values = arrayOfNulls<Any?>(2)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { values[0] = read() }
            PomodoroughTheme(darkTheme = true) { values[1] = read() }
        }
        compose.waitForIdle()
        @Suppress("UNCHECKED_CAST")
        return (values[0] as T) to (values[1] as T)
    }

    private fun sampleSummary(): TaskDailySummary =
        TaskDailySummary(FocusTask("task-alpha", "Alpha"), 2, 50 * 60 * 1000L)
}
