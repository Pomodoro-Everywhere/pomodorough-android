package me.egigoka.pomodorough.ui

import android.app.Application
import android.view.View
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV04: in landscape the scaffold padding already holds the display
 * cutout, so the side rail must not add it a second time through its own
 * window insets. The cutout sits on the left after a 90 degree turn and on
 * the right after a 270 degree turn; mdpi keeps 1 px equal to 1 dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w891dp-h411dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RailCutoutInsetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun leftCutoutInsetsTheRailOnce() {
        val view = render(LayoutDirection.Ltr)
        val noCutout = railBounds()

        applyCutout(view, Insets.of(CutoutPx, 0, 0, 0))

        assertEquals(CutoutPx.dp, railBounds().left - noCutout.left)
    }

    @Test
    fun rightCutoutLeavesTheLeftRailInPlace() {
        val view = render(LayoutDirection.Ltr)
        val noCutout = railBounds()

        applyCutout(view, Insets.of(0, 0, CutoutPx, 0))

        assertEquals(0.dp, railBounds().left - noCutout.left)
    }

    @Test
    fun withoutCutoutTheRailTouchesTheWindowEdge() {
        val view = render(LayoutDirection.Ltr)
        val rootWidth = compose.onRoot().getBoundsInRoot().right
        val noCutout = railBounds()

        applyCutout(view, Insets.NONE)

        assertEquals(noCutout, railBounds())
        assertEquals(rootWidth, compose.onRoot().getBoundsInRoot().right)
    }

    @Test
    fun rightCutoutInsetsTheRightToLeftRailOnce() {
        val view = render(LayoutDirection.Rtl)
        val noCutout = railBounds()

        applyCutout(view, Insets.of(0, 0, CutoutPx, 0))

        assertEquals(CutoutPx.dp, noCutout.right - railBounds().right)
    }

    private fun render(direction: LayoutDirection): View {
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            PomodoroughTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    StaticPomodoroughScreen(AppState(ready = true, authStatus = AuthStatus.SignedOut))
                }
            }
        }
        return view
    }

    private fun railBounds(): DpRect {
        val bounds = compose.onNode(hasTestTag(RailListTag)).getBoundsInRoot()
        return DpRect(bounds.left, bounds.right)
    }

    private fun applyCutout(view: View, cutout: Insets) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, StatusBarPx, 0, 0))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), cutout)
            .build()
        compose.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(view, insets) }
        compose.waitForIdle()
    }

    private data class DpRect(val left: Dp, val right: Dp)

    private companion object {
        const val CutoutPx = 54
        const val StatusBarPx = 24
    }
}
