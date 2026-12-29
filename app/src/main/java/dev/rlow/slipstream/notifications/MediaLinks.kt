package dev.rlow.slipstream.notifications

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

object MediaLinks {
    const val MAX_BYTES = 4 * 1024 * 1024
    private val link = Regex("""https://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private val tag = Regex("""<meta\s[^>]{1,4096}>""", RegexOption.IGNORE_CASE)
    private val attribute = Regex("""(property|name|content)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val giphyHost = Regex("""media\d*\.giphy\.com""")
    private val imageExtensions = listOf(".gif", ".png", ".jpg", ".jpeg", ".webp")

    fun find(text: String): String? = link.findAll(text).map { it.value.trimEnd('.', ',', ')', '!', ']') }
        .firstOrNull { accepted(it) != null }

    fun isMedia(value: String): Boolean = accepted(value)?.let { !isPage(it) } == true

    private fun isPage(uri: URI): Boolean = when (uri.host) {
        "tenor.com", "www.tenor.com" -> uri.rawPath.startsWith("/view/")
        "giphy.com", "www.giphy.com", "klipy.com", "www.klipy.com" -> uri.rawPath.startsWith("/gifs/")
        else -> false
    }

    private fun accepted(value: String): URI? {
        if (value.length !in 12..2048) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        if (uri.scheme != "https" || uri.rawAuthority != host || uri.rawFragment != null) return null
        val path = uri.rawPath
        if (uri.normalize() != uri || path.contains("//") || uri.path.split('/').any { it == ".." || it == "." }) return null
        if (isPage(uri)) return uri
        if (imageExtensions.none { path.endsWith(it, true) }) return null
        return when (host) {
            "cdn.discordapp.com", "media.discordapp.net" -> uri.takeIf {
                path.startsWith("/attachments/") || path.startsWith("/emojis/")
            }
            "media.tenor.com", "media1.tenor.com", "tenor.com", "media.klipy.com",
            "static.klipy.com", "i.giphy.com", "i.imgur.com" -> uri
            else -> uri.takeIf { giphyHost.matches(host) }
        }
    }

    internal fun previewUrl(html: String): String? {
        var fallback: String? = null
        for (match in tag.findAll(html)) {
            val attrs = attribute.findAll(match.value).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
            val type = attrs["property"] ?: attrs["name"]
            if (type != "og:image" && type != "og:image:secure_url" && type != "twitter:image") continue
            val value = attrs["content"]?.replace("&amp;", "&") ?: continue
            if (!isMedia(value)) continue
            if (type != "twitter:image") return value
            fallback = value
        }
        return fallback
    }

    fun fetch(value: String): ByteArray? {
        var uri = accepted(value) ?: return null
        repeat(4) {
            if (Thread.currentThread().isInterrupted) return null
            val page = isPage(uri)
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 3500
                connection.readTimeout = 5000
                connection.setRequestProperty("Accept", if (page) "text/html" else "image/*")
                when (connection.responseCode) {
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location") ?: return null
                        uri = accepted(uri.resolve(location).toString()) ?: return null
                    }
                    200 -> {
                        val limit = if (page) 256 * 1024 else MAX_BYTES
                        if (!page && connection.contentLengthLong > limit) return null
                        val bytes = connection.inputStream.use { read(it, limit, page) } ?: return null
                        if (!page) return bytes
                        uri = accepted(previewUrl(bytes.toString(Charsets.UTF_8)) ?: return null) ?: return null
                    }
                    else -> return null
                }
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    fun read(input: InputStream, limit: Int, prefix: Boolean = false): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (!Thread.currentThread().isInterrupted) {
            val count = input.read(buffer, 0, if (prefix) minOf(buffer.size, limit - output.size()) else buffer.size)
            if (count < 0) return output.toByteArray()
            if (count == 0 || output.size() + count > limit) return null
            output.write(buffer, 0, count)
            if (prefix && output.size() == limit) return output.toByteArray()
        }
        return null
    }
}
