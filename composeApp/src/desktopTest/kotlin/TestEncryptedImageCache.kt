import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.crypto.KeyGenerator
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.escalaralcoiaicomtat.app.cache.EncryptedImageFileSystem

/** Checks that Coil can store and read back images through the encrypted file system. */
class TestEncryptedImageCache {
    @Test
    fun test_coilUsesTheEncryptedCache() = runBlocking {
        val png = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()
        var requests = 0
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests++
            exchange.sendResponseHeaders(200, png.size.toLong())
            exchange.responseBody.use { it.write(png) }
        }
        server.start()

        val directory = kotlin.io.path.createTempDirectory().toFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cache = DiskCache.Builder()
            .fileSystem(EncryptedImageFileSystem(FileSystem.SYSTEM) { key })
            .directory(directory.toOkioPath())
            .build()
        val loader = coil3.ImageLoader.Builder(PlatformContext.INSTANCE)
            .components { add(coil3.network.ktor3.KtorNetworkFetcherFactory()) }
            .diskCache(cache)
            .memoryCache(null)
            .build()
        val request = ImageRequest.Builder(PlatformContext.INSTANCE)
            .data("http://127.0.0.1:${server.address.port}/image.png")
            .build()

        try {
            repeat(2) {
                val result = loader.execute(request)
                if (result is ErrorResult) throw result.throwable
                assertIs<SuccessResult>(result)
            }
            assertEquals(1, requests)

            val stored = directory.listFiles().orEmpty().single { it.name.endsWith(".1") }.readBytes()
            assertTrue(stored.size > png.size)
            assertTrue(stored.copyOfRange(12, 20).contentEquals(png.copyOfRange(0, 8)).not())
        } finally {
            server.stop(0)
            directory.deleteRecursively()
        }
    }
}
