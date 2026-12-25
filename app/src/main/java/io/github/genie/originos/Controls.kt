package io.github.genie.originos

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import kotlin.math.roundToInt

/** The colours of the system's settings. */
internal class Palette(context: Context) {
    val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private fun pick(light: Long, night: Long) = (if (dark) night else light).toInt()
    val back = pick(0xFFF2F2F2, 0xFF000000)
    val group = pick(0xFFFFFFFF, 0xFF202020)
    val text = pick(0xFF1A1A1A, 0xFFE6E6E6)
    val quiet = pick(0xFF7A7A7A, 0xFF969696)
    val line = pick(0xFFE6E6E6, 0xFF363636)
    val track = pick(0xFFDADADA, 0xFF4B4B4B)
    /** Inside a knob. */
    val hole = pick(0xFFFFFFFF, 0xFF000000)
    val accent = context.getColor(if (dark) android.R.color.system_accent1_300 else android.R.color.system_accent1_600)
}

/** The switch of OriginOS: a ring on a bar, or in an outline when off. */
@SuppressLint("ViewConstructor")
internal class Toggle(context: Context, private val palette: Palette) : View(context) {
    private val unit = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var at = 0f
    private var animator: ValueAnimator? = null

    var checked = false
        set(value) {
            if (field == value) return
            field = value
            animator?.cancel()
            if (!isLaidOut) { at = if (value) 1f else 0f; invalidate(); return }
            animator = ValueAnimator.ofFloat(at, if (value) 1f else 0f).apply {
                duration = 180
                addUpdateListener { at = it.animatedValue as Float; invalidate() }
                start()
            }
        }

    override fun onMeasure(width: Int, height: Int) = setMeasuredDimension((44 * unit).roundToInt(), (28 * unit).roundToInt())

    override fun onDraw(canvas: Canvas) {
        val y = height / 2f
        val stroke = 2.5f * unit
        val left = 2 * unit
        val right = width - 2 * unit
        paint.style = Paint.Style.FILL
        paint.color = palette.accent
        paint.alpha = (90 * at).toInt()
        canvas.drawRoundRect(left, y - 6.5f * unit, right, y + 6.5f * unit, 7 * unit, 7 * unit, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.color = palette.quiet
        paint.alpha = (150 * (1 - at)).toInt()
        val half = 10 * unit - stroke / 2
        canvas.drawRoundRect(left + stroke / 2, y - half, right - stroke / 2, y + half, half, half, paint)
        val radius = (10 + at) * unit
        val x = left + radius + (right - left - 2 * radius) * at
        paint.style = Paint.Style.FILL
        paint.color = blend(palette.quiet, palette.accent, at)
        canvas.drawCircle(x, y, radius, paint)
        paint.color = blend(palette.group, palette.hole, at)
        canvas.drawCircle(x, y, radius - stroke, paint)
    }

    private fun blend(from: Int, to: Int, part: Float) = android.animation.ArgbEvaluator().evaluate(part, from, to) as Int
}

/** The slider of OriginOS, with a dot on the bar at 100 %. */
@SuppressLint("ViewConstructor")
internal class Slider(context: Context, private val palette: Palette, private val usual: Float) : SeekBar(context) {
    private val unit = resources.displayMetrics.density
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        fun bar(color: Int) = GradientDrawable().apply { cornerRadius = 2 * unit; setColor(color) }
        progressDrawable = LayerDrawable(arrayOf(bar(palette.track), ClipDrawable(bar(palette.accent), Gravity.START, ClipDrawable.HORIZONTAL))).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
            for (i in 0..1) { setLayerHeight(i, (4 * unit).roundToInt()); setLayerGravity(i, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL) }
        }
        thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.hole)
            setStroke((3 * unit).roundToInt(), palette.accent)
            setSize((18 * unit).roundToInt(), (18 * unit).roundToInt())
        }
        thumbOffset = (9 * unit).roundToInt()
        splitTrack = false
        background = null
        setPadding((9 * unit).roundToInt(), 0, (9 * unit).roundToInt(), 0)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val here = progress.toFloat() / max
        val way = width - paddingLeft - paddingRight
        if (kotlin.math.abs(here - usual) * way < 11 * unit) return
        val x = paddingLeft + usual * way
        dot.color = if (here > usual) palette.group else palette.quiet
        canvas.drawCircle(if (layoutDirection == LAYOUT_DIRECTION_RTL) width - x else x, height / 2f, (if (here > usual) 1.2f else 2f) * unit, dot)
    }
}

/** Makes a row speak as one switch. */
internal class SwitchRow(private val checked: () -> Boolean) : View.AccessibilityDelegate() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        @Suppress("DEPRECATION")
        info.isChecked = checked()
    }
}
