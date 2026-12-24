package org.escalaralcoiaicomtat.app.cache

import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import okio.Buffer
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Sink
import okio.Source
import okio.Timeout
import okio.buffer

/**
 * A file system for Coil's disk cache which encrypts the images it stores, with AES-GCM.
 *
 * Only the data files of the cache (`<key>.1`, and `<key>.1.tmp` while being written) are encrypted: the journal is
 * appended to, and the rest only holds the headers of the responses. Images are encrypted and decrypted in memory.
 *
 * @param key Provides the key. It's requested when needed, outside the main thread.
 */
class EncryptedImageFileSystem(
    delegate: FileSystem,
    key: () -> SecretKey,
) : ForwardingFileSystem(delegate) {
    private val secretKey by lazy(key)

    private val Path.isImage: Boolean get() = name.endsWith(".1") || name.endsWith(".1.tmp")

    override fun source(file: Path): Source =
        if (file.isImage) Buffer().write(read(file)) else super.source(file)

    override fun sink(file: Path, mustCreate: Boolean): Sink {
        if (!file.isImage) return super.sink(file, mustCreate)

        val output = super.sink(file, mustCreate)
        return object : Sink {
            private val plain = Buffer()
            private var closed = false

            override fun write(source: Buffer, byteCount: Long) = plain.write(source, byteCount)

            override fun flush() {
                // Everything is written when closing, since the whole file is authenticated
            }

            override fun timeout(): Timeout = Timeout.NONE

            override fun close() {
                if (closed) return
                closed = true
                output.buffer().use { it.write(encrypt(plain.readByteArray())) }
            }
        }
    }

    override fun appendingSink(file: Path, mustExist: Boolean): Sink {
        if (file.isImage) throw IOException("Cannot append to an encrypted image")
        return super.appendingSink(file, mustExist)
    }

    override fun openReadOnly(file: Path): FileHandle =
        if (file.isImage) BytesFileHandle(read(file)) else super.openReadOnly(file)

    override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
        if (file.isImage) throw IOException("Encrypted images cannot be modified in place")
        return super.openReadWrite(file, mustCreate, mustExist)
    }

    private fun read(file: Path): ByteArray {
        val content = delegate.source(file).buffer().use { it.readByteArray() }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(TAG_BITS, content, 0, IV_SIZE))
            cipher.doFinal(content, IV_SIZE, content.size - IV_SIZE)
        } catch (e: GeneralSecurityException) {
            throw IOException("Could not decrypt $file", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("Could not decrypt $file", e)
        }
    }

    private fun encrypt(content: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        check(cipher.iv.size == IV_SIZE)
        return cipher.iv + cipher.doFinal(content)
    }

    private class BytesFileHandle(private val bytes: ByteArray) : FileHandle(readWrite = false) {
        override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int {
            if (fileOffset >= bytes.size) return -1
            val count = minOf(byteCount, bytes.size - fileOffset.toInt())
            bytes.copyInto(array, arrayOffset, fileOffset.toInt(), fileOffset.toInt() + count)
            return count
        }

        override fun protectedSize(): Long = bytes.size.toLong()

        override fun protectedClose() = Unit

        override fun protectedFlush() = Unit

        override fun protectedResize(size: Long) = throw IOException("Read only")

        override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) =
            throw IOException("Read only")
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}
