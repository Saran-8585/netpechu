package org.netpechu.app.crypto

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private val random = SecureRandom()
fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

/** AES-256-GCM. Output = 12-byte IV + ciphertext + tag. */
object Aead {
    fun seal(key: ByteArray, plaintext: ByteArray): ByteArray {
        val iv = randomBytes(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
        return iv + c.doFinal(plaintext)
    }

    fun open(key: ByteArray, sealed: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
        }
        return c.doFinal(sealed, 12, sealed.size - 12)
    }
}

/**
 * Backup file: "NPB1" + 16-byte salt + AES-GCM(PBKDF2(passphrase, salt), named entries).
 * PBKDF2-HMAC-SHA256 at 600k rounds (OWASP 2023) because Android has no built-in Argon2.
 */
object BackupFormat {
    private val MAGIC = "NPB1".toByteArray()
    private const val ROUNDS = 600_000

    private fun key(passphrase: CharArray, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(passphrase, salt, ROUNDS, 256)).encoded

    fun write(passphrase: CharArray, entries: Map<String, ByteArray>): ByteArray {
        val plain = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeInt(entries.size)
                for ((name, data) in entries) { out.writeUTF(name); out.writeInt(data.size); out.write(data) }
            }
        }.toByteArray()
        val salt = randomBytes(16)
        return MAGIC + salt + Aead.seal(key(passphrase, salt), plain)
    }

    /** Throws [javax.crypto.AEADBadTagException] on a wrong passphrase or a damaged file. */
    fun read(passphrase: CharArray, file: ByteArray): Map<String, ByteArray> {
        require(file.size > 32 && file.copyOfRange(0, 4).contentEquals(MAGIC)) { "Not a Netpechu backup" }
        val plain = Aead.open(key(passphrase, file.copyOfRange(4, 20)), file.copyOfRange(20, file.size))
        DataInputStream(plain.inputStream()).use { input ->
            return (0 until input.readInt()).associate {
                val name = input.readUTF()
                name to ByteArray(input.readInt()).also { input.readFully(it) }
            }
        }
    }
}
