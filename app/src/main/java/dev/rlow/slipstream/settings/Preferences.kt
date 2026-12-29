package dev.rlow.slipstream.settings

import android.content.Context
import android.content.SharedPreferences
import dev.rlow.slipstream.overlay.Edge

interface KeyValueStore {
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getFloat(key: String, defaultValue: Float): Float
    fun putFloat(key: String, value: Float)
    fun getString(key: String, defaultValue: String?): String?
    fun putString(key: String, value: String)
}

class SharedPreferencesStore(private val prefs: SharedPreferences) : KeyValueStore {
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = prefs.getBoolean(key, defaultValue)
    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun getFloat(key: String, defaultValue: Float): Float = prefs.getFloat(key, defaultValue)
    override fun putFloat(key: String, value: Float) {
        prefs.edit().putFloat(key, value).apply()
    }

    override fun getString(key: String, defaultValue: String?): String? = prefs.getString(key, defaultValue)
    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
}

class Preferences(private val store: KeyValueStore) {
    constructor(context: Context) : this(
        SharedPreferencesStore(
            context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE),
        ),
    )

    var overlayEnabled: Boolean
        get() = store.getBoolean(KEY_ENABLED, false)
        set(value) {
            store.putBoolean(KEY_ENABLED, value)
        }

    fun edge(orientation: Int): Edge {
        val raw = store.getString(edgeKey(orientation), Edge.RIGHT.name)
        return if (raw == Edge.LEFT.name) Edge.LEFT else Edge.RIGHT
    }

    fun setEdge(orientation: Int, edge: Edge) {
        store.putString(edgeKey(orientation), edge.name)
    }

    fun anchor(orientation: Int): Float = clamp01(store.getFloat(anchorKey(orientation), DEFAULT_ANCHOR))

    fun setAnchor(orientation: Int, anchor: Float) {
        store.putFloat(anchorKey(orientation), clamp01(anchor))
    }

    fun heightFraction(orientation: Int): Float =
        clampFraction(store.getFloat(heightKey(orientation), defaultHeight(orientation)))

    fun setHeightFraction(orientation: Int, fraction: Float) {
        store.putFloat(heightKey(orientation), clampFraction(fraction))
    }

    companion object {
        const val FILE_NAME = "slipstream_prefs"
        const val ORIENTATION_LANDSCAPE = 0
        const val ORIENTATION_PORTRAIT = 1
        const val DEFAULT_ANCHOR = 0.25f
        const val DEFAULT_HEIGHT_LANDSCAPE = 0.78f
        const val DEFAULT_HEIGHT_PORTRAIT = 0.62f
        const val MIN_HEIGHT_FRACTION = 0.25f
        const val MAX_HEIGHT_FRACTION = 0.95f
        private const val KEY_ENABLED = "overlay_enabled"

        private fun edgeKey(orientation: Int): String = "edge_$orientation"
        private fun anchorKey(orientation: Int): String = "anchor_$orientation"
        private fun heightKey(orientation: Int): String = "height_$orientation"

        fun clamp01(value: Float): Float = if (value.isNaN()) 0f else value.coerceIn(0f, 1f)

        fun clampFraction(value: Float): Float =
            if (value.isNaN()) DEFAULT_HEIGHT_PORTRAIT else value.coerceIn(MIN_HEIGHT_FRACTION, MAX_HEIGHT_FRACTION)

        fun defaultHeight(orientation: Int): Float =
            if (orientation == ORIENTATION_LANDSCAPE) DEFAULT_HEIGHT_LANDSCAPE else DEFAULT_HEIGHT_PORTRAIT
    }
}
