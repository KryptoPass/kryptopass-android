package org.kryptopass.android.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import android.util.Log
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.CRC32

/** A normalized icon ready to publish: strict PNG, its hash, and a small preview. */
class NormalizedIcon(val png: ByteArray, val sha256: String, val preview: Bitmap) {
    override fun toString() = "NormalizedIcon(bytes=${png.size})"
}

/**
 * Content-addressed icon images shared through the Sync ledger (`org.kryptopass.vault-asset.v1`).
 * Only the producer decodes arbitrary formats and re-encodes; received PNGs are validated
 * strictly and never re-encoded, since that would change their hash. Nothing here touches disk
 * or the network.
 */
object VaultIconAssets {
    private const val TAG = "KryptoPassIcons"
    private const val FORMAT = "org.kryptopass.vault-asset.v1"
    private val ID_DOMAIN = "org.kryptopass.vault-asset-id.v1\u0000".toByteArray(Charsets.US_ASCII)
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val ALLOWED_CHUNKS = setOf("IHDR", "IDAT", "IEND", "sRGB", "gAMA", "pHYs")
    private val ANCILLARY_CHUNKS = setOf("sRGB", "gAMA", "pHYs")
    const val MAX_PNG_BYTES = 512 * 1024
    const val MAX_ASSET_BYTES = 768 * 1024
    const val MAX_DIMENSION = 256
    const val MAX_INPUT_BYTES = 4 * 1024 * 1024
    const val MAX_LEDGER_ASSETS = 512
    const val MAX_LEDGER_ASSET_CIPHERTEXT_BYTES = 16L * 1024 * 1024

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Ledger record ID of the asset with this hash in this vault, marked as UUID version 8. */
    fun assetRecordId(vaultId: ByteString, sha256Hex: String): ByteString {
        require(vaultId.size == 16 && LocalVaultEntryCodec.validSha256(sha256Hex))
        val sha = ByteArray(32) { sha256Hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val digest = MessageDigest.getInstance("SHA-256").run {
            update(ID_DOMAIN)
            update(vaultId.toByteArray())
            update(sha)
            digest()
        }
        val id = digest.copyOf(16)
        id[6] = ((id[6].toInt() and 0x0f) or 0x80).toByte()
        id[8] = ((id[8].toInt() and 0x3f) or 0x80).toByte()
        return id.toByteString()
    }

    /** Entries are UUID version 4; assets are version 8, recognizable without decrypting. */
    fun isAssetRecordId(recordId: ByteString): Boolean =
        recordId.size == 16 && (recordId[6].toInt() and 0xf0) == 0x80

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

    /** Asset plaintext for a strictly valid PNG. */
    fun encode(png: ByteArray): ByteArray {
        val (width, height) = validatePng(png)
        val text = StringWriter()
        JsonWriter(text).use { out ->
            out.beginObject()
            out.name("format").value(FORMAT)
            out.name("sha256").value(sha256Hex(png))
            out.name("mediaType").value(LocalVaultEntryCodec.ICON_MEDIA_TYPE_PNG)
            out.name("width").value(width.toLong())
            out.name("height").value(height.toLong())
            out.name("data").value(Base64.encodeToString(png, Base64.NO_WRAP))
            out.endObject()
        }
        val encoded = text.toString().toByteArray(Charsets.UTF_8)
        require(encoded.size <= MAX_ASSET_BYTES) { "vault_asset_size" }
        return encoded
    }

    /** Validates an asset plaintext against the hash its record ID was derived from. */
    fun decode(bytes: ByteArray, expectedSha256: String): ByteArray {
        require(bytes.size in 1..MAX_ASSET_BYTES) { "vault_asset_size" }
        val text = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
        val values = HashMap<String, String>()
        JsonReader(StringReader(text)).use { input ->
            input.isLenient = false
            input.beginObject()
            while (input.hasNext()) {
                val name = input.nextName()
                require(name !in values && values.size < 6) { "vault_asset_keys" }
                values[name] = when (name) {
                    "format", "sha256", "mediaType", "data" -> {
                        require(input.peek() == JsonToken.STRING) { "vault_asset_type" }
                        input.nextString()
                    }
                    "width", "height" -> {
                        require(input.peek() == JsonToken.NUMBER) { "vault_asset_type" }
                        input.nextString().also { require(it.matches(Regex("[1-9][0-9]{0,2}"))) }
                    }
                    else -> throw IllegalArgumentException("vault_asset_keys")
                }
            }
            input.endObject()
            require(input.peek() == JsonToken.END_DOCUMENT)
        }
        require(values.size == 6) { "vault_asset_keys" }
        require(values["format"] == FORMAT && values["mediaType"] == LocalVaultEntryCodec.ICON_MEDIA_TYPE_PNG) {
            "vault_asset_format"
        }
        require(values["sha256"] == expectedSha256) { "vault_asset_hash" }
        val data = values.getValue("data")
        val png = Base64.decode(data, Base64.NO_WRAP)
        // Only the canonical padded form is accepted.
        require(Base64.encodeToString(png, Base64.NO_WRAP) == data) { "vault_asset_base64" }
        require(sha256Hex(png) == expectedSha256) { "vault_asset_hash" }
        val (width, height) = validatePng(png)
        require(values["width"] == width.toString() && values["height"] == height.toString()) {
            "vault_asset_dimensions"
        }
        return png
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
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
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(input, 0, input.size, bounds)
        require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096) { "icon_input_dimensions" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_DIMENSION) sample *= 2
        val sampled = BitmapFactory.decodeByteArray(
            input, 0, input.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        ) ?: throw IllegalArgumentException("icon_decode")
        val scale = minOf(1f, MAX_DIMENSION.toFloat() / maxOf(sampled.width, sampled.height))
        if (scale >= 1f) return sampled
        return Bitmap.createScaledBitmap(
            sampled,
            maxOf(1, (sampled.width * scale).toInt()),
            maxOf(1, (sampled.height * scale).toInt()),
            true,
        ).also { if (it !== sampled) sampled.recycle() }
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
