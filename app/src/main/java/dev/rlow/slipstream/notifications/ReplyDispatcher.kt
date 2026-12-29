package dev.rlow.slipstream.notifications

enum class BlockReason { LOCKED, DISABLED, BLANK, NOT_SELECTED, STALE, PENDING }

enum class FailureReason { CANCELED, SECURITY, FAILED }

sealed class DispatchResult {
    data class HandedOff(val sourceId: String, val threadId: String) : DispatchResult()
    data class Failed(val reason: FailureReason) : DispatchResult()
    data class Blocked(val reason: BlockReason) : DispatchResult()
}

data class DispatchRequest(
    val sourceId: String,
    val threadId: String,
    val session: Long,
    val revision: Long,
    val text: String,
    val unlocked: Boolean,
    val enabled: Boolean,
    val selectedThreadId: String?,
    val replyAvailable: Boolean,
)

class ReplyDispatcher<T : ReplyAction>(
    private val registry: ActionRegistry<T>,
    private val sender: ReplySender<T>,
) {
    private val lock = Any()
    private val inFlight = HashSet<String>()

    fun dispatch(request: DispatchRequest): DispatchResult {
        if (!request.unlocked) return DispatchResult.Blocked(BlockReason.LOCKED)
        if (!request.enabled) return DispatchResult.Blocked(BlockReason.DISABLED)
        if (request.text.isBlank()) return DispatchResult.Blocked(BlockReason.BLANK)
        if (request.selectedThreadId != request.threadId) return DispatchResult.Blocked(BlockReason.NOT_SELECTED)
        if (!request.replyAvailable) return DispatchResult.Blocked(BlockReason.STALE)
        val action = registry.current(request.sourceId, request.session, request.revision)
            ?: return DispatchResult.Blocked(BlockReason.STALE)
        if (action.threadId != request.threadId || !action.allowsFreeForm) {
            return DispatchResult.Blocked(BlockReason.STALE)
        }
        synchronized(lock) {
            if (!inFlight.add(action.sourceId)) return DispatchResult.Blocked(BlockReason.PENDING)
        }
        return try {
            when (sender.sendReply(action, request.text)) {
                SendOutcome.SENT -> {
                    registry.invalidate(action.sourceId)
                    DispatchResult.HandedOff(action.sourceId, action.threadId)
                }
                SendOutcome.CANCELED -> {
                    registry.invalidate(action.sourceId)
                    DispatchResult.Failed(FailureReason.CANCELED)
                }
                SendOutcome.SECURITY -> {
                    registry.invalidate(action.sourceId)
                    DispatchResult.Failed(FailureReason.SECURITY)
                }
                SendOutcome.FAILED -> {
                    registry.invalidate(action.sourceId)
                    DispatchResult.Failed(FailureReason.FAILED)
                }
            }
        } finally {
            synchronized(lock) {
                inFlight.remove(action.sourceId)
            }
        }
    }
}
