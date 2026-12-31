package me.egigoka.pomodorough.crash

import io.sentry.SentryEvent
import io.sentry.protocol.Message
import io.sentry.protocol.SentryException
import io.sentry.protocol.SentryStackFrame
import io.sentry.protocol.SentryStackTrace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SentryScrubberSymbolPreservationTest {
    private data class ExpectedFrame(
        val filename: String,
        val absPath: String,
        val function: String,
        val module: String,
        val pkg: String,
    )

    private val expectedFrames = listOf(
        ExpectedFrame(
            filename = "PomodoroughViewModel.kt",
            absPath = "/app/src/main/java/me/egigoka/pomodorough/ui/PomodoroughViewModel.kt",
            function = "reconcilePendingMutations",
            module = "me.egigoka.pomodorough.ui.PomodoroughViewModel",
            pkg = "me.egigoka.pomodorough.replication_controller",
        ),
        ExpectedFrame(
            filename = "IrohReplicationRepository.kt",
            absPath = "IrohReplicationRepository.kt",
            function = "validateV2ProjectionPending",
            module = "me.egigoka.pomodorough.data.iroh.IrohReplicationRepository",
            pkg = "me.egigoka.pomodorough.data.iroh",
        ),
        ExpectedFrame(
            filename = "LogoutRevocationRetryController.kt",
            absPath = "LogoutRevocationRetryController.kt",
            function = "scheduleLogoutRevocationRetry",
            module = "me.egigoka.pomodorough.data.auth.LogoutRevocationRetryController",
            pkg = "me.egigoka.pomodorough.data.auth",
        ),
        ExpectedFrame(
            filename = "ProjectionCheckpointFolder.kt",
            absPath = "ProjectionCheckpointFolder.kt",
            function = "readProjectionCheckpointFolder",
            module = "me.egigoka.pomodorough.data.ProjectionCheckpointFolder",
            pkg = "me.egigoka.pomodorough.data",
        ),
    )

    @Test
    fun stacktraceAndExceptionSymbolsSurviveScrubEventIntact() {
        val exceptionValue =
            "IllegalStateException in IrohReplicationRepository: ProjectionCheckpointFolder missing"
        val exceptionModule = "me.egigoka.pomodorough.data.auth.LogoutRevocationRetryController"
        val event = SentryEvent().apply {
            exceptions = listOf(
                SentryException().apply {
                    type = "IllegalStateException"
                    value = exceptionValue
                    module = exceptionModule
                    stacktrace = SentryStackTrace(expectedFrames.map(::toStackFrame))
                },
            )
        }

        SentryScrubber.scrubEvent(event)
        SentryScrubber.scrubEvent(event)

        val exception = event.exceptions!!.single()
        assertEquals("IllegalStateException", exception.type)
        assertEquals(exceptionValue, exception.value)
        assertEquals(exceptionModule, exception.module)
        val actualFrames = exception.stacktrace!!.frames!!
        assertEquals(expectedFrames.size, actualFrames.size)
        expectedFrames.zip(actualFrames).forEach { (expected, actual) ->
            assertFramePreserved(expected, actual)
        }
    }

    @Test
    fun pureTextAndSingleDigitLongIdentifiersSurviveIntact() {
        val kept = listOf(
            "PomodoroughViewModel.kt",
            "IrohReplicationRepository",
            "LogoutRevocationRetryController",
            "ProjectionCheckpointFolder",
            "IllegalStateException",
            "ExperimentalMaterial3ExpressiveApi",
            "CoreReconciliationV2Output",
            "kebab-case-diagnostic-label",
            "snake_case_diagnostic_symbol",
            "abcdefghijklmnopqrs1",
            "a1b2c3d4e5f6g7h8i9j",
        )
        kept.forEach { symbol ->
            assertEquals(symbol, SentryScrubber.scrubText(symbol))
        }
    }

    @Test
    fun opaqueIdsAreStillTruncatedAcrossFreeTextAndEvents() {
        val uuid = "550e8400-e29b-41d4-a716-446655440000"
        val lowDigitUuid = "deadbeef-cafe-4bad-aface-decafbadc0de"
        val irohEndpointId = "9b5241e700f24ffb2c9f547753d37197865ec1469de36e5f2e0054520cbdc19f"
        val base32Id = "mfrggzdfmztwq2lk456789abcdef"
        val base64UrlParts = listOf(
            "hdr0123456789ABCDEF_-xyz",
            "pld9876543210abcdef_-uvw",
            "sig2468013579ZzYyXx_-qrs",
        )
        val dottedBase64Token = base64UrlParts.joinToString(".")
        val boundaryTwoDigits = "abcdefghijklmnopqr12"

        assertEquals("550e…00", SentryScrubber.scrubText(uuid))
        assertEquals("dead…de", SentryScrubber.scrubText(lowDigitUuid))
        assertEquals("9b52…9f", SentryScrubber.scrubText(irohEndpointId))
        assertEquals("mfrg…ef", SentryScrubber.scrubText(base32Id))
        assertEquals("hdr0…yz.pld9…vw.sig2…rs", SentryScrubber.scrubText(dottedBase64Token))
        assertEquals("abcd…12", SentryScrubber.scrubText(boundaryTwoDigits))

        val event = SentryEvent().apply {
            message = Message().apply {
                formatted = "IrohReplicationRepository failed for $irohEndpointId ($uuid)"
            }
            setExtra("trace_note", "base32=$base32Id b64=$dottedBase64Token")
        }
        SentryScrubber.scrubEvent(event)
        assertEquals(
            "IrohReplicationRepository failed for 9b52…9f (550e…00)",
            event.message?.formatted,
        )
        val note = checkNotNull(event.getExtra("trace_note") as String)
        assertFalse(note.contains(base32Id))
        assertFalse(note.contains("pld9876543210"))
        assertTrue(note.contains("mfrg…ef"))
        assertTrue(note.contains("hdr0…yz.pld9…vw.sig2…rs"))
    }

    @Test
    fun invitesOfBothRoomVersionsAreRedacted() {
        listOf("pomodorough1", "pomodorough3").forEach { version ->
            val event = SentryEvent().apply {
                exceptions = listOf(SentryException().apply { value = "cannot read $version.eyJ2IjozfQ-_8" })
            }

            SentryScrubber.scrubEvent(event)

            assertEquals("cannot read ${SentryScrubber.REDACTED_INVITE}", event.exceptions!!.single().value)
            assertFalse(SentryKeyPolicy.isDiagnosticName(version))
        }
    }

    @Test
    fun invitesBearerTokensAndSecretValuesRemainRedacted() {
        val invite = "pomodorough1.eyJ2IjoxLCJyb29tSWQiOiJhYmMifQ-_8"
        val bearer = "Bearer PureAlphabeticBearerSecretToken"
        val query = "https://host/sync?token=PureAlphabeticSecretValueLong&mode=fast"
        val json = """{"secret": "PureAlphabeticSecretValueLong", "ok": true}"""
        val event = SentryEvent().apply {
            exceptions = listOf(
                SentryException().apply {
                    value = "IllegalStateException invite=$invite $bearer $query $json"
                },
            )
        }

        SentryScrubber.scrubEvent(event)
        val scrubbed = checkNotNull(event.exceptions!!.single().value)
        assertTrue(scrubbed.contains("IllegalStateException"))
        assertFalse(scrubbed.contains("pomodorough1"))
        assertFalse(scrubbed.contains("eyJ2Ijox"))
        assertFalse(scrubbed.contains("PureAlphabeticBearerSecretToken"))
        assertFalse(scrubbed.contains("PureAlphabeticSecretValueLong"))
        assertTrue(scrubbed.contains(SentryScrubber.REDACTED_INVITE))
        assertTrue(scrubbed.contains(SentryScrubber.REDACTED_AUTHORIZATION))
        assertTrue(scrubbed.contains(SentryScrubber.REDACTED_TOKEN))
    }

    private fun toStackFrame(expected: ExpectedFrame): SentryStackFrame = SentryStackFrame().apply {
        filename = expected.filename
        absPath = expected.absPath
        function = expected.function
        module = expected.module
        `package` = expected.pkg
    }

    private fun assertFramePreserved(expected: ExpectedFrame, actual: SentryStackFrame) {
        assertEquals(expected.filename, actual.filename)
        assertEquals(expected.absPath, actual.absPath)
        assertEquals(expected.function, actual.function)
        assertEquals(expected.module, actual.module)
        assertEquals(expected.pkg, actual.`package`)
    }
}
