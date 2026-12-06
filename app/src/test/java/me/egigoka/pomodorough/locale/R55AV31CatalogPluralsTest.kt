package me.egigoka.pomodorough.locale

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.ui.spokenRemainingTime
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV31: ja-JP and fa-IR show the English catalog, so English plural rules pick the form:
 * "1 minute", not "1 minutes" (Japanese has one form), and "0 pomodoros", not "0 pomodoro"
 * (Persian treats 0 as singular). Bundled languages and pseudo-locales keep the forms that their
 * own resources choose.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "ja-rJP")
class R55AV31CatalogPluralsTest {
    @get:Rule val compose = createComposeRule()

    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun japaneseReadsEnglishSingulars() {
        assertEnglishForms()
        var spoken = ""
        compose.setContent { spoken = spokenRemainingTime(minutes = 1, seconds = 1) }
        compose.waitForIdle()
        assertEquals("1 minute 1 second", spoken)
    }

    @Test
    @Config(qualifiers = "fa-rIR")
    fun persianReadsEnglishPluralForZero() = assertEnglishForms()

    @Test
    @Config(qualifiers = "ar-rEG")
    fun arabicEgyptReadsEnglishForms() = assertEnglishForms()

    @Test
    @Config(qualifiers = "fr-rFR")
    fun frenchFallsBackToEnglishForms() = assertEnglishForms()

    @Test
    @Config(qualifiers = "en-rUS")
    fun englishKeepsItsForms() = assertResourceForms()

    @Test
    @Config(qualifiers = "en-rGB")
    fun britishEnglishKeepsItsForms() = assertResourceForms()

    @Test
    @Config(qualifiers = "en-rXA")
    fun accentedPseudoLocaleKeepsItsForms() = assertResourceForms()

    @Test
    @Config(qualifiers = "ar-rXB")
    fun rightToLeftPseudoLocaleKeepsItsForms() = assertResourceForms()

    private fun assertEnglishForms() {
        val tag = context.resources.configuration.locales[0].toLanguageTag()
        val minutes = listOf(0, 1, 2, 3, 11, 100).map {
            CatalogLocale.quantityString(context, R.plurals.minutes_long, it, it)
        }
        val pomodoros = listOf(0, 1, 2).map {
            CatalogLocale.quantityString(context, R.plurals.pomodoro_today, it, it, "0 min")
        }
        assertEquals(
            tag,
            listOf(
                "0 minutes", "1 minute", "2 minutes", "3 minutes", "11 minutes", "100 minutes",
                "0 pomodoros · 0 min today", "1 pomodoro · 0 min today", "2 pomodoros · 0 min today",
            ),
            minutes + pomodoros,
        )
    }

    // Every plural in the catalog, at quantities that cover each CLDR category, reads what the
    // configured resources choose; a bundled language needs no other plural rules.
    private fun assertResourceForms() {
        val locale = CatalogLocale.of(context)
        R.plurals::class.java.fields.forEach { field ->
            val id = field.getInt(null)
            Quantities.forEach { count ->
                val text = context.resources.getQuantityText(id, count).toString()
                val expected = String.format(locale, text, count, count, count)
                val actual = CatalogLocale.quantityString(context, id, count, count, count, count)
                assertEquals("${field.name} $count", expected, actual)
            }
        }
    }

    private companion object {
        val Quantities = listOf(0, 1, 2, 3, 5, 6, 11, 21, 100, 101, 1_000_000)
    }
}
