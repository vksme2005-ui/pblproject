package com.twinview.app.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.gson.Gson
import com.twinview.app.core.logging.Logger
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class StoredSession(
    val accessToken: String,
    val refreshToken: String,
    /** Epoch seconds. */
    val expiresAt: Long,
    val userId: String,
    val email: String,
)

/**
 * Persists the session encrypted with AES-256-GCM using a non-exportable Android Keystore key.
 * The prefs file is excluded from backups (res/xml/backup rules) because the key cannot be
 * restored on another device. Any decryption failure simply means "signed out".
 */
class SecureSessionStore(context: Context, private val gson: Gson, private val logger: Logger) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(session: StoredSession) {
        runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
            val ct = cipher.doFinal(gson.toJson(session).toByteArray(Charsets.UTF_8))
            val packed = b64(cipher.iv) + ":" + b64(ct)
            prefs.edit().putString(KEY_SESSION, packed).apply()
        }.onFailure { logger.e(TAG, "Could not persist session", it) }
    }

    fun load(): StoredSession? {
        val packed = prefs.getString(KEY_SESSION, null) ?: return null
        return runCatching {
            val (iv, ct) = packed.split(":").let { unb64(it[0]) to unb64(it[1]) }
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            }
            val s = gson.fromJson(String(cipher.doFinal(ct), Charsets.UTF_8), StoredSession::class.java)
            // Gson ignores Kotlin nullability: validate explicitly.
            @Suppress("SENSELESS_COMPARISON")
            check(s != null && s.accessToken != null && s.refreshToken != null && s.userId != null) { "incomplete session" }
            s
        }.onFailure {
            logger.w(TAG, "Stored session unreadable; clearing", it)
            clear()
        }.getOrNull()
    }

    fun clear() {
        prefs.edit().remove(KEY_SESSION).apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    private companion object {
        const val TAG = "SessionStore"
        const val PREFS = "twinview_secure"
        const val KEY_SESSION = "session"
        const val ALIAS = "twinview_session_key"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
