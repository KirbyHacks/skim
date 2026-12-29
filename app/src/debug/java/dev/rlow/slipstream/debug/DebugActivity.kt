package dev.rlow.slipstream.debug

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import dev.rlow.slipstream.R
import dev.rlow.slipstream.notifications.CapabilityReport

class DebugActivity : AppCompatActivity() {
    private lateinit var reportView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density + 0.5f).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0B0B"))
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0B0B"))
            addView(root)
        }
        setContentView(scroll)

        root.addView(TextView(this).apply {
            text = getString(R.string.debug_report_heading)
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
        })
        reportView = TextView(this).apply {
            setTextColor(Color.parseColor("#E6E6E6"))
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(12), 0, dp(12))
        }
        root.addView(reportView)

        addButton(root, R.string.debug_feed_reply) { DebugEventSource.injectReply(this) }
        addButton(root, R.string.debug_feed_media) { DebugEventSource.injectMedia(this) }
        addButton(root, R.string.debug_feed_squad) { DebugEventSource.injectSquad(this) }
        addButton(root, R.string.debug_update_squad) { DebugEventSource.updateSquad(this) }
        addButton(root, R.string.debug_feed_link) { DebugEventSource.injectLink(this) }
        addButton(root, R.string.debug_feed_second) { DebugEventSource.injectSecond(this) }
        addButton(root, R.string.debug_feed_third) { DebugEventSource.injectThird(this) }
        addButton(root, R.string.debug_feed_ignored) { DebugEventSource.injectIgnored(this) }
        addButton(root, R.string.debug_clear) { DebugEventSource.clear(this) }
        addButton(root, R.string.debug_refresh) { refreshReport() }

        root.addView(TextView(this).apply {
            text = getString(R.string.debug_hint)
            setTextColor(Color.parseColor("#AAAAAA"))
            textSize = 12f
            setPadding(0, dp(16), 0, 0)
        })
        refreshReport()
    }

    override fun onResume() {
        super.onResume()
        refreshReport()
    }

    private fun addButton(parent: LinearLayout, labelRes: Int, action: () -> Unit) {
        val density = resources.displayMetrics.density
        val button = Button(this).apply {
            text = getString(labelRes)
            isAllCaps = false
            gravity = Gravity.CENTER
            minHeight = (48 * density + 0.5f).toInt()
            setOnClickListener {
                action()
                refreshReport()
            }
        }
        parent.addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun refreshReport() {
        val report = CapabilityReport
        val text = buildString {
            appendLine("listenerConnected=" + report.listenerConnected)
            appendLine("discordObserved=" + report.discordObserved)
            appendLine("structuredText=" + report.structuredText)
            appendLine("groupSummary=" + report.groupSummaryObserved)
            appendLine("shortcutPresent=" + report.shortcutPresent)
            appendLine("freeFormInput=" + report.freeFormInputObserved)
            appendLine("contentAction=" + report.contentActionObserved)
            appendLine("replyAvailable=" + report.replyAvailableObserved)
            appendLine("postedCount=" + report.postedCount.get())
            appendLine("removedCount=" + report.removedCount.get())
            appendLine("replacedCount=" + report.replacedCount.get())
        }
        reportView.text = text
        reportView.visibility = View.VISIBLE
    }
}
