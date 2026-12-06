package eu.kanade.tachiyomi.ui.reader.translate.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// KMK -->
/** Storage for API keys. Keys never leave the device and are not part of backups or the APK. */
interface KeyVault {
    fun get(id: String): String?
    fun set(id: String, key: String)
    fun remove(id: String)
}

/** Encrypts keys with an AES-GCM key held by the Android Keystore; only ciphertext is written to disk. */
class AndroidKeyVault(context: Context) : KeyVault {

    private val prefs = context.applicationContext.getSharedPreferences("ai_keys", Context.MODE_PRIVATE)

    override fun get(id: String): String? {
        val stored = prefs.getString(id, null) ?: return null
        return try {
            val raw = Base64.decode(stored, Base64.NO_WRAP)
            val iv = raw.copyOfRange(0, IV_SIZE)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(raw, IV_SIZE, raw.size - IV_SIZE), Charsets.UTF_8)
        } catch (e: Exception) {
            // Keystore key was reset (e.g. new lock screen): the key must be entered again.
            null
        }
    }

    override fun set(id: String, key: String) {
        if (key.isBlank()) {
            remove(id)
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(key.trim().toByteArray(Charsets.UTF_8))
        prefs.edit().putString(id, Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)).apply()
    }

    override fun remove(id: String) {
        prefs.edit().remove(id).apply()
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "kodomo_ai_provider_keys"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}

/** "sk-abc…wxyz" style preview so the full key is never shown again. */
fun maskKey(key: String?): String {
    if (key.isNullOrBlank()) return ""
    return if (key.length <= 8) "••••" else key.take(3) + "••••" + key.takeLast(4)
}
// KMK <--
