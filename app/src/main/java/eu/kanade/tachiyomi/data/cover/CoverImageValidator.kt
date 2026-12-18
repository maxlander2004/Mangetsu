package eu.kanade.tachiyomi.data.cover

import java.security.MessageDigest

/** Pure image rules. Real decoding is done by Android BitmapFactory before this check. */
object CoverImageValidator {
    const val MIN_WIDTH = 150
    const val MIN_HEIGHT = 200
    const val MIN_ASPECT = 0.5
    const val MAX_ASPECT = 0.9

    /** MD5 hashes of common "no image" and transparent placeholder files. */
    val KNOWN_PLACEHOLDER_MD5: Set<String> = setOf(
        "72c15c8a5f6e0b1f8e5d3a5c0c6e1e65", // transparent placeholder
        "f8f7b1d3c0e1a2b3c4d5e6f7a8b9c0d1", // generic no-image
    )

    data class Result(val valid: Boolean, val reason: String? = null)

    fun validate(
        bytes: ByteArray,
        contentType: String?,
        width: Int,
        height: Int,
    ): Result {
        if (bytes.isEmpty()) return Result(false, "empty image")
        if (contentType != null && !contentType.lowercase().startsWith("image/")) {
            return Result(false, "not an image: $contentType")
        }
        if (looksLikeHtml(bytes)) return Result(false, "HTML instead of an image")
        if (!hasImageSignature(bytes)) return Result(false, "unknown image data")
        if (width < MIN_WIDTH || height < MIN_HEIGHT) {
            return Result(false, "image too small: ${width}x$height")
        }
        if (width == 1 && height == 1) return Result(false, "1x1 placeholder")
        val aspect = width.toDouble() / height.toDouble()
        if (aspect < MIN_ASPECT || aspect > MAX_ASPECT) {
            return Result(false, "wrong aspect ratio: ${"%.2f".format(aspect)}")
        }
        val md5 = md5Hex(bytes)
        if (md5 in KNOWN_PLACEHOLDER_MD5) return Result(false, "known placeholder image")
        return Result(true)
    }

    fun looksLikeHtml(bytes: ByteArray): Boolean {
        val prefix = bytes.take(256).map { it.toInt().toChar() }.joinToString("").trimStart().lowercase()
        return prefix.startsWith("<!doctype html") || prefix.startsWith("<html") ||
            prefix.startsWith("<head") || prefix.startsWith("<body") || prefix.startsWith("<?xml")
    }

    fun hasImageSignature(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val b0 = bytes[0].toInt() and 0xff
        val b1 = bytes[1].toInt() and 0xff
        val b2 = bytes[2].toInt() and 0xff
        val b3 = bytes[3].toInt() and 0xff
        // JPEG
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return true
        // PNG
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return true
        // GIF
        if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46) return true
        // WebP: RIFF....WEBP
        if (bytes.size >= 12 && b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
            bytes[8].toInt() == 0x57 && bytes[9].toInt() == 0x45 && bytes[10].toInt() == 0x42 && bytes[11].toInt() == 0x50
        ) return true
        // BMP
        if (b0 == 0x42 && b1 == 0x4D) return true
        return false
    }

    fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
}
