package me.egigoka.pomodorough.ui

import kotlinx.coroutines.CancellationException
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.crash.CrashReportingRuntime

/**
 * R55-L02 foreground completion-alert failure classification.
 * The finish is durable before the alert runs, so a failed alert keeps the
 * completed timer and never stops the foreground ticker. Android refusing
 * the post (a SecurityException, for example notification permission
 * withdrawn between the permission check and the post) is expected and
 * stays unreported. Any other failure gets one bounded report with a fixed
 * message: no timer id, task name or exception text leaves the device
 * (R54-L02/L03 privacy rules). Cancellation always propagates to the ticker.
 * R55-A02: the background announcement of an end that waits for trusted
 * time follows the same rules with its own categories and messages.
 */
internal enum class CompletionAlertFailure(val reportMessage: String, val reported: Boolean) {
    NotificationRefused("Foreground completion alert refused by the system: timer stays completed", false),
    Unexpected("Foreground completion alert failed: timer stays completed", true),
    EndAnnouncementRefused("Background end announcement refused by the system: timer keeps running", false),
    EndAnnouncementUnexpected("Background end announcement failed: timer keeps running", true),
}

internal class CompletionAlertReport(category: CompletionAlertFailure) : Exception(category.reportMessage)

internal object CompletionAlertReporter {
    private val reported = mutableSetOf<CompletionAlertFailure>()

    fun report(category: CompletionAlertFailure) {
        if (!category.reported) return
        // R55-L02 L5: a failure while reporting is off must not use up the
        // slot, so a later failure after consent is still reported.
        if (!CrashReportingRuntime.reportingEnabled) return
        if (!claim(category)) return
        CrashReporter.report(CompletionAlertReport(category))
    }

    private fun claim(category: CompletionAlertFailure): Boolean = synchronized(reported) {
        reported.add(category)
    }

    internal fun resetForTest() = synchronized(reported) {
        reported.clear()
    }
}

internal fun classifyCompletionAlertFailure(error: Throwable): CompletionAlertFailure {
    if (error is CancellationException) throw error
    return if (error is SecurityException) CompletionAlertFailure.NotificationRefused
    else CompletionAlertFailure.Unexpected
}

internal fun classifyEndAnnouncementFailure(error: Throwable): CompletionAlertFailure =
    when (classifyCompletionAlertFailure(error)) {
        CompletionAlertFailure.NotificationRefused -> CompletionAlertFailure.EndAnnouncementRefused
        else -> CompletionAlertFailure.EndAnnouncementUnexpected
    }

internal fun handleEndAnnouncementFailure(
    error: Exception,
    report: (CompletionAlertFailure) -> Unit = CompletionAlertReporter::report,
): CompletionAlertFailure {
    val category = classifyEndAnnouncementFailure(error)
    report(category)
    return category
}

internal fun handleCompletionAlertFailure(
    error: Exception,
    report: (CompletionAlertFailure) -> Unit = CompletionAlertReporter::report,
): CompletionAlertFailure {
    val category = classifyCompletionAlertFailure(error)
    report(category)
    return category
}
