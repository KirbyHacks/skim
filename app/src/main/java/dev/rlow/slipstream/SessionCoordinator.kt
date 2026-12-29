package dev.rlow.slipstream

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.service.notification.NotificationListenerService
import androidx.core.content.ContextCompat
import dev.rlow.slipstream.access.AccessState
import dev.rlow.slipstream.bridge.CoreBridge
import dev.rlow.slipstream.bridge.Json
import dev.rlow.slipstream.bridge.JsonValue
import dev.rlow.slipstream.bridge.NativeCore
import dev.rlow.slipstream.bridge.array
import dev.rlow.slipstream.bridge.bool
import dev.rlow.slipstream.bridge.int
import dev.rlow.slipstream.bridge.jsonObject
import dev.rlow.slipstream.bridge.long
import dev.rlow.slipstream.bridge.string
import dev.rlow.slipstream.notifications.ActionRegistry
import dev.rlow.slipstream.notifications.AndroidReplySender
import dev.rlow.slipstream.notifications.BlockReason
import dev.rlow.slipstream.notifications.DISCORD_PACKAGE
import dev.rlow.slipstream.notifications.DiscordListener
import dev.rlow.slipstream.notifications.DispatchRequest
import dev.rlow.slipstream.notifications.DispatchResult
import dev.rlow.slipstream.notifications.ExtractedNotification
import dev.rlow.slipstream.notifications.LiveReplyAction
import dev.rlow.slipstream.notifications.MappedNotification
import dev.rlow.slipstream.notifications.NotificationMapper
import dev.rlow.slipstream.notifications.NotificationMedia
import dev.rlow.slipstream.notifications.OpenOutcome
import dev.rlow.slipstream.notifications.RawNotification
import dev.rlow.slipstream.notifications.ReplyDispatcher
import dev.rlow.slipstream.overlay.OverlayController
import dev.rlow.slipstream.settings.Preferences
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

enum class SessionState { OFF, NEEDS_ACCESS, CONNECTING, READY, LOCKED, DISCONNECTED, ERROR }

enum class ErrorKind { NONE, NATIVE_UNAVAILABLE, REDUCER, OVERLAY }

enum class Notice { NONE, REPLY_HANDED_OFF, REPLY_UNAVAILABLE, REPLY_FAILED, DISCORD_UNAVAILABLE }

enum class PanelPage { WAITING, RECENT, READING }

data class UiMessage(
    val id: String,
    val sender: String?,
    val text: String,
    val timestamp: Long,
    val media: NotificationMedia? = null,
)

data class UiThread(
    val threadId: String,
    val title: String,
    val context: String,
    val preview: String,
    val unread: Int,
    val replyAvailable: Boolean,
    val contentAvailable: Boolean,
    val updatedAt: Long,
    val messages: List<UiMessage>,
    val icon: NotificationMedia? = null,
)

data class OverlayUiState(
    val visible: Boolean,
    val expanded: Boolean,
    val page: PanelPage,
    val threads: List<UiThread>,
    val selectedThreadId: String?,
    val selectedSourceId: String?,
    val selectedRevision: Long,
    val session: Long,
    val unreadTotal: Int,
    val draft: String,
    val draftVersion: Long,
    val draftStale: Boolean,
    val replyAvailable: Boolean,
    val replyPending: Boolean,
    val notice: Notice,
    val noticeId: Long,
    val sessionState: SessionState,
    val error: ErrorKind,
)

data class CoordinatorState(
    val sessionState: SessionState,
    val overlayEnabled: Boolean,
    val notificationAccess: Boolean,
    val overlayAccess: Boolean,
    val listenerConnected: Boolean,
    val error: ErrorKind,
    val overlay: OverlayUiState,
)

class SessionCoordinator private constructor(
    private val appContext: Context,
    private val core: CoreBridge,
    private val preferences: Preferences,
) {
    interface ActiveNotificationProvider {
        fun fetchActive(): List<ExtractedNotification>
    }

    companion object {
        @Volatile
        private var instance: SessionCoordinator? = null

        fun get(context: Context): SessionCoordinator {
            val existing = instance
            if (existing != null) return existing
            return synchronized(this) {
                instance ?: SessionCoordinator(
                    context.applicationContext,
                    NativeCore,
                    Preferences(context.applicationContext),
                ).also { instance = it }
            }
        }

        private const val MAX_REVISIONS = 512
    }

    private data class ThreadRecord(
        val threadId: String,
        val title: String,
        val context: String,
        val preview: String,
        val unread: Int,
        val replyAvailable: Boolean,
        val contentAvailable: Boolean,
        val updatedAt: Long,
        val messages: List<UiMessage>,
    )

    private data class SourceRef(val sourceId: String, val revision: Long)

    private data class DraftRecord(
        val text: String,
        val session: Long,
        val threadId: String,
        val sourceId: String,
        val revision: Long,
        val version: Long,
    )

    private sealed class Event {
        object Init : Event()
        object HostResumed : Event()
        data class ListenerConnected(val provider: ActiveNotificationProvider) : Event()
        object ListenerDisconnected : Event()
        data class Posted(val extracted: ExtractedNotification, val baseline: Boolean) : Event()
        data class Removed(val sourceId: String) : Event()
        object ScreenOff : Event()
        object UserPresent : Event()
        data class SetEnabled(val enabled: Boolean) : Event()
        object Expand : Event()
        object Collapse : Event()
        data class SelectThread(val threadId: String) : Event()
        object Back : Event()
        data class DraftChanged(
            val threadId: String,
            val text: String,
            val session: Long,
            val sourceId: String,
            val revision: Long,
        ) : Event()
        data class SendReply(
            val text: String,
            val session: Long,
            val threadId: String,
            val sourceId: String,
            val revision: Long,
            val draftVersion: Long,
        ) : Event()
        object OpenDiscord : Event()
        data class OpenDiscordResult(val outcome: OpenOutcome) : Event()
        data class MarkSeen(val threadId: String) : Event()
        data class ClearNotice(val noticeId: Long) : Event()
        object OverlayAttachFailed : Event()
        data class Synthetic(val raw: RawNotification) : Event()
        data class SyntheticExtracted(val extracted: ExtractedNotification) : Event()
        object DebugClear : Event()
    }

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "slipstream-session").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val registry = ActionRegistry<LiveReplyAction>()
    private val sender = AndroidReplySender(appContext)
    private val dispatcher = ReplyDispatcher(registry, sender)
    private val observers = CopyOnWriteArraySet<(CoordinatorState) -> Unit>()

    @Volatile
    private var processingAllowed = false

    @Volatile
    private var overlayEnabledFlag = false

    @Volatile
    private var latestState: CoordinatorState = initialState()

    private var overlayController: OverlayController? = null

    private var session = 0L
    private var revisionCounter = 0L
    private var draftVersionCounter = 0L
    private var lastSequence = 0L
    private var state = SessionState.OFF
    private var errorKind = ErrorKind.NONE
    private var overlayEnabled = false
    private var notificationAccess = false
    private var overlayAccess = false
    private var listenerConnected = false
    private var locked = false
    private var expanded = false
    private var userInList = false
    private var viewThreadId: String? = null
    private val threads = LinkedHashMap<String, ThreadRecord>()
    private var unreadTotal = 0
    private val drafts = HashMap<String, DraftRecord>()
    private val threadSource = HashMap<String, SourceRef>()
    private val sourceThread = HashMap<String, String>()
    private val sourceIcons = HashMap<String, NotificationMedia>()
    private val revisions = HashMap<String, Long>()
    private var notice = Notice.NONE
    private var noticeId = 0L
    private var replyPending = false
    private var replyPendingThread: String? = null
    private var rustSelected: String? = null
    private var rustVisible = false
    private var activeProvider: ActiveNotificationProvider? = null
    private var receiverRegistered = false

    private val lifecycleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> enqueue(Event.ScreenOff)
                Intent.ACTION_USER_PRESENT -> enqueue(Event.UserPresent)
            }
        }
    }

    init {
        worker.execute {
            try {
                handle(Event.Init)
            } catch (t: Throwable) {
                enterError(ErrorKind.REDUCER)
            }
        }
    }

    fun isProcessingAllowed(): Boolean = processingAllowed

    fun isOverlayEnabled(): Boolean = overlayEnabledFlag

    fun currentState(): CoordinatorState = latestState

    fun addObserver(observer: (CoordinatorState) -> Unit) {
        observers.add(observer)
        observer(latestState)
    }

    fun removeObserver(observer: (CoordinatorState) -> Unit) {
        observers.remove(observer)
    }

    fun onHostResumed() = enqueue(Event.HostResumed)

    fun onListenerConnected(provider: ActiveNotificationProvider) = enqueue(Event.ListenerConnected(provider))

    fun onListenerDisconnected() = enqueue(Event.ListenerDisconnected)

    fun onDiscordPosted(extracted: ExtractedNotification) = enqueue(Event.Posted(extracted, false))

    fun onDiscordRemoved(sourceId: String) = enqueue(Event.Removed(sourceId))

    fun onPowerTapped() = enqueue(Event.SetEnabled(!overlayEnabledFlag))

    fun setOverlayEnabled(enabled: Boolean) = enqueue(Event.SetEnabled(enabled))

    fun expand() = enqueue(Event.Expand)

    fun collapse() = enqueue(Event.Collapse)

    fun selectThread(threadId: String) = enqueue(Event.SelectThread(threadId))

    fun back() = enqueue(Event.Back)

    fun onDraftChanged(
        threadId: String,
        text: String,
        session: Long,
        sourceId: String,
        revision: Long,
    ) = enqueue(Event.DraftChanged(threadId, text, session, sourceId, revision))

    fun sendReply(
        text: String,
        session: Long,
        threadId: String,
        sourceId: String,
        revision: Long,
        draftVersion: Long,
    ) = enqueue(Event.SendReply(text, session, threadId, sourceId, revision, draftVersion))

    fun openDiscord() = enqueue(Event.OpenDiscord)

    fun onThreadVisible(threadId: String) = enqueue(Event.MarkSeen(threadId))

    fun clearNotice(id: Long) = enqueue(Event.ClearNotice(id))

    fun onOverlayAttachFailed() = enqueue(Event.OverlayAttachFailed)

    fun injectSynthetic(raw: RawNotification) = enqueue(Event.Synthetic(raw))

    fun injectSynthetic(extracted: ExtractedNotification) = enqueue(Event.SyntheticExtracted(extracted))

    fun clearSynthetic() = enqueue(Event.DebugClear)

    private fun enqueue(event: Event) {
        worker.execute {
            try {
                handle(event)
            } catch (t: Throwable) {
                enterError(ErrorKind.REDUCER)
            }
        }
    }

    private fun handle(event: Event) {
        when (event) {
            Event.Init -> {
                overlayEnabled = preferences.overlayEnabled
                overlayEnabledFlag = overlayEnabled
                refreshFromSystem()
            }
            Event.HostResumed -> {
                locked = false
                refreshFromSystem()
            }
            is Event.ListenerConnected -> {
                listenerConnected = true
                activeProvider = event.provider
                if (overlayEnabled && !locked) refreshFromSystem() else publish()
            }
            Event.ListenerDisconnected -> {
                listenerConnected = false
                activeProvider = null
                endSession(sendReset = true)
                state = if (overlayEnabled) SessionState.DISCONNECTED else SessionState.OFF
                errorKind = ErrorKind.NONE
                publish()
            }
            is Event.Posted -> handlePosted(event.extracted, event.baseline)
            is Event.Removed -> handleRemoved(event.sourceId)
            Event.ScreenOff -> handleScreenOff()
            Event.UserPresent -> {
                locked = false
                refreshFromSystem()
            }
            is Event.SetEnabled -> handleSetEnabled(event.enabled)
            Event.Expand -> handleExpand()
            Event.Collapse -> handleCollapse()
            is Event.SelectThread -> handleSelectThread(event.threadId)
            Event.Back -> handleBack()
            is Event.DraftChanged -> handleDraftChanged(
                event.threadId,
                event.text,
                event.session,
                event.sourceId,
                event.revision,
            )
            is Event.SendReply -> handleSendReply(
                event.text,
                event.session,
                event.threadId,
                event.sourceId,
                event.revision,
                event.draftVersion,
            )
            Event.OpenDiscord -> handleOpenDiscord()
            is Event.OpenDiscordResult -> handleOpenDiscordResult(event.outcome)
            is Event.MarkSeen -> handleMarkSeen(event.threadId)
            is Event.ClearNotice -> {
                if (noticeId == event.noticeId && notice != Notice.NONE) {
                    notice = Notice.NONE
                    publish()
                }
            }
            Event.OverlayAttachFailed -> handleOverlayAttachFailed()
            is Event.Synthetic -> handleSynthetic(event.raw)
            is Event.SyntheticExtracted -> handleSyntheticExtracted(event.extracted)
            Event.DebugClear -> {
                if (state == SessionState.READY && !locked) startSession()
            }
        }
    }

    private fun refreshFromSystem() {
        notificationAccess = AccessState.notificationAccessGranted(appContext)
        overlayAccess = AccessState.overlayGranted(appContext)
        overlayEnabled = preferences.overlayEnabled
        overlayEnabledFlag = overlayEnabled
        val power = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguard = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (power != null && !power.isInteractive) locked = true
        if (keyguard != null && keyguard.isKeyguardLocked) locked = true

        if (!overlayEnabled) {
            state = SessionState.OFF
            errorKind = ErrorKind.NONE
            endSession(sendReset = true)
            unregisterLifecycleReceiver()
            publish()
            return
        }
        if (!notificationAccess || !overlayAccess) {
            state = SessionState.NEEDS_ACCESS
            errorKind = ErrorKind.NONE
            endSession(sendReset = true)
            unregisterLifecycleReceiver()
            publish()
            return
        }
        registerLifecycleReceiver()
        if (locked) {
            state = SessionState.LOCKED
            errorKind = ErrorKind.NONE
            endSession(sendReset = true)
            publish()
            return
        }
        if (!listenerConnected) {
            if (state != SessionState.CONNECTING) {
                try {
                    NotificationListenerService.requestRebind(ComponentName(appContext, DiscordListener::class.java))
                } catch (_: RuntimeException) {
                }
            }
            state = SessionState.CONNECTING
            errorKind = ErrorKind.NONE
            endSession(sendReset = true)
            publish()
            return
        }
        if (state != SessionState.READY) {
            startSession()
        } else {
            publish()
        }
    }

    private fun startSession() {
        session += 1
        lastSequence = 0L
        registry.beginSession(session)
        clearEphemeral()
        errorKind = ErrorKind.NONE
        val reset = jsonObject {
            put("type", "reset")
            put("session", session)
        }
        if (!sendCommand(reset)) return
        state = SessionState.READY
        publish()
        requestBaseline(session, activeProvider)
    }

    private fun requestBaseline(capturedSession: Long, provider: ActiveNotificationProvider?) {
        mainHandler.post {
            val items = if (provider != null && processingAllowed) {
                try {
                    provider.fetchActive()
                } catch (t: Throwable) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            worker.execute {
                if (session != capturedSession || state != SessionState.READY || locked || !overlayEnabled) return@execute
                for (item in items) {
                    try {
                        handlePosted(item, baseline = true)
                    } catch (t: Throwable) {
                        enterError(ErrorKind.REDUCER)
                        return@execute
                    }
                    if (state != SessionState.READY) return@execute
                }
            }
        }
    }

    private fun handlePosted(extracted: ExtractedNotification, baseline: Boolean) {
        if (!overlayEnabled || state != SessionState.READY || locked) return
        val raw = extracted.raw
        if (raw.packageName != DISCORD_PACKAGE) return
        val sourceId = NotificationMapper.sourceIdFor(raw)
        val revision = revisionCounter + 1L
        val mapped = NotificationMapper.map(raw, revision, baseline)
        if (mapped == null) {
            if (sourceThread.containsKey(sourceId)) handleRemoved(sourceId)
            return
        }
        revisionCounter = revision
        revisions[sourceId] = revision
        if (revisions.size > MAX_REVISIONS) pruneRevisions()

        val action = extracted.action
        if (mapped.replyAvailable && action != null) {
            val stamped = action.copy(
                sourceId = mapped.sourceId,
                threadId = mapped.threadId,
                session = session,
                revision = revision,
            )
            registry.register(mapped.sourceId, mapped.threadId, session, revision, stamped)
        } else {
            registry.invalidate(mapped.sourceId)
        }

        val previousThread = sourceThread[mapped.sourceId]
        sourceThread[mapped.sourceId] = mapped.threadId
        val icon = NotificationMedia.icon(appContext, raw.conversationIcon)
        if (icon == null) sourceIcons.remove(sourceId) else sourceIcons[sourceId] = icon
        threadSource[mapped.threadId] = SourceRef(mapped.sourceId, revision)
        if (previousThread != null && previousThread != mapped.threadId) {
            refreshThreadSource(previousThread)
        }
        val existing = threads[mapped.threadId]
        if (existing != null) {
            threads[mapped.threadId] = existing.copy(
                replyAvailable = mapped.replyAvailable,
                contentAvailable = mapped.contentAvailable,
            )
        }
        sendCommand(mapped.toSnapshotJson(session), mapped)
        publish()
    }

    private fun handleRemoved(sourceId: String) {
        if (!overlayEnabled || state != SessionState.READY) return
        registry.invalidate(sourceId)
        revisions.remove(sourceId)
        val threadId = sourceThread.remove(sourceId)
        sourceIcons.remove(sourceId)
        if (threadId != null) refreshThreadSource(threadId)
        val command = jsonObject {
            put("type", "remove")
            put("session", session)
            put("sourceId", sourceId)
        }
        sendCommand(command)
        publish()
    }

    private fun refreshThreadSource(threadId: String) {
        val current = threadSource[threadId]
        if (current != null && sourceThread[current.sourceId] == threadId) return
        val replacement = sourceThread.entries.firstOrNull { it.value == threadId }
        if (replacement != null) {
            threadSource[threadId] = SourceRef(replacement.key, revisions[replacement.key] ?: 0L)
        } else {
            threadSource.remove(threadId)
        }
    }

    private fun handleSynthetic(raw: RawNotification) {
        if (state != SessionState.READY || locked) return
        handlePosted(ExtractedNotification(raw, null), baseline = false)
    }

    private fun handleSyntheticExtracted(extracted: ExtractedNotification) {
        if (state != SessionState.READY || locked) return
        handlePosted(extracted, baseline = false)
    }

    private fun sendCommand(command: String, snapshot: MappedNotification? = null): Boolean {
        return when (val result = core.send(command)) {
            is NativeCore.Result.Failure -> {
                enterError(ErrorKind.NATIVE_UNAVAILABLE)
                false
            }
            is NativeCore.Result.Success -> {
                val parsed = Json.parse(result.output) as? JsonValue.Obj
                if (parsed == null || parsed.bool("ok") != true) {
                    enterError(ErrorKind.REDUCER)
                    false
                } else {
                    applyOutput(parsed, snapshot)
                    true
                }
            }
        }
    }

    private fun applyOutput(output: JsonValue.Obj, snapshot: MappedNotification?) {
        val outSession = output.long("session") ?: return
        if (outSession != session) return
        val sequence = output.long("sequence") ?: 0L
        if (sequence < lastSequence) return
        lastSequence = sequence

        output.array("changedThreads")?.forEach { item ->
            val obj = item as? JsonValue.Obj ?: return@forEach
            val record = parseThread(obj, snapshot) ?: return@forEach
            threads[record.threadId] = record
        }

        val removed = ArrayList<String>()
        output.array("removedThreadIds")?.forEach { value ->
            (value as? JsonValue.Str)?.value?.let { removed.add(it) }
        }
        output.array("evictedThreadIds")?.forEach { value ->
            (value as? JsonValue.Str)?.value?.let { removed.add(it) }
        }
        for (id in removed) {
            threads.remove(id)
            threadSource.remove(id)
            drafts.remove(id)
            registry.invalidateThread(id)
            val sources = ArrayList<String>()
            for ((sourceId, threadId) in sourceThread) {
                if (threadId == id) sources.add(sourceId)
            }
            for (sourceId in sources) {
                sourceThread.remove(sourceId)
                sourceIcons.remove(sourceId)
                revisions.remove(sourceId)
            }
            if (viewThreadId == id) viewThreadId = null
        }
        output.array("evictedSourceIds")?.forEach { value ->
            val sourceId = (value as? JsonValue.Str)?.value ?: return@forEach
            registry.invalidate(sourceId)
            revisions.remove(sourceId)
            val threadId = sourceThread.remove(sourceId) ?: return@forEach
            sourceIcons.remove(sourceId)
            refreshThreadSource(threadId)
        }
        output.int("unreadTotal")?.let { unreadTotal = it.coerceAtLeast(0) }
        if (viewThreadId != null && !threads.containsKey(viewThreadId)) viewThreadId = null
        if (threads.isEmpty()) userInList = false
        maybeAutoSelect()
        syncVisibility()
    }

    private fun parseThread(obj: JsonValue.Obj, snapshot: MappedNotification?): ThreadRecord? {
        val threadId = obj.string("threadId") ?: return null
        val incoming = snapshot?.takeIf { it.threadId == threadId }?.messages?.associateBy { it.id }
        val previous = threads[threadId]?.messages?.associateBy { it.id }
        val messages = ArrayList<UiMessage>()
        obj.array("messages")?.forEach { value ->
            val mo = value as? JsonValue.Obj ?: return@forEach
            val id = mo.string("id") ?: return@forEach
            val text = mo.string("text") ?: return@forEach
            val row = incoming?.get(id)
            val media = if (row != null) NotificationMedia.from(appContext, row) else previous?.get(id)?.media
            messages.add(UiMessage(id, mo.string("sender")?.takeIf { it.isNotEmpty() }, text, mo.long("timestamp") ?: 0L, media))
        }
        return ThreadRecord(
            threadId = threadId,
            title = obj.string("title") ?: "",
            context = obj.string("context") ?: "",
            preview = obj.string("preview") ?: "",
            unread = (obj.int("unread") ?: 0).coerceAtLeast(0),
            replyAvailable = obj.bool("replyAvailable") ?: false,
            contentAvailable = obj.bool("contentAvailable") ?: false,
            updatedAt = obj.long("updatedAt") ?: 0L,
            messages = messages,
        )
    }

    private fun maybeAutoSelect() {
        if (!expanded) return
        if (viewThreadId != null) return
        if (userInList) return
        if (threads.size == 1) {
            viewThreadId = threads.keys.first()
        }
    }

    private fun syncVisibility() {
        if (state != SessionState.READY) return
        val reading = expanded && viewThreadId != null && threads.containsKey(viewThreadId)
        val desiredSelected = if (reading) viewThreadId else null
        val desiredVisible = reading
        if (!desiredVisible && rustVisible) {
            rustVisible = false
            val command = jsonObject {
                put("type", "visibility")
                put("session", session)
                put("visible", false)
            }
            if (!sendCommand(command)) return
        }
        if (desiredSelected == null) {
            rustSelected = null
        } else if (desiredSelected != rustSelected) {
            rustSelected = desiredSelected
            val command = jsonObject {
                put("type", "select")
                put("session", session)
                put("threadId", desiredSelected)
            }
            if (!sendCommand(command)) return
        }
        if (desiredVisible && !rustVisible) {
            rustVisible = true
            val command = jsonObject {
                put("type", "visibility")
                put("session", session)
                put("visible", true)
            }
            if (!sendCommand(command)) return
        }
    }

    private fun handleExpand() {
        if (state != SessionState.READY || locked) return
        expanded = true
        userInList = false
        if (viewThreadId == null && threads.size == 1) {
            viewThreadId = threads.keys.first()
        }
        syncVisibility()
        publish()
    }

    private fun handleCollapse() {
        if (!expanded) return
        viewThreadId?.let { drafts.remove(it) }
        expanded = false
        userInList = false
        replyPending = false
        replyPendingThread = null
        syncVisibility()
        publish()
    }

    private fun handleSelectThread(threadId: String) {
        if (!expanded || !threads.containsKey(threadId)) return
        if (viewThreadId == threadId) {
            publish()
            return
        }
        viewThreadId = threadId
        userInList = false
        syncVisibility()
        publish()
    }

    private fun handleBack() {
        if (!expanded) return
        if (viewThreadId != null) {
            drafts.remove(viewThreadId)
            viewThreadId = null
            userInList = true
            syncVisibility()
            publish()
        } else {
            handleCollapse()
        }
    }

    private fun handleDraftChanged(
        threadId: String,
        text: String,
        expectedSession: Long,
        expectedSourceId: String,
        expectedRevision: Long,
    ) {
        if (!expanded || viewThreadId != threadId) return
        if (expectedSession != session) return
        if (text.isEmpty()) {
            drafts.remove(threadId)
            publish()
            return
        }
        val existing = drafts[threadId]
        if (existing != null && existing.session == session && existing.threadId == threadId) {
            drafts[threadId] = existing.copy(text = text)
            return
        }
        drafts[threadId] = DraftRecord(
            text = text,
            session = expectedSession,
            threadId = threadId,
            sourceId = expectedSourceId,
            revision = expectedRevision,
            version = ++draftVersionCounter,
        )
        publish()
    }

    private fun handleSendReply(
        text: String,
        expectedSession: Long,
        expectedThreadId: String,
        expectedSourceId: String,
        expectedRevision: Long,
        expectedDraftVersion: Long,
    ) {
        if (state != SessionState.READY || locked || !expanded) return
        val threadId = viewThreadId ?: return
        if (replyPending) return
        if (text.isBlank()) return
        if (expectedSession != session || expectedThreadId != threadId) {
            notice = Notice.REPLY_UNAVAILABLE
            noticeId += 1
            publish()
            return
        }
        val record = threads[threadId] ?: return
        val ref = threadSource[threadId]
        val action = if (ref != null && record.replyAvailable) {
            registry.current(ref.sourceId, session, ref.revision)
        } else {
            null
        }
        if (ref == null || action == null || !record.replyAvailable) {
            notice = Notice.REPLY_UNAVAILABLE
            noticeId += 1
            publish()
            return
        }
        val draft = drafts[threadId]
        if (draft == null || draft.threadId != threadId || draft.text != text) {
            notice = Notice.REPLY_UNAVAILABLE
            noticeId += 1
            publish()
            return
        }
        val draftRouteMatches = draft.session == session &&
            draft.sourceId == ref.sourceId &&
            draft.revision == ref.revision
        if (!draftRouteMatches) {
            drafts[threadId] = draft.copy(
                session = session,
                sourceId = ref.sourceId,
                revision = ref.revision,
                version = ++draftVersionCounter,
            )
            notice = Notice.REPLY_UNAVAILABLE
            noticeId += 1
            publish()
            return
        }
        val expectedRouteMatches = expectedSourceId == ref.sourceId &&
            expectedRevision == ref.revision
        val versionMatches = expectedDraftVersion == draft.version ||
            (expectedDraftVersion == 0L && draft.version == 1L)
        if (!expectedRouteMatches || !versionMatches) {
            notice = Notice.REPLY_UNAVAILABLE
            noticeId += 1
            publish()
            return
        }
        replyPending = true
        replyPendingThread = threadId
        publish()
        val request = DispatchRequest(
            sourceId = ref.sourceId,
            threadId = threadId,
            session = session,
            revision = ref.revision,
            text = text,
            unlocked = !locked,
            enabled = overlayEnabled && state == SessionState.READY,
            selectedThreadId = viewThreadId,
            replyAvailable = record.replyAvailable,
        )
        val result = dispatcher.dispatch(request)
        replyPending = false
        replyPendingThread = null
        when (result) {
            is DispatchResult.HandedOff -> {
                drafts.remove(threadId)
                notice = Notice.REPLY_HANDED_OFF
                noticeId += 1
            }
            is DispatchResult.Failed -> {
                notice = Notice.REPLY_FAILED
                noticeId += 1
            }
            is DispatchResult.Blocked -> {
                if (result.reason == BlockReason.STALE) {
                    notice = Notice.REPLY_UNAVAILABLE
                    noticeId += 1
                }
            }
        }
        publish()
    }

    private fun handleOpenDiscord() {
        val ref = viewThreadId?.let { threadSource[it] }
        val action = ref?.let { registry.current(it.sourceId, session, it.revision) }
        mainHandler.post {
            val outcome = try {
                sender.openContent(action)
            } catch (t: Throwable) {
                OpenOutcome.UNAVAILABLE
            }
            enqueue(Event.OpenDiscordResult(outcome))
        }
    }

    private fun handleOpenDiscordResult(outcome: OpenOutcome) {
        if (outcome == OpenOutcome.UNAVAILABLE) {
            notice = Notice.DISCORD_UNAVAILABLE
            noticeId += 1
            publish()
        }
    }

    private fun handleMarkSeen(threadId: String) {
        if (state != SessionState.READY || locked || !expanded || viewThreadId != threadId) return
        val record = threads[threadId] ?: return
        if (record.unread <= 0) return
        val command = jsonObject {
            put("type", "seen")
            put("session", session)
            put("threadId", threadId)
        }
        if (sendCommand(command)) publish()
    }

    private fun handleScreenOff() {
        locked = true
        endSession(sendReset = true)
        state = if (overlayEnabled) SessionState.LOCKED else SessionState.OFF
        errorKind = ErrorKind.NONE
        publish()
    }

    private fun handleSetEnabled(enabled: Boolean) {
        if (!enabled) {
            overlayEnabled = false
            overlayEnabledFlag = false
            preferences.overlayEnabled = false
            unregisterLifecycleReceiver()
            endSession(sendReset = true)
            state = SessionState.OFF
            errorKind = ErrorKind.NONE
            notice = Notice.NONE
            publish()
            return
        }
        notificationAccess = AccessState.notificationAccessGranted(appContext)
        overlayAccess = AccessState.overlayGranted(appContext)
        if (!notificationAccess || !overlayAccess) {
            overlayEnabled = false
            overlayEnabledFlag = false
            preferences.overlayEnabled = false
            state = SessionState.NEEDS_ACCESS
            errorKind = ErrorKind.NONE
            publish()
            return
        }
        overlayEnabled = true
        overlayEnabledFlag = true
        preferences.overlayEnabled = true
        registerLifecycleReceiver()
        refreshFromSystem()
    }

    private fun handleOverlayAttachFailed() {
        notificationAccess = AccessState.notificationAccessGranted(appContext)
        overlayAccess = AccessState.overlayGranted(appContext)
        endSession(sendReset = true)
        overlayEnabled = false
        overlayEnabledFlag = false
        preferences.overlayEnabled = false
        unregisterLifecycleReceiver()
        if (!overlayAccess) {
            state = SessionState.NEEDS_ACCESS
            errorKind = ErrorKind.NONE
        } else {
            state = SessionState.ERROR
            errorKind = ErrorKind.OVERLAY
        }
        publish()
    }

    private fun enterError(kind: ErrorKind) {
        errorKind = kind
        state = SessionState.ERROR
        overlayEnabled = false
        overlayEnabledFlag = false
        preferences.overlayEnabled = false
        unregisterLifecycleReceiver()
        endSession(sendReset = true)
        core.shutdown()
        val reset = jsonObject {
            put("type", "reset")
            put("session", session)
        }
        core.send(reset)
        publish()
    }

    private fun clearEphemeral() {
        threads.clear()
        drafts.clear()
        threadSource.clear()
        sourceThread.clear()
        sourceIcons.clear()
        revisions.clear()
        revisionCounter = 0L
        draftVersionCounter = 0L
        unreadTotal = 0
        viewThreadId = null
        expanded = false
        userInList = false
        notice = Notice.NONE
        replyPending = false
        replyPendingThread = null
        rustSelected = null
        rustVisible = false
    }

    private fun endSession(sendReset: Boolean) {
        val hadSession = session > 0L
        registry.endSession()
        clearEphemeral()
        lastSequence = 0L
        if (sendReset && hadSession) {
            session += 1
            val command = jsonObject {
                put("type", "reset")
                put("session", session)
            }
            core.send(command)
        } else if (!sendReset) {
            session += 1
        }
        registry.beginSession(session)
    }

    private fun pruneRevisions() {
        val live = sourceThread.keys
        val iterator = revisions.keys.iterator()
        while (iterator.hasNext()) {
            if (!live.contains(iterator.next())) iterator.remove()
        }
    }

    private fun registerLifecycleReceiver() {
        if (receiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(appContext, lifecycleReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        } catch (t: Throwable) {
            receiverRegistered = false
        }
    }

    private fun unregisterLifecycleReceiver() {
        if (!receiverRegistered) return
        try {
            appContext.unregisterReceiver(lifecycleReceiver)
        } catch (t: Throwable) {
        }
        receiverRegistered = false
    }

    private fun publish() {
        processingAllowed = overlayEnabled && state == SessionState.READY && !locked
        overlayEnabledFlag = overlayEnabled
        val snapshot = buildState()
        latestState = snapshot
        mainHandler.post {
            for (observer in observers) {
                try {
                    observer(snapshot)
                } catch (t: Throwable) {
                }
            }
            try {
                val controller = overlayController ?: OverlayController(appContext, this).also { overlayController = it }
                controller.render(snapshot.overlay)
            } catch (t: Throwable) {
                Log.e("Slipstream", "overlay render failed", t)
            }
        }
    }

    private fun buildState(): CoordinatorState {
        val sorted = threads.values.sortedWith(
            compareByDescending<ThreadRecord> { it.updatedAt }.thenBy { it.threadId },
        )
        val visible = overlayEnabled && state == SessionState.READY && !locked
        val selected = if (expanded) viewThreadId?.takeIf { threads.containsKey(it) } else null
        val page = when {
            selected != null -> PanelPage.READING
            sorted.isEmpty() -> PanelPage.WAITING
            else -> PanelPage.RECENT
        }
        val selectedRecord = selected?.let { threads[it] }
        val selectedRef = selected?.let { threadSource[it] }
        val canReply = selectedRecord != null &&
            selectedRef != null &&
            selectedRecord.replyAvailable &&
            registry.current(selectedRef.sourceId, session, selectedRef.revision) != null
        val uiThreads = sorted.map { record ->
            val ref = threadSource[record.threadId]
            val reply = record.replyAvailable &&
                ref != null &&
                registry.current(ref.sourceId, session, ref.revision) != null
            UiThread(
                threadId = record.threadId,
                title = record.title,
                context = record.context,
                preview = record.preview,
                unread = record.unread,
                replyAvailable = reply,
                contentAvailable = record.contentAvailable,
                updatedAt = record.updatedAt,
                messages = record.messages,
                icon = ref?.let { sourceIcons[it.sourceId] } ?: record.messages.lastOrNull {
                    it.media?.avatar != null || it.media?.avatarUri != null
                }?.media,
            )
        }
        val draftRecord = selected?.let { drafts[it] }
        val draftStale = draftRecord != null && (
            draftRecord.session != session ||
                selectedRef == null ||
                draftRecord.sourceId != selectedRef.sourceId ||
                draftRecord.revision != selectedRef.revision
            )
        val overlay = OverlayUiState(
            visible = visible,
            expanded = expanded && visible,
            page = page,
            threads = uiThreads,
            selectedThreadId = selected,
            selectedSourceId = selectedRef?.sourceId,
            selectedRevision = selectedRef?.revision ?: 0L,
            session = session,
            unreadTotal = unreadTotal,
            draft = draftRecord?.text ?: "",
            draftVersion = draftRecord?.version ?: 0L,
            draftStale = draftStale,
            replyAvailable = canReply,
            replyPending = replyPending && replyPendingThread == selected,
            notice = notice,
            noticeId = noticeId,
            sessionState = state,
            error = errorKind,
        )
        return CoordinatorState(
            sessionState = state,
            overlayEnabled = overlayEnabled,
            notificationAccess = notificationAccess,
            overlayAccess = overlayAccess,
            listenerConnected = listenerConnected,
            error = errorKind,
            overlay = overlay,
        )
    }

    private fun initialState(): CoordinatorState {
        return CoordinatorState(
            sessionState = SessionState.OFF,
            overlayEnabled = false,
            notificationAccess = false,
            overlayAccess = false,
            listenerConnected = false,
            error = ErrorKind.NONE,
            overlay = OverlayUiState(
                visible = false,
                expanded = false,
                page = PanelPage.WAITING,
                threads = emptyList(),
                selectedThreadId = null,
                selectedSourceId = null,
                selectedRevision = 0L,
                session = 0L,
                unreadTotal = 0,
                draft = "",
                draftVersion = 0L,
                draftStale = false,
                replyAvailable = false,
                replyPending = false,
                notice = Notice.NONE,
                noticeId = 0L,
                sessionState = SessionState.OFF,
                error = ErrorKind.NONE,
            ),
        )
    }
}
