package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun selectionAndHeightAnimateWithOnlyTheNewContentAccessible() {
        var expanded by mutableStateOf(false)
        var color = Color.Black
        val details = "First\nSecond\nThird"
        compose.setContent {
            val current = selectionColor(if (expanded) Color.White else Color.Black)
            SideEffect { color = current }
            Box(Modifier.testTag("panel").animateResize().fadeOnChange(expanded)) {
                Text(if (expanded) details else "Summary")
            }
        }

        fun height() = compose.onNodeWithTag("panel").fetchSemanticsNode().size.height
        val start = height()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            expanded = true
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(80)
        compose.onNodeWithText("Summary").assertDoesNotExist()
        compose.onNodeWithText(details).assertExists()
        val during = height()
        assertTrue(color != Color.Black && color != Color.White)

        compose.mainClock.advanceTimeBy(300)
        assertTrue(during > start && during < height())
        assertEquals(Color.White, color)
    }
}
