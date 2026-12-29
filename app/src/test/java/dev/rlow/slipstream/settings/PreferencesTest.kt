package dev.rlow.slipstream.settings

import dev.rlow.slipstream.overlay.Edge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferencesTest {
    private class MemoryStore : KeyValueStore {
        val booleans = HashMap<String, Boolean>()
        val floats = HashMap<String, Float>()
        val strings = HashMap<String, String>()

        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = booleans[key] ?: defaultValue
        override fun putBoolean(key: String, value: Boolean) {
            booleans[key] = value
        }

        override fun getFloat(key: String, defaultValue: Float): Float = floats[key] ?: defaultValue
        override fun putFloat(key: String, value: Float) {
            floats[key] = value
        }

        override fun getString(key: String, defaultValue: String?): String? = strings[key] ?: defaultValue
        override fun putString(key: String, value: String) {
            strings[key] = value
        }
    }

    @Test
    fun defaultsAreNonContentAndOptOut() {
        val prefs = Preferences(MemoryStore())
        assertFalse(prefs.overlayEnabled)
        assertEquals(Edge.RIGHT, prefs.edge(Preferences.ORIENTATION_PORTRAIT))
        assertEquals(Edge.RIGHT, prefs.edge(Preferences.ORIENTATION_LANDSCAPE))
        assertEquals(Preferences.DEFAULT_ANCHOR, prefs.anchor(Preferences.ORIENTATION_PORTRAIT), 0f)
        assertEquals(Preferences.DEFAULT_HEIGHT_PORTRAIT, prefs.heightFraction(Preferences.ORIENTATION_PORTRAIT), 0f)
        assertEquals(Preferences.DEFAULT_HEIGHT_LANDSCAPE, prefs.heightFraction(Preferences.ORIENTATION_LANDSCAPE), 0f)
    }

    @Test
    fun orientationKeysAreIndependent() {
        val prefs = Preferences(MemoryStore())
        prefs.setEdge(Preferences.ORIENTATION_PORTRAIT, Edge.LEFT)
        prefs.setAnchor(Preferences.ORIENTATION_PORTRAIT, 0.8f)
        prefs.setHeightFraction(Preferences.ORIENTATION_PORTRAIT, 0.5f)
        assertEquals(Edge.LEFT, prefs.edge(Preferences.ORIENTATION_PORTRAIT))
        assertEquals(Edge.RIGHT, prefs.edge(Preferences.ORIENTATION_LANDSCAPE))
        assertEquals(0.8f, prefs.anchor(Preferences.ORIENTATION_PORTRAIT), 0f)
        assertEquals(Preferences.DEFAULT_ANCHOR, prefs.anchor(Preferences.ORIENTATION_LANDSCAPE), 0f)
        assertEquals(0.5f, prefs.heightFraction(Preferences.ORIENTATION_PORTRAIT), 0f)
        assertEquals(Preferences.DEFAULT_HEIGHT_LANDSCAPE, prefs.heightFraction(Preferences.ORIENTATION_LANDSCAPE), 0f)
    }

    @Test
    fun valuesAreClampedAndNormalized() {
        val prefs = Preferences(MemoryStore())
        prefs.setAnchor(Preferences.ORIENTATION_LANDSCAPE, 4f)
        assertEquals(1f, prefs.anchor(Preferences.ORIENTATION_LANDSCAPE), 0f)
        prefs.setAnchor(Preferences.ORIENTATION_LANDSCAPE, -2f)
        assertEquals(0f, prefs.anchor(Preferences.ORIENTATION_LANDSCAPE), 0f)
        prefs.setAnchor(Preferences.ORIENTATION_LANDSCAPE, Float.NaN)
        assertEquals(0f, prefs.anchor(Preferences.ORIENTATION_LANDSCAPE), 0f)
        prefs.setHeightFraction(Preferences.ORIENTATION_PORTRAIT, 9f)
        assertEquals(Preferences.MAX_HEIGHT_FRACTION, prefs.heightFraction(Preferences.ORIENTATION_PORTRAIT), 0f)
        prefs.setHeightFraction(Preferences.ORIENTATION_PORTRAIT, 0.01f)
        assertEquals(Preferences.MIN_HEIGHT_FRACTION, prefs.heightFraction(Preferences.ORIENTATION_PORTRAIT), 0f)
    }

    @Test
    fun unknownStoredEdgeFallsBackToRight() {
        val store = MemoryStore()
        store.putString("edge_1", "SOMEWHERE")
        val prefs = Preferences(store)
        assertEquals(Edge.RIGHT, prefs.edge(Preferences.ORIENTATION_PORTRAIT))
    }

    @Test
    fun overlayEnabledPersists() {
        val store = MemoryStore()
        val prefs = Preferences(store)
        prefs.overlayEnabled = true
        assertTrue(Preferences(store).overlayEnabled)
        prefs.overlayEnabled = false
        assertFalse(Preferences(store).overlayEnabled)
    }
}
