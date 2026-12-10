package org.netpechu.app

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netpechu.app.crypto.Aead
import org.netpechu.app.crypto.BackupFormat
import org.netpechu.app.crypto.Crypto
import org.netpechu.app.crypto.MemoryKv
import org.netpechu.app.crypto.SignalStore
import org.netpechu.app.crypto.randomBytes

class CryptoTest {
    private class Phone(val id: String) {
        val changed = mutableListOf<String>()
        val kv = MemoryKv()
        val crypto = Crypto(SignalStore(kv) { changed += it })
        val upload: JSONObject = crypto.createIdentity(oneTimeCount = 2)

        /** What the server's GET /v1/keys returns, built from what this phone uploaded. */
        fun bundle(): JSONObject = JSONObject(upload.toString())
            .put("accountId", id)
            .put("oneTimePreKey", upload.getJSONArray("oneTimePreKeys").getJSONObject(0))
    }

    @Test
    fun sessionRoundTripBothWays() {
        val divya = Phone("divya-id")
        val karthik = Phone("karthik-id")

        divya.crypto.startSession(karthik.bundle())
        val first = divya.crypto.encrypt(karthik.id, "நாளைக்கு எத்தனை மணிக்கு?".toByteArray())
        assertEquals("நாளைக்கு எத்தனை மணிக்கு?", String(karthik.crypto.decrypt(divya.id, first)))

        val reply = karthik.crypto.encrypt(divya.id, "7 o'clock".toByteArray())
        assertEquals("7 o'clock", String(divya.crypto.decrypt(karthik.id, reply)))
        assertTrue(divya.crypto.hasSession(karthik.id))
    }

    @Test
    fun safetyCodesMatchOnBothPhonesAndKeyChangeIsReported() {
        val divya = Phone("divya-id")
        val karthik = Phone("karthik-id")
        divya.crypto.startSession(karthik.bundle())
        karthik.crypto.decrypt(divya.id, divya.crypto.encrypt(karthik.id, "hi".toByteArray()))

        val (digitsD, qrD) = divya.crypto.safetyCode(divya.id, karthik.id)!!
        val (digitsK, qrK) = karthik.crypto.safetyCode(karthik.id, divya.id)!!
        assertEquals(digitsD, digitsK)
        assertEquals(60, digitsD.length)
        assertTrue(divya.crypto.scannedMatches(divya.id, karthik.id, qrK))
        assertTrue(karthik.crypto.scannedMatches(karthik.id, divya.id, qrD))

        // Karthik gets a new phone: same account, new identity.
        val newPhone = Phone("karthik-id")
        divya.crypto.startSession(newPhone.bundle())
        assertEquals(listOf("karthik-id"), divya.changed)
        assertFalse(divya.crypto.scannedMatches(divya.id, karthik.id, qrK))
    }

    @Test
    fun aeadAndBackup() {
        val key = randomBytes(32)
        assertArrayEquals("photo".toByteArray(), Aead.open(key, Aead.seal(key, "photo".toByteArray())))

        val file = BackupFormat.write("tea at 7".toCharArray(), mapOf("db" to byteArrayOf(1, 2, 3), "prefs" to "{}".toByteArray()))
        val back = BackupFormat.read("tea at 7".toCharArray(), file)
        assertArrayEquals(byteArrayOf(1, 2, 3), back["db"])
        assertTrue(runCatching { BackupFormat.read("wrong".toCharArray(), file) }.isFailure)
    }
}
