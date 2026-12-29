package dev.rlow.slipstream.notifications

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.rlow.slipstream.BuildConfig
import dev.rlow.slipstream.SessionCoordinator

const val DISCORD_PACKAGE = "com.discord"

data class ExtractedNotification(
    val raw: RawNotification,
    val action: LiveReplyAction?,
)

class DiscordListener : NotificationListenerService() {
    @Volatile
    private var connected = false

    private val userScope: String = "u" + Process.myUserHandle().hashCode()

    private val provider = object : SessionCoordinator.ActiveNotificationProvider {
        override fun fetchActive(): List<ExtractedNotification> {
            if (!connected) return emptyList()
            val active: Array<StatusBarNotification>? = try {
                activeNotifications
            } catch (t: Throwable) {
                null
            }
            if (active == null) return emptyList()
            val out = ArrayList<ExtractedNotification>()
            for (sbn in active) {
                if (sbn.packageName != DISCORD_PACKAGE) continue
                if (!isCurrentUser(sbn)) continue
                val extracted = try {
                    extract(sbn)
                } catch (t: Throwable) {
                    null
                } ?: continue
                out.add(extracted)
                if (out.size >= MAX_ACTIVE) break
            }
            return out
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        if (BuildConfig.DEBUG) CapabilityReport.listenerConnected = true
        SessionCoordinator.get(applicationContext).onListenerConnected(provider)
    }

    override fun onListenerDisconnected() {
        connected = false
        if (BuildConfig.DEBUG) CapabilityReport.listenerConnected = false
        super.onListenerDisconnected()
        SessionCoordinator.get(applicationContext).onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        handlePosted(sbn)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        handlePosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        handleRemoved(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        handleRemoved(sbn)
    }

    private fun handlePosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName != DISCORD_PACKAGE) return
        val coordinator = SessionCoordinator.get(applicationContext)
        if (!coordinator.isProcessingAllowed()) return
        if (!isCurrentUser(sbn)) return
        val extracted = try {
            extract(sbn)
        } catch (t: Throwable) {
            null
        } ?: return
        if (BuildConfig.DEBUG) recordCapability(sbn, extracted)
        coordinator.onDiscordPosted(extracted)
    }

    private fun handleRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName != DISCORD_PACKAGE) return
        val coordinator = SessionCoordinator.get(applicationContext)
        if (!coordinator.isProcessingAllowed()) return
        if (!isCurrentUser(sbn)) return
        if (BuildConfig.DEBUG) CapabilityReport.recordRemoved()
        coordinator.onDiscordRemoved(NotificationMapper.sourceId(userScope, DISCORD_PACKAGE, sbn.key))
    }

    private fun isCurrentUser(sbn: StatusBarNotification): Boolean {
        return try {
            sbn.user == Process.myUserHandle()
        } catch (t: Throwable) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun recordCapability(sbn: StatusBarNotification, extracted: ExtractedNotification) {
        val notification = sbn.notification
        val extras = notification?.extras
        val rawMessages = extras?.get(Notification.EXTRA_MESSAGES) as? Array<*>
        val structured = rawMessages != null && rawMessages.isNotEmpty()
        val groupSummary = notification != null && (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val shortcut = !notification?.shortcutId.isNullOrBlank()
        val freeFormInputs = countFreeFormInputs(notification)
        val contentAction = extracted.action?.hasContentAction == true || notification?.contentIntent != null
        CapabilityReport.recordPosted(
            structured = structured,
            groupSummary = groupSummary,
            shortcut = shortcut,
            freeFormInputs = freeFormInputs,
            contentAction = contentAction,
            replyAvailable = extracted.raw.replyAvailable,
        )
    }

    private fun countFreeFormInputs(notification: Notification?): Int {
        val actions = notification?.actions ?: return 0
        var count = 0
        for (action in actions) {
            val inputs = action?.remoteInputs ?: continue
            for (input in inputs) {
                if (input != null && input.allowFreeFormInput && !input.resultKey.isNullOrBlank()) count++
            }
        }
        return count
    }

    @Suppress("DEPRECATION")
    private fun extract(sbn: StatusBarNotification): ExtractedNotification? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null
        val flags = notification.flags
        val isGroupSummary = (flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val isOngoing = sbn.isOngoing ||
            (flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        val progress = extras.getInt(Notification.EXTRA_PROGRESS, 0)
        val progressMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val progressIndeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        val hasProgress = NotificationMapper.isProgressActive(progress, progressMax, progressIndeterminate)
        val category = notification.category
        val isNonChatCategory = category != null && category in NON_CHAT_CATEGORIES

        val messages = extractMessages(notification)

        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val extraTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val extraText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        val summaryText = extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()

        val title = conversationTitle ?: extraTitle
        val context = subText ?: summaryText
        val plainText = extraText ?: bigText
        val shortcutId = notification.shortcutId
        val reply = resolveReplyAction(notification, sbn)
        val contentIntent = resolveContentIntent(notification)

        val raw = RawNotification(
            userScope = userScope,
            packageName = DISCORD_PACKAGE,
            key = sbn.key,
            shortcutId = shortcutId,
            title = title,
            context = context,
            text = plainText,
            messages = messages,
            isGroupSummary = isGroupSummary,
            isOngoing = isOngoing,
            hasProgress = hasProgress,
            isNonChatCategory = isNonChatCategory,
            timestamp = sbn.postTime,
            replyAvailable = reply != null,
            conversationIcon = notification.getLargeIcon(),
        )
        return ExtractedNotification(raw, reply)
    }

    private fun resolveReplyAction(notification: Notification, sbn: StatusBarNotification): LiveReplyAction? {
        val actions = notification.actions ?: return null
        var candidate: Notification.Action? = null
        var candidateInputs: Array<RemoteInput>? = null
        var candidateKey: String? = null
        var ambiguous = false
        for (action in actions) {
            if (action == null) continue
            val inputs = action.remoteInputs ?: continue
            val freeForm = ArrayList<RemoteInput>()
            for (input in inputs) {
                if (input != null && input.allowFreeFormInput && !input.resultKey.isNullOrBlank()) {
                    freeForm.add(input)
                }
            }
            if (freeForm.isEmpty()) continue
            if (freeForm.size > 1 || candidate != null) {
                ambiguous = true
                break
            }
            val nonNullInputs = ArrayList<RemoteInput>()
            for (input in inputs) {
                if (input != null) nonNullInputs.add(input)
            }
            candidate = action
            candidateInputs = nonNullInputs.toTypedArray()
            candidateKey = freeForm[0].resultKey
        }
        if (ambiguous) return null
        val chosen = candidate ?: return null
        val inputs = candidateInputs ?: return null
        val resultKey = candidateKey ?: return null
        val intent = chosen.actionIntent ?: return null
        if (!isTrustedPendingIntent(intent)) return null
        val contentIntent = resolveContentIntent(notification)
        return LiveReplyAction(
            sourceId = "",
            packageName = DISCORD_PACKAGE,
            notificationKey = sbn.key,
            userId = Process.myUserHandle().hashCode(),
            resultKey = resultKey,
            allowsFreeForm = true,
            hasContentAction = contentIntent != null,
            replyIntent = intent,
            remoteInputs = inputs,
            contentIntent = contentIntent,
        )
    }

    private fun resolveContentIntent(notification: Notification): PendingIntent? {
        val content = notification.contentIntent ?: return null
        return if (isTrustedPendingIntent(content)) content else null
    }

    private fun isTrustedPendingIntent(intent: PendingIntent): Boolean {
        return try {
            intent.creatorPackage == DISCORD_PACKAGE && intent.creatorUserHandle == Process.myUserHandle()
        } catch (t: Throwable) {
            false
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        internal fun extractMessages(notification: Notification): List<RawMessage> {
            val extras = notification.extras ?: return emptyList()
            val user = extras.get(Notification.EXTRA_MESSAGING_PERSON) as? Person
            val direct = extras.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION) &&
                !extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
            val entries = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return emptyList()
            val messages = if (Build.VERSION.SDK_INT >= 30) {
                Notification.MessagingStyle.Message.getMessagesFromBundleArray(entries)
            } else {
                entries.mapNotNull {
                    val data = it as? Bundle ?: return@mapNotNull null
                    val person = data.get("sender_person") as? Person
                        ?: data.getCharSequence("sender")?.let { name -> Person.Builder().setName(name).build() }
                    Notification.MessagingStyle.Message(data.getCharSequence("text") ?: "", data.getLong("time"), person)
                        .apply {
                            val mime = data.getString("type")
                            val uri = data.get("uri") as? Uri
                            if (mime != null && uri != null) setData(mime, uri)
                        }
                }
            }
            return messages
                .takeLast(NotificationMapper.MAX_MESSAGES)
                .map { message ->
                    val person = message.senderPerson
                    val own = (person == null && message.sender == null) ||
                        (!user?.key.isNullOrBlank() && person?.key == user?.key) ||
                        (!user?.uri.isNullOrBlank() && person?.uri == user?.uri)
                    val avatar = if (own) null else person?.icon ?: notification.getLargeIcon()?.takeIf { direct }
                    val media = message.dataUri?.takeIf {
                        message.dataMimeType?.startsWith("image/", ignoreCase = true) == true &&
                            (it.scheme == "content" || MediaLinks.isMedia(it.toString())) && it.toString().length <= 2048
                    }
                    RawMessage(
                        person?.name?.toString() ?: message.sender?.toString(),
                        message.text?.toString().orEmpty(),
                        message.timestamp,
                        avatar,
                        media?.toString(),
                        own,
                        message.dataMimeType,
                    )
                }
        }

        const val MAX_ACTIVE = 24
        @Suppress("InlinedApi")
        val NON_CHAT_CATEGORIES = setOf(
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_NAVIGATION,
            Notification.CATEGORY_TRANSPORT,
            Notification.CATEGORY_SYSTEM,
            Notification.CATEGORY_ALARM,
            Notification.CATEGORY_CALL,
            Notification.CATEGORY_MISSED_CALL,
            Notification.CATEGORY_VOICEMAIL,
            Notification.CATEGORY_LOCATION_SHARING,
            Notification.CATEGORY_STOPWATCH,
            Notification.CATEGORY_WORKOUT,
        )
    }
}
