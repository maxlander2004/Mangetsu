package eu.kanade.tachiyomi.source.bundle

import java.util.Base64
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Ed25519VerifierTest {

    // RFC 8032 section 7.1, test vector 1: empty message.
    private val publicKey = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
    private val signature = hex(
        "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
            "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
    )
    private val message = ByteArray(0)

    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `pure Kotlin verifier accepts the RFC 8032 signature`() {
        assertTrue(Ed25519Verifier.verify(message, signature, publicKey))
    }

    @Test
    fun `pure Kotlin verifier rejects a changed message`() {
        assertFalse(Ed25519Verifier.verify("changed".toByteArray(), signature, publicKey))
    }

    @Test
    fun `platform verifier accepts the RFC 8032 signature on JDK 21`() {
        assertTrue(ParserBundleLoader.verifyEd25519Platform(message, signature, publicKey))
    }

    @Test
    fun `both paths accept a real manifest signature`() {
        val sigBase64 = Base64.getEncoder().encodeToString(signature)
        val keyBase64 = Base64.getEncoder().encodeToString(publicKey)
        assertTrue(ParserBundleLoader.verifySignatureWithKey(message, sigBase64, keyBase64, usePlatform = false))
        assertTrue(ParserBundleLoader.verifySignatureWithKey(message, sigBase64, keyBase64, usePlatform = true))
    }

    @Test
    fun `API 26 to 32 fallback path verifies without platform Ed25519`() {
        val sigBase64 = Base64.getEncoder().encodeToString(signature)
        val keyBase64 = Base64.getEncoder().encodeToString(publicKey)
        assertTrue(ParserBundleLoader.verifySignatureWithKey(message, sigBase64, keyBase64, usePlatform = false))
        val tampered = signature.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFalse(
            ParserBundleLoader.verifySignatureWithKey(
                message,
                Base64.getEncoder().encodeToString(tampered),
                keyBase64,
                usePlatform = false,
            ),
        )
    }

    @Test
    fun `both paths reject a tampered signature`() {
        val tampered = signature.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFalse(Ed25519Verifier.verify(message, tampered, publicKey))
        assertFalse(ParserBundleLoader.verifyEd25519Platform(message, tampered, publicKey))
    }
}
