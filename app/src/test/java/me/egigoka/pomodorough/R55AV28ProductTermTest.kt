package me.egigoka.pomodorough

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV28: the user sees rooms and a peer route, never the name of the transport library.
 * Logs and crash reports may still say "Iroh"; no catalog string may, in any catalog.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV28ProductTermTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    // The app ships no French catalog, so French resolves to the default `values` catalog.
    @Test
    @Config(qualifiers = "fr")
    fun defaultCatalogNeverNamesTheTransport() = assertNoTransportName()

    @Test
    @Config(qualifiers = "fr")
    fun defaultCatalogUsesTheProductTerm() = assertProductTerms()

    @Test
    @Config(qualifiers = "en")
    fun englishCatalogNeverNamesTheTransport() = assertNoTransportName()

    @Test
    @Config(qualifiers = "en")
    fun roomRouteLabelAndStartingStatusUseTheProductTerm() = assertProductTerms()

    private fun assertProductTerms() {
        assertEquals("Room", context.getString(R.string.iroh_room))
        assertEquals("Starting the encrypted peer route.", context.getString(R.string.binding_encrypted_iroh_transport))
        assertEquals("Leave room?", context.getString(R.string.leave_iroh_room))
        assertEquals("Pomodorough room", context.getString(R.string.pomodorough_iroh_room))
    }

    private fun assertNoTransportName() {
        val strings = R.string::class.java.fields.map { it.name to context.getString(it.getInt(null)) }
        val plurals = R.plurals::class.java.fields.flatMap { field ->
            listOf(1, 2).map { field.name to context.resources.getQuantityText(field.getInt(null), it).toString() }
        }
        val offending = (strings + plurals).filter { (_, value) -> value.contains("Iroh", ignoreCase = true) }
        assertTrue("catalog strings name the transport: $offending", offending.isEmpty())
        assertTrue("the sweep read the catalog", strings.size > 300)
    }
}
