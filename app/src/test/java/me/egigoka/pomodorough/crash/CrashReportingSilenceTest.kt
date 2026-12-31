package me.egigoka.pomodorough.crash

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReportingSilenceTest {
    private val auditedFiles = listOf(
        "me/egigoka/pomodorough/data/TimerRepository.kt",
        "me/egigoka/pomodorough/data/iroh/IrohRoomOrchestration.kt",
        "me/egigoka/pomodorough/data/iroh/IrohEndpointLifecycle.kt",
        "me/egigoka/pomodorough/data/iroh/IrohIncomingRpcHandler.kt",
        "me/egigoka/pomodorough/data/TimerSyncValidation.kt",
        "me/egigoka/pomodorough/data/CentralizedSyncRuntime.kt",
        "me/egigoka/pomodorough/data/RevisionStreamLifecycle.kt",
        "me/egigoka/pomodorough/data/iroh/IrohPeerSynchronization.kt",
        "me/egigoka/pomodorough/data/iroh/RoomPeerRoutes.kt",
        "me/egigoka/pomodorough/data/iroh/RoomLogPersistence.kt",
        "me/egigoka/pomodorough/data/auth/AuthRepository.kt",
        "me/egigoka/pomodorough/data/time/TrustedClock.kt",
        "me/egigoka/pomodorough/data/CoreProjectionDispatcher.kt",
        "me/egigoka/pomodorough/data/CoreProjectionDelta.kt",
        "me/egigoka/pomodorough/data/ProjectionCheckpoint.kt",
        "me/egigoka/pomodorough/data/ProjectionCheckpointFolder.kt",
        "me/egigoka/pomodorough/data/CheckpointedProjection.kt",
        "me/egigoka/pomodorough/data/CoreBatchPlanDispatcher.kt",
        "me/egigoka/pomodorough/data/CoreSynchronizationDispatchers.kt",
        "me/egigoka/pomodorough/data/CoreTimerPolicyDispatchers.kt",
        "me/egigoka/pomodorough/data/api/PomodoroughApi.kt",
        "me/egigoka/pomodorough/core/SharedCore.kt",
        "me/egigoka/pomodorough/crash/CrashReporter.kt",
        "me/egigoka/pomodorough/crash/CrashReportingConsent.kt",
        "me/egigoka/pomodorough/crash/SentryScrubber.kt",
        "me/egigoka/pomodorough/data/AccountDeletionScrubRetry.kt",
        "me/egigoka/pomodorough/data/CentralizedSyncCoordinator.kt",
        "me/egigoka/pomodorough/data/SyncWireBounds.kt",
        "me/egigoka/pomodorough/data/SynchronizedProjectionRequest.kt",
        "me/egigoka/pomodorough/data/TimerLocalInitialization.kt",
        "me/egigoka/pomodorough/data/LegacyDependencyStartup.kt",
        "me/egigoka/pomodorough/data/LocalMutationLock.kt",
        "me/egigoka/pomodorough/data/TimerMutationCoordinator.kt",
        "me/egigoka/pomodorough/data/UuidV7.kt",
        "me/egigoka/pomodorough/data/auth/LogoutRevocationRetryController.kt",
        "me/egigoka/pomodorough/data/auth/TokenVault.kt",
        "me/egigoka/pomodorough/data/iroh/IrohCanonicalRecordPersistence.kt",
        "me/egigoka/pomodorough/data/iroh/IrohEndpointTransport.kt",
        "me/egigoka/pomodorough/data/iroh/IrohReplicationService.kt",
        "me/egigoka/pomodorough/data/iroh/IrohRoomMetadataPersistence.kt",
        "me/egigoka/pomodorough/data/iroh/IrohRoomCheckpointFolder.kt",
        "me/egigoka/pomodorough/data/iroh/IrohSecretVault.kt",
        "me/egigoka/pomodorough/data/iroh/RoomEventLog.kt",
        "me/egigoka/pomodorough/data/iroh/protocol/CanonicalRecordCodec.kt",
        "me/egigoka/pomodorough/data/iroh/protocol/EndpointIdentity.kt",
        "me/egigoka/pomodorough/data/iroh/protocol/InviteCodec.kt",
        "me/egigoka/pomodorough/data/iroh/protocol/RpcMessageCodec.kt",
        "me/egigoka/pomodorough/data/local/TimerMigrations.kt",
        "me/egigoka/pomodorough/domain/SettingsReducer.kt",
        "me/egigoka/pomodorough/domain/TaskReducer.kt",
        "me/egigoka/pomodorough/domain/TimerPresentation.kt",
        "me/egigoka/pomodorough/timer/TimerAlarmReceiver.kt",
        "me/egigoka/pomodorough/timer/TimerAlarmScheduler.kt",
        "me/egigoka/pomodorough/timer/PhaseEndHaptics.kt",
        "me/egigoka/pomodorough/timer/TimerSurfaceTiming.kt",
        "me/egigoka/pomodorough/tile/PomodoroughTileService.kt",
        "me/egigoka/pomodorough/widget/PomodoroughWidget.kt",
        "me/egigoka/pomodorough/widget/WidgetRedrawReceiver.kt",
        "me/egigoka/pomodorough/widget/WidgetRefresh.kt",
        "me/egigoka/pomodorough/timer/BootReceiver.kt",
        "me/egigoka/pomodorough/ui/FocusRain.kt",
        "me/egigoka/pomodorough/ui/TimerHero.kt",
        "me/egigoka/pomodorough/ui/TimerScreenScaffold.kt",
        "me/egigoka/pomodorough/ui/UiComponents.kt",
        "me/egigoka/pomodorough/ui/PomodoroughViewModel.kt",
        "me/egigoka/pomodorough/NotificationSettingsIntents.kt",
        "me/egigoka/pomodorough/ui/TodayTaskSections.kt",
        "me/egigoka/pomodorough/ui/MountainsScreen.kt",
        "me/egigoka/pomodorough/data/TaskPlans.kt",
        "me/egigoka/pomodorough/data/CoreLandscapeDispatcher.kt",
        "me/egigoka/pomodorough/data/CoreStartParseDispatcher.kt",
        "me/egigoka/pomodorough/data/CoreBreakLengthDispatcher.kt",
        "me/egigoka/pomodorough/data/BackgroundSync.kt",
        "me/egigoka/pomodorough/data/PushRegistrationCoordinator.kt",
    )

    private val cancellationGuardSites = listOf(
        "me/egigoka/pomodorough/data/iroh/IrohIncomingRpcHandler.kt" to "fun response(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun afterLocalMutation(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun finishExpiredIrohTimer(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun deleteAccountInternal(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun confirmAccountSwitchInternal(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun commitLocalAccountReset(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun logoutInternal(",
        "me/egigoka/pomodorough/data/iroh/IrohRoomOrchestration.kt" to "fun setMode(",
        "me/egigoka/pomodorough/data/iroh/IrohRoomOrchestration.kt" to "fun createRoom(",
        "me/egigoka/pomodorough/data/iroh/IrohRoomOrchestration.kt" to "fun joinRoom(",
        "me/egigoka/pomodorough/data/iroh/IrohRoomOrchestration.kt" to "fun leaveRoom(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun prepareRemoteLogout(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun refreshResolutionBootstrap(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun recoverCorruptedResolution(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun performBootstrapResolution(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun restoreProfile(",
        "me/egigoka/pomodorough/data/iroh/IrohIncomingRpcHandler.kt" to "fun readAuthenticatedRequest(",
        "me/egigoka/pomodorough/data/iroh/IrohEndpointLifecycle.kt" to "fun bindEndpoint(",
        "me/egigoka/pomodorough/data/iroh/IrohEndpointLifecycle.kt" to "fun stopLocked(",
        "me/egigoka/pomodorough/data/iroh/IrohEndpointLifecycle.kt" to "fun createTicketOrClose(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun validateLoadedMutationState(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun resolutionAttempt(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun resetLocalAccountInternal(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun cancelAccountSwitchInternal(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun quarantineReplicationForReset(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun clearReplicationForReset(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun restoreStoredResolution(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun restorePendingResolutionForSignedOut(",
        "me/egigoka/pomodorough/data/iroh/IrohRoomOrchestration.kt" to "fun recoverLocalOperations(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun commitRetarget(",
        "me/egigoka/pomodorough/timer/TimerAlarmReceiver.kt" to "fun deliver(",
        "me/egigoka/pomodorough/timer/TimerAlarmReceiver.kt" to "fun onReceive(",
        "me/egigoka/pomodorough/data/iroh/IrohReplicationService.kt" to "fun updateState(",
        "me/egigoka/pomodorough/data/iroh/IrohRoomOrchestration.kt" to "fun rollbackJoinedRoom(",
        "me/egigoka/pomodorough/data/TimerLocalInitialization.kt" to "fun load(",
        "me/egigoka/pomodorough/ui/PomodoroughViewModel.kt" to "fun deliverCompletionAlert(",
        "me/egigoka/pomodorough/tile/PomodoroughTileService.kt" to "fun onClick(",
        "me/egigoka/pomodorough/tile/PomodoroughTileService.kt" to "fun initializeQuietly(",
        "me/egigoka/pomodorough/widget/PomodoroughWidget.kt" to "fun initialize(",
        "me/egigoka/pomodorough/widget/WidgetRedrawReceiver.kt" to "fun onReceive(",
        "me/egigoka/pomodorough/widget/WidgetRefresh.kt" to "fun refresh(",
        "me/egigoka/pomodorough/timer/BootReceiver.kt" to "fun onReceive(",
        "me/egigoka/pomodorough/data/iroh/IrohRoomOrchestration.kt" to "fun readStartupRoute(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun reloadStartupWorkspace(",
        "me/egigoka/pomodorough/data/TimerRepository.kt" to "fun restoreEventLogBoardProjectionLocked(",
        "me/egigoka/pomodorough/data/ProjectionCheckpointFolder.kt" to "fun foldOnce(",
        "me/egigoka/pomodorough/data/ProjectionCheckpointFolder.kt" to "fun commit(",
        "me/egigoka/pomodorough/data/ProjectionCheckpointFolder.kt" to "fun discard(",
        "me/egigoka/pomodorough/data/iroh/IrohRoomCheckpointFolder.kt" to "fun verifyFoldedRows(",
        "me/egigoka/pomodorough/data/iroh/IrohRoomCheckpointFolder.kt" to "fun decodeOrDiscard(",
        "me/egigoka/pomodorough/data/BackgroundSync.kt" to "fun doWork(",
        "me/egigoka/pomodorough/data/PushRegistrationCoordinator.kt" to "fun registerIfNeeded(",
        "me/egigoka/pomodorough/data/PushRegistrationCoordinator.kt" to "fun unregister(",
    )

    @Test
    fun everyFileWithCatchOrRunCatchingIsAudited() {
        val root = productionRoot()
        val expected = auditedFiles.toSet()
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .filter { relative ->
                val text = File(root, relative).readText()
                text.contains("catch (") || text.contains("runCatching")
            }
            .filter { it !in expected }
            .toList()
        assertTrue("add silent-catch audit coverage for: $offenders", offenders.isEmpty())
    }

    @Test
    fun auditedFilesAllExist() {
        val missing = auditedFiles.filter { !File(productionRoot(), it).isFile }
        assertTrue("audited files are missing: $missing", missing.isEmpty())
    }

    @Test
    fun logoutRetrySilenceUsesStandardMarker() {
        val text = File(
            productionRoot(),
            "me/egigoka/pomodorough/data/auth/LogoutRevocationRetryController.kt",
        ).readText()
        assertTrue(text.contains("expected-silent:"))
        assertFalse(text.contains("A31:"))
    }

    @Test
    fun expectedSilentBranchesNeverReport() {
        // A57: afterLocalMutation, finishExpiredIrohTimer, setMode, createRoom,
        // joinRoom, and leaveRoom now report plus UI (was 58 markers, now 52).
        var markers = 0
        auditedFiles.forEach { relativePath ->
            val lines = productionFile(relativePath).readText().lines()
            lines.forEachIndexed { index, line ->
                if (!line.contains("expected-silent")) return@forEachIndexed
                markers += 1
                assertSilentCatchBody(relativePath, lines, index)
            }
        }
        assertTrue("expected-silent markers shrank to $markers, update this audit", markers >= 52)
    }

    @Test
    fun everyCatchSiteReportsOrDeclaresExpectedSilent() {
        auditedFiles.forEach { relativePath ->
            val lines = productionFile(relativePath).readText().lines()
            lines.forEachIndexed { index, line ->
                if (!line.contains("catch (")) return@forEachIndexed
                assertTrue(
                    "$relativePath:${index + 1} must report, rethrow, or declare expected-silent",
                    isAuditedCatch(lines, index),
                )
            }
        }
    }

    @Test
    fun runCatchingSitesAreValidatedHandledOrJustified() {
        auditedFiles.forEach { relativePath ->
            val lines = productionFile(relativePath).readText().lines()
            lines.forEachIndexed { index, line ->
                if (!line.contains("runCatching")) return@forEachIndexed
                assertTrue(
                    "$relativePath:${index + 1} runCatching must be validation, handled, or justified",
                    isAuditedRunCatching(lines, index),
                )
            }
        }
    }

    @Test
    fun suspendGenericCatchesRethrowCancellation() {
        // A48+A49+A51+A53+A54+A55+A56+A58+A60+A61+A62+A63+A65: suspend generic
        // catches must rethrow CancellationException first. A53/A55/A56/A60/
        // A61/A62/A63 runCatching sites rethrow via
        // `if (error is CancellationException) throw` instead of a
        // dedicated catch, pinned by the same list through the fallback
        // below. A58 stopLocked swallows the just-cancelled child join
        // (ordinary teardown) and propagates only caller cancellation via
        // `ensureActive()`, pinned the same way (A65 extends it to the
        // trivial stop: unconditional entry + trailing checks).
        // A54: TimerAlarmReceiver.deliver cancellation propagates,
        // pinned by TimerAlarmDeliveryPolicyTest.cancellationPropagatesWithoutReport.
        // IrohPeerSynchronization per-peer TimeoutCancellationException swallow stays,
        // pinned by IrohPeerSynchronizationTimeoutTest + A49 comment in syncPeers.
        cancellationGuardSites.forEach { (relativePath, funSig) ->
            assertHasCancellationGuard(relativePath, funSig)
        }
    }

    private fun assertHasCancellationGuard(relativePath: String, funSig: String) {
        val lines = productionFile(relativePath).readText().lines()
        val start = lines.indexOfFirst { it.contains(funSig) }
        assertTrue("$relativePath $funSig missing", start >= 0)
        val window = lines.subList(start, minOf(lines.size, start + 60))
        val cancelIndex = window.indexOfFirst {
            it.contains("catch (") && it.contains("CancellationException")
        }
        val genericIndex = window.indexOfFirst {
            it.contains("catch (") && it.contains(": Exception)")
        }
        if (cancelIndex >= 0 && genericIndex >= 0) {
            assertTrue(
                "$relativePath $funSig guard must precede generic catch",
                cancelIndex < genericIndex,
            )
            val rethrows = window.subList(cancelIndex, minOf(window.size, cancelIndex + 3))
                .any { it.contains("throw ") }
            assertTrue("$relativePath $funSig guard must rethrow", rethrows)
            return
        }
        assertHasRunCatchingCancellationRethrow(relativePath, funSig, window)
    }

    private fun assertHasRunCatchingCancellationRethrow(
        relativePath: String,
        funSig: String,
        window: List<String>,
    ) {
        assertTrue(
            "$relativePath $funSig must use runCatching when no catch guard exists",
            window.any { it.contains("runCatching") },
        )
        val rethrowIndex = window.indexOfFirst {
            it.contains("is CancellationException") && it.contains("throw")
        }
        // A58: stopLocked swallows the child join (runCatching) and propagates
        // only caller cancellation via ensureActive().
        val ensureActiveIndex = window.indexOfFirst { it.contains("ensureActive()") }
        assertTrue(
            "$relativePath $funSig must rethrow CancellationException or propagate via ensureActive()",
            rethrowIndex >= 0 || ensureActiveIndex >= 0,
        )
    }

    private fun isAuditedCatch(lines: List<String>, catchIndex: Int): Boolean {
        val body = catchBody(lines, catchIndex)
        if (body.any { it.contains("CrashReporter") }) return true
        // R51-A03/A05: deletion preparation/execution delegate to bounded
        // reporters (one fixed-message report per category per process via
        // CrashReporter, no payload; quiet offline transport stays silent
        // with an outcome-unknown notice by design).
        if (body.any { isBoundedDelegatedReport(it) }) return true
        if (body.drop(1).any { it.contains("throw ") }) return true
        return hasSilenceJustification(lines, catchIndex)
    }

    private fun isBoundedDelegatedReport(line: String): Boolean =
        line.contains("handleAccountDeletionFailure") ||
            line.contains("handleAccountDeletionExecutionFailure") ||
            line.contains("AccountDeletionReporter") ||
            line.contains("CorruptStateReporter.report(")

    private fun hasSilenceJustification(lines: List<String>, catchIndex: Int): Boolean {
        val from = maxOf(0, catchIndex - 5)
        val to = minOf(lines.size, catchIndex + 4)
        return lines.subList(from, to).any { line ->
            val colon = line.indexOf("expected-silent:")
            colon >= 0 && line.drop(colon + 17).trim().length >= 10
        }
    }

    private fun catchBody(lines: List<String>, catchIndex: Int): List<String> {
        val body = mutableListOf(lines[catchIndex])
        var depth = 1
        for (next in catchIndex + 1 until minOf(lines.size, catchIndex + 40)) {
            val line = lines[next]
            body += line
            depth += line.count { it == '{' } - line.count { it == '}' }
            if (depth <= 0) break
        }
        return body
    }

    private fun isAuditedRunCatching(lines: List<String>, index: Int): Boolean {
        val window = lines.subList(index, minOf(lines.size, index + 3)).joinToString("\n")
        if (isPureValidation(window)) return true
        if (hasRunCatchingHandling(window)) return true
        if (isBestEffortCleanup(window)) return true
        return hasRunCatchingJustification(lines, index)
    }

    private fun isPureValidation(window: String): Boolean {
        if (!window.contains("runCatching")) return false
        return window.contains("parse") || window.contains("UUID.fromString") ||
            window.contains("URI(") || window.contains("valueOf") ||
            window.contains("Base64") || window.contains("decode") ||
            window.contains("subtractExact") || window.contains("addExact") ||
            window.contains("toRequestStrict") || window.contains("toLongOrNull") ||
            window.contains("jsonObject") || window.contains("jsonPrimitive")
    }

    private fun hasRunCatchingHandling(window: String): Boolean {
        return window.contains(".exceptionOrNull") || window.contains(".fold(") ||
            window.contains(".onFailure") || window.contains(".onSuccess") ||
            window.contains(".getOrNull") || window.contains(".getOrDefault") ||
            window.contains(".getOrElse") || window.contains(".isSuccess") ||
            window.contains(".isFailure")
    }

    private fun isBestEffortCleanup(window: String): Boolean {
        return window.contains("shutdown()") || window.contains("cancelAndJoin()") ||
            window.contains(".close()") || window.contains(".ignore()") ||
            window.contains("discard") || window.contains("auth::clear") ||
            window.contains(".fill(0)") || window.contains(".cancel()")
    }

    private fun hasRunCatchingJustification(lines: List<String>, index: Int): Boolean {
        val from = maxOf(0, index - 3)
        val to = minOf(lines.size, index + 3)
        return lines.subList(from, to).any {
            it.contains("expected-silent:") || it.contains("best-effort") || it.contains("A31:")
        }
    }

    private fun assertSilentCatchBody(relativePath: String, lines: List<String>, marker: Int) {
        var depth = 0
        for (next in marker + 1 until lines.size) {
            val line = lines[next]
            val trimmed = line.trim()
            if (depth == 0 && trimmed.contains("catch (")) return
            depth += line.count { it == '{' } - line.count { it == '}' }
            if (depth < 0) return
            assertTrue(
                "$relativePath:${next + 1} reports from an expected-silent branch",
                !line.contains("CrashReporter"),
            )
        }
    }

    private fun productionFile(relativePath: String) = File(productionRoot(), relativePath)

    private fun productionRoot(): File {
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java"))
            .firstOrNull(File::isDirectory)
        assertNotNull("production source root", root)
        return requireNotNull(root)
    }
}
