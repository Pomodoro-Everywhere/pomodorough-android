package me.egigoka.pomodorough.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R55-AV02: lines are dropped whole in a fixed order, and the toggle keeps its touch target. */
class WidgetLayoutRuleTest {
    private val line = TextExtent(width = 60f, height = 20f)
    private val lines = WidgetLines(phase = line, task = line, status = line, toggleLabel = line)

    @Test
    fun taskSwitchKeepsBothTouchTargetsAndGivesWayToTheTimerWhenTooNarrow() {
        assertFalse(WidgetLayoutRule.choose(100f, 80f, lines, canSwitchTask = true).showTaskSwitch)
        assertFalse(WidgetLayoutRule.choose(300f, 40f, lines, canSwitchTask = true).showTaskSwitch)
        val compact = WidgetLayoutRule.choose(110f, 48f, lines, canSwitchTask = true)
        assertTrue(compact.showTaskSwitch)
        assertEquals(ToggleStyle.Icon, compact.toggle)
        assertEquals(48f, compact.toggleHeight)
        val wide = WidgetLayoutRule.choose(400f, 80f, lines, canSwitchTask = true)
        assertTrue(wide.showTaskSwitch)
        assertEquals(StatusPlacement.BesideToggle, wide.status)
        assertFalse(WidgetLayoutRule.choose(400f, 80f, lines).showTaskSwitch)
    }

    @Test
    fun roomyWidgetShowsEveryLineAndStatusBesideToggle() {
        val layout = WidgetLayoutRule.choose(width = 400f, height = 300f, lines)

        assertTrue(layout.showPhase)
        assertTrue(layout.showTask)
        assertEquals(StatusPlacement.BesideToggle, layout.status)
        assertEquals(ToggleStyle.Labeled(WidgetLayoutRule.ToggleHorizontalPadding), layout.toggle)
    }

    @Test
    fun shrinkingHeightDropsTaskThenPhaseThenStatus() {
        val wideStatus = lines.copy(status = TextExtent(width = 150f, height = 20f))
        // Width 200: gutter 10, content 180, so the status cannot sit beside the toggle. The
        // toggle takes 48 dp and each line 20 dp; the vertical inset is given up first.
        assertVisible(WidgetLayoutRule.choose(200f, 48f + 60f, wideStatus), phase = true, task = true)
        assertVisible(WidgetLayoutRule.choose(200f, 48f + 59f, wideStatus), phase = true, task = false)
        assertVisible(WidgetLayoutRule.choose(200f, 48f + 40f, wideStatus), phase = true, task = false)
        assertVisible(WidgetLayoutRule.choose(200f, 48f + 39f, wideStatus), phase = false, task = false)
        assertVisible(WidgetLayoutRule.choose(200f, 48f + 20f, wideStatus), phase = false, task = false)
        val tight = WidgetLayoutRule.choose(200f, 48f + 19f, wideStatus)
        assertVisible(tight, phase = false, task = false, status = StatusPlacement.Hidden)
    }

    @Test
    fun verticalInsetShrinksBeforeALineDrops() {
        val wideStatus = lines.copy(status = TextExtent(width = 150f, height = 20f))
        // Width 200. The room the lines leave is split into the insets above and below, which
        // centres the content; the insets shrink to none before a line drops (R55-AV25).
        assertEquals(15f, WidgetLayoutRule.choose(200f, 48f + 60f + 30f, wideStatus).verticalPadding)
        assertEquals(10f, WidgetLayoutRule.choose(200f, 48f + 60f + 20f, wideStatus).verticalPadding)
        assertEquals(5f, WidgetLayoutRule.choose(200f, 48f + 60f + 10f, wideStatus).verticalPadding)
        val full = WidgetLayoutRule.choose(200f, 48f + 60f, wideStatus)
        assertVisible(full, phase = true, task = true)
        assertEquals(0f, full.verticalPadding)
    }

    @Test
    fun lineExactlyAsLargeAsTheRoomLeftStillShows() {
        val exact = lines.copy(
            phase = TextExtent(width = 180f, height = 20f),
            status = TextExtent(width = 150f, height = 20f),
        )
        // Width 200: content 180. Height 68 leaves exactly the status; 88 also the phase.
        assertVisible(WidgetLayoutRule.choose(200f, 48f + 20f, exact), phase = false, task = false)
        assertVisible(WidgetLayoutRule.choose(200f, 48f + 40f, exact), phase = true, task = false)
    }

    @Test
    fun statusExactlyAsWideAsTheRoomBesideTheToggleSitsBesideIt() {
        // Width 200: content 180 = status 78 + gutter 10 + toggle (label 60 + 2 x 16 padding).
        val exact = lines.copy(status = TextExtent(width = 78f, height = 20f))
        assertEquals(StatusPlacement.BesideToggle, WidgetLayoutRule.choose(200f, 300f, exact).status)
        val wider = lines.copy(status = TextExtent(width = 79f, height = 20f))
        assertEquals(StatusPlacement.AboveToggle, WidgetLayoutRule.choose(200f, 300f, wider).status)
    }

    @Test
    fun iconToggleKeepsItsTouchTargetWidthBesideTheStatus() {
        // Width 100: content 90, the label is wider, so the toggle is a 48 dp icon. A 50 dp
        // status, the 5 dp gutter and the icon need 103 dp, so the status goes above.
        val narrow = lines.copy(
            status = TextExtent(width = 50f, height = 10f),
            toggleLabel = TextExtent(width = 95f, height = 20f),
        )
        val layout = WidgetLayoutRule.choose(100f, 104f, narrow)

        assertEquals(ToggleStyle.Icon, layout.toggle)
        assertEquals(StatusPlacement.AboveToggle, layout.status)
    }

    @Test
    fun statusTallerThanTheToggleNeverSitsBesideIt() {
        // A fallback-font status can be taller than a toggle capped at a 40 dp host.
        val tallStatus = lines.copy(status = TextExtent(width = 60f, height = 45f))

        val layout = WidgetLayoutRule.choose(width = 400f, height = 40f, tallStatus)

        assertEquals(StatusPlacement.Hidden, layout.status)
    }

    @Test
    fun toggleIsAtLeastTheTouchTargetAndGrowsWithItsLabel() {
        assertEquals(48f, WidgetLayoutRule.choose(200f, 120f, lines).toggleHeight)
        val tallLabel = lines.copy(toggleLabel = TextExtent(width = 60f, height = 40f))
        assertEquals(56f, WidgetLayoutRule.choose(200f, 120f, tallLabel).toggleHeight)
    }

    @Test
    fun hostShorterThanTheTouchTargetGivesTheToggleItsWholeHeight() {
        val layout = WidgetLayoutRule.choose(width = 110f, height = 40f, lines)

        assertEquals(40f, layout.toggleHeight)
        assertEquals(0f, layout.verticalPadding)
    }

    @Test
    fun labelWiderThanTheWidgetFallsBackToAnIcon() {
        val wideLabel = lines.copy(toggleLabel = TextExtent(width = 100f, height = 30f))

        assertEquals(ToggleStyle.Icon, WidgetLayoutRule.choose(width = 110f, height = 104f, wideLabel).toggle)
    }

    @Test
    fun phaseWiderThanTheWidgetIsDroppedNotClipped() {
        val widePhase = lines.copy(phase = TextExtent(width = 200f, height = 20f))

        val layout = WidgetLayoutRule.choose(width = 172f, height = 300f, widePhase)

        assertFalse(layout.showPhase)
        assertFalse("task outranked by the dropped phase", layout.showTask)
    }

    @Test
    fun shortTaskNeverTakesTheRoomOfADroppedPhase() {
        val tallPhase = lines.copy(phase = TextExtent(width = 60f, height = 30f), task = TextExtent(60f, 16f))
        // Width 200: the status sits beside the 48 dp toggle; the 20 dp left fits the task, not the phase.
        val layout = WidgetLayoutRule.choose(200f, 48f + 20f, tallPhase)

        assertVisible(layout, phase = false, task = false, status = StatusPlacement.BesideToggle)
    }

    @Test
    fun hiddenStatusHidesEveryLineBelowIt() {
        val wideStatus = lines.copy(status = TextExtent(width = 400f, height = 20f))

        assertVisible(WidgetLayoutRule.choose(200f, 300f, wideStatus), phase = false, task = false, status = StatusPlacement.Hidden)
    }

    private fun assertVisible(
        layout: WidgetLayout,
        phase: Boolean,
        task: Boolean,
        status: StatusPlacement = StatusPlacement.AboveToggle,
    ) {
        assertEquals("phase", phase, layout.showPhase)
        assertEquals("task", task, layout.showTask)
        assertEquals("status", status, layout.status)
    }
}
