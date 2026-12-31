package io.github.genie.originos

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

/**
 * This phone's home screen in small, with its own apps on it. The window that opens is the settings
 * screen itself, as it looks right now. It is moved and bent by the code the launcher uses, at the
 * real size, and only when something was changed or touched.
 */
@SuppressLint("ViewConstructor")
internal class Preview(context: Context, dark: Boolean, private val config: () -> Config) :
    View(context), Choreographer.FrameCallback {
    private enum class Phase { HOME, OPENING, APP, CLOSING, HELD }

    /** The home screen without its wallpaper, and the icon that opens. */
    private var home: Bitmap? = null
    private var places = emptyList<RectF>()
    private var place = RectF(443f, 2188f, 667f, 2412f)
    private var icon: Bitmap? = null
    private var plate = 0

    private var phase = Phase.HOME
    private var motion: WindowMotion? = null
    private var geometry = WindowGeometry(W, H, RectF(place))
    private var sheet = Sheet()
    private var page: BitmapShader? = null
    private var since = 0.0
    private var last = 0L
    private var ticking = false

    private val screen = Path().apply { addRoundRect(0f, 0f, W.toFloat(), H.toFloat(), RADIUS, RADIUS, Path.Direction.CW) }
    private val outline = Path()
    private val shader = RuntimeShader(Sheet.SHADER)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val source = Home(context, dark)
    private val wall = source.color()
    private var wallpaper: Bitmap? = null
    init {
        contentDescription = context.getString(R.string.preview)
        isClickable = true
    }

    /** Looks for a new picture of the home screen, then calls [ready]. */
    fun load(ready: () -> Unit) = Thread {
        runCatching {
            val still = source.wallpaper()
            val page = source.page()
            val found = page?.let(source::places)?.map { RectF(it).apply { scale(W.toFloat() / page.width) } }.orEmpty()
            // A picture without icons is of something else.
            val (shown, where) = if (found.size >= 4) page!! to found else plain()
            post {
                home = shown
                places = where
                wallpaper = still
                choose(where.minBy { hypot(it.centerX() - 555f, it.centerY() - 2300f) })
                ready()
            }
        }.onFailure { Log.e("No home screen for the preview", it) }
    }.start()

    /** A home screen of this phone's apps, for as long as there is no picture. */
    private fun plain(): Pair<Bitmap, List<RectF>> {
        val rows = listOf(1640f, 1970f, 2300f, 2860f)
        val where = rows.flatMap { y -> COLUMNS.map { x -> RectF(x - ICON / 2, y - ICON / 2, x + ICON / 2, y + ICON / 2) } }
        val page = Bitmap.createBitmap(W / 3, H / 3, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(page)
        canvas.scale(1 / 3f, 1 / 3f)
        fill.color = 0x24FFFFFF
        canvas.drawRoundRect(75f, 2690f, W - 75f, 3030f, 130f, 130f, fill)
        source.icons(where.size, (ICON / 2).toInt()).forEachIndexed { i, one -> canvas.drawBitmap(one, null, where[i], Paint(Paint.FILTER_BITMAP_FLAG)) }
        return page to where
    }

    private fun RectF.scale(by: Float) = set(left * by, top * by, right * by, bottom * by)

    private fun choose(where: RectF) {
        val page = home ?: return
        place = where
        val by = page.width.toFloat() / W
        val x = (where.left * by).toInt().coerceIn(0, page.width - 1)
        val y = (where.top * by).toInt().coerceIn(0, page.height - 1)
        val one = Bitmap.createBitmap(page, x, y, (where.width() * by).toInt().coerceAtMost(page.width - x), (where.height() * by).toInt().coerceAtMost(page.height - y))
        icon = one
        plate = one.getPixel(one.width / 2, one.height / 10) or 0xFF000000.toInt()
        phase = Phase.HOME
        invalidate()
    }

    /** Plays this direction; an app that opens is closed again. */
    fun play(opening: Boolean) = start(if (opening) Phase.OPENING else Phase.CLOSING)

    /** Keeps the window halfway, to show what a setting does to its shape. */
    fun hold(opening: Boolean) {
        if (phase != Phase.HELD || motion?.opening != opening) {
            launch(opening)
            phase = Phase.HELD
            motion?.advance(-1f, if (opening) .11 else .15)
        }
        shape(0.0)
        invalidate()
    }

    private fun start(to: Phase) {
        phase = to
        since = 0.0
        if (to == Phase.OPENING || to == Phase.CLOSING) {
            launch(to == Phase.OPENING)
            shape(0.0)
        }
        if (!ticking && isAttachedToWindow) {
            ticking = true
            last = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
        invalidate()
    }

    private fun launch(opening: Boolean) {
        val now = config()
        val icon = place
        val full = RectF(0f, 0f, W.toFloat(), H.toFloat())
        val speed = style(now, opening).speed
        // A closing starts the way a quick swipe up does.
        val usual = LegSpec.default(opening)
        val leg = if (opening) usual else LegSpec(usual.x, usual.y.at(FLICK_UP), usual.width.at(FLICK_WIDTH), usual.crop)
        geometry = WindowGeometry(W, H, RectF(icon))
        motion = WindowMotion(W, H, RectF(icon), if (opening) RectF(icon) else full, opening, leg.paced(speed), speed,
            if (now.on && now.close.on) now.lift else 0f)
        sheet = Sheet()
        page = snapshot()
    }

    private fun SpringSpec.at(velocity: Float) = SpringSpec(omega, damping, velocity, easing)

    /** Without the genie the window stays a rectangle. */
    private fun style(now: Config, opening: Boolean) = now.style(opening).let { if (now.on && it.on) it else FLAT }

    private fun shape(seconds: Double) {
        val motion = motion ?: return
        val now = config()
        val style = style(now, motion.opening)
        sheet.update(motion, geometry, style.bend, ICON_RADIUS, RADIUS, seconds, style.stretch, now.corners)
        if (motion.opening) sheet.straighten(motion.openness)
    }

    /** The settings screen as it is now. The preview on it shows the home screen. */
    private fun snapshot(): BitmapShader? {
        val root = rootView
        if (root.width == 0 || root.height == 0) return null
        val bitmap = Bitmap.createBitmap(W / 2, H / 2, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).run {
            scale(bitmap.width.toFloat() / root.width, bitmap.height.toFloat() / root.height)
            root.draw(this)
        }
        return BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(2f, 2f) })
        }
    }

    override fun doFrame(time: Long) {
        if (!ticking) return
        val seconds = if (last == 0L) 0.0 else ((time - last) * 1e-9).coerceIn(0.0, .05)
        last = time
        since += seconds
        val motion = motion
        when (phase) {
            Phase.HOME, Phase.HELD -> { ticking = false; return }
            Phase.APP -> if (since > PAUSE) start(Phase.CLOSING)
            else -> if (motion != null) {
                motion.advance(-1f, seconds)
                shape(seconds)
                val arrived = if (motion.opening) motion.travel > .998f
                    else motion.travel < .002f && abs(motion.pose.centerY - geometry.icon.centerY()) < 3f
                if (since > .25 && arrived || since > 4) start(if (motion.opening) Phase.APP else Phase.HOME)
            }
        }
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        ticking = false
        phase = Phase.HOME
    }

    override fun onMeasure(width: Int, height: Int) {
        val h = MeasureSpec.getSize(height)
        setMeasuredDimension(h * W / H, h)
    }

    override fun onDraw(canvas: Canvas) {
        val scale = width.toFloat() / W
        canvas.scale(scale, scale)
        canvas.clipPath(screen)
        canvas.drawColor(wall)
        wallpaper?.let {
            // Fills the screen, as wallpapers do.
            val size = maxOf(W.toFloat() / it.width, H.toFloat() / it.height)
            val x = it.width * size / 2
            val y = it.height * size / 2
            canvas.drawBitmap(it, null, RectF(W / 2f - x, H / 2f - y, W / 2f + x, H / 2f + y), picture.also { paint -> paint.shader = null; paint.alpha = 255 })
        }
        // In its own picture the preview is at rest.
        val away = phase != Phase.HOME && canvas.isHardwareAccelerated
        home?.let {
            canvas.save()
            // The icon that opened has left its place.
            if (away) canvas.clipOutRect(place.left - 6, place.top - 6, place.right + 6, place.bottom + 6)
            canvas.drawBitmap(it, null, RectF(0f, 0f, W.toFloat(), H.toFloat()), picture.also { paint -> paint.shader = null; paint.alpha = 255 })
            canvas.restore()
        }
        if (!away) return
        val motion = motion ?: return
        val page = page ?: return
        if (phase == Phase.APP) {
            canvas.drawPath(screen, picture.also { it.shader = page; it.alpha = 255 })
            return
        }
        outline.rewind()
        sheet.outline { x, y -> if (outline.isEmpty) outline.moveTo(x, y) else outline.lineTo(x, y) }
        outline.close()
        shader.setInputShader("page", page)
        shader.setFloatUniform("size", W.toFloat(), H.toFloat())
        shader.setFloatUniform("span", sheet.top, sheet.bottom)
        shader.setFloatUniform("left", sheet.left)
        shader.setFloatUniform("right", sheet.right)
        shader.setFloatUniform("squeeze", sheet.squeeze)
        shader.setFloatUniform("hanging", if (sheet.hanging) 1f else 0f)
        canvas.drawPath(outline, picture.also { it.shader = shader; it.alpha = 255 })
        val covered = (255 * Curves.iconCover(motion.openness, motion.opening)).toInt().coerceIn(0, 255)
        val icon = icon ?: return
        if (covered == 0) return
        fill.color = plate
        fill.alpha = covered
        canvas.drawPath(outline, fill)
        val x = (sheet.x(sheet.left, .5f) + sheet.x(sheet.right, .5f)) / 2
        val y = (sheet.top + sheet.bottom) / 2
        canvas.drawBitmap(icon, null, RectF(x - place.width() / 2, y - place.height() / 2, x + place.width() / 2, y + place.height() / 2),
            picture.also { it.shader = null; it.alpha = covered })
    }

    /** Opens from the icon that was touched. */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val x = event.x * W / width
            val y = event.y * H / height
            places.minByOrNull { hypot(it.centerX() - x, it.centerY() - y) }?.let(::choose)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        play(true)
        return true
    }

    private companion object {
        const val W = 1440
        const val H = 3168
        const val RADIUS = 150f
        const val ICON = 224f
        /** In window pixels, as the launcher counts it. */
        const val ICON_RADIUS = 578f
        const val PAUSE = .6
        /** A quick swipe up, as recorded. */
        const val FLICK_UP = -1259f
        const val FLICK_WIDTH = -9726f
        val FLAT = Style(bend = 0f, stretch = 0f)
        val COLUMNS = listOf(225f, 555f, 885f, 1215f)
    }
}
