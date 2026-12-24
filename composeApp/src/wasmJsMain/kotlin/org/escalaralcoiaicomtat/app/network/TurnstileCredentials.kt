package org.escalaralcoiaicomtat.app.network

import build.BuildKonfig
import io.github.aakira.napier.Napier
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.parameters
import kotlin.js.Promise
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Public key of the Turnstile widget. The secret one is only known by the server. */
private val SITE_KEY = BuildKonfig.TURNSTILE_SITE_KEY ?: "0x4AAAAAAG-CNNBaCWE-Ar-Q"

/**
 * Runs a Turnstile challenge, and gives its token. The widget is only shown if the visitor has to interact with it.
 * Requires the Turnstile script loaded in `index.html`.
 */
private fun turnstileToken(siteKey: String): Promise<JsString> = js(
    """new Promise((resolve, reject) => {
        const started = Date.now();
        const run = () => {
            if (!window.turnstile) {
                if (Date.now() - started > 10000) reject(new Error('Turnstile did not load'));
                else setTimeout(run, 100);
                return;
            }
            const container = document.createElement('div');
            container.style.cssText = 'position:fixed;right:16px;bottom:16px;z-index:2147483647';
            document.documentElement.appendChild(container);
            let id;
            let timeout;
            const finish = (callback, value) => {
                clearTimeout(timeout);
                window.turnstile.remove(id);
                container.remove();
                callback(value);
            };
            timeout = setTimeout(() => finish(reject, new Error('Turnstile timed out')), 60000);
            id = window.turnstile.render(container, {
                sitekey: siteKey,
                appearance: 'interaction-only',
                callback: (token) => finish(resolve, token),
                'error-callback': () => finish(reject, new Error('Turnstile failed'))
            });
        };
        run();
    })"""
)

/** The web client is verified with Turnstile, which gives it a session on the server. */
object TurnstileCredentials : ClientCredentials {
    /** Sessions are renewed a bit before they expire. */
    private val EXPIRY_MARGIN = 5.minutes

    /** How long to wait after a failure before trying again, so not every image starts a challenge. */
    private val RETRY_DELAY = 1.minutes

    private val client = createHttpClient()
    private val mutex = Mutex()

    private var session: Pair<String, Instant>? = null
    private var retryAt: Instant? = null

    override suspend fun header(): Pair<String, String>? = mutex.withLock {
        val now = Clock.System.now()
        session?.takeIf { (_, expiresAt) -> now < expiresAt - EXPIRY_MARGIN }
            ?.let { (token, _) -> return HttpHeaders.Authorization to "Bearer $token" }
        if (retryAt?.let { now < it } == true) return null

        try {
            val created = createSession()
            session = created
            HttpHeaders.Authorization to "Bearer ${created.first}"
        } catch (e: Throwable) {
            Napier.w(throwable = e) { "Could not create a web session" }
            retryAt = now + RETRY_DELAY
            null
        }
    }

    override fun invalidate() {
        session = null
    }

    private suspend fun createSession(): Pair<String, Instant> {
        val turnstile = turnstileToken(SITE_KEY).await<JsString>().toString()
        val response = client.submitForm(
            url = "${Backend.baseUrl}/session/web",
            formParameters = parameters { append("token", turnstile) }
        )
        val data = Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("data").jsonObject
        return data.getValue("token").jsonPrimitive.content to
            Instant.fromEpochMilliseconds(data.getValue("expiresAt").jsonPrimitive.long)
    }
}
