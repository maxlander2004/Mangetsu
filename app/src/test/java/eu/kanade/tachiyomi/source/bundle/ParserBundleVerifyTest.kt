package eu.kanade.tachiyomi.source.bundle

import java.util.Base64
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ParserBundleVerifyTest {

    @Test
    fun verifiesValidEd25519Signature() {
        val seed = ByteArray(32) { (it + 1).toByte() }
        val priv = Ed25519PrivateKeyParameters(seed, 0)
        val pub = priv.generatePublicKey()
        val pubB64 = Base64.getEncoder().encodeToString(pub.encoded)
        val data = "hello bundle".toByteArray()
        val signer = Ed25519Signer()
        signer.init(true, priv)
        signer.update(data, 0, data.size)
        val sig = signer.generateSignature()
        val sigB64 = Base64.getEncoder().encodeToString(sig)
        assertTrue(ParserBundleLoader.verifySignature(data, sigB64, pubB64))
    }

    @Test
    fun rejectsTamperedData() {
        val seed = ByteArray(32) { (it + 1).toByte() }
        val priv = Ed25519PrivateKeyParameters(seed, 0)
        val pub = priv.generatePublicKey()
        val pubB64 = Base64.getEncoder().encodeToString(pub.encoded)
        val data = "hello bundle".toByteArray()
        val signer = Ed25519Signer()
        signer.init(true, priv)
        signer.update(data, 0, data.size)
        val sig = signer.generateSignature()
        val sigB64 = Base64.getEncoder().encodeToString(sig)
        assertFalse(ParserBundleLoader.verifySignature("tampered".toByteArray(), sigB64, pubB64))
    }

    @Test
    fun rejectsWrongPublicKey() {
        val seed = ByteArray(32) { (it + 1).toByte() }
        val priv = Ed25519PrivateKeyParameters(seed, 0)
        val data = "hello bundle".toByteArray()
        val signer = Ed25519Signer()
        signer.init(true, priv)
        signer.update(data, 0, data.size)
        val sig = signer.generateSignature()
        val sigB64 = Base64.getEncoder().encodeToString(sig)
        val otherPub = Ed25519PrivateKeyParameters(ByteArray(32) { (it + 9).toByte() }, 0).generatePublicKey()
        val otherB64 = Base64.getEncoder().encodeToString(otherPub.encoded)
        assertFalse(ParserBundleLoader.verifySignature(data, sigB64, otherB64))
    }
}
