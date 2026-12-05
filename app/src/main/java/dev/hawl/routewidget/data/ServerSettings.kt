package dev.hawl.routewidget.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The Home Assistant connection, shared by every widget: base URL, an optional
 * fallback URL (e.g. the Nabu Casa / external URL when the local one is not
 * reachable) and a long-lived access token.
 *
 * The token is encrypted with an AES-GCM key that lives in the Android
 * Keystore and never leaves it; only the ciphertext is in SharedPreferences.
 * The app's data is also excluded from backups (see backup rules), so the
 * ciphertext does not travel to a device where the key does not exist.
 */
class ServerSettings(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("server", Context.MODE_PRIVATE)

    var url: String
        get() = prefs.getString(KEY_URL, "") ?: ""
        set(value) = prefs.edit { putString(KEY_URL, value.trim()) }

    var fallbackUrl: String
        get() = prefs.getString(KEY_FALLBACK, "") ?: ""
        set(value) = prefs.edit { putString(KEY_FALLBACK, value.trim()) }

    var token: String
        get() = prefs.getString(KEY_TOKEN, null)?.let { runCatching { decrypt(it) }.getOrNull() } ?: ""
        set(value) = prefs.edit {
            if (value.isBlank()) remove(KEY_TOKEN) else putString(KEY_TOKEN, encrypt(value.trim()))
        }

    val isConfigured: Boolean get() = url.isNotBlank() && token.isNotBlank()

    fun server(): HaServer? =
        if (isConfigured) HaServer(url, fallbackUrl.ifBlank { null }, token) else null

    fun client(): HaClient = HaClient(server() ?: throw HaException.NotConfigured())

    // ------------------------------------------------------------------

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val data = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + data, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val iv = bytes.copyOfRange(0, IV_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(bytes.copyOfRange(IV_BYTES, bytes.size)), Charsets.UTF_8)
    }

    companion object {
        private const val KEY_URL = "url"
        private const val KEY_FALLBACK = "fallback_url"
        private const val KEY_TOKEN = "token"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "ha_token_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
    }
}
