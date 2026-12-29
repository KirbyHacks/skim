package dev.rlow.slipstream.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionRegistryReplyDispatcherTest {
    private data class FakeAction(
        override val sourceId: String,
        override val threadId: String,
        override val session: Long,
        override val revision: Long,
        override val packageName: String = DISCORD_PACKAGE,
        override val notificationKey: String = sourceId,
        override val userId: Int = 0,
        override val resultKey: String = "reply",
        override val allowsFreeForm: Boolean = true,
        override val hasContentAction: Boolean = true,
    ) : ReplyAction

    private class FakeSender(var outcome: SendOutcome = SendOutcome.SENT) : ReplySender<FakeAction> {
        val sent = ArrayList<Pair<FakeAction, String>>()
        var openCalls = 0
        var onSend: (() -> Unit)? = null

        override fun sendReply(action: FakeAction, text: String): SendOutcome {
            sent.add(action to text)
            onSend?.invoke()
            return outcome
        }

        override fun openContent(action: FakeAction?): OpenOutcome {
            openCalls++
            return OpenOutcome.OPENED
        }
    }

    private fun request(
        sourceId: String = "s1",
        threadId: String = "t1",
        session: Long = 1L,
        revision: Long = 1L,
        text: String = "hello",
        unlocked: Boolean = true,
        enabled: Boolean = true,
        selectedThreadId: String? = "t1",
        replyAvailable: Boolean = true,
    ) = DispatchRequest(sourceId, threadId, session, revision, text, unlocked, enabled, selectedThreadId, replyAvailable)

    @Test
    fun registryRequiresMatchingSessionAndRevision() {
        val registry = ActionRegistry<FakeAction>()
        registry.beginSession(2L)
        val action = FakeAction("s1", "t1", 2L, 5L)
        assertTrue(registry.register("s1", "t1", 2L, 5L, action))
        assertNotNull(registry.current("s1", 2L, 5L))
        assertNull(registry.current("s1", 2L, 4L))
        assertNull(registry.current("s1", 1L, 5L))
        assertNull(registry.current("s2", 2L, 5L))
    }

    @Test
    fun registryRejectsStaleSessionAndClearsOnBeginSession() {
        val registry = ActionRegistry<FakeAction>()
        registry.beginSession(1L)
        assertTrue(registry.register("s1", "t1", 1L, 1L, FakeAction("s1", "t1", 1L, 1L)))
        registry.beginSession(2L)
        assertEquals(0, registry.size())
        assertNull(registry.current("s1", 1L, 1L))
        assertTrue(!registry.register("s1", "t1", 1L, 1L, FakeAction("s1", "t1", 1L, 1L)))
    }

    @Test
    fun registryInvalidatesByThreadAndSource() {
        val registry = ActionRegistry<FakeAction>()
        registry.beginSession(1L)
        registry.register("s1", "t1", 1L, 1L, FakeAction("s1", "t1", 1L, 1L))
        registry.register("s2", "t1", 1L, 1L, FakeAction("s2", "t1", 1L, 1L))
        registry.register("s3", "t2", 1L, 1L, FakeAction("s3", "t2", 1L, 1L))
        registry.invalidateThread("t1")
        assertNull(registry.current("s1", 1L, 1L))
        assertNull(registry.current("s2", 1L, 1L))
        assertNotNull(registry.current("s3", 1L, 1L))
        registry.invalidate("s3")
        assertEquals(0, registry.size())
    }

    @Test
    fun dispatcherValidatesBeforeSending() {
        val registry = ActionRegistry<FakeAction>()
        val sender = FakeSender()
        val dispatcher = ReplyDispatcher(registry, sender)
        registry.beginSession(1L)
        registry.register("s1", "t1", 1L, 1L, FakeAction("s1", "t1", 1L, 1L))

        assertEquals(DispatchResult.Blocked(BlockReason.LOCKED), dispatcher.dispatch(request(unlocked = false)))
        assertEquals(DispatchResult.Blocked(BlockReason.DISABLED), dispatcher.dispatch(request(enabled = false)))
        assertEquals(DispatchResult.Blocked(BlockReason.BLANK), dispatcher.dispatch(request(text = "   ")))
        assertEquals(DispatchResult.Blocked(BlockReason.NOT_SELECTED), dispatcher.dispatch(request(selectedThreadId = "t2")))
        assertEquals(DispatchResult.Blocked(BlockReason.STALE), dispatcher.dispatch(request(replyAvailable = false)))
        assertEquals(DispatchResult.Blocked(BlockReason.STALE), dispatcher.dispatch(request(revision = 2L)))
        assertEquals(DispatchResult.Blocked(BlockReason.STALE), dispatcher.dispatch(request(sourceId = "missing")))
        assertTrue(sender.sent.isEmpty())
    }

    @Test
    fun successfulDispatchSendsOnceAndInvalidatesAction() {
        val registry = ActionRegistry<FakeAction>()
        val sender = FakeSender(SendOutcome.SENT)
        val dispatcher = ReplyDispatcher(registry, sender)
        registry.beginSession(1L)
        val action = FakeAction("s1", "t1", 1L, 1L)
        registry.register("s1", "t1", 1L, 1L, action)

        val result = dispatcher.dispatch(request(text = "  exact text  "))
        assertEquals(DispatchResult.HandedOff("s1", "t1"), result)
        assertEquals(1, sender.sent.size)
        assertEquals(action, sender.sent[0].first)
        assertEquals("  exact text  ", sender.sent[0].second)
        assertNull(registry.current("s1", 1L, 1L))

        val second = dispatcher.dispatch(request(text = "again"))
        assertEquals(DispatchResult.Blocked(BlockReason.STALE), second)
        assertEquals(1, sender.sent.size)
    }

    @Test
    fun failedDispatchInvalidatesAndNeverRetries() {
        for (outcome in listOf(SendOutcome.CANCELED, SendOutcome.SECURITY, SendOutcome.FAILED)) {
            val registry = ActionRegistry<FakeAction>()
            val sender = FakeSender(outcome)
            val dispatcher = ReplyDispatcher(registry, sender)
            registry.beginSession(1L)
            registry.register("s1", "t1", 1L, 1L, FakeAction("s1", "t1", 1L, 1L))
            val result = dispatcher.dispatch(request())
            assertTrue(result is DispatchResult.Failed)
            assertEquals(1, sender.sent.size)
            assertNull(registry.current("s1", 1L, 1L))
        }
    }

    @Test
    fun reentrantDoubleTapIsBlockedWhileInFlight() {
        val registry = ActionRegistry<FakeAction>()
        val sender = FakeSender(SendOutcome.SENT)
        val dispatcher = ReplyDispatcher(registry, sender)
        registry.beginSession(1L)
        registry.register("s1", "t1", 1L, 1L, FakeAction("s1", "t1", 1L, 1L))
        var nested: DispatchResult? = null
        sender.onSend = { nested = dispatcher.dispatch(request(text = "second")) }
        val first = dispatcher.dispatch(request(text = "first"))
        assertEquals(DispatchResult.HandedOff("s1", "t1"), first)
        assertEquals(DispatchResult.Blocked(BlockReason.PENDING), nested)
        assertEquals(1, sender.sent.size)
    }
}
