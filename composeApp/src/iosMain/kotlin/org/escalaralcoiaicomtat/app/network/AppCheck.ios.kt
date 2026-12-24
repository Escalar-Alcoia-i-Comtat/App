package org.escalaralcoiaicomtat.app.network

import coil3.SingletonImageLoader
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** Gets App Check tokens. It's implemented in Swift, since the Firebase SDK isn't available from Kotlin. */
interface AppCheckTokenProvider {
    /** Gets a token, a new one if [forceRefresh] is true, and reports it to [completion]. */
    fun token(forceRefresh: Boolean, completion: AppCheckTokenCompletion)
}

/** Receives the result of [AppCheckTokenProvider.token]. */
interface AppCheckTokenCompletion {
    /** Must be called exactly once, with null if no token could be obtained. */
    fun done(token: String?)
}

/** Loads the sector images from the protected endpoint, verifying the app with App Attest. */
fun setupProtectedImages(provider: AppCheckTokenProvider) {
    val credentials = AppCheckCredentials { forceRefresh ->
        suspendCancellableCoroutine { continuation ->
            provider.token(
                forceRefresh,
                object : AppCheckTokenCompletion {
                    override fun done(token: String?) {
                        if (token != null) {
                            continuation.resume(token)
                        } else {
                            continuation.resumeWithException(IllegalStateException("No App Check token"))
                        }
                    }
                },
            )
        }
    }

    ProtectedImages.enabled = true
    SingletonImageLoader.setSafe { protectedImageLoader(it, credentials) }
}
