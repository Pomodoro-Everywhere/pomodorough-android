package me.egigoka.pomodorough.crash

import android.app.Application
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowSystemProperties

/**
 * R55-L04: the packaged-release smoke starts the app with `am start` and `am instrument`,
 * which give the app process no CI environment. The smoke sets
 * [CrashReportingConsent.CRASH_REPORTING_PROPERTY] instead, and only an emulator honours it.
 * These tests read the real `android.os.Build` fields and system property through Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CrashReportingSmokeGateTest {
    private val dsn = "https://key@sentry.invalid/1"

    @After
    fun resetSystemProperties() {
        ShadowSystemProperties.reset()
    }

    @Test
    fun smokePropertyKeepsSentryOffOnAnEmulatorWithoutCi() {
        useEmulatorBuild()
        setSmokeProperty(CrashReportingConsent.CRASH_REPORTING_OFF)

        val suppressed = CrashReportingConsent.isCiOnEmulator(ciValue = null)

        assertTrue(suppressed)
        assertFalse(startsWith(suppressed))
    }

    @Test
    fun smokePropertyIsIgnoredOnARealDevice() {
        usePixelBuild()
        setSmokeProperty(CrashReportingConsent.CRASH_REPORTING_OFF)

        val suppressed = CrashReportingConsent.isCiOnEmulator(ciValue = null)

        assertFalse(suppressed)
        assertTrue(startsWith(suppressed))
    }

    @Test
    fun emulatorWithoutPropertyOrCiFollowsConsent() {
        useEmulatorBuild()

        assertFalse(CrashReportingConsent.isCiOnEmulator(ciValue = null))
        assertFalse(CrashReportingConsent.isCiOnEmulator(ciValue = "false"))
    }

    @Test
    fun onlyTheOffValueKeepsSentryOff() {
        useEmulatorBuild()
        for (value in listOf("", "on", "OFF", "0", "false")) {
            setSmokeProperty(value)
            assertFalse(value, CrashReportingConsent.isCiOnEmulator(ciValue = null))
        }
    }

    @Test
    fun ciOnAnEmulatorStillKeepsSentryOffWithoutTheProperty() {
        useEmulatorBuild()

        assertTrue(CrashReportingConsent.isCiOnEmulator(ciValue = "true"))
    }

    @Test
    fun ciOnARealDeviceStillReports() {
        usePixelBuild()

        assertFalse(CrashReportingConsent.isCiOnEmulator(ciValue = "true"))
    }

    private fun startsWith(isCiOnEmulator: Boolean): Boolean =
        CrashReportingConsent.shouldStart(
            dsn,
            CrashReportingConsent.DEFAULT_ENABLED,
            isInstrumentedTest = false,
            isCiOnEmulator = isCiOnEmulator,
        )

    private fun setSmokeProperty(value: String) {
        ShadowSystemProperties.override(CrashReportingConsent.CRASH_REPORTING_PROPERTY, value)
    }

    private fun useEmulatorBuild() {
        ShadowBuild.setFingerprint("google/sdk_gphone64_x86_64/emu64x:16/BP22.250325.006/1:userdebug/dev-keys")
        ShadowBuild.setHardware("ranchu")
        ShadowBuild.setModel("sdk_gphone64_x86_64")
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setBrand("google")
        ShadowBuild.setDevice("emu64x")
        ShadowBuild.setProduct("sdk_gphone64_x86_64")
    }

    private fun usePixelBuild() {
        ShadowBuild.setFingerprint("google/cheetah/cheetah:14/UP1A.231105.003/11010456:user/release-keys")
        ShadowBuild.setHardware("cheetah")
        ShadowBuild.setModel("Pixel 7 Pro")
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setBrand("google")
        ShadowBuild.setDevice("cheetah")
        ShadowBuild.setProduct("cheetah")
    }
}
