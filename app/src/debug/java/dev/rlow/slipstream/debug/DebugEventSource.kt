package dev.rlow.slipstream.debug

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.os.Build
import androidx.core.content.FileProvider
import dev.rlow.slipstream.R
import dev.rlow.slipstream.SessionCoordinator
import dev.rlow.slipstream.notifications.DISCORD_PACKAGE
import dev.rlow.slipstream.notifications.DiscordListener
import dev.rlow.slipstream.notifications.RawMessage
import dev.rlow.slipstream.notifications.ExtractedNotification
import dev.rlow.slipstream.notifications.LiveReplyAction
import dev.rlow.slipstream.notifications.RawNotification
import java.io.File

object DebugEventSource {
    private const val USER_SCOPE = "debug"

    fun squadThread(): RawNotification = RawNotification(
        userScope = USER_SCOPE,
        packageName = DISCORD_PACKAGE,
        key = "debug:squad",
        shortcutId = "debug-shortcut-squad",
        title = "# squad",
        context = "Night shift",
        text = null,
        messages = listOf(
            RawMessage("Ren", "anyone on tonight?", 1_700_000_060_000L),
            RawMessage("Noa", "loading in", 1_700_000_120_000L),
            RawMessage("Mika", "take the left path", 1_700_000_180_000L),
            RawMessage("Sol", "I’ll cover the bridge", 1_700_000_240_000L),
            RawMessage("Ren", "same lobby?", 1_700_000_300_000L),
            RawMessage("Mika", "yeah, we’re at the ridge", 1_700_000_360_000L),
        ),
        isGroupSummary = false,
        isOngoing = false,
        hasProgress = false,
        isNonChatCategory = false,
        timestamp = 1_700_000_360_000L,
        replyAvailable = false,
    )

    fun secondThread(): RawNotification = RawNotification(
        userScope = USER_SCOPE,
        packageName = DISCORD_PACKAGE,
        key = "debug:dm",
        shortcutId = "debug-shortcut-dm",
        title = "A very long display name that should ellipsize cleanly in the header",
        context = "Direct message",
        text = null,
        messages = listOf(
            RawMessage("A very long display name that should ellipsize cleanly", "こんにちは 🌊 ready when you are", 1_700_000_420_000L),
            RawMessage("A very long display name that should ellipsize cleanly", "first line\nsecond line\nthird line with a long URL https://example.invalid/some/really/long/path/that/keeps/going/without/any/spaces/at/all/0123456789", 1_700_000_480_000L),
        ),
        isGroupSummary = false,
        isOngoing = false,
        hasProgress = false,
        isNonChatCategory = false,
        timestamp = 1_700_000_480_000L,
        replyAvailable = false,
    )

    fun thirdThread(): RawNotification = RawNotification(
        userScope = USER_SCOPE,
        packageName = DISCORD_PACKAGE,
        key = "debug:plain",
        shortcutId = null,
        title = "# squad",
        context = null,
        text = "A plain notification with no sender and no structured messages.",
        messages = emptyList(),
        isGroupSummary = false,
        isOngoing = false,
        hasProgress = false,
        isNonChatCategory = false,
        timestamp = 1_700_000_540_000L,
        replyAvailable = false,
    )

    fun groupSummary(): RawNotification = RawNotification(
        userScope = USER_SCOPE,
        packageName = DISCORD_PACKAGE,
        key = "debug:summary",
        shortcutId = null,
        title = "Discord",
        context = null,
        text = "2 new messages",
        messages = emptyList(),
        isGroupSummary = true,
        isOngoing = false,
        hasProgress = false,
        isNonChatCategory = false,
        timestamp = 1_700_000_600_000L,
        replyAvailable = false,
    )

    fun progressNotification(): RawNotification = RawNotification(
        userScope = USER_SCOPE,
        packageName = DISCORD_PACKAGE,
        key = "debug:progress",
        shortcutId = null,
        title = "Uploading",
        context = null,
        text = "42%",
        messages = emptyList(),
        isGroupSummary = false,
        isOngoing = false,
        hasProgress = true,
        isNonChatCategory = false,
        timestamp = 1_700_000_660_000L,
        replyAvailable = false,
    )

    fun replyThread(context: Context): ExtractedNotification {
        val raw = RawNotification(
            userScope = USER_SCOPE,
            packageName = DISCORD_PACKAGE,
            key = "debug:reply",
            shortcutId = "debug-shortcut-reply",
            title = "# reply test",
            context = "Debug only",
            text = null,
            messages = listOf(
                RawMessage("Tester", "Send a reply to test the composer.", 1_700_000_720_000L),
            ),
            isGroupSummary = false,
            isOngoing = false,
            hasProgress = false,
            isNonChatCategory = false,
            timestamp = 1_700_000_720_000L,
            replyAvailable = true,
        )
        val intent = Intent(context, DebugReplyReceiver::class.java).setAction("dev.rlow.slipstream.debug.REPLY")
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(context, 0, intent, flags)
        val input = RemoteInput.Builder("debug_reply").setLabel("Reply").build()
        val action = LiveReplyAction(
            sourceId = "",
            packageName = DISCORD_PACKAGE,
            notificationKey = raw.key,
            userId = 0,
            resultKey = "debug_reply",
            allowsFreeForm = true,
            hasContentAction = false,
            replyIntent = pending,
            remoteInputs = arrayOf(input),
            contentIntent = null,
        )
        return ExtractedNotification(raw, action)
    }

    fun injectReply(context: Context) {
        SessionCoordinator.get(context.applicationContext).injectSynthetic(replyThread(context))
    }

    fun injectMedia(context: Context) {
        val folder = File(context.cacheDir, "fixtures").apply { mkdirs() }
        val file = File(folder, "campfire.gif")
        context.resources.openRawResource(R.raw.campfire).use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fixture", file)
        val imageFile = File(folder, "camp.png")
        context.resources.openRawResource(R.raw.camp).use { input ->
            imageFile.outputStream().use { output -> input.copyTo(output) }
        }
        val imageUri = FileProvider.getUriForFile(context, "${context.packageName}.fixture", imageFile)
        val bitmap = Bitmap.createBitmap(56, 56, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(0xFF9CAAFA.toInt())
        paint.color = 0xFF202038.toInt()
        canvas.drawCircle(28f, 42f, 23f, paint)
        paint.color = -1
        canvas.drawCircle(21f, 31f, 3f, paint)
        canvas.drawCircle(35f, 31f, 3f, paint)
        val user = Person.Builder().setName("Local").setKey("local").build()
        val sender = Person.Builder().setName("Mika").setIcon(Icon.createWithBitmap(bitmap)).build()
        val style = Notification.MessagingStyle(user)
            .setGroupConversation(true)
            .addMessage("same lobby?", 1L, sender)
            .addMessage("give me two minutes", 2L, user)
            .addMessage(Notification.MessagingStyle.Message("camp here?", 3L, sender).setData("image/gif", uri))
            .addMessage(Notification.MessagingStyle.Message("view from camp", 4L, sender).setData("image/png", imageUri))
        val notification = Notification.Builder(context, "fixture").setStyle(style).build()
        val fixture = replyThread(context)
        val raw = fixture.raw.copy(
            title = "# camp",
            key = "debug:camp",
            shortcutId = "debug-shortcut-camp",
            messages = DiscordListener.extractMessages(notification),
        )
        SessionCoordinator.get(context.applicationContext).injectSynthetic(
            ExtractedNotification(raw, fixture.action?.copy(notificationKey = raw.key)),
        )
    }

    fun injectSquad(context: Context) {
        SessionCoordinator.get(context.applicationContext).injectSynthetic(squadThread())
    }

    private var updates = 0

    fun updateSquad(context: Context) {
        val fixture = squadThread()
        val next = ++updates
        val message = RawMessage("Ren", "next round $next", fixture.timestamp + next * 1000L)
        SessionCoordinator.get(context.applicationContext).injectSynthetic(
            fixture.copy(messages = listOf(message), timestamp = message.timestamp),
        )
    }

    fun injectLink(context: Context) {
        val fixture = squadThread()
        val url = "https://tenor.com/view/cat-waving-cat-gif-8743971920290958563"
        SessionCoordinator.get(context.applicationContext).injectSynthetic(
            fixture.copy(
                key = "debug:link",
                shortcutId = "debug-shortcut-link",
                title = "# GIF link",
                messages = listOf(RawMessage("Ren", url, fixture.timestamp)),
            ),
        )
    }

    fun injectSecond(context: Context) {
        SessionCoordinator.get(context.applicationContext).injectSynthetic(secondThread())
    }

    fun injectThird(context: Context) {
        SessionCoordinator.get(context.applicationContext).injectSynthetic(thirdThread())
    }

    fun injectIgnored(context: Context) {
        val coordinator = SessionCoordinator.get(context.applicationContext)
        coordinator.injectSynthetic(groupSummary())
        coordinator.injectSynthetic(progressNotification())
    }

    fun clear(context: Context) {
        SessionCoordinator.get(context.applicationContext).clearSynthetic()
    }
}
