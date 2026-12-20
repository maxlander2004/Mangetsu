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
        // AVIF/HEIF: ISO BMFF, bytes[4..7] == 'ftyp'
        if (bytes.size >= 12 && bytes[4].toInt() == 0x66 && bytes[5].toInt() == 0x74 &&
            bytes[6].toInt() == 0x79 && bytes[7].toInt() == 0x70
        ) return true
        // BMP
        if (b0 == 0x42 && b1 == 0x4D) return true
        return false
    }

    fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Cheap validation for a stored cover file (used by self-healing). */
    fun isValidStoredCover(bytes: ByteArray, width: Int, height: Int): Boolean {
        if (bytes.size < 1024) return false
        if (width <= 0 || height <= 0) return false
        if (width < 150 || height < 200) return false
        val aspect = width.toDouble() / height.toDouble()
        if (aspect < 0.4 || aspect > 1.0) return false
        if (looksLikeHtml(bytes)) return false
        if (!hasImageSignature(bytes)) return false
        return true
    }

    /** Validates a stored cover file on disk. */
    fun isValidCover(file: java.io.File): Boolean {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return false
        if (bytes.size < 1024) return false
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        return isValidStoredCover(bytes, bounds.outWidth, bounds.outHeight)
    }
}
