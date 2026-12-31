package io.github.genie.originos

import android.animation.ValueAnimator
import android.content.SharedPreferences

/** How one direction looks. 1 is as measured, everywhere. */
internal data class Style(
    val on: Boolean = true,
    val speed: Float = 1f,
    /** How much the window narrows towards the icon. */
    val bend: Float = 1f,
    /** How far its two ends come apart on the way. Goes along with [bend]. */
    val stretch: Float = 1f,
)

/** What the settings screen stores, and what the launcher and System UI read before every animation. */
internal data class Config(
    val on: Boolean = true,
    val open: Style = Style(),
    val close: Style = Style(),
    /** How high a window flies when it is flicked away. */
    val lift: Float = 1f,
    val corners: Float = 1f,
    /** A small window that goes to the side of the screen, and comes back. It belongs to System UI, so this is opt-in. */
    val minimize: Style = Style(on = false),
    val restore: Style = Style(on = false),
) {
    fun style(opening: Boolean) = if (opening) open else close
    fun window(restoring: Boolean) = if (restoring) restore else minimize

    companion object {
        /** The file the settings screen writes; LSPosed lets the launcher read it. */
        const val FILE = "tuning"

        /** Returns null if nothing should be animated. */
        fun active(stored: SharedPreferences?): Config? {
            if (property("enabled") == 0 || !ValueAnimator.areAnimatorsEnabled()) return null
            return read(stored).takeIf { it.on }
        }

        /** Stored values first; `persist.genie.*` properties, from before there was a screen, after them. */
        fun read(stored: SharedPreferences?): Config {
            fun percent(setting: Setting) =
                (stored?.takeIf { it.contains(setting.key) }?.getInt(setting.key, 100) ?: setting.property?.let(::property) ?: 100)
                    .coerceIn(setting.range) / 100f
            fun switch(key: String, property: String? = null, usual: Boolean = true) =
                if (stored != null && stored.contains(key)) stored.getBoolean(key, usual)
                else if (usual) property?.let(::property) != 0 else false
            // One switch for both, in the first version that had it.
            val window = switch("window_on", usual = false)
            return Config(
                switch(ON),
                Style(switch(OPEN_ON, "open"), percent(Setting.OPEN_SPEED), percent(Setting.OPEN_BEND), percent(Setting.OPEN_STRETCH)),
                Style(switch(CLOSE_ON, "close"), percent(Setting.CLOSE_SPEED), percent(Setting.CLOSE_BEND), percent(Setting.CLOSE_STRETCH)),
                percent(Setting.LIFT), percent(Setting.CORNERS),
                Style(switch(MINIMIZE_ON, usual = window), percent(Setting.MINIMIZE_SPEED), percent(Setting.MINIMIZE_BEND), percent(Setting.MINIMIZE_STRETCH)),
                Style(switch(RESTORE_ON, usual = window), percent(Setting.RESTORE_SPEED), percent(Setting.RESTORE_BEND), percent(Setting.RESTORE_STRETCH)))
        }

        const val ON = "on"
        const val OPEN_ON = "open_on"
        const val CLOSE_ON = "close_on"
        const val MINIMIZE_ON = "minimize_on"
        const val RESTORE_ON = "restore_on"

        private val get by lazy {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
        }

        private fun property(key: String) =
            runCatching { get.invoke(null, "persist.genie.$key", "") as String }.getOrNull()?.toIntOrNull()
    }
}

/** What can be animated. */
internal enum class Part { OPEN, CLOSE, MINIMIZE, RESTORE }

/** The values with a slider, in percent. */
internal enum class Setting(val key: String, val part: Part, val range: IntRange, val property: String? = null) {
    OPEN_SPEED("open_speed", Part.OPEN, 50..150),
    OPEN_BEND("open_bend", Part.OPEN, 0..150, "funnel"),
    OPEN_STRETCH("open_stretch", Part.OPEN, 0..150),
    CLOSE_SPEED("close_speed", Part.CLOSE, 50..150),
    CLOSE_BEND("close_bend", Part.CLOSE, 0..150, "funnel"),
    CLOSE_STRETCH("close_stretch", Part.CLOSE, 0..150),
    LIFT("lift", Part.CLOSE, 0..200),
    CORNERS("corners", Part.CLOSE, 0..200),
    MINIMIZE_SPEED("minimize_speed", Part.MINIMIZE, 50..150),
    MINIMIZE_BEND("minimize_bend", Part.MINIMIZE, 0..150),
    MINIMIZE_STRETCH("minimize_stretch", Part.MINIMIZE, 0..150),
    RESTORE_SPEED("restore_speed", Part.RESTORE, 50..150),
    RESTORE_BEND("restore_bend", Part.RESTORE, 0..150),
    RESTORE_STRETCH("restore_stretch", Part.RESTORE, 0..150),
}
