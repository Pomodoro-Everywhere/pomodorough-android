package me.egigoka.pomodorough.data.iroh

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RoomInviteDisclosureTest {
    @Test
    fun roomInvitePrivacyDisclosureHasNoStaleVersion1Reference() {
        val text = ApplicationProvider.getApplicationContext<Context>().getString(R.string.room_invites_grant_full_read_and_write_access)
        assertFalse("Stale Version 1 reference must be removed: $text", text.contains("Version 1", ignoreCase = true))
        assertTrue(text.contains("revocation", ignoreCase = true))
    }
}
