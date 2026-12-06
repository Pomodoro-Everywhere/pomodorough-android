package me.egigoka.pomodorough.crash

import android.content.Context

object CrashReportingConsent {
    const val PREFS_NAME = "pomodorough_crash_reporting"
    const val KEY_ENABLED = "crash_reporting_enabled"
    const val DEFAULT_ENABLED = true

    // R55-L04: the packaged-release smoke sets this system property on its CI
    // emulator with `adb shell setprop` before it starts any app process, because
    // `am start` and `am instrument` give the app process no CI environment.
    // Only an emulator honours it, so on a user device the consent switch alone
    // decides.
    const val CRASH_REPORTING_PROPERTY = "debug.pomodorough.crash_reporting"
    const val CRASH_REPORTING_OFF = "off"

    fun isEnabled(context: Context): Boolean = context
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getBoolean(KEY_ENABLED, DEFAULT_ENABLED)

    fun setEnabled(context: Context, enabled: Boolean) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun shouldStart(dsn: String, enabled: Boolean): Boolean =
        shouldStart(
            dsn,
            enabled,
            isInstrumentedTest = isRunningInstrumentedTest(),
            isCiOnEmulator = isCiOnEmulator(System.getenv("CI")),
        )

    fun shouldStart(
        dsn: String,
        enabled: Boolean,
        isInstrumentedTest: Boolean,
        isCiOnEmulator: Boolean,
    ): Boolean = dsn.isNotBlank() && enabled && !isInstrumentedTest && !isCiOnEmulator

    fun isCiBuild(ciValue: String?): Boolean =
        ciValue.equals("true", ignoreCase = true)

    fun isEmulatorBuild(
        fingerprint: String?,
        hardware: String?,
        model: String?,
        manufacturer: String?,
        brand: String?,
        device: String?,
        product: String?,
    ): Boolean {
        val signature = listOf(fingerprint, hardware, model, manufacturer, brand, device, product)
            .joinToString("\n") { (it ?: "").lowercase() }
        return signature.contains("generic") ||
            signature.contains("emulator") ||
            signature.contains("sdk_gphone") ||
            signature.contains("google_sdk") ||
            signature.contains("goldfish") ||
            signature.contains("ranchu") ||
            signature.contains("vbox") ||
            signature.contains("genymotion")
    }

    private fun isRunningInstrumentedTest(): Boolean = try {
        // R51-A04: JVM unit tests (Robolectric + compose ui-test) carry
        // androidx.test classes without live instrumentation, so presence
        // alone must not disable reporting. Only a registered
        // instrumentation counts as an instrumented run.
        val registry = Class.forName("androidx.test.platform.app.InstrumentationRegistry")
        try {
            registry.getMethod("getInstrumentation").invoke(null)
            true
            // expected-silent: no live instrumentation means JVM unit test, treated as non-instrumented
        } catch (_: Throwable) {
            false
        }
    } catch (_: Throwable) {
        // expected-silent: missing test registry means production device, treated as non-instrumented
        false
    }

    internal fun isCiOnEmulator(ciValue: String?): Boolean {
        val ciRequest = isCiBuild(ciValue) ||
            systemProperty(CRASH_REPORTING_PROPERTY) == CRASH_REPORTING_OFF
        return ciRequest && isEmulatorDevice()
    }

    private fun isEmulatorDevice(): Boolean = try {
        isEmulatorBuild(
            buildField("FINGERPRINT"),
            buildField("HARDWARE"),
            buildField("MODEL"),
            buildField("MANUFACTURER"),
            buildField("BRAND"),
            buildField("DEVICE"),
            buildField("PRODUCT"),
        )
        // expected-silent: emulator probe fails closed to real-device reporting
    } catch (_: Throwable) {
        false
    }

    private fun systemProperty(name: String): String? = try {
        Class.forName("android.os.SystemProperties")
            .getMethod("get", String::class.java)
            .invoke(null, name) as? String
        // expected-silent: an unreadable property is no CI request, so reporting follows consent
    } catch (_: Throwable) {
        null
    }

    private fun buildField(name: String): String? = try {
        Class.forName("android.os.Build").getField(name).get(null) as? String
        // expected-silent: missing Build field means non-Android JVM, treated as non-emulator
    } catch (_: Throwable) {
        null
    }
}
