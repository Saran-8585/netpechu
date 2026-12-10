package org.netpechu.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.netpechu.app.crypto.randomBytes
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The database key: 32 random bytes, stored wrapped by a non-exportable Android Keystore key.
 * A backup carries the raw key inside the passphrase-encrypted file, because Keystore keys never leave the phone.
 */
object DbKey {
    private const val ALIAS = "netpechu-db-wrap"
    private const val PREF = "wrappedDbKey"

    private fun wrapKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("netpechu", Context.MODE_PRIVATE)

    fun get(context: Context): ByteArray? {
        val stored = prefs(context).getString(PREF, null) ?: return null
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, bytes, 0, 12)) }
        return c.doFinal(bytes, 12, bytes.size - 12)
    }

    fun set(context: Context, key: ByteArray) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrapKey()) }
        val wrapped = c.iv + c.doFinal(key)
        prefs(context).edit().putString(PREF, Base64.encodeToString(wrapped, Base64.NO_WRAP)).commit()
    }

    fun getOrCreate(context: Context): ByteArray = get(context) ?: randomBytes(32).also { set(context, it) }

    fun clear(context: Context) { prefs(context).edit().remove(PREF).commit() }
}
