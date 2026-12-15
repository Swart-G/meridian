package dev.rodip.meridian

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keep only the encrypted profile outside of Android backups. */
class Vault(private val context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "profile.enc"))
    private val alias = "meridian.profile"
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(): SecretKey {
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun parse(bytes: ByteArray) = Profile.read(bytes) {
        context.assets.open("legacy.json").bufferedReader().use { it.readText() }
    }

    fun load(): Profile? {
        if (!file.baseFile.exists()) return null
        val bytes = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        return parse(cipher.doFinal(bytes, 12, bytes.size - 12))
    }

    fun importFile(uri: Uri): Profile {
        require(uri.scheme == "content")
        val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
            val buffer = ByteArray(PROFILE_LIMIT + 1)
            var size = 0
            while (size < buffer.size) {
                val n = stream.read(buffer, size, buffer.size - size)
                if (n < 0) break
                size += n
            }
            buffer.copyOf(size)
        }
        return parse(bytes)
    }

    @Synchronized
    fun store(profile: Profile) {
        require(profile.graphs.isNotEmpty())
        val bytes = profile.document.toByteArray()
        require(bytes.size <= PROFILE_LIMIT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        require(cipher.iv.size == 12)
        val sealed = cipher.iv + cipher.doFinal(bytes)
        val out = file.startWrite()
        try {
            out.write(sealed)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    @Synchronized
    fun remove() {
        file.delete()
        store.deleteEntry(alias)
    }
}
