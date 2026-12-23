package org.escalaralcoiaicomtat.app.network

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.network.ktor3.KtorNetworkFetcherFactory

/** An image loader which can load the protected sector images, verifying with [credentials]. */
fun protectedImageLoader(context: PlatformContext, credentials: ClientCredentials): ImageLoader {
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
        .build()
}
