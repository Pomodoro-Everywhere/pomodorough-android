package me.egigoka.pomodorough.ui

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerAccessibilityFixesTest {
    @Test
    fun orbitFontCompensatesLargeFontScale() {
        val normal = orbitTimeFontSize(318.dp, 1f)
        val large = orbitTimeFontSize(318.dp, 1.3f)
        val largest = orbitTimeFontSize(318.dp, 2f)
        assertTrue(large < normal)
        assertTrue(largest < large)
        assertTrue(largest >= 24.sp)
    }

    @Test
    fun orbitFontKeepsSizeOrdering() {
        assertTrue(orbitTimeFontSize(318.dp, 1f) > orbitTimeFontSize(200.dp, 1f))
        assertTrue(orbitTimeFontSize(200.dp, 1.3f) < orbitTimeFontSize(200.dp, 1f))
    }

    @Test
    fun letterSpacingRelaxesAtLargeScale() {
        assertTrue(orbitTimeLetterSpacing(1f) < orbitTimeLetterSpacing(1.3f))
        assertTrue(landscapeReadoutLetterSpacing(1f) < landscapeReadoutLetterSpacing(1.3f))
        assertTrue(landscapeReadoutLetterSpacing(2f) >= (-2).sp)
    }

    @Test
    fun todayTaskRowsEnforceTouchTargetMinimum() {
        val sections = productionText("me/egigoka/pomodorough/ui/TodayTaskSections.kt")
        assertTrue(sections.contains("heightIn(min = 48.dp)"))
    }

    private fun productionText(relative: String): String {
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java"))
            .firstOrNull(File::isDirectory)
        assertNotNull("production source root", root)
        return File(requireNotNull(root), relative).readText()
    }
}
