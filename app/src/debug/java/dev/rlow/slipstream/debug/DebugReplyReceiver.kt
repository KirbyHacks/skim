package dev.rlow.slipstream.debug

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class DebugReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence("debug_reply")?.toString().orEmpty()
        try {
            context.openFileOutput("debug-reply.txt", Context.MODE_PRIVATE).use {
                it.write(("received=" + text.isNotEmpty() + " length=" + text.length).toByteArray())
            }
        } catch (_: Throwable) {
        }
    }
}
