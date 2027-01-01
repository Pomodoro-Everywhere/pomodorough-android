package me.egigoka.pomodorough

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MainActivityLaunchIntentTest {
    @Test
    fun nonNullSavedInstanceStateDoesNotReplayLaunchIntent() {
        val shortcut = Intent(AppLaunchIntent.ActionTypedStart)
            .putExtra(AppLaunchIntent.ExtraStartText, "50 taxes")
        val deepLink = Intent(Intent.ACTION_VIEW, Uri.parse("pomodorough://mountains"))
        val activity = Robolectric.buildActivity(MainActivity::class.java, shortcut).get()

        // Non-null savedInstanceState must skip one-shot shortcuts and deep links
        // (calling viewModel here under test Application would also throw).
        activity.onCreateLaunchIntent(Bundle(), shortcut)
        assertNull(activity.pendingLaunchDestination)

        activity.onCreateLaunchIntent(Bundle(), deepLink)
        assertNull(activity.pendingLaunchDestination)

        // Fresh cold launch (savedInstanceState == null) still handles the intent.
        activity.onCreateLaunchIntent(null, deepLink)
        assertEquals(AppDestinationRoute.Mountains, activity.pendingLaunchDestination)
    }

    @Test
    fun mainActivityOnCreateGuardsLaunchIntentAndOnNewIntentHandlesWarmLaunches() {
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java"))
            .firstOrNull(File::isDirectory)
        assertNotNull(root)
        val source = File(requireNotNull(root), "me/egigoka/pomodorough/MainActivity.kt").readText()
        val onCreate = source.substringAfter("override fun onCreate").substringBefore("internal fun onCreateLaunchIntent")
        val onNewIntent = source.substringAfter("override fun onNewIntent").substringBefore("private fun handleLaunchIntent")
        assertTrue(onCreate.contains("onCreateLaunchIntent(savedInstanceState, intent)"))
        assertTrue(onNewIntent.contains("handleLaunchIntent(intent)"))
    }
}
