package org.kryptopass.android.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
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
 * Site logos fetched by the phone itself, like Desktop's favicon service. Nothing travels through
 * Sync. Memory LRU + private on-disk PNGs named by a SHA-256 of the host; failures are retried after
 * 60 s with backoff up to 4 h; at most 4 downloads run at once and each host is fetched once at a time.
 */
object Favicons {
    private const val SIZE = 64
    private const val MAX_ICON_BYTES = 1024 * 1024
    private const val MAX_PAGE_BYTES = 256 * 1024
    private const val TIMEOUT_MS = 5_000
    private const val MAX_REDIRECTS = 3
    private const val MAX_FILES = 500
    private const val MAX_AGE_MS = 30L * 24 * 3600 * 1000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val memory = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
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
        File(context.applicationContext.noBackupFilesDir, "favicons").listFiles()?.forEach { it.delete() }
        revision++
    }

    private fun load(context: Context, host: String) {
        readDisk(context, host)?.let { publish(host, it); return }
        if (!networkAllowed()) return
        val deadline = System.currentTimeMillis() + 2L * TIMEOUT_MS
        var bitmap = download("https://$host/favicon.ico", MAX_ICON_BYTES, deadline)?.let { decode(it.first) }
        if (bitmap == null) {
            val page = download("https://$host/", MAX_PAGE_BYTES, deadline)
            val icon = page?.let { siteIcon(String(it.first, Charsets.UTF_8), it.second) }
            bitmap = icon?.let { download(it.toString(), MAX_ICON_BYTES, deadline) }?.let { decode(it.first) }
        }
        if (bitmap == null) { recordFailure(host); return }
        writeDisk(context, host, bitmap)
        failures.remove(host)
        publish(host, bitmap)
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

    /** The page's icon link like Desktop: regular icons win, touch icons only stand in. */
    private fun siteIcon(html: String, page: URL): URL? {
        var base = page
        var touch: URL? = null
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
            val apple = "apple-touch-icon" in rel || "apple-touch-icon-precomposed" in rel
            if (!apple && "icon" !in rel) continue
            val resolved = runCatching { URL(base, href) }.getOrNull() ?: continue
            if (!validUrl(resolved) || resolved.path.endsWith(".svg", ignoreCase = true)) continue
            if (!apple) return resolved
            if (touch == null) touch = resolved
        }
        return touch
    }

    /** Decodes within sane bounds and fits the image into a transparent 64 px square. */
    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return null
        var sample = 1
        while (w / (sample * 2) >= SIZE && h / (sample * 2) >= SIZE) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val scale = SIZE.toFloat() / maxOf(decoded.width, decoded.height)
        val tw = maxOf(1, (decoded.width * scale).toInt())
        val th = maxOf(1, (decoded.height * scale).toInt())
        val scaled = Bitmap.createScaledBitmap(decoded, tw, th, true)
        val result = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(result).drawBitmap(scaled, ((SIZE - tw) / 2).toFloat(), ((SIZE - th) / 2).toFloat(), null)
        if (scaled !== decoded) decoded.recycle()
        if (scaled !== result) scaled.recycle()
        return result
    }

    private fun directory(context: Context) = File(context.noBackupFilesDir, "favicons")

    private fun file(context: Context, host: String): File {
        val name = MessageDigest.getInstance("SHA-256").digest(("kp-favicon\u0000" + host).toByteArray())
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
        dir.listFiles()?.takeIf { it.size >= MAX_FILES }?.let { files ->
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
