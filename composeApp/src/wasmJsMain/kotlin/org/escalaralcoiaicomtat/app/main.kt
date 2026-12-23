package org.escalaralcoiaicomtat.app

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import androidx.navigation.ExperimentalBrowserHistoryApi
import androidx.navigation.bindToBrowserNavigation
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import io.github.aakira.napier.DebugAntilog
import io.github.aakira.napier.Napier
import kotlinx.browser.document
import kotlinx.browser.window
import org.escalaralcoiaicomtat.app.cache.StorageProvider
import org.escalaralcoiaicomtat.app.cache.storageProvider
import org.escalaralcoiaicomtat.app.network.ProtectedImages
import org.escalaralcoiaicomtat.app.network.TurnstileCredentials
import org.escalaralcoiaicomtat.app.network.createHttpClient
import org.escalaralcoiaicomtat.app.sync.SyncManager
import org.escalaralcoiaicomtat.app.ui.Locales
import org.escalaralcoiaicomtat.app.ui.navigation.Destinations

@OptIn(ExperimentalComposeUiApi::class, ExperimentalBrowserHistoryApi::class)
fun main() {
    // Initialize the logging library
    Napier.base(DebugAntilog())

    storageProvider = StorageProvider()

    // Sector images are requested to the protected endpoint, verifying with Turnstile
    ProtectedImages.enabled = true

    SyncManager.schedule()

    // Remove the loading indicator
    document.getElementById("loading")?.remove()

    val body = document.body ?: return

    ComposeViewport(body) {
        setSingletonImageLoaderFactory { context ->
            ImageLoader.Builder(context)
                .components {
                    add(
                        KtorNetworkFetcherFactory(
                            httpClient = {
                                createHttpClient {
                                    install(ProtectedImages.Plugin) { credentials = TurnstileCredentials }
                                }
                            }
                        )
                    )
                }
                .build()
        }

        val navController = rememberNavController()

        LaunchedEffect(Unit) {
            val lang = window.navigator.language
            body.lang = Locales.valueOf(lang).key
        }

        LaunchedEffect(navController) {
            navController.bindToBrowserNavigation { entry ->
                val route = entry.destination.route.orEmpty()
                when {
                    route.startsWith(Destinations.Root.serializer().descriptor.serialName) -> {
                        "#root"
                    }
                    route.startsWith(Destinations.Intro.serializer().descriptor.serialName) -> {
                        "#intro"
                    }
                    route.startsWith(Destinations.Area.serializer().descriptor.serialName) -> {
                        val args = entry.toRoute<Destinations.Area>()
                        "#${args.areaId}"
                    }
                    route.startsWith(Destinations.Zone.serializer().descriptor.serialName) -> {
                        val args = entry.toRoute<Destinations.Zone>()
                        "#${args.parentAreaId}/${args.zoneId}"
                    }
                    route.startsWith(Destinations.Sector.serializer().descriptor.serialName) -> {
                        val args = entry.toRoute<Destinations.Sector>()
                        "#${args.parentAreaId}/${args.parentZoneId}/${args.sectorId}${args.pathId?.let { "/$it" } ?: ""}"
                    }
                    route.startsWith(Destinations.Editor.serializer().descriptor.serialName) -> {
                        val args = entry.toRoute<Destinations.Editor>()
                        "#edit/${args.dataTypes}${args.id?.let { "/$it" } ?: "/new"}"
                    }
                    route.startsWith(Destinations.Map.serializer().descriptor.serialName) -> {
                        val args = entry.toRoute<Destinations.Map>()
                        "#map" + (args.kmz?.let { "/$it" } ?: "")
                    }
                    // Doesn't set a URL fragment for all other routes
                    else -> ""
                }
            }
        }

        AppRoot(
            startDestination = Destinations.parse(window.location.hash),
            navController = navController
        )
    }
}
