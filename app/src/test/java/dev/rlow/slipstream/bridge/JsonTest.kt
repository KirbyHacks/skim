package dev.rlow.slipstream.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class JsonTest {
    @Test
    fun quoteEscapesControlCharactersAndQuotes() {
        assertEquals("\"a\\\"b\\\\c\\n\\t\"", Json.quote("a\"b\\c\n\t"))
        assertEquals("\"\\u0001\"", Json.quote("\u0001"))
    }

    @Test
    fun quoteKeepsSurrogatePairs() {
        val emoji = "\uD83D\uDE00"
        assertEquals("\"$emoji\"", Json.quote(emoji))
    }

    @Test
    fun parseRoundTripsNestedOutput() {
        val raw = jsonObject {
            put("ok", true)
            put("session", 7L)
            put("sequence", 3L)
            put("selectedThreadId", null as String?)
            put("unreadTotal", 2)
            putRaw(
                "changedThreads",
                jsonArray(
                    listOf(
                        jsonObject {
                            put("threadId", "t1")
                            put("title", "# squad")
                            put("context", "Night shift")
                            put("preview", "hello")
                            put("unread", 2)
                            put("replyAvailable", true)
                            put("contentAvailable", true)
                            put("updatedAt", 1234L)
                            putRaw(
                                "messages",
                                jsonArray(
                                    listOf(
                                        jsonObject {
                                            put("id", "m1")
                                            put("sender", "Ren")
                                            put("text", "line1\nline2 \"quoted\"")
                                            put("timestamp", 1000L)
                                        },
                                    ),
                                ),
                            )
                        },
                    ),
                ),
            )
            putRaw("removedThreadIds", jsonArray(emptyList()))
            putRaw("evictedThreadIds", jsonArray(emptyList()))
        }
        val parsed = Json.parse(raw) as? JsonValue.Obj
        assertNotNull(parsed)
        assertEquals(true, parsed!!.bool("ok"))
        assertEquals(7L, parsed.long("session"))
        assertEquals(3L, parsed.long("sequence"))
        assertNull(parsed.string("selectedThreadId"))
        assertEquals(2, parsed.int("unreadTotal"))
        val threads = parsed.array("changedThreads")
        assertNotNull(threads)
        assertEquals(1, threads!!.size)
        val thread = threads[0] as JsonValue.Obj
        assertEquals("# squad", thread.string("title"))
        val messages = thread.array("messages")!!
        val message = messages[0] as JsonValue.Obj
        assertEquals("line1\nline2 \"quoted\"", message.string("text"))
        assertEquals(1000L, message.long("timestamp"))
    }

    @Test
    fun parseRejectsMalformedInput() {
        assertNull(Json.parse(""))
        assertNull(Json.parse("{"))
        assertNull(Json.parse("{\"a\":}"))
        assertNull(Json.parse("{\"a\":1} trailing"))
        assertNull(Json.parse("[1,2"))
        assertNull(Json.parse("nul"))
    }

    @Test
    fun parseHandlesUnicodeEscapes() {
        val parsed = Json.parse("{\"text\":\"\\u0041\\u00e9\\ud83d\\ude00\"}") as JsonValue.Obj
        assertEquals("A\u00e9\uD83D\uDE00", parsed.string("text"))
    }
}
