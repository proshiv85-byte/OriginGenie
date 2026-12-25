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

/** What the settings screen stores, and what the launcher reads before every animation. */
internal data class Config(
    val on: Boolean = true,
    val open: Style = Style(),
    val close: Style = Style(),
    /** How high a window flies when it is flicked away. */
    val lift: Float = 1f,
    val corners: Float = 1f,
) {
    fun style(opening: Boolean) = if (opening) open else close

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
            fun switch(key: String, property: String? = null) =
                if (stored != null && stored.contains(key)) stored.getBoolean(key, true) else property?.let(::property) != 0
            return Config(
                switch(ON),
                Style(switch(OPEN_ON, "open"), percent(Setting.OPEN_SPEED), percent(Setting.OPEN_BEND), percent(Setting.OPEN_STRETCH)),
                Style(switch(CLOSE_ON, "close"), percent(Setting.CLOSE_SPEED), percent(Setting.CLOSE_BEND), percent(Setting.CLOSE_STRETCH)),
                percent(Setting.LIFT), percent(Setting.CORNERS))
        }

        const val ON = "on"
        const val OPEN_ON = "open_on"
        const val CLOSE_ON = "close_on"

        private val get by lazy {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
        }

        private fun property(key: String) =
            runCatching { get.invoke(null, "persist.genie.$key", "") as String }.getOrNull()?.toIntOrNull()
    }
}

/** The values with a slider, in percent. */
internal enum class Setting(val key: String, val range: IntRange, val property: String? = null) {
    OPEN_SPEED("open_speed", 50..150),
    OPEN_BEND("open_bend", 0..150, "funnel"),
    OPEN_STRETCH("open_stretch", 0..150),
    CLOSE_SPEED("close_speed", 50..150),
    CLOSE_BEND("close_bend", 0..150, "funnel"),
    CLOSE_STRETCH("close_stretch", 0..150),
    LIFT("lift", 0..200),
    CORNERS("corners", 0..200),
}
