package dev.rlow.slipstream.notifications

import android.graphics.drawable.Icon
import dev.rlow.slipstream.bridge.jsonArray
import dev.rlow.slipstream.bridge.jsonObject
import java.security.MessageDigest

data class RawMessage(
    val sender: String?,
    val text: String,
    val timestamp: Long,
    val avatar: Icon? = null,
    val mediaUri: String? = null,
    val own: Boolean = false,
    val mediaMime: String? = null,
)

data class RawNotification(
    val userScope: String,
    val packageName: String,
    val key: String,
    val shortcutId: String?,
    val title: String?,
    val context: String?,
    val text: String?,
    val messages: List<RawMessage>,
    val isGroupSummary: Boolean,
    val isOngoing: Boolean,
    val hasProgress: Boolean,
    val isNonChatCategory: Boolean,
    val timestamp: Long,
    val replyAvailable: Boolean,
    val conversationIcon: Icon? = null,
)

data class MappedMessage(
    val id: String,
    val sender: String?,
    val text: String,
    val timestamp: Long,
    val avatar: Icon?,
    val mediaUri: String?,
)

data class MappedNotification(
    val sourceId: String,
    val threadId: String,
    val title: String,
    val context: String,
    val revision: Long,
    val baseline: Boolean,
    val replyAvailable: Boolean,
    val contentAvailable: Boolean,
    val messages: List<MappedMessage>,
) {
    fun contentFingerprint(): String {
        val sb = StringBuilder()
        sb.append(title).append('\u0000')
        sb.append(context).append('\u0000')
        sb.append(contentAvailable).append('\u0000')
        for (m in messages) {
            sb.append(m.id).append('\u0001')
            sb.append(m.sender ?: "").append('\u0001')
            sb.append(m.text).append('\u0001')
            sb.append(m.timestamp).append('\u0002')
        }
        return NotificationMapper.fnv1a64Hex(sb.toString())
    }

    fun toSnapshotJson(session: Long): String = jsonObject {
        put("type", "snapshot")
        put("session", session)
        put("sourceId", sourceId)
        put("threadId", threadId)
        put("title", title)
        put("context", context)
        put("revision", revision)
        put("baseline", baseline)
        put("countNewer", true)
        put("replyAvailable", replyAvailable)
        put("contentAvailable", contentAvailable)
        putRaw(
            "messages",
            jsonArray(
                messages.map { m ->
                    jsonObject {
                        put("id", m.id)
                        put("sender", m.sender ?: "")
                        put("text", m.text)
                        put("timestamp", m.timestamp)
                    }
                },
            ),
        )
    }

    fun toCapabilityJson(session: Long): String = jsonObject {
        put("type", "capability")
        put("session", session)
        put("sourceId", sourceId)
        put("revision", revision)
        put("replyAvailable", replyAvailable)
        put("contentAvailable", contentAvailable)
    }
}

object NotificationMapper {
    const val MAX_MESSAGES = 40
    const val MAX_TEXT_BYTES = 4096
    const val MAX_SENDER_CHARS = 128
    const val MAX_TITLE_CHARS = 200
    const val MAX_CONTEXT_CHARS = 200
    const val MAX_TOTAL_MESSAGE_BYTES = 64 * 1024
    const val MAX_ID_CHARS = 256

    fun sourceId(userScope: String, packageName: String, key: String): String {
        return "s:" + sha256Hex("source\u0000" + lengthPrefixed(userScope) + lengthPrefixed(packageName) + lengthPrefixed(key))
    }

    fun sourceIdFor(raw: RawNotification): String = sourceId(raw.userScope, raw.packageName, raw.key)

    fun isProgressActive(progress: Int, progressMax: Int, indeterminate: Boolean): Boolean {
        return indeterminate || progress > 0 || progressMax > 0
    }

    fun map(raw: RawNotification, revision: Long, baseline: Boolean): MappedNotification? {
        if (raw.isGroupSummary || raw.isOngoing || raw.hasProgress || raw.isNonChatCategory) return null
        if (raw.key.isBlank()) return null
        val sourceId = sourceId(raw.userScope, raw.packageName, raw.key)
        val stableId = raw.shortcutId?.takeIf { it.isNotEmpty() }
        val threadId = if (stableId != null) {
            "t:" + sha256Hex("thread\u0000" + lengthPrefixed(raw.userScope) + lengthPrefixed(raw.packageName) + lengthPrefixed(stableId))
        } else {
            sourceId
        }
        val title = sanitizeLine(raw.title).let { if (it.isEmpty()) "Discord" else boundChars(it, MAX_TITLE_CHARS) }
        val context = boundChars(sanitizeLine(raw.context), MAX_CONTEXT_CHARS)
        val messages = buildMessages(raw, sourceId)
        if (messages.isEmpty()) return null
        return MappedNotification(
            sourceId = sourceId,
            threadId = threadId,
            title = title,
            context = context,
            revision = revision,
            baseline = baseline,
            replyAvailable = raw.replyAvailable,
            contentAvailable = true,
            messages = messages,
        )
    }

    private fun buildMessages(raw: RawNotification, sourceId: String): List<MappedMessage> {
        val structured = raw.messages.mapNotNull { message ->
            val text = boundUtf8(sanitizeBody(message.text), MAX_TEXT_BYTES)
            if (text.isEmpty() && message.mediaUri == null) return@mapNotNull null
            val sender = if (message.own) null else sanitizeLine(message.sender).takeIf { it.isNotEmpty() }
            message.copy(
                sender = sender?.let { boundChars(it, MAX_SENDER_CHARS) },
                avatar = if (sender == null) null else message.avatar,
                text = text.ifEmpty { mediaPlaceholder(message.mediaUri, message.mediaMime) },
                timestamp = message.timestamp.takeIf { it > 0 } ?: raw.timestamp,
            )
        }
        val limited = structured.takeLast(MAX_MESSAGES).ifEmpty {
            val text = boundUtf8(sanitizeBody(raw.text), MAX_TEXT_BYTES)
            if (text.isEmpty()) return emptyList()
            val sender = sanitizeLine(raw.title).takeIf { it.isNotEmpty() }?.let { boundChars(it, MAX_SENDER_CHARS) }
            listOf(RawMessage(sender, text, raw.timestamp))
        }
        val occurrences = HashMap<String, Int>()
        val identified = ArrayList<MappedMessage>(limited.size)
        val sizes = IntArray(limited.size)
        for (i in limited.indices) {
            val (sender, text, ts, avatar, mediaUri) = limited[i]
            val base = lengthPrefixed(sender.orEmpty()) + lengthPrefixed(text) + lengthPrefixed(mediaUri.orEmpty()) + ts
            val occurrence = occurrences[base] ?: 0
            occurrences[base] = occurrence + 1
            val id = "m:$sourceId:$occurrence:" + sha256Hex(base)
            identified.add(MappedMessage(id, sender, text, ts, avatar, mediaUri))
            sizes[i] = text.toByteArray(Charsets.UTF_8).size + (sender?.toByteArray(Charsets.UTF_8)?.size ?: 0)
        }
        var total = 0
        for (size in sizes) total += size
        var start = 0
        while (start < identified.size - 1 && total > MAX_TOTAL_MESSAGE_BYTES) {
            total -= sizes[start]
            start++
        }
        return if (start == 0) identified else ArrayList(identified.subList(start, identified.size))
    }

    private fun mediaPlaceholder(uri: String?, mime: String?): String {
        return if (mime.equals("image/gif", ignoreCase = true) || uri?.contains(".gif", ignoreCase = true) == true) {
            "GIF"
        } else {
            "Image"
        }
    }

    private fun lengthPrefixed(value: String): String = value.length.toString() + ":" + value

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            sb.append(HEX[value ushr 4])
            sb.append(HEX[value and 0x0f])
        }
        return sb.toString()
    }

    private const val HEX = "0123456789abcdef"

    fun sanitizeLine(input: String?): String {
        if (input == null) return ""
        val sb = StringBuilder(input.length)
        var pendingSpace = false
        for (ch in input) {
            when {
                ch.isWhitespace() || ch == '\u0000' -> {
                    if (sb.isNotEmpty()) pendingSpace = true
                }
                ch.isISOControl() -> {
                }
                else -> {
                    if (pendingSpace) {
                        sb.append(' ')
                        pendingSpace = false
                    }
                    sb.append(ch)
                }
            }
        }
        return sb.toString().trim()
    }

    fun sanitizeBody(input: String?): String {
        if (input == null) return ""
        val sb = StringBuilder(input.length)
        var newlineRun = 0
        for (ch in input) {
            when {
                ch == '\r' -> {
                }
                ch == '\n' -> {
                    if (newlineRun < 2) {
                        sb.append('\n')
                        newlineRun++
                    }
                }
                ch == '\t' -> {
                    sb.append(' ')
                    newlineRun = 0
                }
                ch.isISOControl() -> {
                }
                else -> {
                    sb.append(ch)
                    newlineRun = 0
                }
            }
        }
        return sb.toString().trim()
    }

    fun boundChars(input: String, maxChars: Int): String {
        if (input.length <= maxChars) return input
        if (maxChars <= 0) return ""
        if (maxChars == 1) return "…"
        var end = maxChars - 1
        if (end > 0 && Character.isHighSurrogate(input[end - 1])) end--
        return input.substring(0, end) + "…"
    }

    fun boundUtf8(input: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val bytes = input.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return input
        val ellipsis = "…"
        val ellipsisBytes = ellipsis.toByteArray(Charsets.UTF_8).size
        val budget = maxBytes - ellipsisBytes
        if (budget <= 0) return ""
        var used = 0
        var index = 0
        while (index < input.length) {
            val cp = input.codePointAt(index)
            val size = utf8Size(cp)
            if (used + size > budget) break
            used += size
            index += Character.charCount(cp)
        }
        return input.substring(0, index) + ellipsis
    }

    private fun utf8Size(codePoint: Int): Int = when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> 3
        else -> 4
    }

    fun fnv1a64Hex(input: String): String {
        var hash = -3750763034362895579L
        for (b in input.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (b.toLong() and 0xffL)
            hash *= 0x100000001b3L
        }
        return java.lang.Long.toHexString(hash)
    }
}
