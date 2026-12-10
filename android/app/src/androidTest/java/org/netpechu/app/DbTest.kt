package org.netpechu.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.netpechu.app.crypto.Crypto
import org.netpechu.app.crypto.SignalStore
import org.netpechu.app.crypto.randomBytes
import org.netpechu.app.data.Db
import org.netpechu.app.data.Message
import java.io.File

/** Runs on a device or emulator: SQLCipher storage and the Signal store on top of it. */
@RunWith(AndroidJUnit4::class)
class DbTest {
    private fun freshDb(): Pair<Db, File> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val f = File(ctx.cacheDir, "test-${System.nanoTime()}.db")
        return Db(f, randomBytes(32)) to f
    }

    @Test
    fun kvRoundTrip() {
        val (db, _) = freshDb()
        db.put("ns", "k", byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), db.get("ns", "k"))
        assertEquals(listOf("k"), db.list("ns").map { it.first })
        db.delete("ns", "k")
        assertEquals(null, db.get("ns", "k"))
    }

    @Test
    fun identityPersistsAndReopensWithKey() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val f = File(ctx.cacheDir, "test-reopen.db").also { it.delete() }
        val key = randomBytes(32)
        val db = Db(f, key)
        val upload = Crypto(SignalStore(db)).createIdentity(3)
        assertEquals(3, upload.getJSONArray("oneTimePreKeys").length())
        db.close()
        val again = Db(f, key)
        assertTrue(SignalStore(again).hasIdentity)
        assertTrue(runCatching { Db(f, randomBytes(32)).get("meta", "identity") }.isFailure)
    }

    @Test
    fun messagesAndStatusOnlyMoveForward() {
        val (db, _) = freshDb()
        db.ensureChat("c1", "direct", "Divya")
        db.addMessage(Message("m1", "c1", "me", "You", true, "text", "hi", null, "sending", 1), "hi")
        db.setStatus("m1", "read")
        db.setStatus("m1", "delivered")
        assertEquals("read", db.message("m1")!!.status)
        assertEquals("hi", db.chats().single().preview)
    }
}
