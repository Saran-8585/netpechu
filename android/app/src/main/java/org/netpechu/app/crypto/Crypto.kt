package org.netpechu.app.crypto

import org.json.JSONArray
import org.json.JSONObject
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.util.KeyHelper
import java.util.Base64

private fun ByteArray.b64(): String = Base64.getEncoder().encodeToString(this)
private fun String.unb64(): ByteArray = Base64.getDecoder().decode(this)

/** Signal Protocol operations for one account. Each peer is addressed by its server account id, device 1. */
class Crypto(val store: SignalStore) {

    private fun address(accountId: String) = SignalProtocolAddress(accountId, 1)

    /** First run: identity, signed prekey, Kyber last-resort key. Returns the PUT /v1/keys body. */
    fun createIdentity(oneTimeCount: Int = 100): JSONObject {
        store.initIdentity(IdentityKeyPair.generate(), KeyHelper.generateRegistrationId(false))
        val identity = store.identityKeyPair
        val now = System.currentTimeMillis()

        val signed = ECKeyPair.generate()
        val signedRecord = SignedPreKeyRecord(1, now, signed, identity.privateKey.calculateSignature(signed.publicKey.serialize()))
        store.storeSignedPreKey(1, signedRecord)

        val kyber = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val kyberRecord = KyberPreKeyRecord(1, now, kyber, identity.privateKey.calculateSignature(kyber.publicKey.serialize()))
        store.storeKyberPreKey(1, kyberRecord)

        return JSONObject()
            .put("identityKey", identity.publicKey.serialize().b64())
            .put("registrationId", store.localRegistrationId)
            .put("signedPreKey", JSONObject().put("keyId", 1).put("publicKey", signed.publicKey.serialize().b64()).put("signature", signedRecord.signature.b64()))
            .put("kyberPreKey", JSONObject().put("keyId", 1).put("publicKey", kyber.publicKey.serialize().b64()).put("signature", kyberRecord.signature.b64()))
            .put("oneTimePreKeys", newOneTimePreKeys(oneTimeCount))
    }

    /** Re-sends the stored identity and long-lived prekeys plus fresh one-time prekeys (refill, or after restoring a backup). */
    fun keysUpload(oneTimeCount: Int): JSONObject {
        val identity = store.identityKeyPair
        val signed = store.loadSignedPreKey(1)
        val kyber = store.loadKyberPreKey(1)
        return JSONObject()
            .put("identityKey", identity.publicKey.serialize().b64())
            .put("registrationId", store.localRegistrationId)
            .put("signedPreKey", JSONObject().put("keyId", 1).put("publicKey", signed.keyPair.publicKey.serialize().b64()).put("signature", signed.signature.b64()))
            .put("kyberPreKey", JSONObject().put("keyId", 1).put("publicKey", kyber.keyPair.publicKey.serialize().b64()).put("signature", kyber.signature.b64()))
            .put("oneTimePreKeys", newOneTimePreKeys(oneTimeCount))
    }

    private fun newOneTimePreKeys(count: Int): JSONArray {
        val first = store.nextPreKeyId(count)
        val out = JSONArray()
        for (id in first until first + count) {
            val pair = ECKeyPair.generate()
            store.storePreKey(id, PreKeyRecord(id, pair))
            out.put(JSONObject().put("keyId", id).put("publicKey", pair.publicKey.serialize().b64()))
        }
        return out
    }

    fun hasSession(accountId: String) = store.containsSession(address(accountId))

    /** Starts a session from a GET /v1/keys/:username bundle. */
    fun startSession(bundle: JSONObject) {
        val spk = bundle.getJSONObject("signedPreKey")
        val kpk = bundle.getJSONObject("kyberPreKey")
        val otk = bundle.optJSONObject("oneTimePreKey")
        val pre = PreKeyBundle(
            bundle.getInt("registrationId"), 1,
            otk?.getInt("keyId") ?: PreKeyBundle.NULL_PRE_KEY_ID,
            otk?.let { ECPublicKey(it.getString("publicKey").unb64()) },
            spk.getInt("keyId"), ECPublicKey(spk.getString("publicKey").unb64()), spk.getString("signature").unb64(),
            IdentityKey(bundle.getString("identityKey").unb64()),
            kpk.getInt("keyId"), KEMPublicKey(kpk.getString("publicKey").unb64()), kpk.getString("signature").unb64(),
        )
        SessionBuilder(store, store, store, store, address(bundle.getString("accountId")), SELF).process(pre)
    }

    private fun cipher(accountId: String) = SessionCipher(store, store, store, store, store, SELF, address(accountId))

    /** Envelope = 1 type byte + libsignal ciphertext. */
    fun encrypt(accountId: String, plaintext: ByteArray): ByteArray {
        val msg = cipher(accountId).encrypt(plaintext)
        return byteArrayOf(msg.type.toByte()) + msg.serialize()
    }

    fun decrypt(accountId: String, envelope: ByteArray): ByteArray {
        val body = envelope.copyOfRange(1, envelope.size)
        return when (envelope[0].toInt()) {
            CiphertextMessage.PREKEY_TYPE -> cipher(accountId).decrypt(PreKeySignalMessage(body))
            CiphertextMessage.WHISPER_TYPE -> cipher(accountId).decrypt(SignalMessage(body))
            else -> throw IllegalArgumentException("unknown envelope type ${envelope[0]}")
        }
    }

    /** Safety code shared by both people: 60 digits plus scannable bytes (base64 for the QR). */
    fun safetyCode(myAccountId: String, theirAccountId: String): Pair<String, String>? {
        val theirs = store.getIdentity(address(theirAccountId)) ?: return null
        val fp = NumericFingerprintGenerator(5200).createFor(
            2, myAccountId.toByteArray(), store.identityKeyPair.publicKey, theirAccountId.toByteArray(), theirs,
        )
        return fp.displayableFingerprint.displayText to fp.scannableFingerprint.serialized.b64()
    }

    /** True when the scanned QR (from the other phone) matches our view of both keys. */
    fun scannedMatches(myAccountId: String, theirAccountId: String, scanned: String): Boolean {
        val theirs = store.getIdentity(address(theirAccountId)) ?: return false
        val fp = NumericFingerprintGenerator(5200).createFor(
            2, myAccountId.toByteArray(), store.identityKeyPair.publicKey, theirAccountId.toByteArray(), theirs,
        )
        return runCatching { fp.scannableFingerprint.compareTo(scanned.unb64()) }.getOrDefault(false)
    }
}

private val SELF = SignalProtocolAddress("self", 1)
