package dev.rlow.slipstream

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rlow.slipstream.overlay.ChatAdapter
import dev.rlow.slipstream.overlay.OverlayPanelRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class HudTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun readingLayoutHasTransparentGapsAndNoSelfLabel() {
        instrumentation.runOnMainSync {
            fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
            val panel = LayoutInflater.from(context).inflate(R.layout.overlay_panel, null) as OverlayPanelRoot
            panel.setBackgroundColor(Color.TRANSPARENT)
            panel.findViewById<TextView>(R.id.panelTitle).text = "squad"
            panel.findViewById<View>(R.id.panelBack).visibility = View.VISIBLE
            panel.findViewById<View>(R.id.composerRow).visibility = View.VISIBLE
            panel.findViewById<View>(R.id.composerUnderline).visibility = View.VISIBLE
            val chat = panel.findViewById<RecyclerView>(R.id.messageList)
            chat.layoutManager = LinearLayoutManager(context, RecyclerView.VERTICAL, true)
            val adapter = ChatAdapter()
            chat.adapter = adapter
            adapter.submit(listOf(
                UiMessage("4", null, "give me two minutes", 4L),
                UiMessage("3", "Sol", "one more after this?", 3L),
                UiMessage("2", "Mika", "yeah, we’re at the ridge", 2L),
                UiMessage("1", "Ren", "same lobby?", 1L),
            ))
            panel.maxHeight = dp(226)
            panel.measure(
                View.MeasureSpec.makeMeasureSpec(dp(320), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(400), View.MeasureSpec.AT_MOST),
            )
            panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
            val self = chat.findViewHolderForAdapterPosition(0)!!.itemView
            assertEquals(View.GONE, self.findViewById<View>(R.id.avatar).visibility)
            assertEquals("give me two minutes", self.findViewById<TextView>(R.id.messageText).text.toString())
            val incoming = chat.findViewHolderForAdapterPosition(1)!!.itemView
            assertEquals("Sol: one more after this?", incoming.findViewById<TextView>(R.id.messageText).text.toString())
            val image = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
            panel.draw(Canvas(image))
            assertEquals(0, Color.alpha(image.getPixel(panel.width - 1, panel.height / 2)))
            if (InstrumentationRegistry.getArguments().getString("exportFixture") == "true") {
                File(context.cacheDir, "fixture-panel.png").outputStream().use {
                    image.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }

    @Test
    fun fixtureHasAnimatedFrames() {
        val source = ImageDecoder.createSource(context.resources, R.raw.campfire)
        assertTrue(ImageDecoder.decodeDrawable(source) is AnimatedImageDrawable)
    }
}
