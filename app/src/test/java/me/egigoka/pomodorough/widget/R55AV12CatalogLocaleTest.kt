package me.egigoka.pomodorough.widget

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import me.egigoka.pomodorough.locale.CatalogLocale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** R55-AV12: the clock locale follows the shown catalog and keeps a matching region. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV12CatalogLocaleTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    @Config(qualifiers = "ar-rEG")
    fun untranslatedLanguageUsesTheCatalogLanguage() {
        assertEquals(Locale.forLanguageTag("en"), CatalogLocale.of(context))
    }

    @Test
    @Config(qualifiers = "en-rGB")
    fun catalogLanguageKeepsTheConfiguredRegion() {
        assertEquals(Locale.forLanguageTag("en-GB"), CatalogLocale.of(context))
    }
}
