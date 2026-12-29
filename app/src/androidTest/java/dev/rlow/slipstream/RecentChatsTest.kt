package dev.rlow.slipstream

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rlow.slipstream.notifications.NotificationMedia
import dev.rlow.slipstream.overlay.OverlayPanelRoot
import dev.rlow.slipstream.overlay.ThreadListAdapter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class RecentChatsTest {
    @Test
    fun showsConversationArtUnreadAndFallbackInitial() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
            val panel = LayoutInflater.from(context).inflate(R.layout.overlay_panel, null) as OverlayPanelRoot
            panel.setBackgroundColor(Color.TRANSPARENT)
            panel.findViewById<TextView>(R.id.panelTitle).apply {
                setText(R.string.recent_chats)
                setPaddingRelative(dp(10), 0, dp(8), 0)
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_grip, 0, 0, 0)
            }
            panel.findViewById<View>(R.id.messageList).visibility = View.GONE
            val list = panel.findViewById<RecyclerView>(R.id.threadList)
            list.visibility = View.VISIBLE
            list.layoutManager = LinearLayoutManager(context)
            var selected = ""
            val adapter = ThreadListAdapter { selected = it }
            list.adapter = adapter
            val avatar = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            Canvas(avatar).apply {
                drawColor(0xFFA9B6F0.toInt())
                paint.color = 0xFF202037.toInt()
                drawCircle(48f, 70f, 39f, paint)
                paint.color = Color.WHITE
                drawCircle(36f, 53f, 5f, paint)
                drawCircle(60f, 53f, 5f, paint)
            }
            val server = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            Canvas(server).apply serverCanvas@{
                drawColor(Color.WHITE)
                context.getDrawable(R.drawable.ic_drift_mark_dark)!!.apply {
                    setBounds(22, 22, 74, 74)
                    draw(this@serverCanvas)
                }
            }
            fun thread(name: String, subtitle: String, body: String, count: Int, image: Bitmap?) =
                UiThread(name, name, subtitle, body, count, true, true, 1L, emptyList(), image?.let {
                    NotificationMedia(it, null, null)
                })
            adapter.submit(listOf(
                thread("# squad", "Night shift", "Ren: same lobby?", 2, server),
                thread("Mika", "", "yeah, we’re at the ridge", 1, avatar),
                thread("Sol", "", "one more after this?", 0, null),
            ))
            panel.measure(
                View.MeasureSpec.makeMeasureSpec(dp(320), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(408), View.MeasureSpec.AT_MOST),
            )
            panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
            val first = list.findViewHolderForAdapterPosition(0)!!.itemView
            assertEquals("2", first.findViewById<TextView>(R.id.threadBadge).text)
            assertEquals(View.GONE, first.findViewById<View>(R.id.threadInitial).visibility)
            val last = list.findViewHolderForAdapterPosition(2)!!.itemView
            assertEquals("S", last.findViewById<TextView>(R.id.threadInitial).text)
            last.performClick()
            assertEquals("Sol", selected)
            if (InstrumentationRegistry.getArguments().getString("exportFixture") == "true") {
                val image = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
                panel.draw(Canvas(image))
                File(context.cacheDir, "fixture-recent.png").outputStream().use {
                    image.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }
}
