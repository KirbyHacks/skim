package dev.rlow.slipstream.notifications

import java.util.concurrent.atomic.AtomicInteger

object CapabilityReport {
    @Volatile
    var listenerConnected: Boolean = false

    @Volatile
    var discordObserved: Boolean = false

    @Volatile
    var structuredText: Boolean = false

    @Volatile
    var groupSummaryObserved: Boolean = false

    @Volatile
    var shortcutPresent: Boolean = false

    @Volatile
    var freeFormInputObserved: Boolean = false

    @Volatile
    var contentActionObserved: Boolean = false

    @Volatile
    var replyAvailableObserved: Boolean = false

    val postedCount = AtomicInteger(0)
    val removedCount = AtomicInteger(0)
    val replacedCount = AtomicInteger(0)

    fun recordPosted(
        structured: Boolean,
        groupSummary: Boolean,
        shortcut: Boolean,
        freeFormInputs: Int,
        contentAction: Boolean,
        replyAvailable: Boolean,
    ) {
        val count = postedCount.incrementAndGet()
        if (count > 1) replacedCount.incrementAndGet()
        discordObserved = true
        if (structured) structuredText = true
        if (groupSummary) groupSummaryObserved = true
        if (shortcut) shortcutPresent = true
        if (freeFormInputs > 0) freeFormInputObserved = true
        if (contentAction) contentActionObserved = true
        if (replyAvailable) replyAvailableObserved = true
    }

    fun recordRemoved() {
        removedCount.incrementAndGet()
    }

    fun reset() {
        listenerConnected = false
        discordObserved = false
        structuredText = false
        groupSummaryObserved = false
        shortcutPresent = false
        freeFormInputObserved = false
        contentActionObserved = false
        replyAvailableObserved = false
        postedCount.set(0)
        removedCount.set(0)
        replacedCount.set(0)
    }
}
