package org.kryptopass.android.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32

/** A normalized icon ready to publish: strict PNG, its hash, and a small preview. */
class NormalizedIcon(val png: ByteArray, val sha256: String, val preview: Bitmap) {
    override fun toString() = "NormalizedIcon(bytes=${png.size})"
}

/**
 * Icon images: a picked picture is decoded and re-encoded as a strict PNG, and a PNG is validated
 * before it is shown. Nothing here touches disk or the network.
 */
object VaultIconAssets {
    private const val TAG = "KryptoPassIcons"
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val ALLOWED_CHUNKS = setOf("IHDR", "IDAT", "IEND", "sRGB", "gAMA", "pHYs")
    private val ANCILLARY_CHUNKS = setOf("sRGB", "gAMA", "pHYs")
    const val MAX_PNG_BYTES = 512 * 1024
    const val MAX_DIMENSION = 256
    const val MAX_INPUT_BYTES = 4 * 1024 * 1024

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * Strict normalized PNG: 8-bit RGB or RGBA, not interlaced, 1 to 256 px, correct CRCs, an
     * allowlist of chunks and one contiguous run of IDAT. Returns width and height.
     */
    fun validatePng(png: ByteArray): Pair<Int, Int> {
        fun fail(reason: String): Nothing = throw IllegalArgumentException("invalid_icon_png_$reason")
        if (png.size < 45 || png.size > MAX_PNG_BYTES) fail("size")
        if (!png.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) fail("signature")
        val buffer = ByteBuffer.wrap(png)
        if (buffer.getInt(8) != 13 || String(png, 12, 4, Charsets.US_ASCII) != "IHDR") fail("ihdr")
        val width = buffer.getInt(16)
        val height = buffer.getInt(20)
        if (width !in 1..MAX_DIMENSION || height !in 1..MAX_DIMENSION) fail("dimensions")
        if (png[24].toInt() != 8 || (png[25].toInt() != 2 && png[25].toInt() != 6) ||
            png[26].toInt() != 0 || png[27].toInt() != 0 || png[28].toInt() != 0
        ) fail("format")
        var offset = 8
        var hasData = false
        var dataClosed = false
        val ancillary = mutableSetOf<String>()
        while (offset < png.size) {
            if (png.size - offset < 12) fail("truncated")
            val length = buffer.getInt(offset).toLong() and 0xffffffffL
            val end = offset + 12L + length
            if (end > png.size) fail("truncated")
            val kind = String(png, offset + 4, 4, Charsets.US_ASCII)
            if (kind !in ALLOWED_CHUNKS) fail("chunk")
            val crc = CRC32().apply { update(png, offset + 4, 4 + length.toInt()) }.value
            if (crc != (buffer.getInt(end.toInt() - 4).toLong() and 0xffffffffL)) fail("crc")
            if ((offset == 8) != (kind == "IHDR")) fail("ihdr_position")
            if (kind == "IDAT") {
                if (dataClosed) fail("idat_split")
                hasData = hasData || length > 0
            } else if (hasData) {
                dataClosed = true
            }
            if (kind in ANCILLARY_CHUNKS && (hasData || !ancillary.add(kind))) fail("ancillary")
            if (kind == "IEND") {
                if (length != 0L || end != png.size.toLong() || !hasData) fail("end")
                return width to height
            }
            offset = end.toInt()
        }
        fail("missing_end")
    }

    /**
     * Producer: reads a picked image (at most 4 MiB), decodes one frame in software, scales it to
     * 256 px at most, copies the pixels into a fresh ARGB_8888 bitmap, encodes PNG and keeps only
     * the allowlisted chunks. The result passes the same strict validator receivers use.
     */
    fun normalize(context: Context, uri: Uri): NormalizedIcon {
        val input = context.contentResolver.openInputStream(uri)?.use { stream ->
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(chunk)
                if (read < 0) break
                buffer.write(chunk, 0, read)
                require(buffer.size() <= MAX_INPUT_BYTES) { "icon_input_size" }
            }
            buffer.toByteArray()
        } ?: throw IllegalArgumentException("icon_input_open")
        require(input.isNotEmpty()) { "icon_input_empty" }
        val decoded = decodeSource(input)
        val copy = Bitmap.createBitmap(decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
        Canvas(copy).drawBitmap(decoded, 0f, 0f, null)
        decoded.recycle()
        val encoded = ByteArrayOutputStream().use { out ->
            require(copy.compress(Bitmap.CompressFormat.PNG, 100, out)) { "icon_encode" }
            out.toByteArray()
        }
        val png = keepAllowedChunks(encoded)
        validatePng(png)
        return NormalizedIcon(png, sha256Hex(png), copy)
    }

    private fun decodeSource(input: ByteArray): Bitmap {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(input))
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            require(!info.isAnimated) { "icon_animated" }
            val width = info.size.width
            val height = info.size.height
            require(width in 1..4096 && height in 1..4096) { "icon_input_dimensions" }
            val scale = minOf(1f, MAX_DIMENSION.toFloat() / maxOf(width, height))
            decoder.setTargetSize(
                maxOf(1, (width * scale).toInt()),
                maxOf(1, (height * scale).toInt()),
            )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
        }
    }

    /** Drops every chunk outside the allowlist (for example an sRGB ICC profile) without touching pixels. */
    private fun keepAllowedChunks(png: ByteArray): ByteArray {
        require(png.size >= 8 && png.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) { "icon_encode" }
        val buffer = ByteBuffer.wrap(png)
        val out = ByteArrayOutputStream(png.size)
        out.write(PNG_SIGNATURE)
        var offset = 8
        val dropped = mutableListOf<String>()
        while (offset + 12 <= png.size) {
            val length = buffer.getInt(offset)
            require(length >= 0 && offset + 12L + length <= png.size) { "icon_encode" }
            val kind = String(png, offset + 4, 4, Charsets.US_ASCII)
            if (kind in ALLOWED_CHUNKS) out.write(png, offset, 12 + length) else dropped += kind
            offset += 12 + length
            if (kind == "IEND") break
        }
        if (dropped.isNotEmpty()) Log.i(TAG, "Icon encoder chunks dropped kinds=${dropped.distinct()}")
        return out.toByteArray()
    }

    /** Display copy of a strictly validated PNG, bounded to [maxPx] on its longer side. */
    fun decodeForDisplay(png: ByteArray, maxPx: Int = 128): Bitmap? {
        validatePng(png)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
        if (bounds.outWidth !in 1..MAX_DIMENSION || bounds.outHeight !in 1..MAX_DIMENSION) return null
        val bitmap = BitmapFactory.decodeByteArray(
            png, 0, png.size,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
        ) ?: return null
        val scale = minOf(1f, maxPx.toFloat() / maxOf(bitmap.width, bitmap.height))
        if (scale >= 1f) return bitmap
        return Bitmap.createScaledBitmap(
            bitmap,
            maxOf(1, (bitmap.width * scale).toInt()),
            maxOf(1, (bitmap.height * scale).toInt()),
            true,
        ).also { if (it !== bitmap) bitmap.recycle() }
    }

    /**
     * Automatic icon resolved locally, without any network request: logins whose first URL points
     * to an IP literal get the server theme icon, as on Desktop. Other entries use their kind icon.
     */
    fun automaticThemeName(entry: LocalVaultEntry): String? {
        if (entry.kind != LocalEntryKind.LOGIN) return null
        val url = entry.urls.firstOrNull() ?: return null
        val uri = try { java.net.URI(url) } catch (_: Exception) { return null }
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        val host = uri.host ?: return null
        val ipv4 = Regex("(?:(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])\\.){3}(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])")
        return if (ipv4.matches(host) || (host.startsWith("[") && host.endsWith("]"))) "network-server" else null
    }
}
