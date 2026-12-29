package dev.rlow.slipstream.notifications

import dev.rlow.slipstream.bridge.Json
import dev.rlow.slipstream.bridge.JsonValue
import dev.rlow.slipstream.bridge.array
import dev.rlow.slipstream.bridge.bool
import dev.rlow.slipstream.bridge.long
import dev.rlow.slipstream.bridge.string
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationMapperTest {
    private fun raw(
        key: String = "0|com.discord|1|null|100",
        shortcutId: String? = null,
        title: String? = "# squad",
        context: String? = "Night shift",
        text: String? = null,
        messages: List<RawMessage> = listOf(RawMessage("Ren", "hello", 1000L)),
        groupSummary: Boolean = false,
        ongoing: Boolean = false,
        progress: Boolean = false,
        nonChat: Boolean = false,
        replyAvailable: Boolean = true,
    ) = RawNotification(
        userScope = "u0",
        packageName = DISCORD_PACKAGE,
        key = key,
        shortcutId = shortcutId,
        title = title,
        context = context,
        text = text,
        messages = messages,
        isGroupSummary = groupSummary,
        isOngoing = ongoing,
        hasProgress = progress,
        isNonChatCategory = nonChat,
        timestamp = 5000L,
        replyAvailable = replyAvailable,
    )

    @Test
    fun ignoresGroupSummariesProgressOngoingAndNonChat() {
        assertNull(NotificationMapper.map(raw(groupSummary = true), 1, false))
        assertNull(NotificationMapper.map(raw(progress = true), 1, false))
        assertNull(NotificationMapper.map(raw(ongoing = true), 1, false))
        assertNull(NotificationMapper.map(raw(nonChat = true), 1, false))
    }

    @Test
    fun zeroProgressValuesAreNotProgressNotifications() {
        assertFalse(NotificationMapper.isProgressActive(0, 0, false))
        assertTrue(NotificationMapper.isProgressActive(1, 0, false))
        assertTrue(NotificationMapper.isProgressActive(0, 100, false))
        assertTrue(NotificationMapper.isProgressActive(0, 0, true))
    }

    @Test
    fun hidesSelfWithoutGuessingFromDisplayNames() {
        val rows = listOf(RawMessage("Ren", "out", 1L, own = true), RawMessage("Ren", "in", 2L))
        val mapped = NotificationMapper.map(raw(messages = rows), 1, false)!!
        assertNull(mapped.messages.first().sender)
        assertEquals("out", mapped.messages.first().text)
        assertEquals("Ren", mapped.messages.last().sender)
    }

    @Test
    fun gifOnlyRowsKeepLocalMediaButDoNotSendUrisToRust() {
        val uri = "content://example.invalid/private.gif"
        val rows = listOf(RawMessage("Ren", "", 10L, mediaUri = uri))
        val mapped = NotificationMapper.map(raw(messages = rows), 1, false)!!
        assertEquals("GIF", mapped.messages.single().text)
        assertEquals(uri, mapped.messages.single().mediaUri)
        assertFalse(mapped.toSnapshotJson(1).contains(uri))
        val other = NotificationMapper.map(raw(key = "other", messages = rows), 1, false)!!
        assertNotEquals(mapped.messages.single().id, other.messages.single().id)
    }

    @Test
    fun imageOnlyRowsUseImagePlaceholderAndKeepLocalUriOutOfRust() {
        val uri = "content://example.invalid/private.png"
        val rows = listOf(RawMessage("Ren", "", 11L, mediaUri = uri, mediaMime = "image/png"))
        val mapped = NotificationMapper.map(raw(messages = rows), 1, false)!!
        assertEquals("Image", mapped.messages.single().text)
        assertEquals(uri, mapped.messages.single().mediaUri)
        assertFalse(mapped.toSnapshotJson(1).contains(uri))
    }

    @Test
    fun mapsStructuredMessages() {
        val mapped = NotificationMapper.map(raw(), 3, false)!!
        assertTrue(mapped.sourceId.startsWith("s:"))
        assertEquals(66, mapped.sourceId.length)
        assertEquals(mapped.sourceId, mapped.threadId)
        assertEquals("# squad", mapped.title)
        assertEquals("Night shift", mapped.context)
        assertEquals(3L, mapped.revision)
        assertFalse(mapped.baseline)
        assertTrue(mapped.replyAvailable)
        assertTrue(mapped.contentAvailable)
        assertEquals(1, mapped.messages.size)
        assertEquals("Ren", mapped.messages[0].sender)
        assertEquals("hello", mapped.messages[0].text)
        assertEquals(1000L, mapped.messages[0].timestamp)
    }

    @Test
    fun shortcutIdDeterminesThreadAcrossSources() {
        val a = NotificationMapper.map(raw(key = "key-a", shortcutId = "chan-1"), 1, false)!!
        val b = NotificationMapper.map(raw(key = "key-b", shortcutId = "chan-1"), 1, false)!!
        assertNotEquals(a.sourceId, b.sourceId)
        assertEquals(a.threadId, b.threadId)
    }

    @Test
    fun shortcutWhitespaceAndLongIdsRemainDistinct() {
        val spaced = NotificationMapper.map(raw(key = "key-a", shortcutId = "A B"), 1, false)!!
        val compact = NotificationMapper.map(raw(key = "key-b", shortcutId = "AB"), 1, false)!!
        assertNotEquals(spaced.threadId, compact.threadId)

        val longPrefix = "x".repeat(256)
        val first = NotificationMapper.map(raw(key = longPrefix + "A"), 1, false)!!
        val second = NotificationMapper.map(raw(key = longPrefix + "B"), 1, false)!!
        assertNotEquals(first.sourceId, second.sourceId)
        assertNotEquals(first.threadId, second.threadId)
    }

    @Test
    fun sameTitleDifferentKeysNeverJoin() {
        val a = NotificationMapper.map(raw(key = "key-a", title = "# squad"), 1, false)!!
        val b = NotificationMapper.map(raw(key = "key-b", title = "# squad"), 1, false)!!
        assertNotEquals(a.threadId, b.threadId)
    }

    @Test
    fun plainFallbackUsesTitleAndText() {
        val mapped = NotificationMapper.map(
            raw(messages = emptyList(), text = "plain body", replyAvailable = false),
            1,
            false,
        )!!
        assertEquals(1, mapped.messages.size)
        assertEquals("# squad", mapped.messages[0].sender)
        assertEquals("plain body", mapped.messages[0].text)
        assertEquals(5000L, mapped.messages[0].timestamp)
        assertFalse(mapped.replyAvailable)
    }

    @Test
    fun blankContentIsIgnored() {
        assertNull(NotificationMapper.map(raw(messages = emptyList(), text = "   "), 1, false))
        assertNull(NotificationMapper.map(raw(messages = listOf(RawMessage("Ren", "  ", 1L))), 1, false))
    }

    @Test
    fun stripsControlCharactersAndCollapsesWhitespace() {
        val mapped = NotificationMapper.map(
            raw(messages = listOf(RawMessage("  Ren\n\t", "a\u0007b\r\nc\n\n\n\nd", 1000L))),
            1,
            false,
        )!!
        assertEquals("Ren", mapped.messages[0].sender)
        assertEquals("ab\nc\n\nd", mapped.messages[0].text)
    }

    @Test
    fun boundsLongTextAtUtf8Boundary() {
        val long = "😀".repeat(2000)
        val mapped = NotificationMapper.map(raw(messages = listOf(RawMessage("Ren", long, 1L))), 1, false)!!
        val text = mapped.messages[0].text
        assertTrue(text.endsWith("…"))
        assertTrue(text.toByteArray(Charsets.UTF_8).size <= NotificationMapper.MAX_TEXT_BYTES)
        assertFalse(text.contains("\uFFFD"))
    }

    @Test
    fun duplicateIdenticalMessagesKeepDistinctIds() {
        val mapped = NotificationMapper.map(
            raw(messages = listOf(RawMessage("Ren", "same", 1000L), RawMessage("Ren", "same", 1000L))),
            1,
            false,
        )!!
        assertEquals(2, mapped.messages.size)
        assertNotEquals(mapped.messages[0].id, mapped.messages[1].id)
    }

    @Test
    fun keepsOnlyLastFortyMessages() {
        val messages = (0 until 60).map { RawMessage("Ren", "m$it", 1000L + it) }
        val mapped = NotificationMapper.map(raw(messages = messages), 1, false)!!
        assertEquals(NotificationMapper.MAX_MESSAGES, mapped.messages.size)
        assertEquals("m20", mapped.messages.first().text)
        assertEquals("m59", mapped.messages.last().text)
    }

    @Test
    fun snapshotJsonMatchesProtocol() {
        val mapped = NotificationMapper.map(raw(shortcutId = "chan-1"), 4, true)!!
        val parsed = Json.parse(mapped.toSnapshotJson(9)) as JsonValue.Obj
        assertEquals("snapshot", parsed.string("type"))
        assertEquals(9L, parsed.long("session"))
        assertEquals(mapped.sourceId, parsed.string("sourceId"))
        assertEquals(mapped.threadId, parsed.string("threadId"))
        assertEquals("# squad", parsed.string("title"))
        assertEquals("Night shift", parsed.string("context"))
        assertEquals(4L, parsed.long("revision"))
        assertEquals(true, parsed.bool("baseline"))
        assertEquals(true, parsed.bool("replyAvailable"))
        assertEquals(true, parsed.bool("contentAvailable"))
        val messages = parsed.array("messages")!!
        val first = messages[0] as JsonValue.Obj
        assertEquals("Ren", first.string("sender"))
        assertEquals("hello", first.string("text"))
        assertEquals(1000L, first.long("timestamp"))
    }

    @Test
    fun capabilityJsonMatchesProtocol() {
        val mapped = NotificationMapper.map(raw(replyAvailable = false), 5, false)!!
        val parsed = Json.parse(mapped.toCapabilityJson(2)) as JsonValue.Obj
        assertEquals("capability", parsed.string("type"))
        assertEquals(2L, parsed.long("session"))
        assertEquals(mapped.sourceId, parsed.string("sourceId"))
        assertEquals(5L, parsed.long("revision"))
        assertEquals(false, parsed.bool("replyAvailable"))
        assertEquals(true, parsed.bool("contentAvailable"))
    }

    @Test
    fun snapshotSerializesMissingSenderAsEmptyString() {
        val mapped = NotificationMapper.map(
            raw(title = null, messages = emptyList(), text = "body", replyAvailable = false),
            1,
            false,
        )!!
        assertEquals("Discord", mapped.title)
        assertNull(mapped.messages[0].sender)
        val parsed = Json.parse(mapped.toSnapshotJson(1)) as JsonValue.Obj
        val first = parsed.array("messages")!![0] as JsonValue.Obj
        assertEquals("", first.string("sender"))
    }

    @Test
    fun fingerprintChangesWithContent() {
        val a = NotificationMapper.map(raw(), 1, false)!!
        val b = NotificationMapper.map(raw(), 2, false)!!
        val c = NotificationMapper.map(raw(messages = listOf(RawMessage("Ren", "different", 1000L))), 1, false)!!
        assertEquals(a.contentFingerprint(), b.contentFingerprint())
        assertNotEquals(a.contentFingerprint(), c.contentFingerprint())
    }
}
