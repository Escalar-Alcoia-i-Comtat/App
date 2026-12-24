package org.escalaralcoiaicomtat.app.cache

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import coil3.disk.DiskCache
import io.github.aakira.napier.Napier
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import okio.FileSystem
import okio.Path.Companion.toOkioPath

private const val CACHE_DIRECTORY = "encrypted_images"

/** Where Coil caches images by default, used before the cache was encrypted. */
private const val OLD_CACHE_DIRECTORY = "coil3_disk_cache"

private const val KEY_FILE = "image_cache.key"
private const val KEYSTORE = "AndroidKeyStore"
private const val KEY_ALIAS = "image_cache"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val IV_SIZE = 12

/**
 * The disk cache of the images, encrypted with a key which can't be taken out of this device. Must not be called on the
 * main thread.
 */
fun encryptedImageCache(context: Context): DiskCache {
    val directory = File(context.cacheDir, CACHE_DIRECTORY)
    // Remove the images that were cached without encryption
    File(context.cacheDir, OLD_CACHE_DIRECTORY).deleteRecursively()

    // Before using the cache: getting a new key clears it
    val key = dataKey(context, directory)

    return DiskCache.Builder()
        .fileSystem(EncryptedImageFileSystem(FileSystem.SYSTEM) { key })
        .directory(directory.toOkioPath())
        .build()
}

/**
 * The key of the images is stored encrypted with a key of the Android Keystore: encrypting whole images with the
 * Keystore itself would be too slow. If it can't be recovered, a new one is made, and the cache is cleared.
 */
private fun dataKey(context: Context, cacheDirectory: File): SecretKey {
    val file = File(context.noBackupFilesDir, KEY_FILE)
    if (file.exists()) {
        try {
            val content = file.readBytes()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, content, 0, IV_SIZE))
            return SecretKeySpec(cipher.doFinal(content, IV_SIZE, content.size - IV_SIZE), "AES")
        } catch (e: Exception) {
            Napier.w(throwable = e) { "Could not recover the key of the image cache" }
        }
    }

    cacheDirectory.listFiles()?.forEach { it.delete() }

    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
    file.writeBytes(cipher.iv + cipher.doFinal(key.encoded))
    return key
}

private fun wrappingKey(): SecretKey {
    val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    (keyStore.getKey(KEY_ALIAS, null) as SecretKey?)?.let { return it }

    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
        init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
    }.generateKey()
}
