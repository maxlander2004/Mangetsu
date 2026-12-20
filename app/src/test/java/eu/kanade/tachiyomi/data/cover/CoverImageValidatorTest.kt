package eu.kanade.tachiyomi.data.cover

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverImageValidatorTest {

    @Test
    fun jpegSignatureAccepted() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        assertTrue(CoverImageValidator.hasImageSignature(bytes))
    }

    @Test
    fun pngSignatureAccepted() {
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertTrue(CoverImageValidator.hasImageSignature(bytes))
    }

    @Test
    fun webpSignatureAccepted() {
        val bytes = "RIFFxxxxWEBP".toByteArray()
        assertTrue(CoverImageValidator.hasImageSignature(bytes))
    }

    @Test
    fun avifSignatureAccepted() {
        // ISO BMFF: bytes[4..7] == 'ftyp'
        val bytes = byteArrayOf(0x00, 0x00, 0x00, 0x20, 0x66, 0x74, 0x79, 0x70, 0x61, 0x76, 0x69, 0x66)
        assertTrue(CoverImageValidator.hasImageSignature(bytes))
    }

    @Test
    fun htmlRejected() {
        val bytes = "<!DOCTYPE html><html>".toByteArray()
        assertFalse(CoverImageValidator.hasImageSignature(bytes))
        assertTrue(CoverImageValidator.looksLikeHtml(bytes))
    }

    @Test
    fun octetStreamAcceptedBySignature() {
        // A valid JPEG served as application/octet-stream still has a valid signature.
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(100)
        assertTrue(CoverImageValidator.hasImageSignature(bytes))
    }
}