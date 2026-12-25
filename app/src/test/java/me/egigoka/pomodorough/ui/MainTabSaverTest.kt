package me.egigoka.pomodorough.ui

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MainTabSaverTest {
    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    @Test
    fun saverRoundTripPreservesEveryRoute() {
        for (route in AppRoute.entries) {
            val saved = with(AppRouteSaver) { scope.save(route) }
            assertEquals(route.name, saved)
            assertEquals(route, restoreAppRoute(saved as? String))
        }
    }

    @Test
    fun legacyTabNamesRestoreToMatchingRoute() {
        assertEquals(AppRoute.Today, restoreAppRoute("Timer"))
        assertEquals(AppRoute.Today, restoreAppRoute("Tasks"))
        assertEquals(AppRoute.Mountains, restoreAppRoute("Arrivals"))
        assertEquals(AppRoute.Settings, restoreAppRoute("Pattern"))
        assertEquals(AppRoute.Settings, restoreAppRoute("Network"))
    }

    @Test
    fun unknownRouteNameFailsClosedToNull() {
        assertNull(restoreAppRoute("NoSuchRoute"))
        assertNull(restoreAppRoute(null))
        assertNull(restoreAppRoute(""))
    }
}
