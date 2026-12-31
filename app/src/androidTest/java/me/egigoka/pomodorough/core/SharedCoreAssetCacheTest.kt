package me.egigoka.pomodorough.core

import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedCoreAssetCacheTest {
    @Test
    fun assetLoadsReuseProcessWideThreadSafeAdapter() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val first = SharedCore.fromAssets(context.assets)
        val second = SharedCore.fromAssets(context.assets)

        assertSame(first, second)
        assertEquals(
            "me.egigoka.pomodorough.core.aot.PomodoroughCoreMachine",
            first.machineClassName,
        )
    }

    @Test
    fun appAsksForTheHeapTheParsedCoreNeeds() {
        val info = ApplicationProvider.getApplicationContext<android.content.Context>().applicationInfo

        assertTrue(info.flags and ApplicationInfo.FLAG_LARGE_HEAP != 0)
    }
}
