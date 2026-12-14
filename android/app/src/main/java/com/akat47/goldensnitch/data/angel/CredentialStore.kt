package com.akat47.goldensnitch.data.angel

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Angel One login details, encrypted with an AES key that lives in the
 * phone's hardware-backed Android Keystore. The key never leaves the device,
 * so a copied prefs file is useless elsewhere. App backup is also off.
 */
class CredentialStore private constructor(context: Context) {

    private val prefs = context.getSharedPreferences("angel_secure", Context.MODE_PRIVATE)

    private val _creds = MutableStateFlow(read())
    val creds: StateFlow<AngelCreds?> = _creds.asStateFlow()

    fun load(): AngelCreds? = _creds.value

    fun save(c: AngelCreds) {
        val json = JSONObject()
            .put("clientCode", c.clientCode.trim())
            .put("pin", c.pin.trim())
            .put("apiKey", c.apiKey.trim())
            .put("totpSecret", c.totpSecret.trim())
            .toString()
        prefs.edit().putString(KEY, encrypt(json)).apply()
        _creds.value = c
    }

    fun clear() {
        prefs.edit().remove(KEY).apply()
        _creds.value = null
    }

    private fun read(): AngelCreds? = runCatching {
        val blob = prefs.getString(KEY, null) ?: return null
        val j = JSONObject(decrypt(blob))
        AngelCreds(j.getString("clientCode"), j.getString("pin"), j.getString("apiKey"), j.getString("totpSecret"))
    }.getOrNull()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return b64(c.iv) + ":" + b64(ct)
    }

    private fun decrypt(blob: String): String {
        val (iv, ct) = blob.split(':', limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, unb64(iv)))
        return String(c.doFinal(unb64(ct)), Charsets.UTF_8)
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    companion object {
        private const val ALIAS = "goldensnitch_angel"
        private const val KEY = "creds"

        @Volatile private var instance: CredentialStore? = null

        fun get(context: Context): CredentialStore = instance ?: synchronized(this) {
            instance ?: CredentialStore(context.applicationContext).also { instance = it }
        }
    }
}
