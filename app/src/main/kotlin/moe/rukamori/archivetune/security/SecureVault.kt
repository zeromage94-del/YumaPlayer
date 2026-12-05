/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesKey
import androidx.datastore.preferences.rx preferencesFlow
import androidx.datastore.rx.RxDataStore
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import io.reactivex.rxjava3.core.Single
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.concurrent.CompletableFuture
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SecureVault @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val dataStore: RxDataStore<Preferences> = RxDataStore.create(context, "secure_vault")
    private val VAULT_KEY_ALIAS = "zm_vault_key_v1"
    private val ENVELOPE_PREFIX = "zmv2:"
    private val FALLBACK_PREFIX = "zmv1:"
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")

    private suspend fun getOrCreateKey(): SecretKey = withContext(io.reactivex.rxjava3.schedulers.Schedulers.io()) {
        if (keyStore.containsAlias(VAULT_KEY_ALIAS)) {
            return@withContext keyStore.getKey(VAULT_KEY_ALIAS, null) as SecretKey
        }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        keyGenerator.init(
            KeyGenParameterSpec.Builder(
                VAULT_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        keyGenerator.generateKey()
    }

    suspend fun encryptSecret(plaintext: String): String = withContext(io.reactivex.rxjava3.schedulers.Schedulers.io()) {
        val clean = plaintext.trim()
        if (clean.isEmpty()) return@withContext ""

        val key = getOrCreateKey()
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val data = clean.toByteArray(StandardCharsets.UTF_8)
        val cipherBytes = cipher.doFinal(data)

        val combined = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)

        return@withContext "$ENVELOPE_PREFIX${Base64.encodeToString(combined, Base64.NO_WRAP)}"
    }

    suspend fun decryptSecret(envelope: String?): String = withContext(io.reactivex.rxjava3.schedulers.Schedulers.io()) {
        val raw = envelope?.trim() ?: return@withContext ""
        if (raw.isEmpty()) return@withContext ""

        if (raw.startsWith(ENVELOPE_PREFIX)) {
            val key = getOrCreateKey()
            try {
                val combined = Base64.decode(raw.substring(ENVELOPE_PREFIX.length), Base64.NO_WRAP)
                if (combined.size <= 12) return@withContext ""
                val iv = combined.copyOfRange(0, 12)
                val cipherBytes = combined.copyOfRange(12, combined.size)
                val gcmSpec = GCMParameterSpec(128, iv)
                cipher.init(Cipher.DECRYPT_MODE, key, gcmSpec)
                val plainBytes = cipher.doFinal(cipherBytes)
                return@withContext String(plainBytes, StandardCharsets.UTF_8)
            } catch (e: Exception) {
                return@withContext ""
            }
        }

        if (raw.startsWith(FALLBACK_PREFIX)) {
            try {
                val bytes = Base64.decode(raw.substring(FALLBACK_PREFIX.length), Base64.NO_WRAP)
                val keyBytes = getOrCreateKey().encoded
                val plain = ByteArray(bytes.size)
                for (i in bytes.indices) {
                    plain[i] = (bytes[i].toInt() xor keyBytes[i % keyBytes.size]).toByte()
                }
                return@withContext String(plain, StandardCharsets.UTF_8)
            } catch (e: Exception) {
                return@withContext ""
            }
        }

        return@withContext ""
    }

    fun maskSecretPreview(secret: String): String {
        val clean = secret.trim()
        if (clean.isEmpty()) return "Não configurado"
        if (clean.length <= 12) return "••••••••••••"
        return "${clean.substring(0, 6)}••••••••${clean.substring(clean.length - 4)}"
    }

    suspend fun storeEncrypted(key: String, value: String): String {
        val encrypted = encryptSecret(value)
        dataStore.updateDataAsync { prefs ->
            prefs[preferencesKey<String>(key)] = encrypted
        }.await()
        return encrypted
    }

    suspend fun retrieveDecrypted(key: String): String {
        val encrypted = dataStore.data
            .map { it[preferencesKey<String>(key)] }
            .firstOrNull()?.blockingGet()
        return decryptSecret(encrypted)
    }
}