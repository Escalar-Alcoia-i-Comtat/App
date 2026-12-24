package org.escalaralcoiaicomtat.app.network

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.network.ktor3.KtorNetworkFetcherFactory

/**
 * An image loader which can load the protected sector images, verifying with [credentials].
 *
 * @param diskCache Creates the cache of the images, or null for Coil's default. It's called in the background.
 */
fun protectedImageLoader(
    context: PlatformContext,
    credentials: ClientCredentials,
    diskCache: (() -> DiskCache)? = null,
): ImageLoader {
    val clientCredentials = credentials
    return ImageLoader.Builder(context)
        .components {
            add(
                KtorNetworkFetcherFactory(
                    httpClient = {
                        createHttpClient {
                            install(ProtectedImages.Plugin) { this.credentials = clientCredentials }
                        }
                    }
                )
            )
        }
        .apply { diskCache?.let { diskCache(it) } }
        .build()
}
