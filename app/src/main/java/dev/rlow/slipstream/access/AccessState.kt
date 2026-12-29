package dev.rlow.slipstream.access

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import dev.rlow.slipstream.notifications.DiscordListener

object AccessState {
    fun notificationAccessGranted(context: Context): Boolean {
        val enabled = try {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        } catch (t: Throwable) {
            null
        } ?: return false
        val expected = ComponentName(context, DiscordListener::class.java)
        for (entry in enabled.split(':')) {
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) continue
            val component = ComponentName.unflattenFromString(trimmed) ?: continue
            if (component.packageName == expected.packageName && component.className == expected.className) {
                return true
            }
        }
        return false
    }

    fun overlayGranted(context: Context): Boolean = try {
        Settings.canDrawOverlays(context)
    } catch (t: Throwable) {
        false
    }

    fun openNotificationAccessSettings(context: Context): Boolean {
        return launch(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    fun openOverlaySettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))
        return launch(context, intent)
    }

    private fun launch(context: Context, intent: Intent): Boolean {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            launchFallback(context)
        } catch (e: SecurityException) {
            launchFallback(context)
        }
    }

    private fun launchFallback(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_SETTINGS)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            false
        }
    }
}
