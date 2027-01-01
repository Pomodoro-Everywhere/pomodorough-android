package me.egigoka.pomodorough.ui

import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerMediumFixesTest {
    @Test
    fun secondaryWidthCapIs840() {
        assertEquals(840.dp, SecondaryTabMaxWidth)
    }

    @Test
    fun settingsListIsCenteredWithWidthCap() {
        val settings = productionText("me/egigoka/pomodorough/ui/SettingsScreen.kt")
        assertTrue(settings.contains("SecondaryTabMaxWidth"))
        assertTrue(settings.contains("widthIn(max = SecondaryTabMaxWidth)"))
        assertTrue(settings.contains("Alignment.TopCenter"))
    }

    @Test
    fun noDummyScrollableModifiersRemain() {
        val hero = productionText("me/egigoka/pomodorough/ui/TimerHero.kt")
        assertTrue(!hero.contains("rememberScrollableState"))
        assertTrue(!hero.contains(".scrollable("))
        val scaffold = productionText("me/egigoka/pomodorough/ui/TimerScreenScaffold.kt")
        assertTrue(!scaffold.contains("rememberScrollableState"))
        assertTrue(!scaffold.contains(".scrollable("))
        val today = productionText("me/egigoka/pomodorough/ui/TodayScreen.kt")
        assertTrue(!today.contains("rememberScrollableState"))
        assertTrue(!today.contains(".scrollable("))
    }

    private fun productionText(relative: String): String {
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java"))
            .firstOrNull(File::isDirectory)
        assertNotNull("production source root", root)
        return File(requireNotNull(root), relative).readText()
    }
}
