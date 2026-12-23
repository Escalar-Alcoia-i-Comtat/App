import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.runTest
import org.escalaralcoiaicomtat.app.network.ClientCredentials
import org.escalaralcoiaicomtat.app.network.ProtectedImages

class TestProtectedImages {
    private val image = Uuid.parse("0f4b1c1e-8f0a-4f3e-9d0b-2a4a6c8e0f11")
    private val url = ProtectedImages.url("https://example.org", 7, image, height = 200)

    private class Credentials(private val header: Pair<String, String>?) : ClientCredentials {
        var invalidated = false

        override suspend fun header() = header

        override fun invalidate() {
            invalidated = true
        }
    }

    /** Requests [url], answering with [protectedStatus] to the protected endpoint, and gives the requests made. */
    private suspend fun request(
        credentials: Credentials,
        protectedStatus: HttpStatusCode = HttpStatusCode.OK
    ): List<Pair<String, String?>> {
        val requests = mutableListOf<Pair<String, String?>>()
        val engine = MockEngine { request ->
            requests += request.url.toString() to request.headers[HttpHeaders.Authorization]
            respond("", if (request.url.encodedPath.endsWith("/image")) protectedStatus else HttpStatusCode.OK)
        }
        HttpClient(engine) {
            install(ProtectedImages.Plugin) { this.credentials = credentials }
        }.get(url)
        return requests
    }

    private val verified = HttpHeaders.Authorization to "Bearer session"

    private val protectedUrl = "https://example.org/sector/7/image?v=$image&height=200"

    private val downloadUrl = "https://example.org/download/$image?height=200"

    @Test
    fun verifiedClientsUseTheProtectedEndpoint() = runTest {
        assertEquals(listOf(protectedUrl to "Bearer session"), request(Credentials(verified)))
    }

    @Test
    fun unverifiedClientsDownloadTheFile() = runTest {
        assertEquals(listOf(downloadUrl to null), request(Credentials(null)))
    }

    @Test
    fun rejectedCredentialsAreInvalidatedAndTheFileDownloaded() = runTest {
        val credentials = Credentials(verified)
        assertEquals(
            listOf(protectedUrl to "Bearer session", downloadUrl to null),
            request(credentials, HttpStatusCode.Forbidden)
        )
        assertEquals(true, credentials.invalidated)
    }

    @Test
    fun serversWithoutTheEndpointStillWork() = runTest {
        val credentials = Credentials(verified)
        assertEquals(
            listOf(protectedUrl to "Bearer session", downloadUrl to null),
            request(credentials, HttpStatusCode.NotFound)
        )
        assertEquals(false, credentials.invalidated)
    }

    @Test
    fun requestsThatCannotBeSentDownloadTheFile() = runTest {
        val requests = mutableListOf<String>()
        val engine = MockEngine { request ->
            requests += request.url.toString()
            if (request.url.encodedPath.endsWith("/image")) error("Blocked by CORS")
            respond("")
        }
        HttpClient(engine) {
            install(ProtectedImages.Plugin) { credentials = Credentials(verified) }
        }.get(url)
        assertEquals(listOf(protectedUrl, downloadUrl), requests)
    }
}
