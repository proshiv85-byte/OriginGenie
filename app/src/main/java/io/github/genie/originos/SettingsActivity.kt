package io.github.genie.originos

import android.app.Activity
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/** Tunes the animation. Every change is stored at once, and the launcher reads it at its next animation. */
class SettingsActivity : Activity() {
    private lateinit var stored: SharedPreferences
    private lateinit var config: Config
    private lateinit var preview: Preview
    private lateinit var palette: Palette
    /** Brings a control in line with [config]. */
    private val refreshers = ArrayList<() -> Unit>()
    private var connected = true
    private var played = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        stored = open()
        config = Config.read(stored)
        if (!stored.contains(Config.ON)) store()
        palette = Palette(this)
        setContentView(content())
        refresh()
    }

    /** LSPosed lets the launcher read a "world readable" file. Without LSPosed, Android refuses to make one. */
    @Suppress("DEPRECATION")
    private fun open(): SharedPreferences = try {
        getSharedPreferences(Config.FILE, MODE_WORLD_READABLE)
    } catch (_: SecurityException) {
        connected = false
        getSharedPreferences("disconnected", MODE_PRIVATE)
    }

    override fun onStart() {
        super.onStart()
        HomeStore.changed = { runOnUiThread { preview.load {} } }
        HomeStore.ask(this)
    }

    override fun onStop() {
        HomeStore.changed = null
        super.onStop()
    }

    private fun value(setting: Setting) = (100 * when (setting) {
        Setting.OPEN_SPEED -> config.open.speed
        Setting.OPEN_BEND -> config.open.bend
        Setting.OPEN_STRETCH -> config.open.stretch
        Setting.CLOSE_SPEED -> config.close.speed
        Setting.CLOSE_BEND -> config.close.bend
        Setting.CLOSE_STRETCH -> config.close.stretch
        Setting.LIFT -> config.lift
        Setting.CORNERS -> config.corners
        Setting.MINIMIZE_SPEED -> config.minimize.speed
        Setting.MINIMIZE_BEND -> config.minimize.bend
        Setting.MINIMIZE_STRETCH -> config.minimize.stretch
        Setting.RESTORE_SPEED -> config.restore.speed
        Setting.RESTORE_BEND -> config.restore.bend
        Setting.RESTORE_STRETCH -> config.restore.stretch
    }).roundToInt()

    private fun with(setting: Setting, percent: Int): Config {
        val v = percent / 100f
        return when (setting) {
            Setting.OPEN_SPEED -> config.copy(open = config.open.copy(speed = v))
            Setting.OPEN_BEND -> config.copy(open = config.open.copy(bend = v))
            Setting.OPEN_STRETCH -> config.copy(open = config.open.copy(stretch = v))
            Setting.CLOSE_SPEED -> config.copy(close = config.close.copy(speed = v))
            Setting.CLOSE_BEND -> config.copy(close = config.close.copy(bend = v))
            Setting.CLOSE_STRETCH -> config.copy(close = config.close.copy(stretch = v))
            Setting.LIFT -> config.copy(lift = v)
            Setting.CORNERS -> config.copy(corners = v)
            Setting.MINIMIZE_SPEED -> config.copy(minimize = config.minimize.copy(speed = v))
            Setting.MINIMIZE_BEND -> config.copy(minimize = config.minimize.copy(bend = v))
            Setting.MINIMIZE_STRETCH -> config.copy(minimize = config.minimize.copy(stretch = v))
            Setting.RESTORE_SPEED -> config.copy(restore = config.restore.copy(speed = v))
            Setting.RESTORE_BEND -> config.copy(restore = config.restore.copy(bend = v))
            Setting.RESTORE_STRETCH -> config.copy(restore = config.restore.copy(stretch = v))
        }
    }

    private fun store() {
        val edit = stored.edit()
        edit.putBoolean(Config.ON, config.on).putBoolean(Config.OPEN_ON, config.open.on).putBoolean(Config.CLOSE_ON, config.close.on)
            .putBoolean(Config.MINIMIZE_ON, config.minimize.on).putBoolean(Config.RESTORE_ON, config.restore.on)
        for (setting in Setting.entries) edit.putInt(setting.key, value(setting))
        edit.apply()
    }

    private fun change(to: Config) {
        config = to
        store()
        refresh()
    }

    private fun refresh() = refreshers.forEach { it() }

    private fun content(): View {
        val root = column().apply { setBackgroundColor(palette.back) }
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, 0)
            insets
        }
        root.addView(text(R.string.title, 28f, palette.text, medium = true).apply { setPadding(dp(MARGIN + 4), dp(18), dp(MARGIN), dp(14)) })

        preview = Preview(this, palette.dark) { config }
        root.addView(group().apply {
            addView(preview, LinearLayout.LayoutParams(WRAP_CONTENT, dp(236)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(18) })
            addView(text(R.string.tap, 12f, palette.quiet).apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(8), dp(12), dp(12)) })
            addView(line(0))
            addView(presets(), LinearLayout.LayoutParams(MATCH_PARENT, dp(52)))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(MARGIN), 0, dp(MARGIN), dp(6)) })

        val list = column().apply { setPadding(dp(MARGIN), dp(8), dp(MARGIN), 0) }
        if (!connected) list.addView(group().apply { addView(text(R.string.disconnected, 15f, palette.text).apply { setPadding(dp(INSET), dp(14), dp(INSET), dp(14)) }) },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        list.addView(group().apply {
            addView(switch(R.string.genie, { config.on }) { change(config.copy(on = it)); preview.play(Part.OPEN) })
        })
        list.addView(caption(R.string.opening))
        list.addView(group().apply {
            addView(switch(R.string.bend_opening, { config.open.on }) { change(config.copy(open = config.open.copy(on = it))); preview.play(Part.OPEN) })
            for ((name, setting) in listOf(R.string.speed to Setting.OPEN_SPEED, R.string.bend to Setting.OPEN_BEND, R.string.stretch to Setting.OPEN_STRETCH)) {
                addView(line(INSET))
                addView(slider(name, setting))
            }
        })
        list.addView(caption(R.string.closing))
        list.addView(group().apply {
            addView(switch(R.string.bend_closing, { config.close.on }) { change(config.copy(close = config.close.copy(on = it))); preview.play(Part.CLOSE) })
            for ((name, setting) in listOf(R.string.speed to Setting.CLOSE_SPEED, R.string.bend to Setting.CLOSE_BEND, R.string.stretch to Setting.CLOSE_STRETCH,
                R.string.lift to Setting.LIFT)) {
                addView(line(INSET))
                addView(slider(name, setting))
            }
        })
        list.addView(caption(R.string.both))
        list.addView(group().apply { addView(slider(R.string.corners, Setting.CORNERS)) })
        list.addView(caption(R.string.minimizing))
        list.addView(group().apply {
            addView(switch(R.string.bend_minimizing, { config.minimize.on }) { change(config.copy(minimize = config.minimize.copy(on = it))); preview.play(Part.MINIMIZE) })
            for ((name, setting) in listOf(R.string.speed to Setting.MINIMIZE_SPEED, R.string.bend to Setting.MINIMIZE_BEND, R.string.stretch to Setting.MINIMIZE_STRETCH)) {
                addView(line(INSET))
                addView(slider(name, setting))
            }
        })
        list.addView(caption(R.string.restoring))
        list.addView(group().apply {
            addView(switch(R.string.bend_restoring, { config.restore.on }) { change(config.copy(restore = config.restore.copy(on = it))); preview.play(Part.RESTORE) })
            for ((name, setting) in listOf(R.string.speed to Setting.RESTORE_SPEED, R.string.bend to Setting.RESTORE_BEND, R.string.stretch to Setting.RESTORE_STRETCH)) {
                addView(line(INSET))
                addView(slider(name, setting))
            }
        })
        list.addView(text(R.string.window_hint, 13f, palette.quiet).apply { setPadding(dp(4), dp(12), dp(4), 0) })
        list.addView(text(R.string.hint, 13f, palette.quiet).apply { setPadding(dp(4), dp(12), dp(4), dp(12)) })

        root.addView(object : ScrollView(this) {
            // Fades out under the preview only.
            override fun getBottomFadingEdgeStrength() = 0f
        }.apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(20))
            clipToPadding = false
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(0, 0, 0, insets.getInsets(WindowInsets.Type.systemBars()).bottom)
                insets
            }
            addView(list)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        preview.load { if (!played) preview.play(Part.OPEN); played = true }
        return root
    }

    /** One row of four, the chosen one in the accent colour. */
    private fun presets() = LinearLayout(this).apply {
        PRESETS.forEachIndexed { i, (name, preset) ->
            if (i > 0) addView(View(context).apply { setBackgroundColor(palette.line) },
                LinearLayout.LayoutParams(1, dp(18)).apply { gravity = Gravity.CENTER_VERTICAL })
            addView(text(name, 15f, palette.text).apply {
                gravity = Gravity.CENTER
                background = touch()
                setOnClickListener {
                    change(preset.copy(on = config.on, open = preset.open.copy(on = config.open.on), close = preset.close.copy(on = config.close.on),
                        minimize = preset.close.copy(on = config.minimize.on), restore = preset.open.copy(on = config.restore.on)))
                    preview.play(Part.OPEN)
                }
                refreshers += {
                    isSelected = Setting.entries.all { value(it) == value(it, preset.copy(minimize = preset.close, restore = preset.open)) }
                    setTextColor(if (isSelected) palette.accent else palette.quiet)
                    typeface = if (isSelected) MEDIUM else Typeface.DEFAULT
                }
            }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }
    }

    private fun slider(name: Int, setting: Setting): View {
        val number = text(R.string.percent, 15f, palette.quiet)
        val bar = Slider(this, palette, (100 - setting.range.first).toFloat() / (setting.range.last - setting.range.first))
        bar.max = (setting.range.last - setting.range.first) / STEP
        bar.contentDescription = getString(name)
        // Speed and height only show in motion.
        val shape = setting !in listOf(Setting.OPEN_SPEED, Setting.CLOSE_SPEED, Setting.MINIMIZE_SPEED, Setting.RESTORE_SPEED, Setting.LIFT)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(view: SeekBar, progress: Int, byUser: Boolean) {
                if (!byUser) return
                change(with(setting, setting.range.first + progress * STEP))
                if (shape) preview.hold(setting.part)
            }
            override fun onStartTrackingTouch(view: SeekBar) { if (shape) preview.hold(setting.part) }
            override fun onStopTrackingTouch(view: SeekBar) = preview.play(setting.part)
        })
        val all = column().apply {
            setPadding(0, dp(13), 0, dp(6))
            addView(LinearLayout(context).apply {
                setPadding(dp(INSET), 0, dp(INSET), 0)
                addView(text(name, 16f, palette.text), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(number)
            })
            // The knob's own margin lines the bar up with the text.
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(36)).apply { setMargins(dp(INSET - 9), 0, dp(INSET - 9), 0) })
        }
        refreshers += {
            val now = value(setting)
            bar.progress = ((now - setting.range.first) / STEP.toFloat()).roundToInt()
            number.text = getString(R.string.percent, now)
            bar.stateDescription = number.text
            val on = config.on && (setting == Setting.CORNERS || when (setting.part) {
                Part.OPEN -> config.open.on
                Part.CLOSE -> config.close.on
                Part.MINIMIZE -> config.minimize.on
                Part.RESTORE -> config.restore.on
            })
            bar.isEnabled = on
            all.alpha = if (on) 1f else .4f
        }
        return all
    }

    private fun switch(name: Int, now: () -> Boolean, set: (Boolean) -> Unit) = LinearLayout(this).apply {
        val toggle = Toggle(context, palette)
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(54)
        setPadding(dp(INSET), 0, dp(INSET - 2), 0)
        background = touch()
        addView(text(name, 16f, palette.text), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(toggle)
        accessibilityDelegate = SwitchRow(now)
        setOnClickListener { set(!now()) }
        refreshers += { toggle.checked = now() }
    }

    private fun value(setting: Setting, of: Config): Int {
        val mine = config
        config = of
        return value(setting).also { config = mine }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun group() = column().apply {
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(palette.group) }
        clipToOutline = true
    }
    private fun caption(name: Int) = text(name, 14f, palette.quiet).apply { setPadding(dp(4), dp(20), dp(4), dp(8)) }
    private fun line(inset: Int) = View(this).apply {
        setBackgroundColor(palette.line)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { marginStart = dp(inset) }
    }
    private fun touch() = RippleDrawable(ColorStateList.valueOf(palette.quiet and 0xFFFFFF or 0x22000000), null, ColorDrawable(palette.text))
    private fun text(content: Int, size: Float, color: Int, medium: Boolean = false) = TextView(this).apply {
        if (content != R.string.percent) setText(content)
        textSize = size
        setTextColor(color)
        if (medium) typeface = MEDIUM
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val STEP = 5
        const val MARGIN = 20
        const val INSET = 16
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val PRESETS = listOf(
            R.string.standard to Config(),
            R.string.subtle to Config(open = Style(speed = 1.1f, bend = .6f, stretch = .7f), close = Style(speed = 1.1f, bend = .6f, stretch = .7f), lift = .5f),
            R.string.dramatic to Config(open = Style(speed = .85f, bend = 1.4f, stretch = 1.2f), close = Style(speed = .85f, bend = 1.4f, stretch = 1.2f), lift = 1.4f),
            R.string.snappy to Config(open = Style(speed = 1.35f), close = Style(speed = 1.35f)))
    }
}
