package org.escalaralcoiaicomtat.app.network

import io.github.aakira.napier.Napier
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import io.ktor.http.path
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.Uuid

/** Proves to the server that the requests come from a genuine client. */
interface ClientCredentials {
    /** The header to add to the requests, or null if the client can't be verified right now. */
    suspend fun header(): Pair<String, String>?

    /** Called when the server rejects the header, so a new one is obtained the next time. */
    fun invalidate()
}

/**
 * Sector images are only served to verified clients, from `/sector/{sectorId}/image`. Until every platform can be
 * verified, the old `/download` endpoint is still used where it can't, and whenever verification fails.
 */
object ProtectedImages {
    /** Whether this client can be verified. Set on start-up by the platforms that can. */
    var enabled = false

    /** The image's file identifier, so a new image has a new URL, and it can be downloaded without verification. */
    private const val VERSION_PARAMETER = "v"

    fun url(baseUrl: String, sectorId: Long, image: Uuid, width: Int? = null, height: Int? = null): Url =
        URLBuilder(baseUrl)
            .appendPathSegments("sector", sectorId.toString(), "image")
            .apply {
                parameters.append(VERSION_PARAMETER, image.toString())
                width?.let { parameters.append("width", it.toString()) }
                height?.let { parameters.append("height", it.toString()) }
            }
            .build()

    class Config {
        lateinit var credentials: ClientCredentials
    }

    /** Adds the credentials to the requests of sector images, and falls back to `/download` if they don't work. */
    val Plugin = createClientPlugin("ProtectedImages", ::Config) {
        val credentials = pluginConfig.credentials

        on(Send) { request ->
            val segments = request.url.pathSegments
            val image = request.url.parameters[VERSION_PARAMETER]
            if (image == null || segments.size < 3 || segments.last() != "image" || segments[segments.size - 3] != "sector") {
                return@on proceed(request)
            }

            val header = credentials.header()
            if (header != null) {
                request.headers[header.first] = header.second
                try {
                    val call = proceed(request)
                    val status = call.response.status
                    if (status.isSuccess()) return@on call

                    Napier.w { "Could not get a protected image: $status" }
                    if (status == HttpStatusCode.Unauthorized || status == HttpStatusCode.Forbidden) {
                        credentials.invalidate()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // For example, browsers throw when CORS doesn't allow the request
                    Napier.w(throwable = e) { "Could not request a protected image" }
                }
                request.headers.remove(header.first)
            }

            request.url.path("download", image)
            request.url.parameters.remove(VERSION_PARAMETER)
            proceed(request)
        }
    }
}
