import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.escalaralcoiaicomtat.app.cache.encryptedImageCache
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Android parts of the encrypted cache: the Keystore, and Android's image decoders. */
class TestEncryptedImageCache {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun test_imagesAreCachedEncrypted() {
        runBlocking {
            for (format in listOf(Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.WEBP)) {
                check(format)
            }
        }
    }

    private suspend fun check(format: Bitmap.CompressFormat) {
        val image = ByteArrayOutputStream().also {
            Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(format, 90, it)
        }.toByteArray()
        var requests = 0
        val cache: DiskCache = encryptedImageCache(context)
        cache.clear()
        val loader = ImageLoader.Builder(context)
            .components {
                add(KtorNetworkFetcherFactory(httpClient = { HttpClient(MockEngine { requests++; respond(image) }) }))
            }
            .diskCache(cache)
            .memoryCache(null)
            .build()
        val request = ImageRequest.Builder(context).data("https://example.org/image").build()

        repeat(2) {
            val result = loader.execute(request)
            if (result is ErrorResult) throw result.throwable
            assertTrue(result is SuccessResult)
        }
        assertEquals(1, requests)

        val directory = File(context.cacheDir, "encrypted_images")
        val stored = directory.listFiles().orEmpty().single { it.name.endsWith(".1") }.readBytes()
        assertFalse(stored.copyOfRange(12, 20).contentEquals(image.copyOfRange(0, 8)))
        // A new instance recovers the same key
        loader.diskCache!!.openSnapshot("https://example.org/image")!!.use { snapshot ->
            assertArrayEquals(image, encryptedImageCache(context).fileSystem.read(snapshot.data) { readByteArray() })
        }
        cache.clear()
    }
}
