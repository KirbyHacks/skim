package dev.rlow.slipstream

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rlow.slipstream.overlay.Edge
import dev.rlow.slipstream.settings.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreferencesInstrumentedTest {
    private lateinit var prefs: Preferences

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences(Preferences.FILE_NAME, 0).edit().clear().commit()
        prefs = Preferences(context)
    }

    @Test
    fun storesOnlyOptInAndNormalizedGeometry() {
        assertFalse(prefs.overlayEnabled)
        prefs.overlayEnabled = true
        prefs.setEdge(Preferences.ORIENTATION_LANDSCAPE, Edge.LEFT)
        prefs.setAnchor(Preferences.ORIENTATION_LANDSCAPE, 0.6f)
        prefs.setHeightFraction(Preferences.ORIENTATION_LANDSCAPE, 0.7f)
        val reloaded = Preferences(InstrumentationRegistry.getInstrumentation().targetContext)
        assertEquals(true, reloaded.overlayEnabled)
        assertEquals(Edge.LEFT, reloaded.edge(Preferences.ORIENTATION_LANDSCAPE))
        assertEquals(0.6f, reloaded.anchor(Preferences.ORIENTATION_LANDSCAPE), 0.001f)
        assertEquals(0.7f, reloaded.heightFraction(Preferences.ORIENTATION_LANDSCAPE), 0.001f)
    }
}
