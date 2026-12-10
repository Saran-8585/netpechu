package org.netpechu.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.protocol.IdentityKeyPair

/** Proves libsignal is wired in: identity key generation and signatures work. */
class LibsignalTest {
    @Test
    fun identityKeySignsAndVerifies() {
        val identity = IdentityKeyPair.generate()
        val msg = "signed prekey".toByteArray()
        val sig = identity.privateKey.calculateSignature(msg)
        assertTrue(identity.publicKey.publicKey.verifySignature(msg, sig))
        assertFalse(identity.publicKey.publicKey.verifySignature("tampered".toByteArray(), sig))
    }
}
