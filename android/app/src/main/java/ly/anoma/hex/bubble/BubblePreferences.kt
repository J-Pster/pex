package ly.anoma.hex.bubble

import android.content.Context

/** Persisted customization and behavior settings for the Floating Bubble overlay. */
internal class BubblePreferences(context: Context) {
    companion object {
        const val PREFS_NAME = "bubble"
        val SCALE_OPTIONS = listOf(0.70f, 0.85f, 1.00f, 1.15f)
        const val DEFAULT_SCALE = 0.85f
        const val MIN_OPACITY = 0.45f
        const val MAX_OPACITY = 1.00f
        const val DEFAULT_OPACITY = 0.92f
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var scale: Float
        get() = prefs.getFloat("scale", DEFAULT_SCALE).coerceIn(0.65f, 1.25f)
        set(value) { prefs.edit().putFloat("scale", value.coerceIn(0.65f, 1.25f)).apply() }

    var opacity: Float
        get() = prefs.getFloat("opacity", DEFAULT_OPACITY).coerceIn(MIN_OPACITY, MAX_OPACITY)
        set(value) { prefs.edit().putFloat("opacity", value.coerceIn(MIN_OPACITY, MAX_OPACITY)).apply() }

    /** Shrinks the idle bubble into a slim edge handle after 6 seconds of inactivity. */
    var autoShrink: Boolean
        get() = prefs.getBoolean("autoShrink", true)
        set(value) { prefs.edit().putBoolean("autoShrink", value).apply() }

    /** Hides the idle bubble unless an editable text field is currently focused. */
    var showOnlyInTextFields: Boolean
        get() = prefs.getBoolean("showOnlyInTextFields", false)
        set(value) { prefs.edit().putBoolean("showOnlyInTextFields", value).apply() }

    var autoPaste: Boolean
        get() = prefs.getBoolean("autoPaste", true)
        set(value) { prefs.edit().putBoolean("autoPaste", value).apply() }

    var autoCopy: Boolean
        get() = prefs.getBoolean("autoCopy", true)
        set(value) { prefs.edit().putBoolean("autoCopy", value).apply() }

    var haptics: Boolean
        get() = prefs.getBoolean("haptics", true)
        set(value) { prefs.edit().putBoolean("haptics", value).apply() }

    /** Lets the user pause/resume the bubble overlay from Home without disabling Accessibility. */
    var paused: Boolean
        get() = prefs.getBoolean("paused", false)
        set(value) { prefs.edit().putBoolean("paused", value).apply() }

    var savedX: Int
        get() = prefs.getInt("bubble_x", -1)
        set(value) { prefs.edit().putInt("bubble_x", value).apply() }

    var savedY: Int
        get() = prefs.getInt("bubble_y", -1)
        set(value) { prefs.edit().putInt("bubble_y", value).apply() }
}
