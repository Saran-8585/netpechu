package org.netpechu.app.crypto

import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.KyberPreKeyStore
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyStore
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SessionStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyStore
import java.nio.ByteBuffer

/**
 * libsignal's stores over [Kv]. Not thread-safe: callers serialize access.
 * Trust model: trust on first use; a changed key is accepted but reported through [onIdentityChanged]
 * so the UI can show the key-change warning and drop the contact's Verified state.
 */
class SignalStore(
    private val kv: Kv,
    private val onIdentityChanged: (accountId: String) -> Unit = {},
) : IdentityKeyStore, PreKeyStore, SignedPreKeyStore, KyberPreKeyStore, SessionStore {

    val hasIdentity get() = kv.get(META, "identity") != null

    fun initIdentity(identity: IdentityKeyPair, registrationId: Int) {
        kv.put(META, "identity", identity.serialize())
        kv.put(META, "registrationId", ByteBuffer.allocate(4).putInt(registrationId).array())
    }

    /** Next id for one-time prekeys, persisted so ids never repeat. */
    fun nextPreKeyId(count: Int): Int {
        val next = kv.get(META, "nextPreKeyId")?.let { ByteBuffer.wrap(it).int } ?: 1
        kv.put(META, "nextPreKeyId", ByteBuffer.allocate(4).putInt(next + count).array())
        return next
    }

    override fun getIdentityKeyPair() = IdentityKeyPair(kv.get(META, "identity") ?: error("no identity"))
    override fun getLocalRegistrationId() = ByteBuffer.wrap(kv.get(META, "registrationId") ?: error("no identity")).int

    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey): IdentityKeyStore.IdentityChange {
        val old = kv.get(IDENTITIES, address.name)
        kv.put(IDENTITIES, address.name, identityKey.serialize())
        if (old != null && !old.contentEquals(identityKey.serialize())) {
            onIdentityChanged(address.name)
            return IdentityKeyStore.IdentityChange.REPLACED_EXISTING
        }
        return IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
    }

    override fun isTrustedIdentity(address: SignalProtocolAddress, identityKey: IdentityKey, direction: IdentityKeyStore.Direction) = true
    override fun getIdentity(address: SignalProtocolAddress) = kv.get(IDENTITIES, address.name)?.let { IdentityKey(it) }

    override fun loadPreKey(preKeyId: Int) = PreKeyRecord(kv.get(PREKEYS, "$preKeyId") ?: throw InvalidKeyIdException("no prekey $preKeyId"))
    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) = kv.put(PREKEYS, "$preKeyId", record.serialize())
    override fun containsPreKey(preKeyId: Int) = kv.get(PREKEYS, "$preKeyId") != null
    override fun removePreKey(preKeyId: Int) = kv.delete(PREKEYS, "$preKeyId")

    override fun loadSignedPreKey(id: Int) = SignedPreKeyRecord(kv.get(SIGNED, "$id") ?: throw InvalidKeyIdException("no signed prekey $id"))
    override fun loadSignedPreKeys() = kv.list(SIGNED).map { SignedPreKeyRecord(it.second) }
    override fun storeSignedPreKey(id: Int, record: SignedPreKeyRecord) = kv.put(SIGNED, "$id", record.serialize())
    override fun containsSignedPreKey(id: Int) = kv.get(SIGNED, "$id") != null
    override fun removeSignedPreKey(id: Int) = kv.delete(SIGNED, "$id")

    override fun loadKyberPreKey(id: Int) = KyberPreKeyRecord(kv.get(KYBER, "$id") ?: throw InvalidKeyIdException("no kyber prekey $id"))
    override fun loadKyberPreKeys() = kv.list(KYBER).map { KyberPreKeyRecord(it.second) }
    override fun storeKyberPreKey(id: Int, record: KyberPreKeyRecord) = kv.put(KYBER, "$id", record.serialize())
    override fun containsKyberPreKey(id: Int) = kv.get(KYBER, "$id") != null

    // Our Kyber key is a last-resort key that stays; refuse a replayed (kyber, signed prekey, base key) triple.
    override fun markKyberPreKeyUsed(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: ECPublicKey) {
        val key = "$kyberPreKeyId:$signedPreKeyId:${baseKey.serialize().toHex()}"
        if (kv.get(KYBER_USED, key) != null) throw ReusedBaseKeyException()
        kv.put(KYBER_USED, key, byteArrayOf(1))
    }

    override fun loadSession(address: SignalProtocolAddress) = kv.get(SESSIONS, address.name)?.let { SessionRecord(it) }
    override fun loadExistingSessions(addresses: List<SignalProtocolAddress>) =
        addresses.map { loadSession(it) ?: throw NoSessionException("no session for ${it.name}") }
    override fun getSubDeviceSessions(name: String) = emptyList<Int>() // one device per account
    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) = kv.put(SESSIONS, address.name, record.serialize())
    override fun containsSession(address: SignalProtocolAddress) = loadSession(address)?.hasSenderChain() == true
    override fun deleteSession(address: SignalProtocolAddress) = kv.delete(SESSIONS, address.name)
    override fun deleteAllSessions(name: String) = kv.delete(SESSIONS, name)

    private companion object {
        const val META = "meta"
        const val IDENTITIES = "identity"
        const val PREKEYS = "prekey"
        const val SIGNED = "signed"
        const val KYBER = "kyber"
        const val KYBER_USED = "kyberUsed"
        const val SESSIONS = "session"
    }
}

fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
