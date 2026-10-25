package org.kryptopass.android.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/** Host rules shared with Desktop (`entry_icon.rs`: `favicon_for_url`, `valid_favicon_host`). */
object FaviconRules {
    private val RESERVED_SUFFIXES = setOf("localhost", "local", "internal", "test", "invalid", "example", "onion")
    private val RESERVED_HOSTS = setOf("example.com", "example.net", "example.org")

    fun validHost(host: String): Boolean {
        if (host.length > 253 || '.' !in host || host != host.lowercase()) return false
        val labels = host.split('.')
        val last = labels.last()
        if (last in RESERVED_SUFFIXES || host in RESERVED_HOSTS || last.length < 2 || !last.all { it in 'a'..'z' }) return false
        return labels.all { label ->
            label.isNotEmpty() && label.length <= 63 && !label.startsWith('-') && !label.endsWith('-') &&
                label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
        }
    }

    /** Host whose favicon an entry shows when its icon is automatic; null for IPs, ports, other schemes. */
    fun hostForUrl(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val uri = try { URI(value.trim()) } catch (_: Exception) { return null }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port != -1 && uri.port != defaultPort) return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        return host.takeIf(::validHost)
    }
}

/** The "Mostrar logos de los sitios" setting. Default on. */
object FaviconPreferences {
    private const val PREFS = "kp_display_prefs"
    private const val KEY = "show_site_logos"
    private var state by mutableStateOf<Boolean?>(null)

    fun isEnabled(context: Context): Boolean {
        state?.let { return it }
        val stored = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)
        state = stored
        return stored
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, enabled).apply()
        state = enabled
    }
}

/**
 * Site logos fetched by the phone itself, like Desktop's favicon service. The page's declared icons
 * and /favicon.ico compete by decoded size, so the best one wins instead of the first hit. Nothing
 * travels through Sync. Memory LRU + private on-disk PNGs named by a SHA-256 of the host; failures
 * are retried after 60 s with backoff up to 4 h; at most 4 downloads run at once and each host is
 * fetched once at a time.
 */
object Favicons {
    private const val MAX_SIDE = 128
    // A multi-size /favicon.ico is usually at least 48 px. Rank it with the declared icons so a
    // good ICO is not ignored just because the page lists three tiny PNGs.
    private const val FAVICON_ICO_DECLARED = 64
    private const val MAX_ICON_BYTES = 1024 * 1024
    private const val MAX_PAGE_BYTES = 256 * 1024
    private const val TIMEOUT_MS = 5_000
    private const val MAX_REDIRECTS = 3
    private const val MAX_FILES = 500
    private const val MAX_AGE_MS = 30L * 24 * 3600 * 1000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val memory = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private class Failure(val count: Int, val retryAtMillis: Long)
    private val failures = ConcurrentHashMap<String, Failure>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val executor = Executors.newFixedThreadPool(4) { r -> Thread(r, "favicons").apply { isDaemon = true } }

    /** Read by the UI so badges recompose when a logo arrives or the cache is cleared. */
    private var revision by mutableIntStateOf(0)

    /** The app sets this from its network privacy policy; false means no download is attempted. */
    @Volatile var networkAllowed: () -> Boolean = { true }

    /** The logo for [host] if it is already loaded; reads [revision] so callers recompose. */
    fun cached(context: Context, host: String): Bitmap? {
        revision // snapshot read
        if (!FaviconPreferences.isEnabled(context)) return null
        return synchronized(memory) { memory.get(host) }
    }

    /** Starts loading [host]'s logo in the background when it is useful; never blocks the caller. */
    fun request(context: Context, host: String) {
        if (!FaviconPreferences.isEnabled(context) || !FaviconRules.validHost(host)) return
        if (synchronized(memory) { memory.get(host) } != null) return
        failures[host]?.let { if (System.currentTimeMillis() < it.retryAtMillis) return }
        if (!inFlight.add(host)) return
        val app = context.applicationContext
        executor.execute {
            try {
                load(app, host)
            } catch (_: Throwable) {
                recordFailure(host)
            } finally {
                inFlight.remove(host)
            }
        }
    }

    /** Removes every downloaded logo from memory and disk. */
    fun clear(context: Context) {
        synchronized(memory) { memory.evictAll() }
        failures.clear()
        directory(context).listFiles()?.filter { it.name != ".v3" }?.forEach { it.delete() }
        revision++
    }

    private class Candidate(val url: URL, val declared: Int, val touch: Boolean)
    private class Decoded(val bitmap: Bitmap, val side: Int, val touch: Boolean)

    private fun load(context: Context, host: String) {
        readDisk(context, host)?.let { publish(host, it); return }
        if (!networkAllowed()) return
        val deadline = System.currentTimeMillis() + 4L * TIMEOUT_MS
        // The page declares the real icons (with sizes); /favicon.ico is only one more candidate.
        val page = download("https://$host/", MAX_PAGE_BYTES, deadline)
        val declared = page?.let { candidates(String(it.first, Charsets.UTF_8), it.second) }.orEmpty()
        val fallback = runCatching { Candidate(URL("https://$host/favicon.ico"), FAVICON_ICO_DECLARED, false) }.getOrNull()
        val ranked = (declared + listOfNotNull(fallback)).distinctBy { it.url.toString() }
            .sortedWith(compareByDescending<Candidate> { it.declared }.thenBy { it.touch })
        val chosen = ranked.take(3).toMutableList()
        // Always keep one regular (transparent) candidate in the set when any exists.
        if (chosen.none { !it.touch }) ranked.firstOrNull { !it.touch }?.let { chosen[chosen.lastIndex] = it }
        val decoded = ArrayList<Decoded>()
        for (candidate in chosen) {
            val body = download(candidate.url.toString(), MAX_ICON_BYTES, deadline) ?: continue
            decode(body.first)?.let { decoded += Decoded(it.first, it.second, candidate.touch) }
        }
        val best = pick(decoded)
        if (best == null) { recordFailure(host); return }
        writeDisk(context, host, best)
        failures.remove(host)
        publish(host, best)
    }

    /** Largest decoded regular icon; an opaque touch icon only replaces a genuinely tiny one. */
    private fun pick(all: List<Decoded>): Bitmap? {
        val regular = all.filter { !it.touch }.maxByOrNull { it.side }
        val touch = all.filter { it.touch }.maxByOrNull { it.side }
        val winner = when {
            regular == null -> touch
            touch == null -> regular
            // A 32 px regular icon is already usable and keeps its transparency; only 16 px or
            // smaller regular icons lose to a much larger (usually opaque) touch icon.
            regular.side < 32 && touch.side >= 2 * regular.side -> touch
            else -> regular
        }
        return winner?.bitmap
    }

    private fun publish(host: String, bitmap: Bitmap) {
        synchronized(memory) { memory.put(host, bitmap) }
        revision++
    }

    private fun recordFailure(host: String) {
        val count = (failures[host]?.count ?: 0) + 1
        val delay = minOf(60_000L shl minOf(count - 1, 8), 4L * 3600 * 1000)
        failures[host] = Failure(count, System.currentTimeMillis() + delay)
    }

    private fun validUrl(url: URL): Boolean =
        url.protocol == "https" && url.userInfo == null && (url.port == -1 || url.port == 443) &&
            FaviconRules.validHost(url.host.lowercase())

    /** Body and final URL of a 2xx answer within [maxBytes]; same-scheme redirects only, no cookies. */
    private fun download(start: String, maxBytes: Int, deadline: Long): Pair<ByteArray, URL>? {
        var current = try { URL(start) } catch (_: Exception) { return null }
        repeat(MAX_REDIRECTS + 1) {
            if (!validUrl(current) || System.currentTimeMillis() >= deadline) return null
            val connection = current.openConnection() as? HttpsURLConnection ?: return null
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept", "image/*,text/html;q=0.8,*/*;q=0.5")
                val code = connection.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location") ?: return null
                    current = try { URL(current, location) } catch (_: Exception) { return null }
                    return@repeat
                }
                if (code !in 200..299) return null
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                connection.inputStream.use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        if (out.size() > maxBytes) return null
                    }
                }
                return out.toByteArray() to current
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    private val TAG = Regex("<link\\b[^>]*>|<base\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val ATTRIBUTE = Regex("(\\w[\\w:.-]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")

    /** Every icon link of the page with its declared size; SVG and invalid URLs are skipped. */
    private fun candidates(html: String, page: URL): List<Candidate> {
        var base = page
        val found = ArrayList<Candidate>()
        for (match in TAG.findAll(html)) {
            val element = match.value
            val attributes = HashMap<String, String>()
            for (a in ATTRIBUTE.findAll(element)) {
                val value = a.groups[2]?.value ?: a.groups[3]?.value ?: a.groups[4]?.value ?: ""
                attributes[a.groupValues[1].lowercase()] = value.trim()
            }
            val href = attributes["href"].orEmpty()
            if (href.isEmpty()) continue
            if (element.startsWith("<base", ignoreCase = true)) {
                runCatching { URL(page, href) }.getOrNull()?.takeIf(::validUrl)?.let { base = it }
                continue
            }
            val rel = attributes["rel"].orEmpty().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val touch = "apple-touch-icon" in rel || "apple-touch-icon-precomposed" in rel
            if (!touch && "icon" !in rel) continue
            if (attributes["type"].orEmpty().contains("svg", ignoreCase = true)) continue
            val resolved = runCatching { URL(base, href) }.getOrNull() ?: continue
            if (!validUrl(resolved) || resolved.path.endsWith(".svg", ignoreCase = true)) continue
            found += Candidate(resolved, declaredSide(attributes["sizes"].orEmpty(), touch), touch)
        }
        return found
    }

    /** Largest side in a `sizes` attribute ("32x32 64x64", "any"); touch icons default to 180, others unknown. */
    private fun declaredSide(sizes: String, touch: Boolean): Int {
        var best = 0
        for (token in sizes.lowercase().split(Regex("\\s+"))) {
            if (token == "any") best = maxOf(best, 256)
            else Regex("(\\d{1,4})x(\\d{1,4})").matchEntire(token)?.let {
                best = maxOf(best, it.groupValues[1].toInt(), it.groupValues[2].toInt())
            }
        }
        return if (best == 0 && touch) 180 else best
    }

    /** Decoded bitmap at its own size (only reduced above 128 px, never enlarged) and its original largest side. */
    private fun decode(bytes: ByteArray): Pair<Bitmap, Int>? {
        // Prefer the largest PNG frame explicitly; if it is not decodable, let the platform ICO
        // decoder choose (it already selects the largest embedded frame, including BMP entries).
        largestIcoFrame(bytes)?.let { frame -> decodeImage(frame)?.let { return it } }
        return decodeImage(bytes)
    }

    private fun decodeImage(bytes: ByteArray): Pair<Bitmap, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return null
        var sample = 1
        while (w / (sample * 2) >= MAX_SIDE && h / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val side = maxOf(w, h)
        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= MAX_SIDE) return decoded to side
        val scale = MAX_SIDE.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            decoded, maxOf(1, (decoded.width * scale).toInt()), maxOf(1, (decoded.height * scale).toInt()), true,
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled to side
    }

    /**
     * For an ICO file, the bytes of its largest embedded PNG frame so the decoder cannot pick a small
     * one; null for other formats or when the largest frame is a BMP. The platform ICO decoder
     * already selects the largest frame, so the whole file remains a valid fallback for BMP entries.
     */
    private fun largestIcoFrame(b: ByteArray): ByteArray? {
        if (b.size < 22 || b[0].toInt() != 0 || b[1].toInt() != 0 || b[2].toInt() != 1 || b[3].toInt() != 0) return null
        fun u8(i: Int) = b[i].toInt() and 0xFF
        fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        fun u32(i: Int) = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
        val count = u16(4)
        var bestSide = -1
        var bestOffset = 0
        var bestSize = 0
        for (i in 0 until minOf(count, 64)) {
            val entry = 6 + i * 16
            if (entry + 16 > b.size) break
            val side = maxOf(u8(entry).let { if (it == 0) 256 else it }, u8(entry + 1).let { if (it == 0) 256 else it })
            val size = u32(entry + 8)
            val offset = u32(entry + 12)
            if (side > bestSide && offset + size <= b.size && size > 0) {
                bestSide = side; bestOffset = offset.toInt(); bestSize = size.toInt()
            }
        }
        if (bestSide < 0) return null
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        if (bestSize < 4 || !png.indices.all { b[bestOffset + it] == png[it] }) return null
        return b.copyOfRange(bestOffset, bestOffset + bestSize)
    }

    private val versionChecked = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The cache folder; files from older versions (64 px or pre-quality-selection) are deleted once. */
    private fun directory(context: Context): File {
        val dir = File(context.noBackupFilesDir, "favicons")
        if (versionChecked.compareAndSet(false, true)) {
            val marker = File(dir, ".v3")
            if (!marker.exists()) {
                dir.listFiles()?.forEach { it.delete() }
                if (dir.isDirectory || dir.mkdirs()) runCatching { marker.createNewFile() }
            }
        }
        return dir
    }

    private fun file(context: Context, host: String): File {
        val name = MessageDigest.getInstance("SHA-256").digest(("kp-favicon-v3\u0000" + host).toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(directory(context), "$name.png")
    }

    private fun readDisk(context: Context, host: String): Bitmap? {
        val f = file(context, host)
        if (!f.isFile) return null
        if (System.currentTimeMillis() - f.lastModified() > MAX_AGE_MS || f.length() > 512 * 1024) { f.delete(); return null }
        return BitmapFactory.decodeFile(f.path) ?: run { f.delete(); null }
    }

    private fun writeDisk(context: Context, host: String, bitmap: Bitmap) {
        val dir = directory(context)
        if (!dir.isDirectory && !dir.mkdirs()) return
        dir.listFiles()?.filter { !it.name.startsWith(".") }?.takeIf { it.size >= MAX_FILES }?.let { files ->
            files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES + 50).forEach { it.delete() }
        }
        val target = file(context, host)
        val temp = File(dir, target.name + ".tmp")
        try {
            temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!temp.renameTo(target)) temp.delete()
        } catch (_: Exception) { temp.delete() }
    }
}
