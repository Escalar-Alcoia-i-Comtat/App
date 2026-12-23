package org.escalaralcoiaicomtat.app.network

import io.github.aakira.napier.Napier
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Credentials of the mobile apps, which are verified with Firebase App Check.
 *
 * The SDK already caches the tokens. This limits how often it's asked for them when things go wrong, since attestations
 * are limited, and images shouldn't wait for one that isn't going to arrive.
 *
 * @param fetchToken Gets an App Check token, a new one if `forceRefresh` is true.
 */
class AppCheckCredentials(
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val fetchToken: suspend (forceRefresh: Boolean) -> String,
) : ClientCredentials {
    private val mutex = Mutex()
    private var rejected = false
    private var lastFailure: TimeMark? = null
    private var lastForcedRefresh: TimeMark? = null

    override suspend fun header(): Pair<String, String>? = mutex.withLock {
        lastFailure?.let { if (it.elapsedNow() < RETRY_AFTER) return@withLock null }

        val forceRefresh = rejected && lastForcedRefresh.let { it == null || it.elapsedNow() >= REFRESH_EVERY }
        if (forceRefresh) lastForcedRefresh = timeSource.markNow()
        rejected = false

        val token = try {
            withTimeoutOrNull(TIMEOUT) { fetchToken(forceRefresh) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Napier.w(throwable = e) { "Could not get an App Check token" }
            null
        }
        if (token == null) {
            lastFailure = timeSource.markNow()
            null
        } else {
            lastFailure = null
            HEADER to token
        }
    }

    override fun invalidate() {
        rejected = true
    }

    private companion object {
        const val HEADER = "X-Firebase-AppCheck"

        val TIMEOUT = 10.seconds
        val RETRY_AFTER = 1.minutes
        val REFRESH_EVERY = 5.minutes
    }
}
