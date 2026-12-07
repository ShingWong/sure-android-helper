// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Pure Keystore policy: record names, byte budgets, and the on-disk envelope.
 *
 * The envelope is `version (1) || IV (12) || ciphertext+tag`. A value is never
 * written in cleartext and the key material never leaves the Android Keystore.
 */
object KeystorePolicy {
    const val KEY_ALIAS = "sure.keystore.aes.v1"
    const val DIRECTORY_NAME = "sure-keystore"
    const val MAX_VALUE_BYTES = 64 * 1024
    const val MAX_ENTRIES = 128
    const val MAX_STORED_BYTES = MAX_VALUE_BYTES + 1 + 12 + 16
    const val ENVELOPE_VERSION: Byte = 1
    const val IV_BYTES = 12
    const val TAG_BITS = 128
    const val KEY_BITS = 256

    fun requireName(name: String): String = PortNames.requireRecordName(name, BridgeErrors.KEYSTORE)

    fun requireValue(value: ByteArray) {
        if (value.size > MAX_VALUE_BYTES) {
            throw BridgeException(BridgeErrors.KEYSTORE, "secret exceeds the $MAX_VALUE_BYTES byte cap")
        }
    }

    fun requireCapacity(existingEntries: Int, isNewEntry: Boolean) {
        if (isNewEntry && existingEntries >= MAX_ENTRIES) {
            throw BridgeException(BridgeErrors.KEYSTORE, "secret store is full ($MAX_ENTRIES entries)")
        }
    }

    fun encodeEnvelope(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        require(iv.size == IV_BYTES) { "GCM IV must be $IV_BYTES bytes" }
        require(ciphertext.isNotEmpty()) { "ciphertext must not be empty" }
        val out = ByteArray(1 + iv.size + ciphertext.size)
        out[0] = ENVELOPE_VERSION
        iv.copyInto(out, destinationOffset = 1)
        ciphertext.copyInto(out, destinationOffset = 1 + iv.size)
        return out
    }

    fun decodeEnvelope(record: ByteArray): Pair<ByteArray, ByteArray> {
        if (record.size < 1 + IV_BYTES + 16) {
            throw BridgeException(BridgeErrors.KEYSTORE, "stored secret is truncated")
        }
        if (record[0] != ENVELOPE_VERSION) {
            throw BridgeException(BridgeErrors.KEYSTORE, "stored secret has an unsupported version")
        }
        val iv = record.copyOfRange(1, 1 + IV_BYTES)
        val ciphertext = record.copyOfRange(1 + IV_BYTES, record.size)
        return iv to ciphertext
    }

    /** True when the failure means the Keystore key itself is no longer usable. */
    fun isKeyInvalidated(error: Throwable): Boolean =
        error is KeyPermanentlyInvalidatedException ||
            error is UnrecoverableKeyException
}

/**
 * Android Keystore AES-256-GCM secret store.
 *
 * - The key is created on first use, is non-exportable, and is never backed up.
 * - Ciphertext lives in [Context.getNoBackupFilesDir], which Android excludes
 *   from cloud backup and device transfer.
 * - A decrypt failure is terminal for the affected data: the entry (or the
 *   whole store when the key was invalidated) is deleted. There is no plaintext
 *   fallback and values are never logged.
 */
class KeystorePort(private val context: Context) {
    private val directory: File
        get() = File(context.noBackupFilesDir, KeystorePolicy.DIRECTORY_NAME)

    fun get(name: String): ByteArray? {
        val file = entryFile(name)
        if (!file.isFile) return null
        if (file.length() > KeystorePolicy.MAX_STORED_BYTES) {
            // A corrupted or foreign file must never be decrypted or logged.
            file.delete()
            throw BridgeException(BridgeErrors.KEYSTORE, "stored secret exceeds the storage cap")
        }
        val record = try {
            file.readBytes()
        } catch (error: java.io.IOException) {
            throw BridgeException(BridgeErrors.KEYSTORE, "stored secret could not be read", error)
        }
        val (iv, ciphertext) = try {
            KeystorePolicy.decodeEnvelope(record)
        } catch (error: BridgeException) {
            file.delete()
            throw error
        }
        return try {
            decrypt(iv, ciphertext)
        } catch (error: BridgeException) {
            throw error
        } catch (error: GeneralSecurityException) {
            handleDecryptFailure(file, error)
        } catch (error: RuntimeException) {
            handleDecryptFailure(file, error)
        }
    }

    fun set(name: String, value: ByteArray) {
        KeystorePolicy.requireValue(value)
        val file = entryFile(name)
        KeystorePolicy.requireCapacity(countEntries(), isNewEntry = !file.isFile)
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val ciphertext = cipher.doFinal(value)
        val envelope = KeystorePolicy.encodeEnvelope(cipher.iv, ciphertext)
        directory.mkdirs()
        val temporary = File(directory, "${file.name}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(envelope)
                output.fd.sync()
            }
            if (!temporary.renameTo(file)) {
                throw BridgeException(BridgeErrors.KEYSTORE, "secret could not be committed")
            }
        } catch (error: BridgeException) {
            temporary.delete()
            throw error
        } catch (error: Exception) {
            temporary.delete()
            throw BridgeException(BridgeErrors.KEYSTORE, "secret could not be written", error)
        } finally {
            envelope.fill(0)
        }
    }

    fun delete(name: String): Boolean {
        val file = entryFile(name)
        return file.isFile && file.delete()
    }

    fun clear() {
        directory.listFiles()?.forEach { it.delete() }
        deleteKey()
    }

    /** Number of stored entries; exposed for diagnostics and cap tests. */
    fun countEntries(): Int {
        val files = directory.listFiles() ?: return 0
        return files.count { it.isFile && it.name.endsWith(ENTRY_SUFFIX) }
    }

    private fun entryFile(name: String): File {
        KeystorePolicy.requireName(name)
        return File(directory, "$name$ENTRY_SUFFIX")
    }

    private fun decrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, existingKey(), GCMParameterSpec(KeystorePolicy.TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun handleDecryptFailure(file: File, error: Throwable): Nothing {
        if (KeystorePolicy.isKeyInvalidated(error)) {
            // An OS upgrade, lock-screen change, or key reset invalidated the
            // key. Every record is unusable, so clear them together and force a
            // fresh key on the next write. This is explicit, never silent.
            clear()
            throw BridgeException(
                BridgeErrors.KEYSTORE,
                "keystore key was invalidated; stored secrets were cleared",
                error,
            )
        }
        if (error is AEADBadTagException) {
            file.delete()
            throw BridgeException(
                BridgeErrors.KEYSTORE,
                "stored secret failed authentication and was cleared",
                error,
            )
        }
        // A provider outage must not destroy ciphertext that may still be
        // readable after the provider recovers.
        throw BridgeException(BridgeErrors.KEYSTORE, "stored secret could not be decrypted", error)
    }

    /**
     * Reads the current key without ever creating one. A read must never
     * silently rotate the key and orphan existing ciphertext.
     */
    private fun existingKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val key = try {
            keyStore.getKey(KeystorePolicy.KEY_ALIAS, null) as? SecretKey
        } catch (error: UnrecoverableKeyException) {
            null
        }
        if (key == null || key.algorithm != KeyProperties.KEY_ALGORITHM_AES) {
            clear()
            throw BridgeException(
                BridgeErrors.KEYSTORE,
                "keystore key was invalidated; stored secrets were cleared",
            )
        }
        return key
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(KeystorePolicy.KEY_ALIAS)) {
            val existing = try {
                keyStore.getKey(KeystorePolicy.KEY_ALIAS, null) as? SecretKey
            } catch (error: UnrecoverableKeyException) {
                null
            }
            if (existing != null && existing.algorithm == KeyProperties.KEY_ALGORITHM_AES) return existing
            // An unreadable or unexpected alias is deleted and re-created;
            // ciphertext that depended on it hits the decrypt failure path.
            keyStore.deleteEntry(KeystorePolicy.KEY_ALIAS)
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KeystorePolicy.KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KeystorePolicy.KEY_BITS)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }

    private fun deleteKey() {
        runCatching {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                .deleteEntry(KeystorePolicy.KEY_ALIAS)
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val ENTRY_SUFFIX = ".bin"
    }
}

/** Bridge adapter for `keystore` (`get/set/delete/clear`). */
class KeystoreHandler(private val port: KeystorePort) : AsyncPortHandler("keystore") {
    override fun handle(op: String, params: Map<String, Any?>): Any? {
        return when (op) {
            "get" -> {
                val name = KeystorePolicy.requireName(requireString(params, "name"))
                val value = port.get(name)
                BridgeJson.obj(
                    "valueBase64" to value?.let { Base64.getEncoder().encodeToString(it) },
                )
            }
            "set" -> {
                val name = KeystorePolicy.requireName(requireString(params, "name"))
                val encoded = requireString(params, "valueBase64")
                val value = try {
                    Base64.getDecoder().decode(encoded)
                } catch (_: IllegalArgumentException) {
                    throw BridgeException(BridgeErrors.KEYSTORE, "secret value is not valid base64")
                }
                try {
                    port.set(name, value)
                } finally {
                    value.fill(0)
                }
                BridgeJson.obj("stored" to true)
            }
            "delete" -> {
                val name = KeystorePolicy.requireName(requireString(params, "name"))
                BridgeJson.obj("deleted" to port.delete(name))
            }
            "clear" -> {
                port.clear()
                BridgeJson.obj("cleared" to true)
            }
            else -> throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported keystore operation")
        }
    }

    private fun requireString(params: Map<String, Any?>, key: String): String =
        BridgeJson.string(params[key])
            ?: throw BridgeException(BridgeErrors.KEYSTORE, "$key is required")
}
