package dev.rlow.slipstream.notifications

import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle

interface ReplyAction {
    val sourceId: String
    val threadId: String
    val session: Long
    val revision: Long
    val packageName: String
    val notificationKey: String
    val userId: Int
    val resultKey: String
    val allowsFreeForm: Boolean
    val hasContentAction: Boolean
}

data class LiveReplyAction(
    override val sourceId: String,
    override val threadId: String = "",
    override val session: Long = 0L,
    override val revision: Long = 0L,
    override val packageName: String,
    override val notificationKey: String,
    override val userId: Int,
    override val resultKey: String,
    override val allowsFreeForm: Boolean,
    override val hasContentAction: Boolean,
    val replyIntent: PendingIntent,
    val remoteInputs: Array<RemoteInput>,
    val contentIntent: PendingIntent?,
) : ReplyAction

class ActionRegistry<T : ReplyAction> {
    private val lock = Any()
    private var session: Long = -1L
    private val entries = HashMap<String, Entry<T>>()

    private data class Entry<T>(
        val threadId: String,
        val session: Long,
        val revision: Long,
        val payload: T,
    )

    fun beginSession(session: Long) {
        synchronized(lock) {
            this.session = session
            entries.clear()
        }
    }

    fun register(sourceId: String, threadId: String, session: Long, revision: Long, payload: T): Boolean {
        synchronized(lock) {
            if (session != this.session) return false
            if (payload.sourceId != sourceId || payload.threadId != threadId) return false
            entries[sourceId] = Entry(threadId, session, revision, payload)
            return true
        }
    }

    fun current(sourceId: String, session: Long, revision: Long): T? {
        synchronized(lock) {
            if (session != this.session) return null
            val entry = entries[sourceId] ?: return null
            if (entry.session != session || entry.revision != revision) return null
            return entry.payload
        }
    }

    fun invalidate(sourceId: String) {
        synchronized(lock) {
            entries.remove(sourceId)
        }
    }

    fun invalidateThread(threadId: String) {
        synchronized(lock) {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value.threadId == threadId) iterator.remove()
            }
        }
    }

    fun invalidateAll() {
        synchronized(lock) {
            entries.clear()
        }
    }

    fun endSession() {
        synchronized(lock) {
            entries.clear()
            session = -1L
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }
}

enum class SendOutcome { SENT, CANCELED, SECURITY, FAILED }

enum class OpenOutcome { OPENED, UNAVAILABLE }

interface ReplySender<T : ReplyAction> {
    fun sendReply(action: T, text: String): SendOutcome
    fun openContent(action: T?): OpenOutcome
}

class AndroidReplySender(private val context: Context) : ReplySender<LiveReplyAction> {
    override fun sendReply(action: LiveReplyAction, text: String): SendOutcome {
        return try {
            val resultIntent = Intent()
            val results = Bundle()
            results.putCharSequence(action.resultKey, text)
            RemoteInput.addResultsToIntent(action.remoteInputs, resultIntent, results)
            action.replyIntent.send(context, 0, resultIntent)
            SendOutcome.SENT
        } catch (e: PendingIntent.CanceledException) {
            SendOutcome.CANCELED
        } catch (e: SecurityException) {
            SendOutcome.SECURITY
        } catch (e: IllegalArgumentException) {
            SendOutcome.FAILED
        } catch (e: RuntimeException) {
            SendOutcome.FAILED
        }
    }

    override fun openContent(action: LiveReplyAction?): OpenOutcome {
        val content = action?.contentIntent
        if (content != null) {
            try {
                content.send()
                return OpenOutcome.OPENED
            } catch (e: PendingIntent.CanceledException) {
            } catch (e: SecurityException) {
            } catch (e: RuntimeException) {
            }
        }
        return openDiscordApp()
    }

    private fun openDiscordApp(): OpenOutcome {
        return try {
            val launch = context.packageManager.getLaunchIntentForPackage(DISCORD_PACKAGE) ?: return OpenOutcome.UNAVAILABLE
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            OpenOutcome.OPENED
        } catch (e: ActivityNotFoundException) {
            OpenOutcome.UNAVAILABLE
        } catch (e: SecurityException) {
            OpenOutcome.UNAVAILABLE
        } catch (e: RuntimeException) {
            OpenOutcome.UNAVAILABLE
        }
    }
}
