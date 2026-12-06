package me.egigoka.pomodorough.data

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertTrue

/**
 * R55-AV16/AV17: the Core call now runs on the workspace dispatcher. When a cancellation crosses
 * it, the coroutine stack-trace recovery that test assertions turn on may rethrow a copy: the
 * same class and message, with the original as its direct cause. Anything else, such as a wrapper
 * of another class or a deeper chain, is a different failure.
 */
internal fun assertCancellationReachedCaller(cancellation: CancellationException, escaped: Throwable?) {
    val recoveredCopy = escaped != null &&
        escaped::class == cancellation::class &&
        escaped.message == cancellation.message &&
        escaped.cause === cancellation
    assertTrue("the cancellation must reach the caller: $escaped", escaped === cancellation || recoveredCopy)
}
