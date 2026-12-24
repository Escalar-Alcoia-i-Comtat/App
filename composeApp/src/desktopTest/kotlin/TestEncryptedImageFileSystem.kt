import java.io.File
import javax.crypto.KeyGenerator
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toOkioPath
import org.escalaralcoiaicomtat.app.cache.EncryptedImageFileSystem

class TestEncryptedImageFileSystem {
    private val directory = kotlin.io.path.createTempDirectory().toFile()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val fileSystem = EncryptedImageFileSystem(FileSystem.SYSTEM) { key }
    private val content = ByteArray(100_000) { (it % 251).toByte() }

    private fun file(name: String) = File(directory, name)

    @AfterTest
    fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test
    fun test_imagesAreEncrypted() {
        val path = file("abc.1").toOkioPath()
        fileSystem.write(path) { write(content) }

        assertFalse(file("abc.1").readBytes().copyOfRange(12, 1012).contentEquals(content.copyOfRange(0, 1000)))
        assertContentEquals(content, fileSystem.read(path) { readByteArray() })
        fileSystem.openReadOnly(path).use { handle ->
            val read = ByteArray(10)
            handle.read(500, read, 0, 10)
            assertContentEquals(content.copyOfRange(500, 510), read)
        }
    }

    @Test
    fun test_otherFilesAreNot() {
        fileSystem.write(file("abc.0").toOkioPath()) { write(content) }

        assertContentEquals(content, file("abc.0").readBytes())
    }

    @Test
    fun test_modifiedImagesAreRejected() {
        val path = file("abc.1").toOkioPath()
        fileSystem.write(path) { write(content) }
        val modified = file("abc.1").readBytes().also { it[50] = (it[50] + 1).toByte() }
        file("abc.1").writeBytes(modified)

        assertFailsWith<IOException> { fileSystem.read(path) { readByteArray() } }
    }
}
