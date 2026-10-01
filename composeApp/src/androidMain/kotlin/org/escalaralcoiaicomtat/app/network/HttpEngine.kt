package org.escalaralcoiaicomtat.app.network

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import java.util.concurrent.TimeUnit

actual fun createHttpClient(commonConfig: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(OkHttp) {
    commonConfig()

    engine {
        config {
            connectTimeout(100_000, TimeUnit.MILLISECONDS)
            readTimeout(100_000, TimeUnit.MILLISECONDS)
        }
    }
}
