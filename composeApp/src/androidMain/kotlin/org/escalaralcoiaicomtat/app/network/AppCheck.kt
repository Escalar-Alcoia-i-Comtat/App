package org.escalaralcoiaicomtat.app.network

import android.content.Context
import android.content.pm.ApplicationInfo
import coil3.SingletonImageLoader
import com.google.firebase.appcheck.AppCheckProviderFactory
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import org.escalaralcoiaicomtat.app.cache.encryptedImageCache

/** Loads the sector images from the protected endpoint, verifying the app with Play Integrity. */
fun setupProtectedImages(context: Context) {
    val appCheck = FirebaseAppCheck.getInstance()
    appCheck.installAppCheckProviderFactory(providerFactory(context))

    val credentials = AppCheckCredentials { forceRefresh ->
        suspendCancellableCoroutine { continuation ->
            appCheck.getAppCheckToken(forceRefresh)
                .addOnSuccessListener { continuation.resume(it.token) }
                .addOnFailureListener { continuation.resumeWithException(it) }
        }
    }

    ProtectedImages.enabled = true
    SingletonImageLoader.setSafe { protectedImageLoader(it, credentials) { encryptedImageCache(it) } }
}

/**
 * Play Integrity only verifies apps installed from Google Play, so debug builds use the debug provider, which prints a
 * token to the log that has to be registered in the Firebase console. Its library is only included in debug builds.
 */
private fun providerFactory(context: Context): AppCheckProviderFactory {
    val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    if (!debuggable) return PlayIntegrityAppCheckProviderFactory.getInstance()

    return Class.forName("com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory")
        .getMethod("getInstance")
        .invoke(null) as AppCheckProviderFactory
}
